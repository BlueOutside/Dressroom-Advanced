package dev.denver.dressroomadvanced;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Surface;
import android.view.TextureView;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Isolated {@link MediaPlayer} + {@link TextureView} controller that executes all binder/codec setup
 * on a dedicated daemon {@link HandlerThread} and keeps {@code TextureView} hidden at
 * {@code alpha = 0f} until the first real decoded video frame reaches the surface.
 */
final class LiveCoverPlayer implements TextureView.SurfaceTextureListener {
    private static final long REVEAL_DURATION_MS = 260L;

    interface FrameListener {
        void onFirstFrameRevealed();

        void onVideoFrameUpdated();
    }

    private static HandlerThread sharedThread;
    private static Handler sharedWorker;
    private static final class Stills {
        static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(1, 1, 0L,
                TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, "DressroomCoverStill");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Matrix transformMatrix = new Matrix();
    private final AtomicLong generation = new AtomicLong();
    private final Object positionLock = new Object();
    private long positionEpoch; // Guarded by positionLock; independent of surface replacement.

    private TextureView textureView;
    private SurfaceTexture surfaceTexture;
    private FrameListener frameListener;

    private String currentKey = "";
    private File currentFile;
    private volatile boolean desiredPlaying;
    private boolean prepared;
    private boolean firstFrameRendered;
    private boolean holdingPausedFrame;
    private boolean revealHeld;
    private long hiddenFrameTimestamp;
    private float targetOpacity = 1f;
    private float revealMix;
    private final ValueAnimator reveal = ValueAnimator.ofFloat(0f, 1f);
    private volatile int resumePositionMs;
    private int viewWidth;
    private int viewHeight;
    private int videoWidth;
    private int videoHeight;
    private int viewportWidth, viewportHeight;
    private final Object stillLock = new Object();
    private StillRead pendingStill;

    // Owned exclusively by workerHandler thread.
    private MediaPlayer workerPlayer;
    private Surface workerSurface;
    private boolean workerPrepared;
    private boolean workerPlaying;

    LiveCoverPlayer(FrameListener frameListener) {
        this.frameListener = frameListener;
        reveal.setDuration(REVEAL_DURATION_MS);
        reveal.addUpdateListener(animation -> {
            revealMix = animation.getAnimatedFraction();
            applyOpacity();
            if (this.frameListener != null) this.frameListener.onVideoFrameUpdated();
        });
    }

    private static synchronized Handler worker() {
        if (sharedWorker == null) {
            sharedThread = new HandlerThread("DressroomLiveCover");
            sharedThread.setDaemon(true);
            sharedThread.start();
            sharedWorker = new Handler(sharedThread.getLooper());
        }
        return sharedWorker;
    }

    void bind(TextureView view) {
        if (textureView == view) return;
        if (textureView != null) {
            textureView.setSurfaceTextureListener(null);
        }
        textureView = view;
        if (view != null) {
            view.setOpaque(false);
            view.setAlpha(0f);
            view.setPivotX(0f);
            view.setPivotY(0f);
            view.setSurfaceTextureListener(this);
            if (view.isAvailable() && view.getSurfaceTexture() != null) {
                onSurfaceTextureAvailable(
                        view.getSurfaceTexture(), view.getWidth(), view.getHeight());
            }
        }
    }

    boolean isVideoVisible() {
        return ((desiredPlaying && firstFrameRendered) || holdingPausedFrame)
                && textureView != null
                && textureView.getAlpha() > 0.01f;
    }

    boolean isHoldingPausedFrame() {
        return holdingPausedFrame;
    }

    float revealMix() {
        if (holdingPausedFrame) return 1f;
        return desiredPlaying && firstFrameRendered ? revealMix : 0f;
    }

    int videoWidth() {
        return videoWidth;
    }

    int videoHeight() {
        return videoHeight;
    }

    void play(String assetKey, File mp4File, float opacity) {
        if (assetKey == null || assetKey.isEmpty() || mp4File == null) {
            pauseAndHide();
            return;
        }
        targetOpacity = Math.max(0f, Math.min(1f, opacity));
        boolean sameAsset = assetKey.equals(currentKey) && mp4File.equals(currentFile);
        if (sameAsset && desiredPlaying) {
            applyOpacity();
            return;
        }
        if (!mp4File.isFile()) {
            pauseAndHide();
            return;
        }

        desiredPlaying = true;
        if (sameAsset && prepared) {
            if (holdingPausedFrame) {
                holdingPausedFrame = false;
                firstFrameRendered = true;
                revealMix = 1f;
                applyOpacity();
            }
            long seq = generation.get();
            SurfaceTexture st = surfaceTexture;
            worker().post(() -> resumeOnWorker(seq, st));
            return;
        }

        currentKey = assetKey;
        currentFile = mp4File;
        prepared = false;
        firstFrameRendered = false;
        holdingPausedFrame = false;
        videoWidth = 0;
        videoHeight = 0;
        hideTextureImmediately();

        long seq = advanceGeneration(!sameAsset);
        SurfaceTexture st = surfaceTexture;
        if (st != null) {
            worker().post(() -> prepareOnWorker(seq, mp4File, st));
        }
    }

    void updateOpacity(float opacity) {
        targetOpacity = Math.max(0f, Math.min(1f, opacity));
        applyOpacity();
    }

    void holdReveal(boolean held) {
        if (revealHeld == held) return;
        revealHeld = held;
        if (!held && desiredPlaying && firstFrameRendered && revealMix == 0f && !reveal.isStarted())
            reveal.start();
    }

    void pauseAndHide() {
        boolean wasHolding = holdingPausedFrame;
        if (!desiredPlaying && !wasHolding) return;
        desiredPlaying = false;
        firstFrameRendered = false;
        holdingPausedFrame = false;
        hideTextureImmediately();
        if (!wasHolding) {
            long seq = generation.get();
            worker().post(() -> pauseOnWorker(seq));
        }
    }

    /**
     * Pauses decoding on the worker thread while leaving the last rendered GPU video frame visible
     * on {@link TextureView}, preventing both main-thread {@code getBitmap()} stalls and flashing
     * static artwork while the off-thread AOD still decodes.
     */
    void pauseKeepingFrame() {
        if (!desiredPlaying) return;
        boolean visible = firstFrameRendered && textureView != null && textureView.getAlpha() > 0.01f;
        desiredPlaying = false;
        firstFrameRendered = false;
        if (visible) {
            reveal.cancel();
            revealMix = 1f;
            holdingPausedFrame = true;
            if (textureView.getAlpha() != targetOpacity) textureView.setAlpha(targetOpacity);
            hiddenFrameTimestamp =
                    surfaceTexture == null ? Long.MIN_VALUE : surfaceTexture.getTimestamp();
        } else {
            holdingPausedFrame = false;
            hideTextureImmediately();
        }
        long seq = generation.get();
        worker().post(() -> pauseOnWorker(seq));
    }

    void hidePausedFrame() {
        if (!holdingPausedFrame) return;
        holdingPausedFrame = false;
        hideTextureImmediately();
    }

    void readPausedFrame(File file, Consumer<Bitmap> ready) {
        int width = videoWidth, height = videoHeight;
        long seq = generation.get();
        // Runs after pauseOnWorker, so the still uses that exact paused position.
        worker().post(() -> {
            if (seq != generation.get()) { main.post(() -> ready.accept(null)); return; }
            readStill(file, width, height, resumePositionMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST, ready);
        });
    }

    /** Snapshot position on the worker before a collapse can reset the player on the UI thread. */
    void readClosingFrame(File file, Consumer<Bitmap> ready) {
        int width = videoWidth, height = videoHeight;
        long seq = generation.get();
        worker().post(() -> {
            if (seq != generation.get()) { main.post(() -> ready.accept(null)); return; }
            long position = resumePositionMs;
            if (workerPlayer != null && workerPrepared) {
                try { position = Math.max(0, workerPlayer.getCurrentPosition()); }
                catch (IllegalStateException ignored) {}
            }
            long timeUs = position * 1000L;
            readStill(file, width, height, timeUs, MediaMetadataRetriever.OPTION_CLOSEST, ready);
        });
    }

    void readOpeningFrame(AnimatedCoverProvider.AnimatedCoverAsset asset, Consumer<Bitmap> ready) {
        readStill(asset.videoFile(), asset.videoWidth(), asset.videoHeight(), 0L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC, ready);
    }

    private void readStill(File file, int width, int height, long timeUs,
            int option, Consumer<Bitmap> ready) {
        StillRead request = new StillRead(ready);
        request.task = new FutureTask<>(() -> {
            Bitmap frame = null;
            try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
                retriever.setDataSource(file.getAbsolutePath());
                float scale = Math.min(1f, 1440f / Math.max(width, height));
                frame = width > 0 && height > 0
                        ? retriever.getScaledFrameAtTime(timeUs, option,
                                Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)))
                        : retriever.getFrameAtTime(timeUs, option);
            } catch (IOException | RuntimeException error) {
                DressroomModule.note("Live artwork doze frame unavailable", error);
            }
            request.finish(frame);
            return null;
        });
        synchronized (stillLock) {
            cancelStill();
            pendingStill = request;
            // One in-flight native extraction and one pending read per player.
            // Neither can delay MediaPlayer.pause/start on the codec-control thread.
            Stills.WORKER.execute(request.task);
        }
    }

    private final class StillRead {
        final Consumer<Bitmap> ready;
        final AtomicBoolean finished = new AtomicBoolean();
        FutureTask<Void> task;

        StillRead(Consumer<Bitmap> ready) { this.ready = ready; }

        void finish(Bitmap frame) {
            if (!finished.compareAndSet(false, true)) {
                if (frame != null) frame.recycle();
                return;
            }
            synchronized (stillLock) {
                if (pendingStill == this) pendingStill = null;
            }
            main.post(() -> ready.accept(frame));
        }
    }

    private void cancelStill() {
        synchronized (stillLock) {
            StillRead previous = pendingStill;
            pendingStill = null;
            if (previous != null) {
                previous.task.cancel(false);
                Stills.WORKER.remove(previous.task);
                previous.finish(null);
            }
        }
    }

    void resetMedia() {
        advanceGeneration(true);
        cancelStill();
        desiredPlaying = false;
        prepared = false;
        firstFrameRendered = false;
        currentKey = "";
        currentFile = null;
        videoWidth = 0;
        videoHeight = 0;
        hideTextureImmediately();
        worker().post(this::releaseOnWorker);
    }

    void release() {
        resetMedia();
        if (textureView != null) {
            textureView.setSurfaceTextureListener(null);
            textureView = null;
        }
        surfaceTexture = null;
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
        surfaceTexture = st;
        viewWidth = width;
        viewHeight = height;
        applyCenterCropTransform();
        if (desiredPlaying && currentFile != null && currentFile.isFile()) {
            long seq = advanceGeneration(false);
            firstFrameRendered = false;
            prepared = false;
            hideTextureImmediately();
            File file = currentFile;
            worker().post(() -> prepareOnWorker(seq, file, st));
        }
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
        viewWidth = width;
        viewHeight = height;
        applyCenterCropTransform();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        if (surfaceTexture == st) surfaceTexture = null;
        desiredPlaying = false;
        prepared = false;
        firstFrameRendered = false;
        hideTextureImmediately();
        advanceGeneration(false);
        worker().post(this::releaseOnWorker);
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {
        if (st != surfaceTexture || !desiredPlaying) return;
        if (!firstFrameRendered && prepared && videoWidth > 0 && videoHeight > 0
                && st.getTimestamp() != hiddenFrameTimestamp) {
            markFirstFrameAndReveal(generation.get());
            return;
        }
        if (firstFrameRendered && frameListener != null) {
            frameListener.onVideoFrameUpdated();
        }
    }

    private void hideTextureImmediately() {
        reveal.cancel();
        revealMix = 0f;
        holdingPausedFrame = false;
        hiddenFrameTimestamp = surfaceTexture == null ? Long.MIN_VALUE : surfaceTexture.getTimestamp();
        if (textureView != null) {
            if (textureView.getAlpha() != 0f) textureView.setAlpha(0f);
        }
    }

    private void applyOpacity() {
        if (textureView == null) return;
        if (holdingPausedFrame) {
            textureView.setAlpha(targetOpacity);
        } else if (desiredPlaying && firstFrameRendered) {
            textureView.setAlpha(targetOpacity * revealMix);
        }
    }

    private void markFirstFrameAndReveal(long seq) {
        if (seq != generation.get() || !desiredPlaying) return;
        boolean newlyRevealed = !firstFrameRendered;
        firstFrameRendered = true;
        if (newlyRevealed) {
            applyCenterCropTransform();
            if (!revealHeld) reveal.start();
            android.util.Log.i(
                    DressroomModule.TAG,
                    "Live cover video frame visible ("
                            + videoWidth
                            + "x"
                            + videoHeight
                            + ") for "
                            + currentKey);
            if (frameListener != null) frameListener.onFirstFrameRevealed();
        }
    }

    private void applyCenterCropTransform() {
        if (textureView == null) return;
        int w = viewWidth > 0 ? viewWidth : textureView.getWidth();
        int h = viewHeight > 0 ? viewHeight : textureView.getHeight();
        if (w <= 0 || h <= 0) return;
        int cropW = viewportWidth > 0 ? viewportWidth : w;
        int cropH = viewportHeight > 0 ? viewportHeight : h;
        float sx = cropW / (float) w, sy = cropH / (float) h;
        if (textureView.getScaleX() != sx) textureView.setScaleX(sx);
        if (textureView.getScaleY() != sy) textureView.setScaleY(sy);
        if (videoWidth <= 0 || videoHeight <= 0) return;
        float uniform = Math.max(cropW / (float) videoWidth, cropH / (float) videoHeight);
        transformMatrix.reset();
        transformMatrix.setScale(videoWidth * uniform / cropW, videoHeight * uniform / cropH,
                w * .5f, h * .5f);
        textureView.setTransform(transformMatrix);
    }

    void setViewportSize(int width, int height) {
        if (viewportWidth == width && viewportHeight == height) return;
        viewportWidth = width;
        viewportHeight = height;
        applyCenterCropTransform();
    }

    private void prepareOnWorker(long seq, File file, SurfaceTexture st) {
        if (seq != generation.get() || st == null) return;
        releaseOnWorker();
        if (!file.isFile()) return;

        MediaPlayer mp = new MediaPlayer();
        Surface surface;
        try {
            surface = new Surface(st);
        } catch (RuntimeException error) {
            mp.release();
            return;
        }
        workerPlayer = mp;
        workerSurface = surface;
        workerPrepared = false;
        workerPlaying = false;

        try {
            mp.setAudioAttributes(
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build());
            mp.setSurface(surface);
            mp.setDataSource(file.getAbsolutePath());
            mp.setLooping(true);
            mp.setVolume(0f, 0f);
            // TextureView applies the crop. Keep the producer buffer in video proportions.
            mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            mp.setOnVideoSizeChangedListener(
                    (player, w, h) ->
                            main.post(
                                    () -> {
                                        if (seq != generation.get()) return;
                                        videoWidth = w;
                                        videoHeight = h;
                                        applyCenterCropTransform();
                                    }));
            mp.setOnPreparedListener(
                    player -> {
                        if (seq != generation.get() || workerPlayer != player) return;
                        workerPrepared = true;
                        int position = resumePositionMs;
                        if (position > 0) {
                            try {
                                player.seekTo(position, MediaPlayer.SEEK_CLOSEST);
                            } catch (IllegalStateException error) {
                                DressroomModule.note("Live artwork resume position unavailable", error);
                            }
                        }
                        main.post(
                                () -> {
                                    if (seq != generation.get()) return;
                                    prepared = true;
                                });
                        if (desiredPlaying) {
                            try {
                                player.start();
                                workerPlaying = true;
                            } catch (IllegalStateException ignored) {
                            }
                        }
                    });
            mp.setOnErrorListener(
                    (player, what, extra) -> {
                        android.util.Log.w(
                                DressroomModule.TAG,
                                "Live cover MediaPlayer error what=" + what + " extra=" + extra);
                        releaseOnWorker();
                        main.post(
                                () -> {
                                    if (seq != generation.get()) return;
                                    prepared = false;
                                    firstFrameRendered = false;
                                    hideTextureImmediately();
                                });
                        return true;
                    });
            mp.prepareAsync();
        } catch (IOException | RuntimeException error) {
            releaseOnWorker();
            DressroomModule.note("Live cover media prepare failed", error);
        }
    }

    private void resumeOnWorker(long seq, SurfaceTexture st) {
        if (seq != generation.get() || workerPlayer == null || !workerPrepared) return;
        try {
            if ((workerSurface == null || !workerSurface.isValid()) && st != null) {
                if (workerSurface != null) workerSurface.release();
                workerSurface = new Surface(st);
                workerPlayer.setSurface(workerSurface);
            }
            if (!workerPlaying) {
                workerPlayer.start();
                workerPlaying = true;
            }
        } catch (IllegalStateException | IllegalArgumentException error) {
            releaseOnWorker();
        }
    }

    private void pauseOnWorker(long seq) {
        long epoch;
        synchronized (positionLock) {
            if (seq != generation.get()) return;
            epoch = positionEpoch;
        }
        if (workerPlayer == null || !workerPrepared) return;
        try {
            if (workerPlaying) {
                if (workerPlayer.isPlaying()) workerPlayer.pause();
                int pos = workerPlayer.getCurrentPosition();
                int duration = workerPlayer.getDuration();
                if (duration > 0 && pos >= duration) pos = pos % duration;
                synchronized (positionLock) {
                    // A binder position read can finish after the UI replaces the track.
                    // Surface replacement can retain this asset's latest paused position.
                    if (epoch == positionEpoch && pos >= 0) resumePositionMs = pos;
                }
            }
            workerPlaying = false;
        } catch (IllegalStateException ignored) {
            workerPlaying = false;
        }
    }

    private long advanceGeneration(boolean resetPosition) {
        synchronized (positionLock) {
            long seq = generation.incrementAndGet();
            if (resetPosition) {
                positionEpoch++;
                resumePositionMs = 0;
            }
            return seq;
        }
    }

    private void releaseOnWorker() {
        workerPrepared = false;
        workerPlaying = false;
        if (workerPlayer != null) {
            try {
                workerPlayer.reset();
            } catch (RuntimeException ignored) {
            }
            try {
                workerPlayer.release();
            } catch (RuntimeException ignored) {
            }
            workerPlayer = null;
        }
        if (workerSurface != null) {
            try {
                workerSurface.release();
            } catch (RuntimeException ignored) {
            }
            workerSurface = null;
        }
    }
}
