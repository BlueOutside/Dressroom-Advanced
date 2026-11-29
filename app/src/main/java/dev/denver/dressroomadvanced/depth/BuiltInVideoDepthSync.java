package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.SurfaceHolder;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Syncs pre-baked {@link VideoDepthTrack} mattes to SystemUI's built-in {@code VideoEngine}
 * playback clock with zero runtime NPU usage, PLL VSync smoothing, zero-hop synchronous cache hits,
 * and self-healing session recovery across AOD/doze wake cycles.
 */
final class BuiltInVideoDepthSync {
    private static final Set<ClassLoader> installed =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final int SLOTS = 2; // 0 = MAIN, 1 = SUB
    private static final int PREFETCH_AHEAD = 6;
    private static final long PLAYER_POLL_MS = 32L;
    private static final long WAKE_PROBE_MS = 1800L;
    private static final long DOZE_CACHE_RELEASE_MS = 15_000L;

    private static final class BoundTrack {
        final int screen;
        final int wallpaperId;
        final int bytesHash;
        final int bytesLength;
        final VideoDepthTrack track;
        volatile int lastFrameIndex = -1;
        volatile int inflightFrameIndex = -1;
        volatile int prefetchQueuedUpTo = -1;

        BoundTrack(int screen, int wallpaperId, byte[] raw, VideoDepthTrack track) {
            this.screen = screen;
            this.wallpaperId = wallpaperId;
            this.bytesHash = Arrays.hashCode(raw);
            this.bytesLength = raw.length;
            this.track = track;
        }

        boolean matches(int wallpaperId, byte[] raw) {
            return this.wallpaperId == wallpaperId
                    && raw != null
                    && raw.length == bytesLength
                    && Arrays.hashCode(raw) == bytesHash;
        }
    }

    private static final class SessionSlot {
        WeakReference<Object> session = new WeakReference<>(null);
        WeakReference<Object> controller = new WeakReference<>(null);
        WeakReference<Object> player = new WeakReference<>(null);
        final VideoPlaybackClock clock = new VideoPlaybackClock();
        volatile boolean playing;
        volatile long lastPollUptimeMs;
        volatile int lastRawPtsMs = -1;
        volatile long wakeProbeUntilUptimeMs;
    }

    private static final BoundTrack[] tracks = new BoundTrack[SLOTS];
    private static final SessionSlot[] sessions = {new SessionSlot(), new SessionSlot()};
    private static final Object stateLock = new Object();

    private static volatile Field controllerActiveSessionField;
    private static volatile Field sessionPlayerField;

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static final ExecutorService decoder =
            Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "Dressroom-video-depth");
                        thread.setDaemon(true);
                        return thread;
                    });

    private static volatile boolean frameLoopScheduled;
    private static volatile boolean loggedFirstPlaybackFrame;
    private static final Runnable dozeCacheCleaner =
            () -> {
                if (anyPlayingOrProbing()) return;
                synchronized (stateLock) {
                    for (BoundTrack bound : tracks) {
                        if (bound != null) bound.track.clearCache();
                    }
                }
            };

    private static final Choreographer.FrameCallback frameCallback =
            frameTimeNanos -> {
                frameLoopScheduled = false;
                tickPlayback();
            };

    private BuiltInVideoDepthSync() {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        LiveNpuDepth.installTouch(module, loader);
        int hookedEngines = 0;
        if (installVideoHooks(module, loader)) hookedEngines++;
        if (installSemMediaPlayerHooks(module, loader)) hookedEngines++;
        if (installGifHooks(module, loader)) hookedEngines++;
        if (installMultipackHooks(module, loader)) hookedEngines++;
        installed.add(loader);
        if (hookedEngines > 0) {
            Log.i(
                    DressroomModule.TAG,
                    "Built-in video/GIF/multipack depth sync installed (" + hookedEngines + " hooks)");
        }
    }

    private static boolean installSemMediaPlayerHooks(DressroomModule module, ClassLoader loader) {
        try {
            Class<?> playerType =
                    Class.forName("com.samsung.android.media.SemMediaPlayer", false, loader);
            try (HookTransaction hooks = new HookTransaction()) {
                int count = 0;
                for (Method method : playerType.getDeclaredMethods()) {
                    if (method.isBridge()) continue;
                    String name = method.getName();
                    int params = method.getParameterCount();
                    if (name.equals("start") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.sysui-semplayer-start")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onDirectPlayerStart(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if (name.equals("pause") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.sysui-semplayer-pause")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onDirectPlayerPause(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if (name.equals("seekTo") && params >= 1 && params <= 2) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.sysui-semplayer-seek-" + params)
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getArg(0) instanceof Number n) {
                                                        onDirectPlayerSeek(
                                                                chain.getThisObject(),
                                                                n.intValue());
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                        count++;
                    } else if ((name.equals("release") || name.equals("reset")) && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.sysui-semplayer-" + name)
                                        .intercept(
                                                chain -> {
                                                    onDirectPlayerReleased(chain.getThisObject());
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
            DressroomModule.note("Optional SystemUI SemMediaPlayer hooks unavailable", error);
            return false;
        }
    }

    private static boolean installVideoHooks(DressroomModule module, ClassLoader loader) {
        try {
            Class<?> engineType =
                    Class.forName(
                            "com.android.systemui.wallpaper.engines.video.VideoEngine",
                            false,
                            loader);
            Class<?> controllerType =
                    Class.forName(
                            "com.android.systemui.wallpaper.engines.video.VideoController",
                            false,
                            loader);
            Class<?> sessionType =
                    Class.forName(
                            "com.android.systemui.wallpaper.engines.video.VideoController$PlayerSession",
                            false,
                            loader);
            Class<?> semPlayerType = null;
            try {
                semPlayerType =
                        Class.forName("com.samsung.android.media.SemMediaPlayer", false, loader);
            } catch (ClassNotFoundException ignored) {
            }
            Field controllerField = findFieldByType(engineType, controllerType);
            Field activeSessionField = findFieldByType(controllerType, sessionType);
            Field playerField =
                    semPlayerType == null ? null : findFieldByType(sessionType, semPlayerType);
            controllerActiveSessionField = activeSessionField;
            sessionPlayerField = playerField;
            Method whichMethod = findZeroArgMethod(engineType, "getWhich");

            try (HookTransaction hooks = new HookTransaction()) {
                for (String name :
                        new String[] {
                            "playVideo",
                            "pauseVideo",
                            "pauseAndSeekToFirstFrame",
                            "onDestroy"
                        }) {
                    Method method = findZeroArgMethod(engineType, name);
                    if (method == null) continue;
                    final boolean isPlay = "playVideo".equals(name);
                    final boolean isPause = "pauseVideo".equals(name);
                    final boolean isFirst = "pauseAndSeekToFirstFrame".equals(name);
                    final boolean isDestroy = "onDestroy".equals(name);
                    hooks.add(
                            module.hook(method)
                                    .setId("dressroom-advanced.video-depth-engine-" + name)
                                    .intercept(
                                            chain -> {
                                                Object result = chain.proceed();
                                                try {
                                                    Object engine = chain.getThisObject();
                                                    int screen = engineScreen(engine, whichMethod);
                                                    Object ctrl =
                                                            controllerField == null
                                                                    ? null
                                                                    : controllerField.get(engine);
                                                    Object session = readActiveSession(ctrl);
                                                    if (isDestroy) {
                                                        onSessionDestroyed(screen, session);
                                                    } else {
                                                        onEngineState(
                                                                screen,
                                                                ctrl,
                                                                session,
                                                                isPlay,
                                                                isPause || isFirst,
                                                                isFirst);
                                                    }
                                                } catch (Throwable error) {
                                                    DressroomModule.note(
                                                            "VideoEngine depth hook", error);
                                                }
                                                return result;
                                            })
                                    ::unhook);
                    module.deoptimize(method);
                }

                // Hook VideoEngine visibility & display state transitions to capture controller
                // references early and restart cleanly on AOD -> ON wake transitions.
                for (Method m : engineType.getDeclaredMethods()) {
                    if (m.isBridge()) continue;
                    String name = m.getName();
                    if (name.equals("onVisibilityChanged")
                            && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == boolean.class) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.video-depth-engine-visibility")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    try {
                                                        Object engine = chain.getThisObject();
                                                        int screen =
                                                                engineScreen(engine, whichMethod);
                                                        Object ctrl =
                                                                controllerField == null
                                                                        ? null
                                                                        : controllerField.get(
                                                                                engine);
                                                        boolean vis =
                                                                Boolean.TRUE.equals(
                                                                        chain.getArg(0));
                                                        onEngineVisibility(screen, ctrl, vis);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    } else if (name.equals("onDisplayStateChanged") && m.getParameterCount() == 2) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.video-depth-engine-display")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    try {
                                                        Object engine = chain.getThisObject();
                                                        int screen =
                                                                engineScreen(engine, whichMethod);
                                                        Object ctrl =
                                                                controllerField == null
                                                                        ? null
                                                                        : controllerField.get(
                                                                                engine);
                                                        String nextState =
                                                                String.valueOf(chain.getArg(0));
                                                        boolean awake = "ON".equals(nextState);
                                                        onEngineVisibility(screen, ctrl, awake);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    }
                }

                // Deoptimize VideoController dispatch/session creation so AOT inlining never hides
                // newly created PlayerSession instances after waking from doze.
                for (Method m : controllerType.getDeclaredMethods()) {
                    if (m.isBridge()) continue;
                    String name = m.getName();
                    if (name.equals("createPlayerSession") && m.getParameterCount() == 0) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.video-depth-create-session")
                                        .intercept(
                                                chain -> {
                                                    Object created = chain.proceed();
                                                    if (created != null) {
                                                        onSessionCreated(
                                                                chain.getThisObject(), created);
                                                    }
                                                    return created;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    } else if (name.equals("dispatchCommands")) {
                        module.deoptimize(m);
                    }
                }

                Method play = findZeroArgMethod(sessionType, "play");
                if (play != null) {
                    hooks.add(
                            module.hook(play)
                                    .setId("dressroom-advanced.video-depth-session-play")
                                    .intercept(
                                            chain -> {
                                                Object result = chain.proceed();
                                                onSessionPlay(chain.getThisObject());
                                                return result;
                                            })
                                    ::unhook);
                    module.deoptimize(play);
                }

                for (Method m : sessionType.getDeclaredMethods()) {
                    if (m.isBridge()) continue;
                    if (m.getName().equals("pause") && m.getParameterCount() <= 1) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.video-depth-session-pause")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onSessionPause(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    } else if (m.getName().equals("seekTo")
                            && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == int.class) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.video-depth-session-seek")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getArg(0) instanceof Number n) {
                                                        onSessionSeek(
                                                                chain.getThisObject(),
                                                                n.intValue());
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    } else if (m.getName().equals("release") && m.getParameterCount() == 0) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.video-depth-session-release")
                                        .intercept(
                                                chain -> {
                                                    onSessionReleased(chain.getThisObject());
                                                    return chain.proceed();
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    }
                }
                hooks.commit();
            }
            return true;
        } catch (Throwable error) {
            DressroomModule.note("Optional VideoEngine depth hooks unavailable", error);
            return false;
        }
    }

    private static boolean installGifHooks(DressroomModule module, ClassLoader loader) {
        try {
            Class<?> gifType =
                    Class.forName(
                            "com.android.systemui.wallpaper.engines.gif.GifEngine",
                            false,
                            loader);
            Method whichMethod = findZeroArgMethod(gifType, "getWhich");
            try (HookTransaction hooks = new HookTransaction()) {
                for (Method m : gifType.getDeclaredMethods()) {
                    if (m.getName().equals("onVisibilityChanged")
                            && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == boolean.class) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.gif-depth-visibility")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    int screen =
                                                            engineScreen(
                                                                    chain.getThisObject(),
                                                                    whichMethod);
                                                    LiveNpuDepth.onEngineVisibility(
                                                            screen,
                                                            Boolean.TRUE.equals(chain.getArg(0)));
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    } else if (m.getName().equals("pauseAndDrawFirstFrame")
                            && m.getParameterCount() == 0) {
                        hooks.add(
                                module.hook(m)
                                        .setId("dressroom-advanced.gif-depth-first-frame")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    int screen =
                                                            engineScreen(
                                                                    chain.getThisObject(),
                                                                    whichMethod);
                                                    LiveNpuDepth.onSlideChanged(screen);
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(m);
                    }
                }
                hooks.commit();
            }
            return true;
        } catch (Throwable error) {
            DressroomModule.note("Optional GifEngine depth hooks unavailable", error);
            return false;
        }
    }

    private static boolean installMultipackHooks(DressroomModule module, ClassLoader loader) {
        try {
            Class<?> mpType =
                    Class.forName(
                            "com.android.systemui.wallpaper.engines.multipack.MultipackEngine",
                            false,
                            loader);
            Method whichMethod = findZeroArgMethod(mpType, "getWhich");
            try (HookTransaction hooks = new HookTransaction()) {
                for (Method m : mpType.getDeclaredMethods()) {
                    String name = m.getName();
                    boolean match =
                            (name.equals("updateWallpaper") && m.getParameterCount() == 0)
                                    || (name.equals("updateWallpaperIfReady")
                                            && m.getParameterCount() == 1)
                                    || (name.equals("onSurfaceRedrawNeeded")
                                            && m.getParameterCount() == 1
                                            && m.getParameterTypes()[0] == SurfaceHolder.class);
                    if (!match) continue;
                    hooks.add(
                            module.hook(m)
                                    .setId("dressroom-advanced.multipack-depth-" + name)
                                    .intercept(
                                            chain -> {
                                                Object result = chain.proceed();
                                                int screen =
                                                        engineScreen(
                                                                chain.getThisObject(), whichMethod);
                                                LiveNpuDepth.onSlideChanged(screen);
                                                return result;
                                            })
                                    ::unhook);
                    module.deoptimize(m);
                }
                hooks.commit();
            }
            return true;
        } catch (Throwable error) {
            DressroomModule.note("Optional MultipackEngine depth hooks unavailable", error);
            return false;
        }
    }

    static void bindTrack(int screen, int wallpaperId, byte[] trackBytes) {
        int slot = slotOf(screen);
        boolean changed = false;
        VideoDepthTrack newlyBound = null;
        synchronized (stateLock) {
            BoundTrack existing = tracks[slot];
            if (trackBytes == null || trackBytes.length == 0 || wallpaperId < 0) {
                if (existing != null) {
                    existing.track.clearCache();
                    tracks[slot] = null;
                    changed = true;
                }
            } else if (existing == null || !existing.matches(wallpaperId, trackBytes)) {
                VideoDepthTrack decoded = VideoDepthTrack.decode(trackBytes);
                if (decoded != null) {
                    if (existing != null) existing.track.clearCache();
                    tracks[slot] = new BoundTrack(screen, wallpaperId, trackBytes, decoded);
                    newlyBound = decoded;
                    changed = true;
                    Log.i(
                            DressroomModule.TAG,
                            "Pre-baked video depth track bound: screen="
                                    + screen
                                    + " frames="
                                    + decoded.frameCount()
                                    + " duration="
                                    + decoded.durationMs
                                    + "ms");
                } else if (existing != null) {
                    existing.track.clearCache();
                    tracks[slot] = null;
                    changed = true;
                }
            }
        }
        if (changed) {
            if (newlyBound != null) {
                final VideoDepthTrack boundTrack = newlyBound;
                Main.HANDLER.post(() -> scheduleWarmup(slot, boundTrack));
            }
            LiveNpuDepth.notifyStateChanged();
            requestImmediateSync(slot);
        }
    }

    static void onBlurTargetUpdated() {
        Main.HANDLER.post(
                () -> {
                    for (int i = 0; i < SLOTS; i++) {
                        BoundTrack bound;
                        synchronized (stateLock) {
                            bound = tracks[i];
                        }
                        if (bound != null) {
                            scheduleWarmup(i, bound.track);
                        }
                    }
                });
    }

    static boolean hasTrack(int screen, int wallpaperId) {
        synchronized (stateLock) {
            BoundTrack bound = tracks[slotOf(screen)];
            return bound != null && (wallpaperId < 0 || bound.wallpaperId == wallpaperId);
        }
    }

    /** Optional fallback frame grabber for unbaked built-in video wallpapers. */
    static Bitmap captureCurrentVideoFrame(int screen) {
        Object session;
        synchronized (stateLock) {
            session = sessions[slotOf(screen)].session.get();
            if (session == null) {
                session = sessions[0].session.get();
            }
        }
        if (session == null) return null;
        try {
            Object released = Reflect.call(session, "isReleased");
            if (Boolean.TRUE.equals(released)) return null;
            Object ready = Reflect.call(session, "isPlayerReady");
            if (Boolean.FALSE.equals(ready)) return null;
            Object frame = Reflect.call(session, "getCurrentVideoFrame");
            return frame instanceof Bitmap bmp && !bmp.isRecycled() ? bmp : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static void onEngineVisibility(int screen, Object controller, boolean awakeVisible) {
        int slot = slotOf(screen);
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            SessionSlot s = sessions[slot];
            if (controller != null) s.controller = new WeakReference<>(controller);
            Object active = readActiveSession(controller);
            if (active != null && !isSessionReleased(active)) {
                s.session = new WeakReference<>(active);
                Object p = readSessionPlayer(active);
                if (p != null) s.player = new WeakReference<>(p);
            }
            if (awakeVisible) {
                s.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
                s.lastPollUptimeMs = 0L;
                s.clock.invalidate();
                BoundTrack b = tracks[slot];
                if (b != null) b.lastFrameIndex = -1;
            }
        }
        if (awakeVisible) {
            Main.HANDLER.removeCallbacks(dozeCacheCleaner);
            scheduleFrameLoop();
        } else {
            scheduleDozeCacheRelease();
        }
    }

    private static void onEngineState(
            int screen,
            Object controller,
            Object session,
            boolean playing,
            boolean paused,
            boolean seekFirst) {
        int slot = slotOf(screen);
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            SessionSlot s = sessions[slot];
            if (controller != null) s.controller = new WeakReference<>(controller);
            if (session != null && !isSessionReleased(session)) {
                s.session = new WeakReference<>(session);
                Object p = readSessionPlayer(session);
                if (p != null) s.player = new WeakReference<>(p);
            }
            if (playing) {
                s.playing = true;
                s.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
                s.lastPollUptimeMs = 0L;
                s.clock.invalidate();
                BoundTrack b = tracks[slot];
                if (b != null) b.lastFrameIndex = -1;
            }
            if (paused) {
                s.playing = false;
                s.wakeProbeUntilUptimeMs = 0L;
            }
            if (seekFirst) {
                s.lastRawPtsMs = 0;
                s.clock.reset(0, now);
                BoundTrack b = tracks[slot];
                if (b != null) b.lastFrameIndex = -1;
            }
        }
        if (playing) {
            Main.HANDLER.removeCallbacks(dozeCacheCleaner);
            scheduleFrameLoop();
            LiveNpuDepth.notifyStateChanged();
        } else if (seekFirst) {
            requestImmediateSync(slot);
            scheduleDozeCacheRelease();
        }
    }

    private static void onSessionCreated(Object controller, Object session) {
        long now = SystemClock.uptimeMillis();
        int matchedSlot = findSlotForController(controller);
        Object p = readSessionPlayer(session);
        synchronized (stateLock) {
            SessionSlot s = sessions[matchedSlot];
            if (controller != null) s.controller = new WeakReference<>(controller);
            s.session = new WeakReference<>(session);
            if (p != null) s.player = new WeakReference<>(p);
            s.lastPollUptimeMs = 0L;
            s.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
        }
        scheduleFrameLoop();
    }

    private static void onSessionPlay(Object session) {
        long now = SystemClock.uptimeMillis();
        int matchedSlot = findOrAssignSlot(session);
        Object p = readSessionPlayer(session);
        synchronized (stateLock) {
            SessionSlot s = sessions[matchedSlot];
            s.session = new WeakReference<>(session);
            if (p != null) s.player = new WeakReference<>(p);
            s.playing = true;
            s.lastPollUptimeMs = 0L;
            s.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
            s.clock.invalidate();
        }
        Main.HANDLER.removeCallbacks(dozeCacheCleaner);
        scheduleFrameLoop();
        LiveNpuDepth.notifyStateChanged();
    }

    private static void onSessionPause(Object session) {
        synchronized (stateLock) {
            for (SessionSlot s : sessions) {
                if (s.session.get() == session) {
                    s.playing = false;
                    s.wakeProbeUntilUptimeMs = 0L;
                }
            }
        }
        scheduleDozeCacheRelease();
    }

    private static void onSessionSeek(Object session, int ptsMs) {
        int matched = -1;
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            for (int i = 0; i < sessions.length; i++) {
                if (sessions[i].session.get() == session) {
                    sessions[i].lastRawPtsMs = Math.max(0, ptsMs);
                    sessions[i].lastPollUptimeMs = 0L;
                    sessions[i].clock.reset(Math.max(0, ptsMs), now);
                    matched = i;
                    break;
                }
            }
        }
        if (matched >= 0) requestImmediateSync(matched);
    }

    private static void onSessionReleased(Object session) {
        synchronized (stateLock) {
            for (SessionSlot s : sessions) {
                if (s.session.get() == session) {
                    s.session.clear();
                    s.player.clear();
                    s.playing = false;
                }
            }
        }
        scheduleDozeCacheRelease();
    }

    private static void onSessionDestroyed(int screen, Object session) {
        int slot = slotOf(screen);
        synchronized (stateLock) {
            SessionSlot s = sessions[slot];
            if (session == null || s.session.get() == session) {
                s.session.clear();
                s.player.clear();
                s.playing = false;
                s.wakeProbeUntilUptimeMs = 0L;
            }
        }
        scheduleDozeCacheRelease();
    }

    private static void onDirectPlayerStart(Object semPlayer) {
        if (semPlayer == null) return;
        int matchedSlot = findSlotForPlayer(semPlayer);
        if (matchedSlot < 0) return;
        long now = SystemClock.uptimeMillis();
        int rawPos = queryPlayerPositionMs(semPlayer);
        synchronized (stateLock) {
            SessionSlot s = sessions[matchedSlot];
            s.player = new WeakReference<>(semPlayer);
            s.playing = true;
            s.lastPollUptimeMs = 0L;
            s.lastRawPtsMs = rawPos >= 0 ? rawPos : 0;
            s.clock.reset(Math.max(0, rawPos), now);
            BoundTrack b = tracks[matchedSlot];
            if (b != null) b.lastFrameIndex = -1;
        }
        Main.HANDLER.removeCallbacks(dozeCacheCleaner);
        scheduleFrameLoop();
        LiveNpuDepth.notifyStateChanged();
    }

    private static void onDirectPlayerPause(Object semPlayer) {
        if (semPlayer == null) return;
        synchronized (stateLock) {
            for (SessionSlot s : sessions) {
                if (s.player.get() == semPlayer) {
                    s.playing = false;
                    s.wakeProbeUntilUptimeMs = 0L;
                }
            }
        }
        scheduleDozeCacheRelease();
    }

    private static void onDirectPlayerSeek(Object semPlayer, int ptsMs) {
        if (semPlayer == null) return;
        int matched = -1;
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            for (int i = 0; i < sessions.length; i++) {
                if (sessions[i].player.get() == semPlayer) {
                    sessions[i].lastRawPtsMs = Math.max(0, ptsMs);
                    sessions[i].lastPollUptimeMs = 0L;
                    sessions[i].clock.reset(Math.max(0, ptsMs), now);
                    matched = i;
                    break;
                }
            }
        }
        if (matched >= 0) requestImmediateSync(matched);
    }

    private static void onDirectPlayerReleased(Object semPlayer) {
        if (semPlayer == null) return;
        synchronized (stateLock) {
            for (SessionSlot s : sessions) {
                if (s.player.get() == semPlayer) {
                    s.player.clear();
                    s.playing = false;
                }
            }
        }
        scheduleDozeCacheRelease();
    }

    private static int findSlotForController(Object controller) {
        synchronized (stateLock) {
            if (controller != null) {
                for (int i = 0; i < sessions.length; i++) {
                    if (sessions[i].controller.get() == controller) return i;
                }
            }
            return slotOf(ScreenIdentity.current());
        }
    }

    private static int findSlotForPlayer(Object semPlayer) {
        synchronized (stateLock) {
            for (int i = 0; i < sessions.length; i++) {
                if (sessions[i].player.get() == semPlayer) return i;
            }
            for (int i = 0; i < sessions.length; i++) {
                Object sess = sessions[i].session.get();
                if (sess != null && readSessionPlayer(sess) == semPlayer) return i;
                Object ctrl = sessions[i].controller.get();
                Object active = readActiveSession(ctrl);
                if (active != null && readSessionPlayer(active) == semPlayer) {
                    sessions[i].session = new WeakReference<>(active);
                    return i;
                }
            }
            int current = slotOf(ScreenIdentity.current());
            if (tracks[current] != null) return current;
            for (int i = 0; i < SLOTS; i++) {
                if (tracks[i] != null) return i;
            }
            return -1;
        }
    }

    private static int findOrAssignSlot(Object session) {
        synchronized (stateLock) {
            for (int i = 0; i < sessions.length; i++) {
                if (sessions[i].session.get() == session) return i;
            }
            int current = ScreenIdentity.current();
            return slotOf(current);
        }
    }

    static void notifyVisibilityChanged() {
        notifyVisibilityChanged(!WallpaperMotion.interactive());
    }

    static void notifyVisibilityChanged(boolean dozing) {
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            for (int i = 0; i < SLOTS; i++) {
                if (tracks[i] == null) continue;
                SessionSlot s = sessions[i];
                if (dozing) {
                    s.playing = false;
                    s.wakeProbeUntilUptimeMs = 0L;
                    s.lastRawPtsMs = 0;
                    s.clock.reset(0, now);
                    tracks[i].lastFrameIndex = -1;
                } else {
                    s.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
                    s.lastPollUptimeMs = 0L;
                    s.clock.invalidate();
                    tracks[i].lastFrameIndex = -1;
                }
            }
        }
        if (dozing) {
            for (int i = 0; i < SLOTS; i++) {
                if (tracks[i] != null) requestImmediateSync(i);
            }
            scheduleDozeCacheRelease();
        } else {
            Main.HANDLER.removeCallbacks(dozeCacheCleaner);
            for (int i = 0; i < SLOTS; i++) {
                if (tracks[i] != null) requestImmediateSync(i);
            }
            scheduleFrameLoop();
        }
    }

    private static void scheduleDozeCacheRelease() {
        Main.HANDLER.removeCallbacks(dozeCacheCleaner);
        Main.HANDLER.postDelayed(dozeCacheCleaner, DOZE_CACHE_RELEASE_MS);
    }

    private static void scheduleFrameLoop() {
        Main.HANDLER.post(
                () -> {
                    if (frameLoopScheduled) return;
                    if (!anyPlayingOrProbing()) return;
                    frameLoopScheduled = true;
                    Choreographer.getInstance().postFrameCallback(frameCallback);
                });
    }

    private static boolean anyPlayingOrProbing() {
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            for (int i = 0; i < SLOTS; i++) {
                if (tracks[i] != null
                        && (sessions[i].playing || sessions[i].wakeProbeUntilUptimeMs > now)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void requestImmediateSync(int slot) {
        Main.HANDLER.post(
                () -> {
                    syncSlot(slot);
                    if (anyPlayingOrProbing() && !frameLoopScheduled) {
                        frameLoopScheduled = true;
                        Choreographer.getInstance().postFrameCallback(frameCallback);
                    }
                });
    }

    private static void tickPlayback() {
        boolean keepRunning = false;
        for (int i = 0; i < SLOTS; i++) {
            if (syncSlot(i)) keepRunning = true;
        }
        if (keepRunning && !frameLoopScheduled) {
            frameLoopScheduled = true;
            Choreographer.getInstance().postFrameCallback(frameCallback);
        }
    }

    private static boolean syncSlot(int slot) {
        long now = SystemClock.uptimeMillis();
        BoundTrack bound;
        Object session;
        Object controller;
        Object player;
        boolean playing;
        boolean probing;
        long lastPoll;
        int rawPts;
        VideoPlaybackClock clock;
        synchronized (stateLock) {
            bound = tracks[slot];
            SessionSlot s = sessions[slot];
            session = s.session.get();
            controller = s.controller.get();
            player = s.player.get();
            playing = s.playing;
            probing = s.wakeProbeUntilUptimeMs > now;
            lastPoll = s.lastPollUptimeMs;
            rawPts = s.lastRawPtsMs;
            clock = s.clock;
        }
        if (bound == null) return false;

        // Self-heal stale/released session references after doze -> wake recreation.
        if ((session == null || isSessionReleased(session)) && controller != null) {
            Object active = readActiveSession(controller);
            if (active != null && !isSessionReleased(active)) {
                session = active;
                Object p = readSessionPlayer(active);
                if (p != null) player = p;
                synchronized (stateLock) {
                    SessionSlot s = sessions[slot];
                    s.session = new WeakReference<>(active);
                    if (p != null) s.player = new WeakReference<>(p);
                }
            }
        }
        if (player == null && session != null && !isSessionReleased(session)) {
            player = readSessionPlayer(session);
            if (player != null) {
                synchronized (stateLock) {
                    sessions[slot].player = new WeakReference<>(player);
                }
            }
        }

        if (!playing && !probing && !WallpaperMotion.visible(bound.screen)) return false;

        boolean shouldPoll = now - lastPoll >= PLAYER_POLL_MS || rawPts < 0 || probing;
        if (shouldPoll) {
            int queried = -1;
            if (player != null) {
                queried = queryPlayerPositionMs(player);
                if (!playing && isPlayerPlaying(player)) {
                    playing = true;
                    synchronized (stateLock) {
                        sessions[slot].playing = true;
                        sessions[slot].wakeProbeUntilUptimeMs = 0L;
                    }
                    probing = false;
                }
            }
            if (queried < 0 && session != null && !isSessionReleased(session)) {
                queried = querySessionPositionMs(session);
            }
            synchronized (stateLock) {
                sessions[slot].lastPollUptimeMs = now;
                if (queried >= 0) {
                    sessions[slot].lastRawPtsMs = queried;
                    rawPts = queried;
                }
            }
        }

        int ptsMs = clock.sample(rawPts, playing, now, bound.track.durationMs);
        int index = bound.track.frameIndexForPts(ptsMs);
        if (index >= 0 && index != bound.lastFrameIndex) {
            if (bound.track.isFrameEmpty(index)) {
                bound.lastFrameIndex = index;
                DepthEffects.updateDynamicEmptyMask(bound.screen, bound.wallpaperId);
            } else {
                VideoDepthTrack.DecodedFrame cached = bound.track.getCachedFrame(index);
                if (cached != null) {
                    // Zero-hop synchronous apply directly inside Choreographer VSync!
                    bound.lastFrameIndex = index;
                    if (!loggedFirstPlaybackFrame) {
                        loggedFirstPlaybackFrame = true;
                        Log.i(
                                DressroomModule.TAG,
                                "Pre-baked video depth frame applied: screen="
                                        + bound.screen
                                        + " frame="
                                        + index
                                        + "/"
                                        + bound.track.frameCount()
                                        + " pts="
                                        + ptsMs
                                        + " bounds="
                                        + cached.alphaBounds());
                    }
                    DepthEffects.updateDynamicFrame(bound.screen, bound.wallpaperId, cached);
                    schedulePrefetch(slot, bound, index);
                } else if (index != bound.inflightFrameIndex) {
                    bound.inflightFrameIndex = index;
                    final BoundTrack target = bound;
                    final int frameIndex = index;
                    final DepthEffects.BlurPrecomputeSpec blurSpec =
                            DepthEffects.captureBlurPrecomputeSpec(target.screen);
                    decoder.execute(
                            () -> {
                                VideoDepthTrack.DecodedFrame decoded;
                                try {
                                    decoded = target.track.decodeBitmapFrame(frameIndex);
                                    if (decoded != null && blurSpec != null) {
                                        DepthEffects.precomputeBlurClip(decoded, blurSpec);
                                    }
                                } catch (Throwable error) {
                                    Log.w(
                                            DressroomModule.TAG,
                                            "Pre-baked video depth frame decode failed",
                                            error);
                                    if (target.inflightFrameIndex == frameIndex) {
                                        target.inflightFrameIndex = -1;
                                    }
                                    return;
                                }
                                final VideoDepthTrack.DecodedFrame ready = decoded;
                                Main.HANDLER.post(
                                        () -> {
                                            synchronized (stateLock) {
                                                if (tracks[slot] != target) return;
                                            }
                                            target.lastFrameIndex = frameIndex;
                                            if (target.inflightFrameIndex == frameIndex) {
                                                target.inflightFrameIndex = -1;
                                            }
                                            if (ready != null) {
                                                if (!loggedFirstPlaybackFrame) {
                                                    loggedFirstPlaybackFrame = true;
                                                    Log.i(
                                                            DressroomModule.TAG,
                                                            "Pre-baked video depth frame applied: screen="
                                                                    + target.screen
                                                                    + " frame="
                                                                    + frameIndex
                                                                    + "/"
                                                                    + target.track.frameCount()
                                                                    + " pts="
                                                                    + ptsMs
                                                                    + " bounds="
                                                                    + ready.alphaBounds());
                                                }
                                                DepthEffects.updateDynamicFrame(
                                                        target.screen, target.wallpaperId, ready);
                                            } else {
                                                DepthEffects.updateDynamicEmptyMask(
                                                        target.screen, target.wallpaperId);
                                            }
                                        });
                            });
                }
            }
        }
        return playing || probing;
    }

    private static void schedulePrefetch(int slot, BoundTrack target, int currentIndex) {
        VideoDepthTrack track = target.track;
        int count = track.frameCount();
        if (count <= 1) return;
        final DepthEffects.BlurPrecomputeSpec blurSpec =
                DepthEffects.captureBlurPrecomputeSpec(target.screen);
        int next = (currentIndex + 1) % count;
        if (target.prefetchQueuedUpTo == currentIndex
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
        target.prefetchQueuedUpTo = currentIndex;
        decoder.execute(
                () -> {
                    for (int i = 1; i <= PREFETCH_AHEAD; i++) {
                        synchronized (stateLock) {
                            if (tracks[slot] != target) return;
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

    private static void scheduleWarmup(int slot, VideoDepthTrack track) {
        int screen = slot == 1 ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        final DepthEffects.BlurPrecomputeSpec blurSpec =
                DepthEffects.captureBlurPrecomputeSpec(screen);
        decoder.execute(
                () -> {
                    int count = track.frameCount();
                    for (int i = 0; i < count; i++) {
                        synchronized (stateLock) {
                            BoundTrack cur = tracks[slot];
                            if (cur == null || cur.track != track) return;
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

    private static Object readActiveSession(Object controller) {
        Field f = controllerActiveSessionField;
        if (controller == null || f == null) return null;
        try {
            return f.get(controller);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    private static Object readSessionPlayer(Object session) {
        Field f = sessionPlayerField;
        if (session == null || f == null) return null;
        try {
            return f.get(session);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isSessionReleased(Object session) {
        if (session == null) return true;
        try {
            return Boolean.TRUE.equals(Reflect.call(session, "isReleased"));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private static int querySessionPositionMs(Object session) {
        if (session == null) return -1;
        try {
            Object pos = Reflect.call(session, "getCurrentPosition");
            if (pos instanceof Number n && n.intValue() >= 0) return n.intValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return -1;
    }

    private static int queryPlayerPositionMs(Object player) {
        if (player == null) return -1;
        try {
            Object pos = Reflect.call(player, "getCurrentPosition");
            if (pos instanceof Number n && n.intValue() >= 0) return n.intValue();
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

    private static int engineScreen(Object engine, Method whichMethod) {
        if (engine == null || whichMethod == null) return ScreenIdentity.MAIN;
        try {
            Object val = whichMethod.invoke(engine);
            if (val instanceof Number n) {
                return (n.intValue() & 16) != 0 ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return ScreenIdentity.MAIN;
    }

    private static int slotOf(int screen) {
        return screen == ScreenIdentity.SUB ? 1 : 0;
    }

    private static Field findFieldByType(Class<?> owner, Class<?> targetType) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (targetType.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    private static Method findZeroArgMethod(Class<?> owner, String name) {
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }
}
