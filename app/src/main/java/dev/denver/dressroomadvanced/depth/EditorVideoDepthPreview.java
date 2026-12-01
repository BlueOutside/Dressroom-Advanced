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

/**
 * Plays a freshly baked {@link VideoDepthTrack} inside Dressroom's own wallpaper editor.
 *
 * <p>It watches the preview's video player, so the clock preview cuts the subject out of the same
 * frame the wallpaper below it is showing. Lossless alpha mattes are decoded and prefetched on a bounded worker, outside the display thread.
 */
final class EditorVideoDepthPreview {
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
    private static volatile boolean frameLoopScheduled;
    private static volatile boolean loggedFirstFrame;
    private static long lastPlayerPollUptimeMs;
    private static int lastPolledRawPtsMs = -1;

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static final Choreographer.FrameCallback frameCallback =
            frameTimeNanos -> {
                frameLoopScheduled = false;
                tick();
            };

    private EditorVideoDepthPreview() {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        int hooked = 0;
        if (hookPlayer(module, "com.samsung.android.media.SemMediaPlayer", loader, "sem")) hooked++;
        if (hookPlayer(module, "android.media.MediaPlayer", loader, "media")) hooked++;
        installed.add(loader);
        if (hooked > 0) {
            Log.i(DressroomModule.TAG, "Editor video depth preview installed");
        }
    }

    private static boolean hookPlayer(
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
                                                    if (chain.getArg(0) instanceof Number number) {
                                                        onPlayerSeek(
                                                                chain.getThisObject(),
                                                                number.intValue());
                                                    }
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
                                                    onPlayerReleased(chain.getThisObject());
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

    /** Binds the track the editor just baked, or clears the previous one for an empty payload. */
    static void bindTrack(byte[] trackBytes) {
        if (trackBytes == null || trackBytes.length == 0) {
            clearTrack();
            return;
        }
        int hash = Arrays.hashCode(trackBytes);
        VideoDepthTrack bound = null;
        synchronized (stateLock) {
            if (activeTrack == null || trackBytesLength != trackBytes.length || trackBytesHash != hash) {
                VideoDepthTrack decoded = VideoDepthTrack.decode(trackBytes);
                if (decoded == null) {
                    clearLocked();
                    return;
                }
                if (activeTrack != null) activeTrack.close();
                activeTrack = decoded;
                bound = decoded;
                trackBytesHash = hash;
                trackBytesLength = trackBytes.length;
                resetPlayhead();
            }
        }
        if (bound != null) {
            Log.i(
                    DressroomModule.TAG,
                    "Editor video depth preview bound: frames="
                            + bound.frameCount()
                            + " duration="
                            + bound.durationMs
                            + "ms");
            scheduleLoop();
        }
    }

    static void clearTrack() {
        boolean cleared;
        synchronized (stateLock) {
            cleared = activeTrack != null;
            clearLocked();
        }
        if (cleared) Main.HANDLER.post(DepthEffects::clearEditorFrame);
    }

    private static void clearLocked() {
        if (activeTrack != null) activeTrack.close();
        activeTrack = null;
        trackBytesHash = 0;
        trackBytesLength = 0;
        resetPlayhead();
    }

    private static void resetPlayhead() {
        lastFrameIndex = -1;
        lastPlayerPollUptimeMs = 0L;
        lastPolledRawPtsMs = -1;
        playbackClock.invalidate();
    }

    private static void onPlayerStart(Object player) {
        if (player == null) return;
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            activePlayer = new WeakReference<>(player);
            playerPlaying = true;
            lastPlayerPollUptimeMs = 0L;
        }
        playbackClock.reset(Math.max(0, queryPosition(player)), now);
        scheduleLoop();
    }

    private static void onPlayerPause(Object player) {
        synchronized (stateLock) {
            if (activePlayer.get() == player) playerPlaying = false;
        }
    }

    private static void onPlayerSeek(Object player, int ptsMs) {
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            if (activePlayer.get() == null || activePlayer.get() == player) {
                activePlayer = new WeakReference<>(player);
                lastPlayerPollUptimeMs = 0L;
                lastPolledRawPtsMs = Math.max(0, ptsMs);
                lastFrameIndex = -1;
            }
        }
        playbackClock.reset(Math.max(0, ptsMs), now);
        scheduleLoop();
    }

    private static void onPlayerReleased(Object player) {
        synchronized (stateLock) {
            if (activePlayer.get() == player) {
                activePlayer.clear();
                playerPlaying = false;
                lastPolledRawPtsMs = -1;
                playbackClock.invalidate();
            }
        }
    }

    static void refresh() { lastFrameIndex = -1; scheduleLoop(); }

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
        if (player != null
                && (now - lastPlayerPollUptimeMs >= PLAYER_POLL_MS || lastPolledRawPtsMs < 0)) {
            lastPlayerPollUptimeMs = now;
            int position = queryPosition(player);
            if (position >= 0) {
                lastPolledRawPtsMs = position;
                if (!playing && isPlaying(player)) {
                    playing = true;
                    synchronized (stateLock) {
                        if (activePlayer.get() == player) playerPlaying = true;
                    }
                }
            }
        }

        if (lastPolledRawPtsMs < 0) return;
        int ptsMs = playbackClock.sample(lastPolledRawPtsMs, playing, now, track.durationMs);
        int index = track.frameIndexForPts(ptsMs);
        if (index >= 0 && index != lastFrameIndex) {
            VideoDepthTrack.DecodedFrame frame = track.request(index, EditorVideoDepthPreview::scheduleLoop);
            if (frame != null) lastFrameIndex = index;
            if (frame != null && !loggedFirstFrame) {
                loggedFirstFrame = true;
                Log.i(
                        DressroomModule.TAG,
                        "Editor video depth frame applied: " + index + "/" + track.frameCount());
            }
            if (frame != null) DepthEffects.applyEditorFrame(frame);
        }

        if (playing || playerPlaying) {
            if (!frameLoopScheduled) {
                frameLoopScheduled = true;
                Choreographer.getInstance().postFrameCallback(frameCallback);
            }
        }
    }

    private static int queryPosition(Object player) {
        if (player == null) return -1;
        try {
            Object position = Reflect.call(player, "getCurrentPosition");
            if (position instanceof Number number && number.intValue() >= 0)
                return number.intValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return -1;
    }

    private static boolean isPlaying(Object player) {
        if (player == null) return false;
        try {
            return Boolean.TRUE.equals(Reflect.call(player, "isPlaying"));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }
}
