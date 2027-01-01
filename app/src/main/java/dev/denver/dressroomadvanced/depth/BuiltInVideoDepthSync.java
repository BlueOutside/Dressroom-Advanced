package dev.denver.dressroomadvanced;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Plays a baked {@link VideoDepthTrack} against SystemUI's built-in {@code VideoEngine} clock.
 *
 * <p>The engine's own player is the only source of position: each vsync samples it through {@link
 * VideoPlaybackClock}, picks the matching outline and hands it to {@link DepthEffects}. No detector runs
 * at playback time and a bounded decoder prefetches the next two alpha mattes off the display thread.
 */
final class BuiltInVideoDepthSync {
    private static final Set<ClassLoader> installed =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final int SLOTS = 2; // 0 = MAIN, 1 = SUB
    private static final long PLAYER_POLL_MS = 32L;
    private static final long WAKE_PROBE_MS = 1800L;

    private static final class BoundTrack {
        final int screen;
        final int wallpaperId;
        final int bytesHash;
        final int bytesLength;
        final byte[] bytes;
        final VideoDepthTrack track;
        volatile int lastFrameIndex = -1;
        int display = AodState.UNKNOWN_DISPLAY;
        boolean visible;

        boolean updateVisibility() {
            boolean previous = visible;
            visible = WallpaperMotion.visible(screen) && !AodCoordinator.displayOff(display);
            return visible && !previous;
        }

        BoundTrack(int screen, int wallpaperId, byte[] raw, VideoDepthTrack track) {
            this.screen = screen;
            this.wallpaperId = wallpaperId;
            this.bytesHash = Arrays.hashCode(raw);
            this.bytesLength = raw.length;
            this.bytes = raw;
            this.track = track;
        }

        boolean matches(int wallpaperId, byte[] raw) {
            if (raw == bytes && (wallpaperId < 0 || this.wallpaperId == wallpaperId)) return true;
            boolean sameWallpaper =
                    this.wallpaperId < 0 || wallpaperId < 0 || this.wallpaperId == wallpaperId;
            return sameWallpaper
                    && raw != null
                    && raw.length == bytesLength
                    && Arrays.hashCode(raw) == bytesHash && Arrays.equals(raw, bytes);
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
    private static volatile boolean frameLoopScheduled;
    private static volatile boolean loggedFirstFrame;

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static final Choreographer.FrameCallback frameCallback =
            frameTimeNanos -> {
                frameLoopScheduled = false;
                tick();
            };

    // Keep engine discovery eager so we can sample an already playing session on first bind.
    private static DressroomModule host;
    private static ClassLoader hostLoader;
    private static HookTransaction playerHooks;

    private BuiltInVideoDepthSync() {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        int hooked = 0;
        if (installVideoHooks(module, loader)) hooked++;
        host = module;
        hostLoader = loader;
        syncPlayerHooks();
        installed.add(loader);
        if (hooked > 0) {
            Log.i(
                    DressroomModule.TAG,
                    "Built-in video depth playback sync installed (" + hooked + " hook groups)");
        }
    }

    /** Hooks the engine's own play/pause/visibility to follow its player without polling costs. */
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
            Class<?> playerType = null;
            try {
                playerType =
                        Class.forName("com.samsung.android.media.SemMediaPlayer", false, loader);
            } catch (ClassNotFoundException ignored) {
            }
            Field controllerField = findFieldByType(engineType, controllerType);
            controllerActiveSessionField = findFieldByType(controllerType, sessionType);
            sessionPlayerField =
                    playerType == null ? null : findFieldByType(sessionType, playerType);
            Method whichMethod = findZeroArgMethod(engineType, "getWhich");
            if (whichMethod == null || whichMethod.getReturnType() != int.class)
                throw new NoSuchMethodException("Video engine screen identity");

            try (HookTransaction hooks = new HookTransaction()) {
                for (String name :
                        new String[] {
                            "playVideo", "pauseVideo", "pauseAndSeekToFirstFrame", "onDestroy"
                        }) {
                    Method method = findZeroArgMethod(engineType, name);
                    if (method == null) continue;
                    final boolean isPlay = "playVideo".equals(name);
                    final boolean isPause = "pauseVideo".equals(name) || "pauseAndSeekToFirstFrame".equals(name);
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
                                                    Object controller =
                                                            controllerField == null
                                                                    ? null
                                                                    : controllerField.get(engine);
                                                    Object session = readActiveSession(controller);
                                                    if (isDestroy) {
                                                        onSessionGone(screen, session);
                                                    } else {
                                                        onEngineState(
                                                                screen,
                                                                controller,
                                                                session,
                                                                isPlay,
                                                                isPause);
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
                for (Method method : engineType.getDeclaredMethods()) {
                    if (method.isBridge()) continue;
                    String name = method.getName();
                    boolean visibility =
                            name.equals("onVisibilityChanged")
                                    && method.getParameterCount() == 1
                                    && method.getParameterTypes()[0] == boolean.class;
                    boolean display =
                            name.equals("onDisplayStateChanged") && method.getParameterCount() == 2;
                    if (!visibility && !display) continue;
                    hooks.add(
                            module.hook(method)
                                    .setId(
                                            "dressroom-advanced.video-depth-engine-"
                                                    + (visibility ? "visibility" : "display"))
                                    .intercept(
                                            chain -> {
                                                Object result = chain.proceed();
                                                try {
                                                    Object engine = chain.getThisObject();
                                                    int screen = engineScreen(engine, whichMethod);
                                                    Object controller =
                                                            controllerField == null
                                                                    ? null
                                                                    : controllerField.get(engine);
                                                    boolean awake =
                                                            visibility
                                                                    ? Boolean.TRUE.equals(
                                                                            chain.getArg(0))
                                                                    : "ON".equals(
                                                                            String.valueOf(
                                                                                    chain.getArg(0)));
                                                    onEngineVisibility(
                                                            screen, controller, awake);
                                                } catch (Throwable ignored) {
                                                }
                                                return result;
                                            })
                                    ::unhook);
                    module.deoptimize(method);
                }
                for (Method method : controllerType.getDeclaredMethods()) {
                    if (method.isBridge()) continue;
                    String name = method.getName();
                    if (name.equals("createPlayerSession") && method.getParameterCount() == 0) {
                        hooks.add(
                                module.hook(method)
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
                        module.deoptimize(method);
                    } else if (name.equals("dispatchCommands")) {
                        module.deoptimize(method);
                    }
                }
                for (Method method : sessionType.getDeclaredMethods()) {
                    if (method.isBridge()) continue;
                    String name = method.getName();
                    int params = method.getParameterCount();
                    if (name.equals("play") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-session-play")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onSessionPlay(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                    } else if (name.equals("pause") && params <= 1) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-session-pause")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onSessionPaused(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                    } else if (name.equals("seekTo")
                            && params == 1
                            && method.getParameterTypes()[0] == int.class) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-session-seek")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getArg(0) instanceof Number number) {
                                                        onSeek(
                                                                chain.getThisObject(),
                                                                number.intValue());
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        module.deoptimize(method);
                    } else if (name.equals("release") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-session-release")
                                        .intercept(
                                                chain -> {
                                                    onSessionGone(-1, chain.getThisObject());
                                                    return chain.proceed();
                                                })
                                        ::unhook);
                        module.deoptimize(method);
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

    // One framework hook set covers both displays. Never enter the bridge under stateLock.
    private static synchronized void syncPlayerHooks() {
        boolean needed;
        synchronized (stateLock) {
            needed = tracks[0] != null || tracks[1] != null;
        }
        if (needed && host != null && playerHooks == null) {
            HookTransaction lifetime = new HookTransaction();
            if (installPlayerHooks(host, hostLoader, lifetime)) playerHooks = lifetime;
        } else if (!needed && playerHooks != null) {
            HookTransaction previous = playerHooks;
            playerHooks = null;
            try {
                previous.close();
            } catch (RuntimeException | LinkageError error) {
                DressroomModule.note("Video depth player hook cleanup failed", error);
            }
        }
    }

    /** Hooks the player directly, so a session the engine hands over late still reports position. */
    private static boolean installPlayerHooks(DressroomModule module, ClassLoader loader, HookTransaction lifetime) {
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
                                        .setId("dressroom-advanced.video-depth-player-start")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onPlayerStart(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(method, module::deoptimize);
                        count++;
                    } else if (name.equals("pause") && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-player-pause")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    onPlayerPaused(chain.getThisObject());
                                                    return result;
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(method, module::deoptimize);
                        count++;
                    } else if (name.equals("seekTo") && params >= 1 && params <= 2) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-player-seek-" + params)
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getArg(0) instanceof Number number) {
                                                        onSeek(
                                                                chain.getThisObject(),
                                                                number.intValue());
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(method, module::deoptimize);
                        count++;
                    } else if ((name.equals("release") || name.equals("reset")) && params == 0) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.video-depth-player-" + name)
                                        .intercept(
                                                chain -> {
                                                    onSessionGone(-1, chain.getThisObject());
                                                    return chain.proceed();
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(method, module::deoptimize);
                        count++;
                    }
                }
                if (count == 0) return false;
                hooks.commitTo(lifetime);
            }
            return true;
        } catch (Throwable error) {
            DressroomModule.note("Optional SemMediaPlayer depth hooks unavailable", error);
            return false;
        }
    }

    static void bindTrack(int screen, int wallpaperId, byte[] trackBytes) {
        bindTrack(screen, wallpaperId, trackBytes, AodState.UNKNOWN_DISPLAY);
    }

    static void bindTrack(int screen, int wallpaperId, byte[] trackBytes, int display) {
        int slot = slotOf(screen);
        VideoDepthTrack decoded = null;
        synchronized (stateLock) {
            BoundTrack existing = tracks[slot];
            if (trackBytes == null || trackBytes.length == 0) {
                if (existing == null) return;
                if (existing != null) existing.track.close();
                tracks[slot] = null;
            } else if (existing == null || !existing.matches(wallpaperId, trackBytes)) {
                if (existing != null) existing.track.close();
                decoded = VideoDepthTrack.decode(trackBytes);
                tracks[slot] =
                        decoded == null ? null : new BoundTrack(screen, wallpaperId, trackBytes, decoded);
            }
            BoundTrack bound = tracks[slot];
            if (bound != null) {
                if (display != AodState.UNKNOWN_DISPLAY) bound.display = display;
                if (bound.updateVisibility() || decoded != null) reanchor(slot);
                bound.lastFrameIndex = -1;
            }
        }
        syncPlayerHooks();
        if (decoded != null) {
            Log.i(
                    DressroomModule.TAG,
                    "Baked video depth track bound: screen="
                            + screen
                            + " frames="
                            + decoded.frameCount()
                            + " duration="
                            + decoded.durationMs
                            + "ms");
        }
        requestImmediateSync(slot);
    }

    static void clearAll() {
        synchronized (stateLock) {
            for (int i = 0; i < SLOTS; i++) {
                if (tracks[i] != null) tracks[i].track.close();
                tracks[i] = null;
            }
        }
        syncPlayerHooks();
    }

    // Called with stateLock held. Preserve the last rendered mask until a fresh PTS arrives.
    private static void reanchor(int slot) {
        SessionSlot state = sessions[slot];
        state.lastPollUptimeMs = 0L;
        state.lastRawPtsMs = -1;
        state.clock.invalidate();
        tracks[slot].lastFrameIndex = -1;
    }

    static void visibilityChanged() {
        for (int slot = 0; slot < SLOTS; slot++) {
            synchronized (stateLock) {
                BoundTrack bound = tracks[slot];
                if (bound == null || !bound.updateVisibility()) continue;
                reanchor(slot);
            }
            requestImmediateSync(slot);
        }
    }

    static boolean hasTrack(int screen, int wallpaperId) {
        synchronized (stateLock) {
            BoundTrack bound = tracks[slotOf(screen)];
            return bound != null && (wallpaperId < 0 || bound.wallpaperId == wallpaperId);
        }
    }

    private static void onEngineVisibility(int screen, Object controller, boolean awakeVisible) {
        int slot = slotOf(screen);
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            SessionSlot state = sessions[slot];
            if (controller != null) state.controller = new WeakReference<>(controller);
            Object active = readActiveSession(controller);
            if (active != null && !isSessionReleased(active)) {
                state.session = new WeakReference<>(active);
                Object player = readSessionPlayer(active);
                if (player != null) state.player = new WeakReference<>(player);
            }
            if (awakeVisible) {
                state.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
                state.lastPollUptimeMs = 0L;
                state.clock.invalidate();
                BoundTrack bound = tracks[slot];
                if (bound != null) bound.lastFrameIndex = -1;
            }
        }
        if (awakeVisible) scheduleFrameLoop();
    }

    private static void onEngineState(
            int screen, Object controller, Object session, boolean playing, boolean paused) {
        int slot = slotOf(screen);
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            SessionSlot state = sessions[slot];
            if (controller != null) state.controller = new WeakReference<>(controller);
            if (session != null && !isSessionReleased(session)) {
                state.session = new WeakReference<>(session);
                Object player = readSessionPlayer(session);
                if (player != null) state.player = new WeakReference<>(player);
            }
            if (playing) {
                state.playing = true;
                state.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
                state.lastPollUptimeMs = 0L;
                state.clock.invalidate();
                BoundTrack bound = tracks[slot];
                if (bound != null) bound.lastFrameIndex = -1;
            }
            if (paused) {
                state.playing = false;
                state.wakeProbeUntilUptimeMs = 0L;
            }
        }
        if (playing) scheduleFrameLoop();
        else if (paused) requestImmediateSync(slot);
    }

    private static void onSessionCreated(Object controller, Object session) {
        int slot = slotOf(ScreenIdentity.current());
        Object player = readSessionPlayer(session);
        synchronized (stateLock) {
            SessionSlot state = sessions[slot];
            if (controller != null) state.controller = new WeakReference<>(controller);
            state.session = new WeakReference<>(session);
            if (player != null) state.player = new WeakReference<>(player);
            state.lastPollUptimeMs = 0L;
        }
        scheduleFrameLoop();
    }

    private static void onSessionPlay(Object session) {
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            for (SessionSlot state : sessions) {
                if (state.session.get() != session) continue;
                Object player = readSessionPlayer(session);
                if (player != null) state.player = new WeakReference<>(player);
                state.playing = true;
                state.lastPollUptimeMs = 0L;
                state.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
                state.clock.invalidate();
                break;
            }
            for (BoundTrack bound : tracks) {
                if (bound != null) bound.lastFrameIndex = -1;
            }
        }
        scheduleFrameLoop();
    }

    private static void onSessionPaused(Object session) {
        synchronized (stateLock) {
            for (SessionSlot state : sessions) {
                if (state.session.get() != session && state.player.get() != session) continue;
                state.playing = false;
                state.wakeProbeUntilUptimeMs = 0L;
            }
        }
        for (int i = 0; i < SLOTS; i++) requestImmediateSync(i);
    }

    private static void onPlayerStart(Object player) {
        long now = SystemClock.uptimeMillis();
        int slot = slotOfPlayer(player);
        if (slot < 0) return;
        int rawPosition = queryPosition(player);
        synchronized (stateLock) {
            SessionSlot state = sessions[slot];
            state.player = new WeakReference<>(player);
            state.playing = true;
            state.lastPollUptimeMs = 0L;
            state.lastRawPtsMs = Math.max(0, rawPosition);
            state.clock.reset(Math.max(0, rawPosition), now);
            state.wakeProbeUntilUptimeMs = now + WAKE_PROBE_MS;
            BoundTrack bound = tracks[slot];
            if (bound != null) bound.lastFrameIndex = -1;
        }
        scheduleFrameLoop();
    }

    private static void onPlayerPaused(Object player) {
        synchronized (stateLock) {
            for (SessionSlot state : sessions) {
                if (state.player.get() != player) continue;
                state.playing = false;
                state.wakeProbeUntilUptimeMs = 0L;
            }
        }
        for (int i = 0; i < SLOTS; i++) requestImmediateSync(i);
    }

    private static void onSeek(Object target, int ptsMs) {
        int slot = -1;
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            for (int i = 0; i < SLOTS; i++) {
                SessionSlot state = sessions[i];
                if (state.session.get() != target && state.player.get() != target) continue;
                state.lastRawPtsMs = Math.max(0, ptsMs);
                state.lastPollUptimeMs = 0L;
                state.clock.reset(Math.max(0, ptsMs), now);
                BoundTrack bound = tracks[i];
                if (bound != null) bound.lastFrameIndex = -1;
                slot = i;
                break;
            }
        }
        if (slot >= 0) requestImmediateSync(slot);
    }

    /** Drops the session state a released player or destroyed engine leaves behind. */
    private static void onSessionGone(int screen, Object session) {
        synchronized (stateLock) {
            for (int i = 0; i < SLOTS; i++) {
                if (screen >= 0 && slotOf(screen) != i) continue;
                SessionSlot state = sessions[i];
                if (screen < 0
                        && session != null
                        && state.session.get() != session
                        && state.player.get() != session) continue;
                state.session.clear();
                state.player.clear();
                state.playing = false;
                state.wakeProbeUntilUptimeMs = 0L;
            }
        }
    }

    private static int slotOfPlayer(Object player) {
        synchronized (stateLock) {
            for (int i = 0; i < SLOTS; i++) {
                if (sessions[i].player.get() == player) return i;
            }
            for (int i = 0; i < SLOTS; i++) {
                Object session = sessions[i].session.get();
                if (session != null && readSessionPlayer(session) == player) return i;
                Object active = readActiveSession(sessions[i].controller.get());
                if (active != null && readSessionPlayer(active) == player) {
                    sessions[i].session = new WeakReference<>(active);
                    return i;
                }
            }
            return -1;
        }
    }

    private static void scheduleFrameLoop() {
        if (!anyPlayingOrProbing()) return;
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
                        && DepthSourcePolicy.needsVideoFrame(
                                tracks[i].visible, sessions[i].playing,
                                sessions[i].wakeProbeUntilUptimeMs > now)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void requestImmediateSync(int slot) {
        synchronized (stateLock) {
            if (tracks[slot] == null || !tracks[slot].visible) return;
        }
        Main.HANDLER.post(
                () -> {
                    syncSlot(slot);
                    if (anyPlayingOrProbing() && !frameLoopScheduled) {
                        frameLoopScheduled = true;
                        Choreographer.getInstance().postFrameCallback(frameCallback);
                    }
                });
    }

    private static void tick() {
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
        if (!Main.HANDLER.getLooper().isCurrentThread()) {
            Main.HANDLER.post(() -> syncSlot(slot));
            return false;
        }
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
            if (bound == null || !bound.visible) return false;
            SessionSlot state = sessions[slot];
            session = state.session.get();
            controller = state.controller.get();
            player = state.player.get();
            playing = state.playing;
            probing = state.wakeProbeUntilUptimeMs > now;
            lastPoll = state.lastPollUptimeMs;
            rawPts = state.lastRawPtsMs;
            clock = state.clock;
        }

        if ((session == null || isSessionReleased(session)) && controller != null) {
            Object active = readActiveSession(controller);
            if (active != null && !isSessionReleased(active)) {
                session = active;
                Object revived = readSessionPlayer(active);
                if (revived != null) player = revived;
                synchronized (stateLock) {
                    SessionSlot state = sessions[slot];
                    state.session = new WeakReference<>(active);
                    if (revived != null) state.player = new WeakReference<>(revived);
                }
            }
        }
        if (player == null && session != null && !isSessionReleased(session)) {
            Object revived = readSessionPlayer(session);
            if (revived != null) {
                player = revived;
                synchronized (stateLock) {
                    sessions[slot].player = new WeakReference<>(revived);
                }
            }
        }

        if (now - lastPoll >= PLAYER_POLL_MS || rawPts < 0 || probing) {
            int queried = queryPosition(player);
            if (!playing && isPlayerPlaying(player)) {
                playing = true;
                synchronized (stateLock) {
                    sessions[slot].playing = true;
                    sessions[slot].wakeProbeUntilUptimeMs = 0L;
                }
                probing = false;
            }
            if (queried < 0 && session != null && !isSessionReleased(session)) {
                queried = queryPosition(session);
            }
            synchronized (stateLock) {
                sessions[slot].lastPollUptimeMs = now;
                if (queried >= 0) {
                    sessions[slot].lastRawPtsMs = queried;
                    rawPts = queried;
                }
            }
        }

        if (rawPts < 0) return playing || probing;
        int ptsMs = clock.sample(rawPts, playing, now, bound.track.durationMs);
        int index = bound.track.frameIndexForPts(ptsMs);
        if (index >= 0 && index != bound.lastFrameIndex) {
            VideoDepthTrack.DecodedFrame frame = bound.track.request(index, () -> requestImmediateSync(slot));
            if (frame == null) return playing || probing;
            bound.lastFrameIndex = index;
            if (frame != null && !loggedFirstFrame) {
                loggedFirstFrame = true;
                Log.i(
                        DressroomModule.TAG,
                        "Baked video depth frame applied: screen="
                                + bound.screen
                                + " frame="
                                + index
                                + "/"
                                + bound.track.frameCount()
                                + " pts="
                                + ptsMs);
            }
            DepthEffects.applyRuntimeFrame(bound.screen, frame);
        }
        return playing || probing;
    }

    private static Object readActiveSession(Object controller) {
        Field field = controllerActiveSessionField;
        if (controller == null || field == null) return null;
        try {
            return field.get(controller);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    private static Object readSessionPlayer(Object session) {
        Field field = sessionPlayerField;
        if (session == null || field == null) return null;
        try {
            return field.get(session);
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

    private static int queryPosition(Object source) {
        if (source == null) return -1;
        try {
            Object position = Reflect.call(source, "getCurrentPosition");
            if (position instanceof Number number && number.intValue() >= 0)
                return number.intValue();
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
            Object value = whichMethod.invoke(engine);
            if (value instanceof Number number) {
                return (number.intValue() & 16) != 0 ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return ScreenIdentity.MAIN;
    }

    private static int slotOf(int screen) {
        return screen == ScreenIdentity.SUB ? 1 : 0;
    }

    private static Field findFieldByType(Class<?> owner, Class<?> targetType) throws NoSuchFieldException {
        Field found = null;
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.getType() != targetType) continue;
                if (found != null) throw new NoSuchFieldException("Ambiguous video owner of type " + targetType.getName());
                found = field;
            }
        }
        if (found == null) throw new NoSuchFieldException("Missing video owner of type " + targetType.getName());
        found.setAccessible(true);
        return found;
    }

    private static Method findZeroArgMethod(Class<?> owner, String name) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }
}
