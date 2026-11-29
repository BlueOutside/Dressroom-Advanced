package dev.denver.dressroomadvanced;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Syncs a baked {@link VideoDepthTrack} live inside Dressroom's wallpaper editor preview by
 * observing Samsung's {@code SemMediaPlayer} (and {@code android.media.MediaPlayer} fallback) with
 * PLL VSync clock smoothing and zero-hop synchronous cache hits.
 */
final class EditorVideoDepthPreview {
    private static final int PREFETCH_AHEAD = 6;
    private static final long PLAYER_POLL_MS = 32L;
    private static final Set<ClassLoader> installed =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final Object stateLock = new Object();

    private static WeakReference<Object> activePlayer = new WeakReference<>(null);
    private static volatile boolean playerPlaying;
    private static final VideoPlaybackClock playbackClock = new VideoPlaybackClock();
    private static VideoDepthTrack activeTrack;
    private static int trackBytesHash;
    private static int trackBytesLength;
    private static volatile int lastFrameIndex = -1;
    private static volatile int inflightFrameIndex = -1;
    private static volatile int prefetchQueuedUpTo = -1;
    private static volatile boolean frameLoopScheduled;
    private static volatile boolean loggedAttachedPlayer;
    private static volatile boolean loggedFirstFrame;
    private static long lastPlayerPollUptimeMs;
    private static int lastPolledRawPtsMs = -1;

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static final ExecutorService decoder =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "Dressroom-editor-video-depth");
                        thread.setDaemon(true);
                        return thread;
                    });

    private static final Choreographer.FrameCallback frameCallback =
            frameTimeNanos -> {
                frameLoopScheduled = false;
                tick();
            };

    private EditorVideoDepthPreview() {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        int hooked = 0;
        if (hookPlayerClass(module, "com.samsung.android.media.SemMediaPlayer", loader, "sem")) {
            hooked++;
        }
        if (hookPlayerClass(module, "android.media.MediaPlayer", loader, "media")) {
            hooked++;
        }
        installed.add(loader);
        if (hooked > 0) {
            Log.i(DressroomModule.TAG, "Editor live video depth preview sync installed");
        }
    }

    private static boolean hookPlayerClass(
            DressroomModule module, String className, ClassLoader loader, String tag) {
        try {
            Class<?> playerType = Class.forName(className, false, loader);
            try (HookTransaction hooks = new HookTransaction()) {
                int count = 0;
                for (Method method : playerType.getDeclaredMethods()) {
                    if (method.isBridge()) continue;
                    String name = method.getName();
                    int params = method.getParameterCount();
                    if (name.equals("start") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.editor-video-" + tag + "-start")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onPlayerStart(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if (name.equals("pause") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.editor-video-" + tag + "-pause")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onPlayerPause(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if (name.equals("seekTo") && params >= 1 && params <= 2) {
                        hooks.add(
                                module.hook(method)
                                        .setId(
                                                "dressroom-advanced.editor-video-"
                                                        + tag
                                                        + "-seek-"
                                                        + params)
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getArg(0) instanceof Number n) {
                                                        onPlayerSeek(
                                                                chain.getThisObject(),
                                                                n.intValue());
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if ((name.equals("setSurface") || name.equals("setLooping"))
                            && params == 1) {
                        hooks.add(
                                module.hook(method)
                                        .setId(
                                                "dressroom-advanced.editor-video-"
                                                        + tag
                                                        + "-"
                                                        + name)
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onPlayerObserved(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if ((name.equals("release") || name.equals("reset")) && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId(
                                                "dressroom-advanced.editor-video-"
                                                        + tag
                                                        + "-"
                                                        + name)
                                        .intercept(
                                                chain -> {
                                                    onPlayerRelease(chain.getThisObject());
                                                    return chain.proceed();
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    }
                }
                if (count == 0) return false;
                hooks.commit();
            }
            return true;
        } catch (Throwable error) {
            DressroomModule.note("Optional editor video player hook unavailable: " + className, error);
            return false;
        }
    }

    static void bindTrack(byte[] trackBytes) {
        if (trackBytes == null || trackBytes.length == 0) {
            clearTrack();
            return;
        }
        int hash = Arrays.hashCode(trackBytes);
        boolean changed = false;
        VideoDepthTrack newlyBound = null;
        synchronized (stateLock) {
            if (activeTrack == null || trackBytesLength != trackBytes.length || trackBytesHash != hash) {
                VideoDepthTrack decoded = VideoDepthTrack.decode(trackBytes);
                if (decoded == null) {
                    clearTrackLocked();
                    return;
                }
                if (activeTrack != null) activeTrack.clearCache();
                activeTrack = decoded;
                newlyBound = decoded;
                trackBytesHash = hash;
                trackBytesLength = trackBytes.length;
                lastFrameIndex = -1;
                inflightFrameIndex = -1;
                prefetchQueuedUpTo = -1;
                lastPlayerPollUptimeMs = 0L;
                lastPolledRawPtsMs = -1;
                playbackClock.invalidate();
                changed = true;
            }
        }
        if (changed && newlyBound != null) {
            Log.i(
                    DressroomModule.TAG,
                    "Editor live video depth preview bound: frames="
                            + newlyBound.frameCount()
                            + " duration="
                            + newlyBound.durationMs
                            + "ms");
            final VideoDepthTrack boundTrack = newlyBound;
            Main.HANDLER.post(() -> scheduleWarmup(boundTrack));
            scheduleLoop();
        }
    }

    static void onBlurTargetUpdated() {
        Main.HANDLER.post(
                () -> {
                    VideoDepthTrack track;
                    synchronized (stateLock) {
                        track = activeTrack;
                    }
                    if (track != null) {
                        scheduleWarmup(track);
                    }
                });
    }

    static void clearTrack() {
        boolean cleared;
        synchronized (stateLock) {
            cleared = activeTrack != null;
            clearTrackLocked();
        }
        if (cleared) {
            Main.HANDLER.post(DepthEffects::clearEditorDynamicMask);
        }
    }

    private static void clearTrackLocked() {
        if (activeTrack != null) {
            activeTrack.clearCache();
            activeTrack = null;
        }
        trackBytesHash = 0;
        trackBytesLength = 0;
        lastFrameIndex = -1;
        inflightFrameIndex = -1;
        prefetchQueuedUpTo = -1;
        lastPlayerPollUptimeMs = 0L;
        lastPolledRawPtsMs = -1;
        playbackClock.invalidate();
    }

    private static void onPlayerObserved(Object player) {
        if (player == null) return;
        boolean newlyAttached;
        synchronized (stateLock) {
            newlyAttached = activePlayer.get() != player;
            if (activePlayer.get() == null) {
                activePlayer = new WeakReference<>(player);
            }
        }
        if (newlyAttached && !loggedAttachedPlayer) {
            loggedAttachedPlayer = true;
            Log.i(
                    DressroomModule.TAG,
                    "Editor video player observed: " + player.getClass().getSimpleName());
        }
    }

    private static void onPlayerStart(Object player) {
        if (player == null) return;
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            activePlayer = new WeakReference<>(player);
            playerPlaying = true;
            lastPlayerPollUptimeMs = 0L;
        }
        int pos = queryRawPositionMs(player);
        playbackClock.reset(Math.max(0, pos), now);
        if (!loggedAttachedPlayer) {
            loggedAttachedPlayer = true;
            Log.i(
                    DressroomModule.TAG,
                    "Editor video player started: " + player.getClass().getSimpleName());
        }
        scheduleLoop();
    }

    private static void onPlayerPause(Object player) {
        synchronized (stateLock) {
            if (activePlayer.get() == player) {
                playerPlaying = false;
            }
        }
    }

    private static void onPlayerSeek(Object player, int ptsMs) {
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            if (activePlayer.get() == null || activePlayer.get() == player) {
                activePlayer = new WeakReference<>(player);
                lastPlayerPollUptimeMs = 0L;
                lastPolledRawPtsMs = Math.max(0, ptsMs);
            }
        }
        playbackClock.reset(Math.max(0, ptsMs), now);
        scheduleLoop();
    }

    private static void onPlayerRelease(Object player) {
        synchronized (stateLock) {
            if (activePlayer.get() == player) {
                activePlayer.clear();
                playerPlaying = false;
                lastPolledRawPtsMs = -1;
                playbackClock.invalidate();
            }
        }
    }

    private static void scheduleLoop() {
        Main.HANDLER.post(
                () -> {
                    if (frameLoopScheduled) return;
                    if (!shouldTick()) return;
                    frameLoopScheduled = true;
                    Choreographer.getInstance().postFrameCallback(frameCallback);
                });
    }

    private static boolean shouldTick() {
        synchronized (stateLock) {
            return activeTrack != null && DepthEffects.hasActiveEditorView();
        }
    }

    private static void tick() {
        VideoDepthTrack track;
        Object player;
        boolean playing;
        synchronized (stateLock) {
            track = activeTrack;
            player = activePlayer.get();
            playing = playerPlaying;
        }
        if (track == null || !DepthEffects.hasActiveEditorView()) return;

        long now = SystemClock.uptimeMillis();
        if (player != null && (now - lastPlayerPollUptimeMs >= PLAYER_POLL_MS || lastPolledRawPtsMs < 0)) {
            lastPlayerPollUptimeMs = now;
            int rawPos = queryRawPositionMs(player);
            if (rawPos >= 0) {
                lastPolledRawPtsMs = rawPos;
                if (!playing && isPlayerPlaying(player)) {
                    playing = true;
                    synchronized (stateLock) {
                        if (activePlayer.get() == player) playerPlaying = true;
                    }
                }
            }
        }

        int ptsMs = playbackClock.sample(lastPolledRawPtsMs, playing, now, track.durationMs);
        int index = track.frameIndexForPts(ptsMs);
        if (index >= 0 && index != lastFrameIndex) {
            if (track.isFrameEmpty(index)) {
                lastFrameIndex = index;
                DepthEffects.updateEditorDynamicEmptyMask();
            } else {
                VideoDepthTrack.DecodedFrame cached = track.getCachedFrame(index);
                if (cached != null) {
                    // Zero-hop synchronous apply directly inside Choreographer VSync!
                    lastFrameIndex = index;
                    if (!loggedFirstFrame) {
                        loggedFirstFrame = true;
                        Log.i(
                                DressroomModule.TAG,
                                "Editor live video depth frame applied: frame="
                                        + index
                                        + " pts="
                                        + ptsMs
                                        + " rawPts="
                                        + lastPolledRawPtsMs);
                    }
                    DepthEffects.updateEditorDynamicFrame(cached);
                    schedulePrefetch(track, index);
                } else if (index != inflightFrameIndex) {
                    inflightFrameIndex = index;
                    final VideoDepthTrack target = track;
                    final int frameIndex = index;
                    final DepthEffects.BlurPrecomputeSpec blurSpec =
                            DepthEffects.captureEditorBlurPrecomputeSpec();
                    decoder.execute(
                            () -> {
                                VideoDepthTrack.DecodedFrame decoded;
                                try {
                                    decoded = target.decodeBitmapFrame(frameIndex);
                                    if (decoded != null && blurSpec != null) {
                                        DepthEffects.precomputeBlurClip(decoded, blurSpec);
                                    }
                                } catch (Throwable error) {
                                    Log.w(
                                            DressroomModule.TAG,
                                            "Editor video depth frame decode failed",
                                            error);
                                    if (inflightFrameIndex == frameIndex) inflightFrameIndex = -1;
                                    return;
                                }
                                final VideoDepthTrack.DecodedFrame ready = decoded;
                                Main.HANDLER.post(
                                        () -> {
                                            synchronized (stateLock) {
                                                if (activeTrack != target) return;
                                            }
                                            lastFrameIndex = frameIndex;
                                            if (inflightFrameIndex == frameIndex) {
                                                inflightFrameIndex = -1;
                                            }
                                            if (ready != null) {
                                                DepthEffects.updateEditorDynamicFrame(ready);
                                            } else {
                                                DepthEffects.updateEditorDynamicEmptyMask();
                                            }
                                        });
                            });
                }
            }
        }

        if (shouldTick() && !frameLoopScheduled) {
            frameLoopScheduled = true;
            Choreographer.getInstance().postFrameCallback(frameCallback);
        }
    }

    private static void schedulePrefetch(VideoDepthTrack track, int currentIndex) {
        int count = track.frameCount();
        if (count <= 1) return;
        final DepthEffects.BlurPrecomputeSpec blurSpec =
                DepthEffects.captureEditorBlurPrecomputeSpec();
        int next = (currentIndex + 1) % count;
        if (prefetchQueuedUpTo == currentIndex
                && track.isCachedOrEmpty(next)
                && (blurSpec == null
                        || track.isFrameEmpty(next)
                        || (track.getCachedFrame(next) != null
                                && track.getCachedFrame(next).cachedBlurClip(blurSpec.clipKey)
                                        != null))) {
            return;
        }
        boolean needsWork = false;
        for (int i = 1; i <= PREFETCH_AHEAD; i++) {
            int idx = (currentIndex + i) % count;
            if (!track.isCachedOrEmpty(idx)) {
                needsWork = true;
                break;
            }
            if (blurSpec != null && !track.isFrameEmpty(idx)) {
                VideoDepthTrack.DecodedFrame cached = track.getCachedFrame(idx);
                if (cached == null || cached.cachedBlurClip(blurSpec.clipKey) == null) {
                    needsWork = true;
                    break;
                }
            }
        }
        if (!needsWork) return;
        prefetchQueuedUpTo = currentIndex;
        decoder.execute(
                () -> {
                    for (int i = 1; i <= PREFETCH_AHEAD; i++) {
                        synchronized (stateLock) {
                            if (activeTrack != track) return;
                        }
                        int idx = (currentIndex + i) % count;
                        if (track.isFrameEmpty(idx)) continue;
                        try {
                            VideoDepthTrack.DecodedFrame f = track.decodeBitmapFrame(idx);
                            if (f != null && blurSpec != null) {
                                DepthEffects.precomputeBlurClip(f, blurSpec);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    private static void scheduleWarmup(VideoDepthTrack track) {
        final DepthEffects.BlurPrecomputeSpec blurSpec =
                DepthEffects.captureEditorBlurPrecomputeSpec();
        decoder.execute(
                () -> {
                    int count = track.frameCount();
                    for (int i = 0; i < count; i++) {
                        synchronized (stateLock) {
                            if (activeTrack != track) return;
                        }
                        if (track.isFrameEmpty(i)) continue;
                        try {
                            VideoDepthTrack.DecodedFrame f = track.decodeBitmapFrame(i);
                            if (f != null && blurSpec != null) {
                                DepthEffects.precomputeBlurClip(f, blurSpec);
                            }
                        } catch (Throwable ignored) {
                            return;
                        }
                    }
                });
    }

    private static int queryRawPositionMs(Object player) {
        if (player == null) return -1;
        try {
            Object pos = Reflect.call(player, "getCurrentPosition");
            if (pos instanceof Number n && n.intValue() >= 0) {
                return n.intValue();
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return -1;
    }

    private static boolean isPlayerPlaying(Object player) {
        if (player == null) return false;
        try {
            return Boolean.TRUE.equals(Reflect.call(player, "isPlaying"));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }
}
