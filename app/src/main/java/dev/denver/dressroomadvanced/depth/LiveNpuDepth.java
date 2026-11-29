package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded wallpaper-only capture and inference for live and touch-driven wallpapers. */
final class LiveNpuDepth {
    static final String KEY = "liveNpuDepth";
    private static final int THUMB_SIZE = 32, NPU_MAX_LONG_SIDE = 512, SLIDE_CACHE_LIMIT = 15;
    private static final long IDLE_RELEASE_MS = 15_000L;
    private record Target(int screen, int wallpaperId, boolean dynamic,
            boolean engineVisible, long revision) {}
    private record Request(int screen, int wallpaperId, long revision, long generation,
            int displayId, int width, int height) {}
    private record CachedMask(Bitmap mask, Path contour, Rect bounds,
            int[] sample, int width, int height) {}
    private record Result(Request request, Bitmap mask, Path contour, Rect bounds) {}
    private static final Object lock = new Object();
    private static final Target[] targets = {
        new Target(ScreenIdentity.MAIN, -1, false, true, 0),
        new Target(ScreenIdentity.SUB, -1, false, true, 0)
    };
    private static Context appContext;
    private static boolean workerStarted, refreshQueued, resultQueued;
    private static long generation;
    private static Result pending;
    private static volatile Request request;
    private static volatile boolean trackingActive;
    private static volatile long interactiveUntil;
    private static long lastTouch;
    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }
    private LiveNpuDepth() {}

    static boolean isSystemUiProcess() {
        return "com.android.systemui".equals(android.app.Application.getProcessName());
    }
    static boolean isTrackingActive() { return trackingActive; }

    static void installTouch(DressroomModule module, ClassLoader loader) {
        try {
            Class<?> animator = Class.forName(
                    "com.android.systemui.keyguard.animator.KeyguardTouchAnimator", false, loader);
            java.lang.reflect.Method touch = animator.getDeclaredMethod("onTouchEvent", MotionEvent.class);
            if (touch.getReturnType() != boolean.class)
                throw new NoSuchMethodException("Unexpected keyguard touch return type");
            try (HookTransaction hooks = new HookTransaction()) {
                hooks.add(module.hook(touch).setId("dressroom-advanced.live-depth-touch").intercept(chain -> {
                    Object result = chain.proceed();
                    if (request != null) {
                        long now = SystemClock.uptimeMillis();
                        if (now - lastTouch >= 32L) {
                            lastTouch = now;
                            interactiveUntil = now + 750L;
                            synchronized (lock) { lock.notifyAll(); }
                        }
                    }
                    return result;
                })::unhook);
                module.deoptimize(touch);
                hooks.commit();
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            // Periodic sampling still follows sensor-driven or older native renderers.
            DressroomModule.note("Optional interactive depth wakeup unavailable", error);
        }
    }

    /** Pure activation predicate also used by the existing JVM contract. */
    static boolean shouldRun(boolean enabled, boolean dynamic, boolean baked,
            boolean interactive, boolean visible, boolean dozing, boolean media,
            boolean unavailable) {
        return enabled && dynamic && !baked && interactive && visible
                && !dozing && !media && !unavailable;
    }

    static void configure(Context context, int screen, int wallpaperId, boolean dynamic) {
        if (context == null || !isSystemUiProcess()) return;
        int slot = screen == ScreenIdentity.SUB ? 1 : 0;
        synchronized (lock) {
            appContext = context.getApplicationContext();
            if (appContext == null) appContext = context;
            Target old = targets[slot];
            if (old.wallpaperId != wallpaperId || old.dynamic != dynamic) {
                targets[slot] = new Target(old.screen, wallpaperId, dynamic, true, old.revision + 1);
            }
            if (dynamic && !workerStarted) {
                workerStarted = true;
                Thread worker = new Thread(LiveNpuDepth::workerLoop, "Dressroom-live-npu");
                worker.setDaemon(true);
                worker.start();
            }
        }
        notifyStateChanged();
    }

    static void notifyStateChanged() {
        synchronized (lock) {
            if (refreshQueued) return;
            refreshQueued = true;
        }
        Main.HANDLER.post(refreshState);
    }

    static void onSlideChanged(int screen) {
        changeEngine(screen, null);
    }
    static void onEngineVisibility(int screen, boolean visible) {
        changeEngine(screen, visible);
    }
    private static void changeEngine(int screen, Boolean visible) {
        int slot = screen == ScreenIdentity.SUB ? 1 : 0;
        synchronized (lock) {
            Target old = targets[slot];
            targets[slot] = new Target(old.screen, old.wallpaperId, old.dynamic,
                    visible == null ? old.engineVisible : visible, old.revision + 1);
        }
        notifyStateChanged();
    }

    // All View, display and settings queries stay on the main thread. The worker never
    // holds lock across Binder, View traversal, native inference or detector teardown.
    private static final Runnable refreshState = new Runnable() {
        @Override public void run() {
            Context context;
            Target target;
            boolean armed;
            int slot = ScreenIdentity.current() == ScreenIdentity.SUB ? 1 : 0;
            synchronized (lock) {
                refreshQueued = false;
                context = appContext;
                target = targets[slot];
                armed = targets[0].dynamic || targets[1].dynamic;
            }
            Request next = null;
            // Old GIF/video engines can report hidden while a new external interactive
            // engine is already visible. Actual lockscreen views own activation here.
            if (context != null && shouldRun(RuntimeExtras.enabled(context, KEY),
                    target.dynamic && target.wallpaperId >= 0,
                    BuiltInVideoDepthSync.hasTrack(target.screen, target.wallpaperId)
                            || GraphicalDepthClient.active(target.screen, target.wallpaperId),
                    WallpaperMotion.interactive(), WallpaperMotion.visible(target.screen)
                            && DepthEffects.hasActiveRuntimeView(target.screen),
                    DepthEffects.isScreenDozing(target.screen),
                    DepthEffects.isScreenMediaSuspended(target.screen), false)) {
                Display display = DepthEffects.runtimeDisplay(target.screen);
                if (display != null) {
                    Point size = new Point();
                    display.getRealSize(size);
                    Request old = request;
                    if (old != null && old.screen == target.screen
                            && old.wallpaperId == target.wallpaperId && old.revision == target.revision
                            && old.displayId == display.getDisplayId()
                            && old.width == size.x && old.height == size.y) next = old;
                    else if (size.x > 0 && size.y > 0) next = new Request(target.screen,
                            target.wallpaperId, target.revision, ++generation,
                            display.getDisplayId(), size.x, size.y);
                }
            }
            if (request != next) {
                request = next;
                synchronized (lock) { lock.notifyAll(); }
            }
            Main.HANDLER.removeCallbacks(this);
            if (armed) Main.HANDLER.postDelayed(this, 250L);
        }
    };

    private static void workerLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        NpuSubjectSegmenter segmenter = new NpuSubjectSegmenter(null);
        WallpaperFrameCapture capture = new WallpaperFrameCapture();
        Bitmap thumbnail = Bitmap.createBitmap(THUMB_SIZE, THUMB_SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(thumbnail);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        Rect thumbnailRect = new Rect(0, 0, THUMB_SIZE, THUMB_SIZE);
        int[] previous = null, sample = new int[THUMB_SIZE * THUMB_SIZE];
        Request previousRequest = null;
        CachedMask lastPublished = null;
        int stationary = 0, emptyStreak = 0, captureFailures = 0;
        boolean loggedFirst = false;
        long lastWork = 0, retryAt = 0, lastError = 0;
        Map<Integer, CachedMask> cache = new LinkedHashMap<>(16, .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Integer, CachedMask> eldest) {
                return size() > SLIDE_CACHE_LIMIT;
            }
        };
        while (true) {
            Request current = request;
            if (current == null || segmenter.isPermanentlyUnavailable()) {
                trackingActive = false;
                if (segmenter.isInitialized() && SystemClock.uptimeMillis() - lastWork >= IDLE_RELEASE_MS) {
                    segmenter.release();
                    previous = null;
                    cache.clear();
                }
                await(current, segmenter.isInitialized() ? 250L : 0L);
                continue;
            }
            trackingActive = true;
            boolean forced = current != previousRequest;
            if (forced) {
                if (previousRequest == null || current.screen != previousRequest.screen
                        || current.wallpaperId != previousRequest.wallpaperId
                        || current.width != previousRequest.width || current.height != previousRequest.height) {
                    cache.clear();
                }
                previousRequest = current;
                previous = null;
                stationary = emptyStreak = captureFailures = 0;
                retryAt = 0;
                lastPublished = null;
            }
            long start = SystemClock.uptimeMillis();
            Bitmap frame = null;
            try {
                frame = capture.capture(current.displayId, current.width, current.height, NPU_MAX_LONG_SIDE);
                if (frame == null) {
                    Bitmap video = BuiltInVideoDepthSync.captureCurrentVideoFrame(current.screen);
                    if (video != null) frame = WallpaperFrameCapture.software(video, NPU_MAX_LONG_SIDE);
                }
                if (frame == null) {
                    await(current, Math.min(1000L, 120L * ++captureFailures));
                    continue;
                }
                captureFailures = 0;
                canvas.drawColor(android.graphics.Color.BLACK);
                canvas.drawBitmap(frame, null, thumbnailRect, paint);
                thumbnail.getPixels(sample, 0, THUMB_SIZE, 0, 0, THUMB_SIZE, THUMB_SIZE);
                boolean changed = LiveDepthFrames.changed(previous, sample);
                if (!forced && !changed && (emptyStreak == 0 || start < retryAt)) {
                    await(current, LiveDepthFrames.stationaryDelay(++stationary));
                    continue;
                }
                stationary = 0;
                int hash = Arrays.hashCode(sample);
                CachedMask hit = cache.get(hash);
                if (hit != null && LiveDepthFrames.cachedFrame(hit.sample, hit.width, hit.height,
                        sample, frame.getWidth(), frame.getHeight())) {
                    emptyStreak = 0;
                    if (hit != lastPublished) {
                        post(new Result(current, hit.mask, hit.contour, hit.bounds));
                        lastPublished = hit;
                    }
                } else {
                    Bitmap mask = segmenter.segment(frame, true);
                    lastWork = SystemClock.uptimeMillis();
                    if (mask != null) {
                        Rect bounds = MaskAlpha.bounds(mask);
                        if (bounds.isEmpty()) { mask.recycle(); mask = null; }
                        else {
                            Path contour = DepthEffects.buildContour(mask);
                            CachedMask result = new CachedMask(mask, contour, bounds,
                                    sample.clone(), frame.getWidth(), frame.getHeight());
                            cache.put(hash, result);
                            post(new Result(current, mask, contour, bounds));
                            if (!loggedFirst) {
                                loggedFirst = true;
                                Log.i(DressroomModule.TAG, "Live depth tracking: screen=" + current.screen
                                        + " wallpaperId=" + current.wallpaperId + " frame="
                                        + frame.getWidth() + "x" + frame.getHeight());
                            }
                            lastPublished = result;
                            emptyStreak = 0;
                        }
                    }
                    if (mask == null) {
                        emptyStreak++;
                        // Retry stationary failures: a transient miss is not a permanent motion gate.
                        retryAt = SystemClock.uptimeMillis() + (emptyStreak <= 2 ? 150L : 1000L);
                        if (emptyStreak == 3) {
                            post(new Result(current, null, null, null));
                            lastPublished = null;
                        }
                    }
                }
                if (previous == null) previous = sample.clone();
                else System.arraycopy(sample, 0, previous, 0, sample.length);
                await(current, LiveDepthFrames.activeDelay(SystemClock.uptimeMillis() - start));
            } catch (RuntimeException | LinkageError | OutOfMemoryError error) {
                // One bad renderer frame must not kill the tracker permanently.
                if (SystemClock.uptimeMillis() - lastError > 10_000L) {
                    Log.w(DressroomModule.TAG, "Live depth frame failed; retrying", error);
                    lastError = SystemClock.uptimeMillis();
                }
                previous = null;
                await(current, 1000L);
            } finally {
                if (frame != null && !frame.isRecycled()) frame.recycle();
            }
        }
    }

    private static void post(Result result) {
        synchronized (lock) {
            pending = result;
            if (resultQueued) return;
            resultQueued = true;
        }
        Main.HANDLER.post(() -> {
            Result latest;
            synchronized (lock) {
                latest = pending;
                pending = null;
                resultQueued = false;
            }
            if (latest == null || latest.request != request) return;
            Request r = latest.request;
            int slot = ScreenIdentity.current() == ScreenIdentity.SUB ? 1 : 0;
            synchronized (lock) {
                Target target = targets[slot];
                if (!LiveDepthFrames.sameSource(r.screen, r.wallpaperId, r.revision,
                        target.screen, target.wallpaperId, target.revision)
                        || !target.dynamic) return;
            }
            Context context = appContext;
            if (context == null || !RuntimeExtras.enabled(context, KEY)
                    || !WallpaperMotion.interactive()
                    || DepthEffects.isScreenDozing(r.screen)
                    || DepthEffects.isScreenMediaSuspended(r.screen)
                    || BuiltInVideoDepthSync.hasTrack(r.screen, r.wallpaperId)
                    || GraphicalDepthClient.active(r.screen, r.wallpaperId)) return;
            if (latest.mask == null) DepthEffects.updateDynamicEmptyMask(r.screen, r.wallpaperId);
            else DepthEffects.updateDynamicMask(r.screen, r.wallpaperId,
                    latest.mask, latest.contour, latest.bounds);
        });
    }

    private static void await(Request expected, long ms) {
        synchronized (lock) {
            if (request != expected) return;
            if (expected != null && ms > 50L
                    && SystemClock.uptimeMillis() < interactiveUntil) ms = 50L;
            try {
                if (ms <= 0) lock.wait();
                else lock.wait(ms);
            } catch (InterruptedException ignored) { /* Re-evaluate state without a spin loop. */ }
        }
    }
}
