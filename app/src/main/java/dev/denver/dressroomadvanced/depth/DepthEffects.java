package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import io.github.libxposed.api.XposedModule;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

final class DepthEffects {
    interface Result {
        void done(byte[] mask, String message);

        default void retry(String message) {
            done(null, message);
        }
    }

    private static final Map<View, Entry> entries =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, android.view.ViewTreeObserver.OnGlobalLayoutListener>
            editorRoots = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ClassLoader, XposedModule> watchedEditorLoaders =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Boolean> drawingClock = ThreadLocal.withInitial(() -> false);
    private static byte[] editorPng;
    private static boolean editorEnabled;
    private static boolean editorPreviewClip;
    private static float editorScale = 1f, editorOriginX, editorOriginY;
    private static final Paint erase = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static byte[] cachedPng;
    private static Bitmap cachedMask;
    private static Path cachedSubject;
    private static Rect cachedAlphaBounds;
    private static LiveSubject activeSubject;

    private record LocalPath(Path screen, Matrix matrix, Path path) {}

    private static final Map<View, LocalPath> localPaths = new WeakHashMap<>();
    private static final java.util.Set<View> blurRefreshPending =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<Class<?>> withoutNativeBlur =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final java.util.Set<View> mediaClocks =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final java.util.Set<View> dozingViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static java.lang.ref.WeakReference<View> editorWallpaper =
            new java.lang.ref.WeakReference<>(null);
    private static XposedModule hookModule;
    private static final java.util.ArrayList<Runnable> drawUnhooks = new java.util.ArrayList<>();
    private static volatile boolean hasEntries;
    private static boolean installed;

    private static final class DrawScratch {
        final Matrix local = new Matrix();
        final Matrix inverse = new Matrix();
        final Matrix transform = new Matrix();
        final RectF bounds = new RectF();
        final RectF sourceRect = new RectF();
        final RectF destRect = new RectF();
        int displayId = Integer.MIN_VALUE;
        int dmW, dmH;
        float winW, winH;
    }

    private static final ThreadLocal<DrawScratch> drawScratch =
            ThreadLocal.withInitial(DrawScratch::new);
    private static volatile long editorGeneration;
    private static volatile long scanRequest;
    private static java.util.function.Consumer<View> wallpaperListener;
    private static boolean sourcePending;
    private static String detectionFailure;
    private static final android.os.Handler scanMain =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.concurrent.ExecutorService scanner =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    task -> {
                        Thread thread = new Thread(task, "Dressroom-depth-scan");
                        thread.setDaemon(true);
                        return thread;
                    });

    static {
        erase.setColor(0xFFFFFFFF);
        erase.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
    }

    private DepthEffects() {}

    static synchronized void install(XposedModule module) throws ReflectiveOperationException {
        if (installed) return;
        hookModule = module;
        installed = true;
        syncDrawHooks();
    }

    private static void syncDrawHooks() {
        boolean active = !entries.isEmpty();
        hasEntries = active;
        if (active == !drawUnhooks.isEmpty()) return;
        synchronized (DepthEffects.class) {
            active = !entries.isEmpty();
            hasEntries = active;
            if (active && drawUnhooks.isEmpty() && hookModule != null) {
                XposedModule module = hookModule;
                try (HookTransaction hooks = new HookTransaction()) {
                    java.util.ArrayList<Runnable> pending = new java.util.ArrayList<>(3);
                    Method draw = ViewGroup.class.getDeclaredMethod("dispatchDraw", Canvas.class);
                    Runnable h1 =
                            module.hook(draw)
                                            .setId("dressroom-advanced.depth-clock-draw")
                                            .intercept(
                                                    chain -> {
                                                        if (!hasEntries) return chain.proceed();
                                                        Object target = chain.getThisObject();
                                                        if (!(target instanceof View))
                                                            return chain.proceed();
                                                        View view = (View) target;
                                                        Entry entry = entries.get(view);
                                                        Bitmap drawMask =
                                                                entry == null
                                                                        ? null
                                                                        : entry.activeMask();
                                                        if (entry == null
                                                                || drawMask == null
                                                                || !entry.enabled
                                                                || (entry.editor && sourcePending)
                                                                || entry.nodeClip
                                                                || drawingClock.get()
                                                                || subjectSuppressed(view, entry))
                                                            return chain.proceed();
                                                        Canvas canvas = (Canvas) chain.getArg(0);
                                                        Matrix mask =
                                                                visibleMask(canvas, view, entry);
                                                        if (mask == null) return chain.proceed();
                                                        // Grid children can extend beyond the
                                                        // native one-row host during unlock. Keep
                                                        // the incoming canvas clip, not the host's
                                                        // old bounds.
                                                        int save = canvas.saveLayer(null, null);
                                                        boolean previous = drawingClock.get();
                                                        drawingClock.set(true);
                                                        try {
                                                            Object result = chain.proceed();
                                                            canvas.drawBitmap(
                                                                    drawMask, mask, erase);
                                                            return result;
                                                        } finally {
                                                            drawingClock.set(previous);
                                                            canvas.restoreToCount(save);
                                                        }
                                                    })
                                    ::unhook;
                    hooks.add(h1);
                    pending.add(h1);
                    Runnable h2 =
                            module.hook(View.class.getDeclaredMethod("draw", Canvas.class))
                                            .setId("dressroom-advanced.depth-whole-clock")
                                            .intercept(
                                                    chain -> {
                                                        if (!hasEntries) return chain.proceed();
                                                        View view = (View) chain.getThisObject();
                                                        Entry entry = entries.get(view);
                                                        Bitmap drawMask =
                                                                entry == null
                                                                        ? null
                                                                        : entry.activeMask();
                                                        if (entry == null
                                                                || drawMask == null
                                                                || !entry.enabled
                                                                || (entry.editor && sourcePending)
                                                                || !entry.wholeDraw
                                                                || drawingClock.get()
                                                                || subjectSuppressed(view, entry))
                                                            return chain.proceed();
                                                        Canvas canvas = (Canvas) chain.getArg(0);
                                                        Matrix mask =
                                                                visibleMask(canvas, view, entry);
                                                        if (mask == null) return chain.proceed();
                                                        int save = canvas.saveLayer(null, null);
                                                        boolean previous = drawingClock.get();
                                                        drawingClock.set(true);
                                                        try {
                                                            Object result = chain.proceed();
                                                            canvas.drawBitmap(
                                                                    drawMask, mask, erase);
                                                            return result;
                                                        } finally {
                                                            drawingClock.set(previous);
                                                            canvas.restoreToCount(save);
                                                        }
                                                    })
                                    ::unhook;
                    hooks.add(h2);
                    pending.add(h2);
                    Runnable h3 =
                            module.hook(TextView.class.getDeclaredMethod("onDraw", Canvas.class))
                                            .setId("dressroom-advanced.depth-digit-draw")
                                            .intercept(
                                                    chain -> {
                                                        if (!hasEntries || drawingClock.get())
                                                            return chain.proceed();
                                                        View view = (View) chain.getThisObject();
                                                        Entry entry = textDrawEntry(view);
                                                        Bitmap drawMask =
                                                                entry == null
                                                                        ? null
                                                                        : entry.activeMask();
                                                        if (entry == null
                                                                || drawMask == null
                                                                || !entry.enabled
                                                                || (entry.editor && sourcePending)
                                                                || subjectSuppressed(view, entry))
                                                            return chain.proceed();
                                                        Canvas canvas = (Canvas) chain.getArg(0);
                                                        Matrix mask =
                                                                visibleMask(canvas, view, entry);
                                                        if (mask == null) return chain.proceed();
                                                        int save = canvas.saveLayer(null, null);
                                                        try {
                                                            Object result = chain.proceed();
                                                            canvas.drawBitmap(
                                                                    drawMask, mask, erase);
                                                            return result;
                                                        } finally {
                                                            canvas.restoreToCount(save);
                                                        }
                                                    })
                                    ::unhook;
                    hooks.add(h3);
                    pending.add(h3);
                    hooks.commit();
                    drawUnhooks.addAll(pending);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    DressroomModule.note("Depth draw hooks unavailable", error);
                }
            } else if (!active && !drawUnhooks.isEmpty()) {
                for (int i = drawUnhooks.size() - 1; i >= 0; i--) {
                    try {
                        drawUnhooks.get(i).run();
                    } catch (RuntimeException | LinkageError ignored) {
                    }
                }
                drawUnhooks.clear();
            }
        }
    }

    private static Matrix visibleMask(Canvas canvas, View view, Entry entry) {
        Rect alphaBounds = entry.activeAlphaBounds();
        if (alphaBounds.isEmpty()) return null;
        Matrix source = subjectTransform(view, entry, 0, 0);
        if (source == null) return null;
        DrawScratch scratch = drawScratch.get();
        Matrix local = scratch.local;
        Matrix inverse = scratch.inverse;
        local.reset();
        view.transformMatrixToGlobal(local);
        if (!local.invert(inverse)) return null;
        local.setConcat(inverse, source);
        RectF bounds = scratch.bounds;
        bounds.set(alphaBounds);
        local.mapRect(bounds);
        // Check against the incoming canvas clip. Grid content can exceed the view bounds.
        if (canvas.quickReject(bounds)) return null;
        int ox = entry.activeMaskOffsetX();
        int oy = entry.activeMaskOffsetY();
        if (ox != 0 || oy != 0) local.preTranslate(ox, oy);
        return local;
    }

    static void apply(View view, boolean enabled, byte[] png) {
        apply(view, enabled, png, false, false);
    }

    static void apply(
            View view, boolean enabled, byte[] png, boolean hideOnAod, boolean aodView) {
        if (!enabled || png == null || png.length == 0) {
            ClockContentClip.watch(view, false);
            DepthViewMotion.watch(view, false);
            Entry removed = entries.remove(view);
            if (removed != null) {
                syncDrawHooks();
                if (removed.runtimeMotion && !removed.editor) {
                    syncDynamicScreen(view.getContext(), removed.screen);
                }
                view.invalidate();
                refreshNativeBlur(view);
            }
            return;
        }
        Entry entry = entries.get(view);
        LiveSubject binding =
                activeSubject != null && Arrays.equals(activeSubject.png, png)
                        ? activeSubject
                        : null;
        boolean changed = entry == null || entry.live != binding || !Arrays.equals(entry.png, png);
        if (changed) {
            Bitmap mask;
            if (Arrays.equals(cachedPng, png)) mask = cachedMask;
            else {
                Bitmap decoded = BitmapFactory.decodeByteArray(png, 0, png.length);
                mask = decoded;
                cachedPng = png;
                cachedMask = mask;
                cachedSubject = null;
                cachedAlphaBounds = null;
            }
            if (mask == null) {
                ClockContentClip.watch(view, false);
                DepthViewMotion.watch(view, false);
                if (entries.remove(view) != null) {
                    syncDrawHooks();
                    view.invalidate();
                    refreshNativeBlur(view);
                }
                return;
            }
            entry = new Entry(png, mask);
            entries.put(view, entry);
            syncDrawHooks();
        }
        String packageName = view.getContext().getPackageName();
        if (packageName.equals("com.android.systemui")
                || packageName.equals("com.samsung.android.app.aodservice")
                || packageName.equals("com.samsung.android.app.clockpack")) {
            int screen = ScreenIdentity.current();
            if (changed || !entry.runtimeMotion || entry.screen != screen) {
                entry.runtimeMotion = true;
                entry.screen = screen;
                entry.wallpaperId = SettingsBridge.wallpaperId(view.getContext(), screen);
            }
            WallpaperMotion.start(view, entry.wallpaperId);
        }
        boolean aodChanged = entry.hideOnAod != hideOnAod || entry.aodView != aodView;
        entry.enabled = true;
        entry.wholeDraw = isClockView(view);
        entry.nodeClip = false;
        entry.hideOnAod = hideOnAod;
        entry.aodView = aodView;
        if (aodChanged) entry.identity = new Object();
        ClockContentClip.watch(view, false);
        if (entry.runtimeMotion && entry.wholeDraw) DepthViewMotion.watch(view, true);
        if (changed || aodChanged) {
            view.invalidate();
            refreshNativeBlur(view);
        }
    }

    static void refreshEditorClock(View view) {
        if (!isEditorClock(view)) return;
        view.invalidate();
        // Native blur lives outside the clock's normal draw pass. Its matte can be
        // unchanged while Samsung has replaced the underlying blur owner.
        refreshNativeBlur(view);
    }

    private static void refreshNativeBlur(View view) {
        if (withoutNativeBlur.contains(view.getClass())
                || !isClockView(view) || !blurRefreshPending.add(view)) return;
        java.lang.ref.WeakReference<View> reference = new java.lang.ref.WeakReference<>(view);
        view.post(
                () -> {
                    View current = reference.get();
                    if (current == null) return;
                    blurRefreshPending.remove(current);
                    if (!current.isAttachedToWindow()) return;
                    try {
                        Reflect.call(current, "setClockTextBlur");
                    } catch (NoSuchMethodException noNativeBlur) {
                        // The first stretch clocks have no separate blur layer to rebuild.
                        withoutNativeBlur.add(current.getClass());
                    } catch (Exception error) {
                        android.util.Log.w(
                                DressroomModule.TAG, "Depth blur rebuild unavailable", error);
                    }
                });
    }

    static void viewMotionChanged(View view) {
        if (!hasVisibleSubject(view)) return;
        invalidateTree(view);
        if (isClockView(view)) refreshNativeBlur(view);
        else WidgetDepthBlur.mediaChanged(view);
    }

    static Path nativeSubjectPath(View clock, float hostX, float hostY) {
        Entry entry = inheritedSubject(clock);
        if (entry == null
                || !entry.enabled
                || (entry.editor && sourcePending)
                || subjectSuppressed(clock, entry)) return null;
        return screenSubjectPath(clock, entry, hostX, hostY);
    }

    private static Entry textDrawEntry(View view) {
        if (!hasEntries) return null;
        synchronized (entries) {
            if (entries.isEmpty()) return null;
            Entry direct = entries.get(view);
            if (direct != null) return direct;
            for (android.view.ViewParent parent = view.getParent();
                    parent instanceof View current;
                    parent = current.getParent()) {
                Entry entry = entries.get(current);
                if (entry != null && entry.enabled) return entry.nodeClip ? null : entry;
            }
        }
        return null;
    }

    private static Entry inheritedSubject(View view) {
        if (!hasEntries) return null;
        synchronized (entries) {
            if (entries.isEmpty()) return null;
            for (View current = view; current != null; ) {
                Entry entry = entries.get(current);
                if (entry != null && entry.enabled) return entry;
                android.view.ViewParent parent = current.getParent();
                current = parent instanceof View up ? up : null;
            }
        }
        return null;
    }

    static boolean hasSubject(View view) {
        return inheritedSubject(view) != null;
    }

    static void setDozing(View view, boolean dozing) {
        if (view == null) return;
        boolean changed = dozing ? dozingViews.add(view) : dozingViews.remove(view);
        if (!changed) return;
        refreshAodState(view);
        LiveNpuDepth.notifyStateChanged();
        BuiltInVideoDepthSync.notifyVisibilityChanged(dozing);
    }

    private static boolean viewDozing(View view) {
        if (dozingViews.isEmpty()) return false;
        for (View current = view;
                current != null;
                current = current.getParent() instanceof View parent ? parent : null)
            if (dozingViews.contains(current)) return true;
        return false;
    }

    private static boolean aodSuppressed(View view, Entry entry) {
        return DepthSourcePolicy.suppressedOnAod(
                WallpaperMotion.interactive(), entry.hideOnAod, entry.aodView, viewDozing(view));
    }

    static boolean wallpaperHidden(View view) {
        Entry entry = inheritedSubject(view);
        return entry != null
                && entry.runtimeMotion
                && !entry.editor
                && (!WallpaperMotion.visible(entry.screen) || aodSuppressed(view, entry));
    }

    static boolean hasVisibleSubject(View view) {
        Entry entry = inheritedSubject(view);
        return entry != null && !subjectSuppressed(view, entry);
    }

    private static boolean subjectSuppressed(View view, Entry entry) {
        return mediaSuspended(view)
                || entry.runtimeMotion
                        && !entry.editor
                        && (!WallpaperMotion.visible(entry.screen) || aodSuppressed(view, entry));
    }

    static Object subjectIdentity(View view) {
        Entry e = inheritedSubject(view);
        return e == null || subjectSuppressed(view, e) ? null : e.currentSubjectToken();
    }

    static Object viewMotionIdentity(View view) {
        Entry e = inheritedSubject(view);
        return e == null || subjectSuppressed(view, e) ? null : e.identity;
    }

    static Path localSubjectPath(View view) {
        Entry entry = inheritedSubject(view);
        if (entry == null
                || entry.activeAlphaBounds().isEmpty()
                || (entry.editor && sourcePending)
                || subjectSuppressed(view, entry))
            return null;
        Matrix global = new Matrix(), local = new Matrix();
        view.transformMatrixToGlobal(global);
        if (!global.invert(local)) return null;
        Matrix transform = subjectTransform(view, entry, 0, 0);
        if (transform == null) return null;
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            RectF bounds = new RectF(entry.activeAlphaBounds());
            transform.mapRect(bounds);
            if (bounds.width() > 0 && bounds.height() > 0) {
                local.mapRect(bounds);
                if (!bounds.intersects(0, 0, view.getWidth(), view.getHeight())) return null;
            }
        }
        Path subject = screenSubjectPath(entry, transform);
        if (subject == null) return null;
        LocalPath cached = localPaths.get(view);
        if (cached != null && cached.screen == subject && cached.matrix.equals(local))
            return cached.path;
        Path result = new Path(subject);
        result.transform(local);
        localPaths.put(view, new LocalPath(subject, new Matrix(local), result));
        return result;
    }

    static void media(View clock, boolean active) {
        boolean changed = active ? mediaClocks.add(clock) : mediaClocks.remove(clock);
        if (!changed) return;
        invalidateTree(clock);
        refreshNativeBlur(clock);
        LiveNpuDepth.notifyStateChanged();
    }

    private static boolean mediaSuspended(View view) {
        if (mediaClocks.isEmpty()) return false;
        for (View current = view;
                current != null;
                current = current.getParent() instanceof View parent ? parent : null)
            if (mediaClocks.contains(current)) return true;
        return false;
    }

    static boolean mediaActive(View view) {
        return mediaSuspended(view);
    }

    private static void invalidateTree(View view) {
        localPaths.remove(view);
        view.invalidate();
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) invalidateTree(group.getChildAt(i));
    }

    private static Matrix subjectTransform(View clock, Entry entry, float hostX, float hostY) {
        Bitmap activeMask = entry.activeMask();
        if (activeMask == null) return null;
        DrawScratch scratch = drawScratch.get();
        android.util.DisplayMetrics dm = clock.getResources().getDisplayMetrics();
        android.view.Display display = clock.getDisplay();
        int displayId = display == null ? -1 : display.getDisplayId();
        float screenWidth;
        float screenHeight;
        if (scratch.displayId == displayId
                && scratch.dmW == dm.widthPixels
                && scratch.dmH == dm.heightPixels
                && scratch.winW > 0
                && scratch.winH > 0) {
            screenWidth = scratch.winW;
            screenHeight = scratch.winH;
        } else {
            screenWidth = dm.widthPixels;
            screenHeight = dm.heightPixels;
            try {
                WindowManager wm = clock.getContext().getSystemService(WindowManager.class);
                if (wm != null) {
                    Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                    screenWidth = bounds.width();
                    screenHeight = bounds.height();
                }
            } catch (Throwable ignored) {
            }
            scratch.displayId = displayId;
            scratch.dmW = dm.widthPixels;
            scratch.dmH = dm.heightPixels;
            scratch.winW = screenWidth;
            scratch.winH = screenHeight;
        }
        float width = screenWidth * entry.previewScale;
        float height = screenHeight * entry.previewScale;
        int maskW = entry.activeMaskWidth();
        int maskH = entry.activeMaskHeight();
        RectF source = scratch.sourceRect;
        source.set(0, 0, maskW, maskH);
        float ratio = width / height;
        if (source.width() / source.height() > ratio) {
            float crop = source.height() * ratio;
            source.inset((source.width() - crop) / 2, 0);
        } else {
            float crop = source.width() / ratio;
            source.inset(0, (source.height() - crop) / 2);
        }
        Matrix transform = scratch.transform;
        transform.reset();
        RectF dest = scratch.destRect;
        dest.set(
                entry.previewOriginX - hostX,
                entry.previewOriginY - hostY,
                entry.previewOriginX - hostX + width,
                entry.previewOriginY - hostY + height);
        transform.setRectToRect(source, dest, Matrix.ScaleToFit.FILL);
        if (entry.live != null) {
            transform = entry.live.global();
            if (transform == null) return null;
            if (maskW != entry.live.width || maskH != entry.live.height) {
                transform = new Matrix(transform);
                transform.preScale(
                        (float) entry.live.width / Math.max(1, maskW),
                        (float) entry.live.height / Math.max(1, maskH));
            }
            transform.postTranslate(-hostX, -hostY);
        } else if (entry.runtimeMotion && !entry.editor) {
            // Work in wallpaper screen coordinates before moving into the blur host.
            transform.postTranslate(hostX, hostY);
            WallpaperMotion.transform(transform, entry.wallpaperId, entry.screen, width, height);
            transform.postTranslate(-hostX, -hostY);
        }
        return transform;
    }

    private static Path screenSubjectPath(View clock, Entry entry, float hostX, float hostY) {
        return screenSubjectPath(entry, subjectTransform(clock, entry, hostX, hostY));
    }

    private static Path screenSubjectPath(Entry entry, Matrix transform) {
        if (transform == null) return null;
        Path base = entry.activeSubject();
        if (base == null) return null;
        Path cached = entry.paths.get(transform);
        if (cached != null) return cached;
        Path subject = new Path(base);
        subject.transform(transform);
        if (entry.paths.size() >= 8) entry.paths.clear();
        entry.paths.put(new Matrix(transform), subject);
        return subject;
    }

    private static boolean onAffectedScreen(Entry entry, int screens) {
        int screen = entry.screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        return entry.enabled && entry.runtimeMotion && !entry.editor && (screens & screen) != 0;
    }

    static void wallpaperMotionChanged(int screens) {
        java.util.ArrayList<View> roots = new java.util.ArrayList<>();
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!onAffectedScreen(entry, screens)) continue;
                // Screen paths are already keyed by their transform and bounded by the cache.
                entry.identity = new Object();
                View view = item.getKey();
                boolean nested = false;
                for (android.view.ViewParent parent = view.getParent();
                        parent instanceof View up;
                        parent = up.getParent()) {
                    Entry ancestor = entries.get(up);
                    if (ancestor != null && onAffectedScreen(ancestor, screens)) {
                        nested = true;
                        break;
                    }
                }
                if (!nested) roots.add(view);
            }
        }
        for (View root : roots) notifyMotionRoot(root);
        LiveNpuDepth.notifyStateChanged();
        BuiltInVideoDepthSync.notifyVisibilityChanged();
    }

    private static final long DYNAMIC_BLUR_MIN_INTERVAL_MS = 32L;

    private record DynamicState(
            int wallpaperId,
            VideoDepthTrack.DecodedFrame frame,
            Bitmap mask,
            Path subject,
            Rect alphaBounds,
            boolean empty) {}

    private static final DynamicState[] lastRuntimeDynamic = new DynamicState[2];
    private static volatile DynamicState lastEditorDynamic;
    private static final Map<View, Long> lastDynamicBlurRefresh =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<View> trailingBlurScheduled =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    static void configureDynamicRuntime(View view, Bundle profile) {
        if (view == null || !LiveNpuDepth.isSystemUiProcess()) return;
        android.content.Context ctx = view.getContext();
        if (ctx == null) return;
        Entry entry = entries.get(view);
        int screen = entry != null && entry.runtimeMotion ? entry.screen : ScreenIdentity.current();
        if (entry != null && entry.runtimeMotion && !entry.editor) {
            if (profile != null) {
                byte[] track = profile.getByteArray(DepthMetadata.VIDEO_TRACK);
                entry.videoTrack = track != null && track.length > 0 ? track : null;
                entry.dynamicProfile =
                        profile.getBoolean(DepthMetadata.DYNAMIC)
                                || entry.videoTrack != null
                                || isActiveLockWallpaperDynamic(ctx, screen);
                int slot = screen == ScreenIdentity.SUB ? 1 : 0;
                DynamicState cached = lastRuntimeDynamic[slot];
                if (cached != null
                        && (cached.wallpaperId() < 0 || cached.wallpaperId() == entry.wallpaperId)
                        && entry.dynamicMask == null
                        && entry.dynamicFrame == null
                        && !entry.dynamicEmpty) {
                    entry.applyDynamic(cached);
                    view.invalidate();
                }
            } else {
                entry.videoTrack = null;
                entry.dynamicProfile = false;
            }
        }
        if (entry != null && entry.enabled && entry.dynamicProfile && entry.videoTrack == null)
            GraphicalDepthClient.watch(view, screen, entry.wallpaperId, false);
        syncDynamicScreen(ctx, screen);
    }

    private static boolean isActiveLockWallpaperDynamic(android.content.Context context, int screen) {
        try {
            android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(context);
            if (wm == null) return false;
            int which =
                    ScreenIdentity.wallpaperWhich(
                            screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN,
                            true);
            try {
                Object typeObj = Reflect.call(wm, "semGetWallpaperType", which);
                if (typeObj instanceof Number n) {
                    int type = n.intValue();
                    // 0 = static image; 3=multipack, 4=animated, 5=GIF, 7=live, 8=video.
                    if (type != 0 && type != -1) return true;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                try {
                    if (Reflect.call(wm, "getWallpaperInfo", which) != null) return true;
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            }
            return wm.getWallpaperInfo() != null;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void syncDynamicScreen(android.content.Context context, int rawScreen) {
        if (context == null || !LiveNpuDepth.isSystemUiProcess()) return;
        int screen = rawScreen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        int slot = screen == ScreenIdentity.SUB ? 1 : 0;
        byte[] track = null;
        int trackWallpaperId = -1;
        boolean dynamic = false;
        int dynamicWallpaperId = -1;
        synchronized (entries) {
            for (Entry entry : entries.values()) {
                if (!entry.enabled || !entry.runtimeMotion || entry.editor) continue;
                int entryScreen =
                        entry.screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
                if (entryScreen != screen) continue;
                if (entry.videoTrack != null && entry.videoTrack.length > 0 && track == null) {
                    track = entry.videoTrack;
                    trackWallpaperId = entry.wallpaperId;
                }
                if (entry.dynamicProfile) {
                    dynamic = true;
                    if (dynamicWallpaperId < 0) dynamicWallpaperId = entry.wallpaperId;
                }
            }
        }
        if (track != null && trackWallpaperId >= 0) {
            DynamicState prev = lastRuntimeDynamic[slot];
            if (prev != null && prev.wallpaperId() >= 0 && prev.wallpaperId() != trackWallpaperId) {
                lastRuntimeDynamic[slot] = null;
            }
            BuiltInVideoDepthSync.bindTrack(screen, trackWallpaperId, track);
            LiveNpuDepth.configure(context, screen, trackWallpaperId, false);
        } else {
            if (!dynamic) lastRuntimeDynamic[slot] = null;
            BuiltInVideoDepthSync.bindTrack(screen, -1, null);
            LiveNpuDepth.configure(context, screen, dynamic ? dynamicWallpaperId : -1, dynamic);
        }
    }

    static void updateDynamicFrame(
            int screen, int wallpaperId, VideoDepthTrack.DecodedFrame frame) {
        if (frame == null || frame.mask() == null || frame.mask().isRecycled()) return;
        applyDynamicState(
                screen,
                new DynamicState(
                        wallpaperId, frame, frame.mask(), null, frame.alphaBounds(), false));
    }

    static void updateDynamicMask(
            int screen, int wallpaperId, Bitmap mask, Path subject, Rect alphaBounds) {
        if (mask == null || mask.isRecycled() || subject == null || alphaBounds == null) return;
        applyDynamicState(
                screen, new DynamicState(wallpaperId, null, mask, subject, alphaBounds, false));
    }

    static void updateDynamicEmptyMask(int screen, int wallpaperId) {
        applyDynamicState(screen, new DynamicState(wallpaperId, null, null, null, null, true));
    }

    private static void applyDynamicState(int screen, DynamicState state) {
        int normalized = screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        int slot = normalized == ScreenIdentity.SUB ? 1 : 0;
        lastRuntimeDynamic[slot] = state;
        java.util.ArrayList<View> roots = new java.util.ArrayList<>();
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!onAffectedScreen(entry, normalized)) continue;
                if (state.wallpaperId() >= 0 && entry.wallpaperId != state.wallpaperId()) continue;
                entry.applyDynamic(state);
                View view = item.getKey();
                boolean nested = false;
                for (android.view.ViewParent parent = view.getParent();
                        parent instanceof View up;
                        parent = up.getParent()) {
                    Entry ancestor = entries.get(up);
                    if (ancestor != null && onAffectedScreen(ancestor, normalized)) {
                        nested = true;
                        break;
                    }
                }
                if (!nested) roots.add(view);
            }
        }
        for (View root : roots) notifyDynamicRoot(root);
    }

    static android.view.Display runtimeDisplay(int screen) {
        int normalized = screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                if (!onAffectedScreen(item.getValue(), normalized)) continue;
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow() && view.isShown()
                        && view.getDisplay() != null) return view.getDisplay();
            }
        }
        return null;
    }

    static boolean hasActiveRuntimeView(int screen) {
        int normalized = screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!onAffectedScreen(entry, normalized)) continue;
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow() && view.isShown()) return true;
            }
        }
        return false;
    }

    static boolean isScreenDozing(int screen) {
        int normalized = screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!onAffectedScreen(entry, normalized)) continue;
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow() && viewDozing(view)) return true;
            }
        }
        return false;
    }

    static boolean isScreenMediaSuspended(int screen) {
        int normalized = screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!onAffectedScreen(entry, normalized)) continue;
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow() && mediaSuspended(view)) return true;
            }
        }
        return false;
    }

    static boolean hasActiveEditorView() {
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!entry.editor || !entry.enabled) continue;
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow() && view.isShown()) return true;
            }
        }
        return false;
    }

    static void updateEditorDynamicFrame(VideoDepthTrack.DecodedFrame frame) {
        if (frame == null || frame.mask() == null || frame.mask().isRecycled()) return;
        applyEditorDynamicState(
                new DynamicState(-1, frame, frame.mask(), null, frame.alphaBounds(), false));
    }

    static void updateEditorDynamicMask(Bitmap mask, Path subject, Rect alphaBounds) {
        if (mask == null || mask.isRecycled() || subject == null || alphaBounds == null) return;
        applyEditorDynamicState(new DynamicState(-1, null, mask, subject, alphaBounds, false));
    }

    static void updateEditorDynamicEmptyMask() {
        applyEditorDynamicState(new DynamicState(-1, null, null, null, null, true));
    }

    static void clearEditorDynamicMask() {
        lastEditorDynamic = null;
        applyEditorDynamicState(null);
    }

    private static void applyEditorDynamicState(DynamicState state) {
        lastEditorDynamic = state;
        java.util.ArrayList<View> targets = new java.util.ArrayList<>();
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!entry.editor || !entry.enabled) continue;
                entry.applyDynamic(state);
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow()) targets.add(view);
            }
        }
        for (View view : targets) {
            Entry entry = entries.get(view);
            boolean clock = isClockView(view);
            if (entry != null && entry.wholeDraw) {
                localPaths.remove(view);
                view.invalidate();
            } else {
                invalidateTree(view);
            }
            if (entry != null && entry.nodeClip) WidgetContentClip.refresh(view);
            if (!clock) WidgetDepthBlur.updateDynamic(view);
            if (clock && !DepthBlurHooks.updateDynamicClockBlur(view)) {
                refreshNativeBlurDynamic(view);
            }
        }
    }

    private static void refreshAodState(View root) {
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!entry.enabled || !entry.runtimeMotion || entry.editor) continue;
                View view = item.getKey();
                if (view == root || isDescendant(view, root)) entry.identity = new Object();
            }
        }
        notifyMotionRoot(root);
    }

    private static boolean isDescendant(View view, View root) {
        for (android.view.ViewParent parent = view.getParent();
                parent instanceof View up;
                parent = up.getParent()) if (up == root) return true;
        return false;
    }

    private static void notifyMotionRoot(View root) {
        if (!root.isAttachedToWindow()) return;
        invalidateTree(root);
        Entry entry = entries.get(root);
        if (entry != null && entry.nodeClip)
            WidgetDepthBlur.clipWidgets(root, hasVisibleSubject(root));
        WidgetDepthBlur.mediaChanged(root);
        if (isClockView(root) && !mediaSuspended(root)) refreshNativeBlur(root);
    }

    private static void notifyDynamicRoot(View root) {
        if (!root.isAttachedToWindow()) return;
        Entry entry = entries.get(root);
        boolean clock = isClockView(root);
        if (entry != null && entry.wholeDraw) {
            localPaths.remove(root);
            root.invalidate();
        } else {
            invalidateTree(root);
        }
        if (entry != null && !clock) {
            if (entry.nodeClip) {
                WidgetDepthBlur.clipWidgets(root, hasVisibleSubject(root));
            }
            WidgetDepthBlur.updateDynamic(root);
        }
        if (clock
                && !mediaSuspended(root)
                && !DepthBlurHooks.updateDynamicClockBlur(root)) {
            refreshNativeBlurDynamic(root);
        }
    }

    static final class BlurClipKey {
        final Object originalKey;
        final float[] matrixValues;
        final int hash;

        BlurClipKey(Object originalKey, Matrix transform) {
            this.originalKey = originalKey;
            this.matrixValues = new float[9];
            transform.getValues(this.matrixValues);
            this.hash = 31 * System.identityHashCode(originalKey) + Arrays.hashCode(matrixValues);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof BlurClipKey o)) return false;
            return originalKey == o.originalKey && Arrays.equals(matrixValues, o.matrixValues);
        }
    }

    static final class BlurPrecomputeSpec {
        final Path originalPath;
        final Matrix subjectTransform;
        final BlurClipKey clipKey;

        BlurPrecomputeSpec(Path originalPath, Matrix subjectTransform, BlurClipKey clipKey) {
            this.originalPath = originalPath;
            this.subjectTransform = subjectTransform;
            this.clipKey = clipKey;
        }
    }

    static Path resolveDynamicClockBlurPath(
            View clock, float hostX, float hostY, Path originalPath, Object originalKey) {
        if (clock == null || originalPath == null || originalKey == null) return null;
        Entry entry = inheritedSubject(clock);
        if (entry == null
                || !entry.enabled
                || (entry.editor && sourcePending)
                || subjectSuppressed(clock, entry)) {
            return null;
        }
        if (entry.dynamicEmpty) return new Path(originalPath);
        Matrix transform = subjectTransform(clock, entry, hostX, hostY);
        if (transform == null) return null;

        VideoDepthTrack.DecodedFrame frame = entry.dynamicFrame;
        if (frame != null) {
            BlurClipKey clipKey = entry.blurClipKeyFor(originalKey, transform);
            Path cached = frame.cachedBlurClip(clipKey);
            if (cached != null) return cached;
            Path base = frame.contour();
            if (base == null) return new Path(originalPath);
            Path subject = new Path(base);
            subject.transform(transform);
            Path visible = DepthGeometry.subtractFast(originalPath, subject);
            frame.putBlurClip(clipKey, visible);
            return visible;
        }

        Path subject = screenSubjectPath(entry, transform);
        if (subject == null) return new Path(originalPath);
        return DepthGeometry.subtractFast(originalPath, subject);
    }

    static BlurPrecomputeSpec captureBlurPrecomputeSpec(int screen) {
        int normalized = screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN;
        View clock = null;
        Entry entry = null;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry e = item.getValue();
                View v = item.getKey();
                if (v != null
                        && v.isAttachedToWindow()
                        && onAffectedScreen(e, normalized)
                        && isClockView(v)) {
                    clock = v;
                    entry = e;
                    break;
                }
            }
        }
        return buildBlurPrecomputeSpec(clock, entry);
    }

    static BlurPrecomputeSpec captureEditorBlurPrecomputeSpec() {
        View clock = null;
        Entry entry = null;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry e = item.getValue();
                View v = item.getKey();
                if (v != null
                        && v.isAttachedToWindow()
                        && e.editor
                        && e.enabled
                        && isClockView(v)) {
                    clock = v;
                    entry = e;
                    break;
                }
            }
        }
        return buildBlurPrecomputeSpec(clock, entry);
    }

    private static BlurPrecomputeSpec buildBlurPrecomputeSpec(View clock, Entry entry) {
        if (clock == null || entry == null || !entry.enabled) return null;
        DepthBlurHooks.FastClockTarget target = DepthBlurHooks.fastClockTarget(clock);
        if (target == null) return null;
        Matrix transform = subjectTransform(clock, entry, target.origin.x, target.origin.y);
        if (transform == null) return null;
        Matrix copy = new Matrix(transform);
        BlurClipKey clipKey = entry.blurClipKeyFor(target.originalKey, copy);
        return new BlurPrecomputeSpec(new Path(target.originalPath), copy, clipKey);
    }

    /** Background-thread precomputation of contour + subtracted blur clip path for {@code frame}. */
    static void precomputeBlurClip(VideoDepthTrack.DecodedFrame frame, BlurPrecomputeSpec spec) {
        if (frame == null || spec == null) return;
        if (frame.cachedBlurClip(spec.clipKey) != null) return;
        Path base = frame.contour();
        if (base == null) return;
        Path subject = new Path(base);
        subject.transform(spec.subjectTransform);
        Path visible = DepthGeometry.subtractFast(spec.originalPath, subject);
        frame.putBlurClip(spec.clipKey, visible);
    }

    private static boolean isNativeBlurEnabled(View clock) {
        if (withoutNativeBlur.contains(clock.getClass())) return false;
        try {
            Object enabled = Reflect.call(clock, "isBlurEffectEnabled");
            if (Boolean.FALSE.equals(enabled)) return false;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return true;
    }

    private static void refreshNativeBlurDynamic(View view) {
        if (!isClockView(view) || !isNativeBlurEnabled(view)) return;
        long now = android.os.SystemClock.uptimeMillis();
        Long last = lastDynamicBlurRefresh.get(view);
        long elapsed = last == null ? DYNAMIC_BLUR_MIN_INTERVAL_MS : now - last;
        if (elapsed >= DYNAMIC_BLUR_MIN_INTERVAL_MS) {
            lastDynamicBlurRefresh.put(view, now);
            refreshNativeBlur(view);
        } else if (trailingBlurScheduled.add(view)) {
            java.lang.ref.WeakReference<View> ref = new java.lang.ref.WeakReference<>(view);
            view.postDelayed(
                    () -> {
                        View current = ref.get();
                        if (current == null) return;
                        trailingBlurScheduled.remove(current);
                        if (!current.isAttachedToWindow() || !isNativeBlurEnabled(current)) return;
                        lastDynamicBlurRefresh.put(
                                current, android.os.SystemClock.uptimeMillis());
                        refreshNativeBlur(current);
                    },
                    DYNAMIC_BLUR_MIN_INTERVAL_MS - elapsed);
        }
    }

    static void resetEditor() {
        detectionFailure = null;
        EditorWallpaperSource.reset();
        editorGeneration++;
        scanRequest++;
        bakeRequest++;
        activeVideoTrack = null;
        activeVideoTrackKey = "";
        activeVideoTrackHighFps = false;
        lastEditorDynamic = null;
        EditorVideoDepthPreview.clearTrack();
        sourcePending = false;
        editorWallpaper.clear();
        if (activeSubject != null) activeSubject.stop();
        activeSubject = null;
        localPaths.clear();
        synchronized (entries) {
            entries.entrySet()
                    .removeIf(
                            item -> {
                                if (!item.getValue().editor) return false;
                                ClockContentClip.watch(item.getKey(), false);
                                return true;
                            });
        }
        syncDrawHooks();
        synchronized (editorRoots) {
            for (Map.Entry<View, android.view.ViewTreeObserver.OnGlobalLayoutListener> item :
                    editorRoots.entrySet())
                if (item.getKey().getViewTreeObserver().isAlive())
                    item.getKey()
                            .getViewTreeObserver()
                            .removeOnGlobalLayoutListener(item.getValue());
            editorRoots.clear();
        }
        editorEnabled = false;
        editorPreviewClip = false;
        editorPng = null;
        editorScale = 1;
        editorOriginX = editorOriginY = 0;
    }

    private static boolean isClockView(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass())
            if ("com.samsung.android.uniform.widget.clock.AbsClockView".equals(type.getName()))
                return true;
        return false;
    }

    static boolean isEditorClock(View view) {
        for (View current = view;
                current != null;
                current = current.getParent() instanceof View parent ? parent : null) {
            if (current != view && isClockView(current)) return false;
            if (current.getId() != View.NO_ID)
                try {
                    if ("clock_preview"
                            .equals(current.getResources().getResourceEntryName(current.getId())))
                        return true;
                } catch (android.content.res.Resources.NotFoundException ignored) {
                }
        }
        return false;
    }

    static void applyEditor(View view, boolean enabled, byte[] png) {
        png = editorMask(png);
        if (enabled && png != null) {
            editorEnabled = true;
            editorPng = png;
        }
        apply(view, enabled, png);
        Entry entry = entries.get(view);
        if (entry != null) {
            entry.editor = true;
            entry.wholeDraw = isClockView(view);
            entry.nodeClip = false;
            ClockContentClip.watch(view, false);
            entry.previewScale = editorScale;
            entry.previewOriginX = editorOriginX;
            entry.previewOriginY = editorOriginY;
            DynamicState editorDyn = lastEditorDynamic;
            if (editorDyn != null
                    && entry.dynamicMask == null
                    && entry.dynamicFrame == null
                    && !entry.dynamicEmpty) {
                entry.applyDynamic(editorDyn);
            }
            view.invalidate();
        }
        observeEditorRoot(view.getRootView());
        if (enabled && !currentStillSource()) {
            try {
                int screen = ScreenIdentity.current();
                android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(view.getContext());
                int which = ScreenIdentity.wallpaperWhich(screen == ScreenIdentity.SUB ? ScreenIdentity.SUB : ScreenIdentity.MAIN, true);
                int wallpaper = wm.getWallpaperId(which);
                if (wallpaper < 0) wallpaper = wm.getWallpaperId((which & ~3) | 1);
                GraphicalDepthClient.watch(view, screen, wallpaper, true);
            } catch (RuntimeException ignored) { }
        }
    }

    static void setEditorState(View view, boolean enabled, byte[] png) {
        png = editorMask(png);
        editorEnabled = enabled && png != null;
        editorPng = editorEnabled ? png : null;
        View root = view.getRootView();
        View world = root == null ? null : find(root, "world_clock_view");
        editorPreviewClip = world != null && world.isShown();
        if (root != null) {
            View preview = find(root, "clock_preview");
            if (preview != null) {
                applyEditorPreview(preview, editorEnabled, editorPng, editorPreviewClip);
                View time = find(preview, "common_stretch_time_area");
                if (time != null) applyEditor(time, editorEnabled, editorPng);
                applyDigitChildren(preview, editorEnabled, editorPng, true);
            }
            applyEditorClockOwners(root, editorEnabled, editorPng);
        }
    }

    static void applyEditorPreview(View preview, boolean enabled, byte[] png, boolean nodeClip) {
        applyEditor(preview, enabled, png);
        Entry entry = entries.get(preview);
        if (entry == null) return;
        entry.nodeClip = nodeClip && WidgetContentClip.supported();
        ClockContentClip.watch(preview, entry.nodeClip);
    }

    private static void observeEditorRoot(View root) {
        if (root == null || editorRoots.containsKey(root)) return;
        android.view.ViewTreeObserver.OnGlobalLayoutListener listener =
                () -> {
                    if (wallpaperListener != null) {
                        View tracked = editorWallpaper.get();
                        if (!EditorWallpaperSource.available(tracked)) {
                            View discovered = EditorWallpaperSource.findWallpaperView(root);
                            if (EditorWallpaperSource.available(discovered)) {
                                editorWallpaper = new java.lang.ref.WeakReference<>(discovered);
                                wallpaperListener.accept(discovered);
                            }
                        }
                    }
                    if (!editorEnabled || editorPng == null) return;
                    View preview = find(root, "clock_preview");
                    if (preview != null) {
                        applyEditorPreview(preview, true, editorPng, editorPreviewClip);
                        View time = find(preview, "common_stretch_time_area");
                        if (time != null) applyEditor(time, true, editorPng);
                        applyDigitChildren(preview, true, editorPng, true);
                    }
                    applyEditorClockOwners(root, true, editorPng);
                    View widgets = find(root, "widget_item_preview");
                    if (widgets != null) {
                        applyEditorWidgets(widgets, true, editorPng);
                    }
                };
        editorRoots.put(root, listener);
        root.getViewTreeObserver().addOnGlobalLayoutListener(listener);
    }

    private static void applyEditorClockOwners(View root, boolean enabled, byte[] png) {
        if (isClockView(root) && isEditorClock(root)) applyEditor(root, enabled, png);
        if (root instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                applyEditorClockOwners(group.getChildAt(i), enabled, png);
    }

    static void applyWidgets(View clock, boolean enabled, byte[] png, boolean editor) {
        View root = clock.getRootView();
        if (root == null) return;
        View widgets = find(root, editor ? "widget_item_preview" : "grid_layout");
        if (widgets == null || widgets == clock) return;
        if (editor) applyEditorWidgets(widgets, enabled, png);
        else applyWidgetRoot(widgets, enabled, png);
    }

    private static Boolean editorWidgetDepth;
    private static byte[] editorWidgetMask;

    static void setEditorWidgetPolicy(Boolean enabled, byte[] mask) {
        editorWidgetDepth = enabled;
        editorWidgetMask = mask;
    }

    static void applyEditorWidgets(View widgets, boolean inherited, byte[] mask) {
        boolean enabled = editorWidgetDepth == null ? inherited : editorWidgetDepth;
        byte[] png = editorWidgetDepth == null ? mask : editorWidgetMask;
        boolean oldEnabled = editorEnabled;
        byte[] oldPng = editorPng;
        try {
            applyEditor(widgets, enabled, png);
        } finally {
            editorEnabled = oldEnabled;
            editorPng = oldPng;
        }
    }

    static void applyWidgetRoot(View widgets, boolean enabled, byte[] png) {
        applyWidgetRoot(widgets, enabled, png, false);
    }

    static void applyWidgetRoot(View widgets, boolean enabled, byte[] png, boolean hideOnAod) {
        if (widgets.getContext().getPackageName().equals("com.samsung.android.app.dressroom"))
            png = editorMask(png);
        apply(widgets, enabled, png, hideOnAod, false);
        Entry entry = entries.get(widgets);
        if (ScreenIdentity.supported()) {
            boolean active = entry != null && entry.enabled;
            if (entry != null) entry.nodeClip = active && WidgetContentClip.supported();
            WidgetDepthBlur.clipWidgets(widgets, active && !subjectSuppressed(widgets, entry));
            WidgetDepthBlur.watch(widgets, active || WidgetMediaOcclusion.active(widgets));
            WidgetDepthBlur.mediaChanged(widgets);
        } else {
            if (entry != null) entry.nodeClip = false;
            WidgetContentClip.apply(widgets, false);
            WidgetDepthBlur.watch(widgets, false);
        }
        DepthViewMotion.watch(widgets, entry != null && enabled);
    }

    static void applyDigits(View clock, boolean enabled, byte[] png) {
        applyDigits(clock, enabled, png, false, false);
    }

    static void applyDigits(
            View clock, boolean enabled, byte[] png, boolean hideOnAod, boolean aodView) {
        applyDigitChildren(clock, enabled, png, false, hideOnAod, aodView);
    }

    static void applyEditorDigits(View clock, boolean enabled, byte[] png) {
        applyDigitChildren(clock, enabled, png, true);
        long generation = editorGeneration;
        clock.post(
                () -> {
                    if (generation == editorGeneration && clock.isAttachedToWindow())
                        applyDigitChildren(clock, enabled, png, true);
                });
    }

    private static void applyDigitChildren(
            View root, boolean enabled, byte[] png, boolean editor) {
        applyDigitChildren(root, enabled, png, editor, false, false);
    }

    private static void applyDigitChildren(
            View root,
            boolean enabled,
            byte[] png,
            boolean editor,
            boolean hideOnAod,
            boolean aodView) {
        if (root == null) return;
        if (root.getId() != View.NO_ID)
            try {
                String name = root.getResources().getResourceEntryName(root.getId());
                if (name.startsWith("common_stretch_hour")
                        || name.startsWith("common_stretch_minute")
                        || name.equals("common_stretch_colon")
                        || name.startsWith("common_hour")
                        || name.startsWith("common_minute")
                        || name.equals("common_colon")
                        || name.equals("common_time_area")
                        || name.equals("common_stretch_time_area")) {
                    if (editor) applyEditor(root, enabled, png);
                    else apply(root, enabled, png, hideOnAod, aodView);
                }
            } catch (android.content.res.Resources.NotFoundException ignored) {
            }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++)
                applyDigitChildren(group.getChildAt(i), enabled, png, editor, hideOnAod, aodView);
        }
    }

    private static View find(View root, String entry) {
        if (root.getId() != View.NO_ID)
            try {
                if (entry.equals(root.getResources().getResourceEntryName(root.getId())))
                    return root;
            } catch (android.content.res.Resources.NotFoundException ignored) {
            }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), entry);
                if (found != null) return found;
            }
        }
        return null;
    }

    static void editorTransform(View clock, float scale, Rect fullClockRect) {
        Entry entry = entries.get(clock);
        if (entry == null || fullClockRect == null) return;
        long generation = editorGeneration;
        Rect position = new Rect(fullClockRect);
        clock.post(
                () -> {
                    if (generation != editorGeneration || !clock.isAttachedToWindow()) return;
                    int[] location = new int[2];
                    clock.getLocationOnScreen(location);
                    entry.previewScale = scale;
                    entry.previewOriginX = location[0] - position.left * scale;
                    entry.previewOriginY = location[1] - position.top * scale;
                    editorScale = entry.previewScale;
                    editorOriginX = entry.previewOriginX;
                    editorOriginY = entry.previewOriginY;
                    synchronized (entries) {
                        for (Map.Entry<View, Entry> item : entries.entrySet()) {
                            Entry layer = item.getValue();
                            if (!layer.editor) continue;
                            layer.previewScale = editorScale;
                            layer.previewOriginX = editorOriginX;
                            layer.previewOriginY = editorOriginY;
                            item.getKey().invalidate();
                        }
                    }
                    refreshNativeBlur(clock);
                });
    }

    static void watchEditorWallpaper(XposedModule module, ClassLoader loader)
            throws ReflectiveOperationException {
        watchEditorWallpaper(module, loader, false);
    }

    static void watchEditorWallpaper(XposedModule module, ClassLoader loader, boolean legacy)
            throws ReflectiveOperationException {
        synchronized (watchedEditorLoaders) {
            if (watchedEditorLoaders.get(loader) == module) return;
            Class<?> cropType =
                    Class.forName(
                            "com.samsung.android.app.dressroom.presentation.preview.widget.CropImageView",
                            false,
                            loader);
            java.lang.reflect.Method draw = cropType.getDeclaredMethod("onDraw", Canvas.class);
            module.hook(draw)
                    .setId("dressroom-advanced.editor-wallpaper-source")
                    .intercept(
                            chain -> {
                                View view = (View) chain.getThisObject();
                                if (!EditorBlurCapture.capturingWallpaper() && view.isShown()
                                        && view.getWidth() > 0
                                        && view.getHeight() > 0) {
                                    View primary = EditorWallpaperSource.primaryCropView(view);
                                    boolean overlay = primary != null && primary != view;
                                    if (primary != null && (!overlay || !primary.isShown())) {
                                        if (overlay
                                                || (primary.getWidth() > 0
                                                        && primary.getHeight() > 0)) {
                                            editorWallpaper =
                                                    new java.lang.ref.WeakReference<>(primary);
                                        }
                                        if (wallpaperListener != null)
                                            wallpaperListener.accept(primary);
                                        if (activeSubject != null
                                                && activeSubject.image.get() == primary) {
                                            updateLiveMask();
                                        }
                                    }
                                }
                                return chain.proceed();
                            });
            module.deoptimize(draw);
            watchedEditorLoaders.put(loader, module);
            try {
                Class<?> surfaceType =
                        Class.forName(
                                "com.samsung.android.app.dressroom.editorcomponent.component.wallpaper.image.effects.weather.WeatherSurfaceView",
                                false,
                                loader);
                // SurfaceView has its own lifecycle and can become ready after the controller's
                // configuration callback. Bind there too, without relying on a short method name.
                for (Method lifecycle :
                        new Method[] {
                            surfaceType.getDeclaredMethod(
                                    "surfaceCreated", android.view.SurfaceHolder.class),
                            surfaceType.getDeclaredMethod(
                                    "surfaceChanged",
                                    android.view.SurfaceHolder.class,
                                    int.class,
                                    int.class,
                                    int.class)
                        }) {
                    module.hook(lifecycle)
                            .setId("dressroom-advanced.weather-surface-source")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        View surface = (View) chain.getThisObject();
                                        View crop = findCropView(enclosingPreviewRoot(surface), false);
                                        if (crop != null) {
                                            EditorWallpaperSource.bind(crop, surface);
                                            if (wallpaperListener != null)
                                                wallpaperListener.accept(crop);
                                            updateLiveMask();
                                        }
                                        return result;
                                    });
                    module.deoptimize(lifecycle);
                }
                WeatherPreviewBinding.Hooks weather =
                        WeatherPreviewBinding.resolve(loader, cropType, surfaceType, legacy);
                for (Method method : weather.methods()) {
                    module.hook(method)
                            .setId("dressroom-advanced.weather-depth-source")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        bindWeatherControllerSource(
                                                weather.crop(),
                                                weather.surface(),
                                                chain.getThisObject());
                                        return result;
                                    });
                    module.deoptimize(method);
                }
            } catch (ReflectiveOperationException error) {
                android.util.Log.w(
                        DressroomModule.TAG, "Weather depth source unavailable", error);
            }
            try {
                Class<?> roundedSurface =
                        Class.forName(
                                "com.samsung.android.app.dressroom.utils.widgets.RoundedSurfaceView",
                                false,
                                loader);
                Method surfaceDraw = roundedSurface.getDeclaredMethod("dispatchDraw", Canvas.class);
                module.hook(surfaceDraw)
                        .setId("dressroom-advanced.live-surface-wallpaper-source")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    View view = (View) chain.getThisObject();
                                    if (view.isShown()
                                            && view.getWidth() > 0
                                            && view.getHeight() > 0
                                            && editorWallpaper.get() != view) {
                                        View root = view.getRootView();
                                        if (root != null
                                                && EditorWallpaperSource.findWallpaperView(root)
                                                        == view) {
                                            editorWallpaper =
                                                    new java.lang.ref.WeakReference<>(view);
                                            if (wallpaperListener != null)
                                                wallpaperListener.accept(view);
                                        }
                                    }
                                    return result;
                                });
                module.deoptimize(surfaceDraw);
            } catch (ReflectiveOperationException | LinkageError ignored) {
            }
        }
    }

    private static void bindWeatherControllerSource(
            Field cropField, Field surfaceField, Object owner) {
        try {
            Object crop = cropField.get(owner);
            Object surface = surfaceField.get(owner);
            if (crop instanceof View image && surface instanceof View layer) {
                EditorWallpaperSource.bind(image, layer);
                image.post(
                        () -> {
                            if (wallpaperListener != null) wallpaperListener.accept(image);
                            updateLiveMask();
                        });
            }
        } catch (ReflectiveOperationException error) {
            android.util.Log.w(DressroomModule.TAG, "Weather depth binding unavailable", error);
        }
    }

    private static void updateLiveMask() {
        if (activeSubject == null || !activeSubject.changed()) return;
        synchronized (entries) {
            for (Map.Entry<View, Entry> item : entries.entrySet())
                if (item.getValue().live == activeSubject) {
                    item.getValue().identity = new Object();
                    View layer = item.getKey();
                    layer.invalidate();
                    if (item.getValue().nodeClip) WidgetContentClip.refresh(layer);
                    if (isClockView(layer)) refreshNativeBlur(layer);
                }
        }
    }

    static void listenWallpaper(java.util.function.Consumer<View> listener) {
        wallpaperListener = listener;
    }

    static void cancelScan() {
        detectionFailure = null;
        scanRequest++;
        bakeRequest++;
    }

    static void clearVideoTrack() {
        bakeRequest++;
        activeVideoTrack = null;
        activeVideoTrackKey = "";
        activeVideoTrackHighFps = false;
        lastEditorDynamic = null;
        EditorVideoDepthPreview.clearTrack();
    }

    static void clearEditorSubject() {
        cancelScan();
        activeVideoTrack = null;
        activeVideoTrackKey = "";
        activeVideoTrackHighFps = false;
        lastEditorDynamic = null;
        EditorVideoDepthPreview.clearTrack();
        sourcePending = false;
        if (activeSubject != null) activeSubject.stop();
        activeSubject = null;
        editorEnabled = false;
        editorPng = null;
        editorWidgetDepth = false;
        editorWidgetMask = null;
        for (View view : new java.util.ArrayList<>(entries.keySet())) {
            Entry entry = entries.get(view);
            if (entry != null && entry.editor) {
                applyWidgetRoot(view, false, null);
                view.invalidate();
            }
        }
        localPaths.clear();
    }

    static void detectionFailure(String message) {
        detectionFailure = message;
    }

    static void pendingSource(boolean pending) {
        if (!pending) detectionFailure = null;
        if (sourcePending == pending) return;
        sourcePending = pending;
        synchronized (entries) {
            for (Map.Entry<View, Entry> item : entries.entrySet())
                if (item.getValue().editor) {
                    item.getValue().identity = new Object();
                    View view = item.getKey();
                    view.invalidate();
                    if (item.getValue().nodeClip) WidgetContentClip.refresh(view);
                    refreshNativeBlur(view);
                }
        }
    }

    private static volatile String activeSourceKey = "";
    private static volatile boolean activeEffectApplied;
    private static volatile boolean activeStillSource = true;
    private static volatile java.lang.ref.WeakReference<Object> activeEditorData =
            new java.lang.ref.WeakReference<>(null);
    private static volatile byte[] activeVideoTrack;
    private static volatile String activeVideoTrackKey = "";
    private static volatile boolean activeVideoTrackHighFps;
    private static volatile long bakeRequest;

    static void sourceKey(String key, boolean effectApplied) {
        sourceKey(key, effectApplied, activeEditorData.get(), activeStillSource);
    }

    static void sourceKey(String key, boolean effectApplied, Object editorData, boolean still) {
        String normalized = key == null ? "" : key;
        if (!normalized.equals(activeSourceKey)) {
            activeVideoTrack = null;
            activeVideoTrackKey = "";
            activeVideoTrackHighFps = false;
            lastEditorDynamic = null;
            EditorVideoDepthPreview.clearTrack();
            bakeRequest++;
        }
        activeSourceKey = normalized;
        activeEffectApplied = effectApplied;
        activeStillSource = still;
        activeEditorData = new java.lang.ref.WeakReference<>(editorData);
        LiveSubject current = activeSubject;
        if (current != null && !activeSourceKey.isEmpty()) {
            current.adoptSourceKey(activeSourceKey);
        }
    }

    static String currentSourceKey() {
        return activeSourceKey;
    }

    static boolean currentStillSource() {
        return activeStillSource;
    }

    static Object currentEditorData() {
        return activeEditorData.get();
    }

    static boolean hasVideoTrackForCurrentSource() {
        byte[] track = activeVideoTrack;
        return track != null
                && track.length > 0
                && !activeSourceKey.isEmpty()
                && activeVideoTrackKey.equals(activeSourceKey);
    }

    static boolean hasHighFpsVideoTrackForCurrentSource() {
        return hasVideoTrackForCurrentSource() && activeVideoTrackHighFps;
    }

    static void attachVideoTrack(String sourceKey, byte[] trackBytes) {
        if (sourceKey == null
                || sourceKey.isEmpty()
                || trackBytes == null
                || trackBytes.length == 0) return;
        if (sourceKey.equals(activeSourceKey)) {
            VideoDepthTrack decoded = VideoDepthTrack.decode(trackBytes);
            activeVideoTrack = trackBytes;
            activeVideoTrackKey = sourceKey;
            activeVideoTrackHighFps = decoded != null && decoded.isHighFps();
            EditorVideoDepthPreview.bindTrack(trackBytes);
        }
    }

    static void submitVideoBake(
            android.content.Context editorContext,
            String videoPath,
            int viewportWidth,
            int viewportHeight,
            VideoDepthBaker.Progress callback) {
        final long generation = editorGeneration;
        final long scan = scanRequest;
        final long request = ++bakeRequest;
        scanner.execute(
                () -> {
                    java.util.function.BooleanSupplier cancelled =
                            () ->
                                    generation != editorGeneration
                                            || scan != scanRequest
                                            || request != bakeRequest;
                    if (cancelled.getAsBoolean()) return;
                    VideoDepthBaker.bakeSync(
                            editorContext,
                            videoPath,
                            viewportWidth,
                            viewportHeight,
                            cancelled,
                            new VideoDepthBaker.Progress() {
                                @Override
                                public void onProgress(int done, int total) {
                                    if (cancelled.getAsBoolean()) return;
                                    scanMain.post(
                                            () -> {
                                                if (!cancelled.getAsBoolean())
                                                    callback.onProgress(done, total);
                                            });
                                }

                                @Override
                                public void onComplete(
                                        byte[] trackBytes, int frameCount, int durationMs) {
                                    if (cancelled.getAsBoolean()) return;
                                    scanMain.post(
                                            () -> {
                                                if (!cancelled.getAsBoolean())
                                                    callback.onComplete(
                                                            trackBytes, frameCount, durationMs);
                                            });
                                }

                                @Override
                                public void onSkipped(String reason) {
                                    if (cancelled.getAsBoolean()) return;
                                    scanMain.post(
                                            () -> {
                                                if (!cancelled.getAsBoolean())
                                                    callback.onSkipped(reason);
                                            });
                                }
                            });
                });
    }

    static boolean effectApplied() {
        return activeEffectApplied;
    }

    static View wallpaper(View clock) {
        View image = EditorWallpaperSource.findWallpaperView(clock.getRootView());
        return image == null ? editorWallpaper.get() : image;
    }

    static boolean hasSubjectFor(View image) {
        return activeSubject != null && activeSubject.image.get() == image;
    }

    static boolean hasLiveSource(View image) {
        return activeSubject != null
                && activeSubject.image.get() == image
                && activeSubject.global() != null;
    }

    static byte[] liveMask(View image) {
        return hasLiveSource(image) ? activeSubject.png : null;
    }

    static byte[] editorMask(byte[] png) {
        return activeSubject != null && activeSubject.matches(png) && activeSubject.global() != null
                ? activeSubject.png
                : null;
    }

    static void sourceMetadata(Bundle settings) {
        if (activeSubject != null && activeSubject.matches(settings.getByteArray("depthMask"))) {
            settings.putInt("depthSourceVersion", 2);
            settings.putString(DepthMetadata.FINGERPRINT, activeSubject.fingerprint);
            settings.putByteArray(DepthMetadata.SOURCE, activeSubject.png);
            if (!activeStillSource) settings.putBoolean(DepthMetadata.DYNAMIC, true);
            byte[] track = activeVideoTrack;
            if (track != null
                    && track.length > 0
                    && !activeSourceKey.isEmpty()
                    && activeVideoTrackKey.equals(activeSourceKey)) {
                settings.putByteArray(DepthMetadata.VIDEO_TRACK, track);
            }
        }
    }

    static void restoreSource(View image, Bundle saved, String fingerprint) throws Exception {
        byte[] png = saved.getByteArray(DepthMetadata.SOURCE);
        if (png == null
                || saved.getInt("depthSourceVersion") != 2
                || !fingerprint.equals(saved.getString(DepthMetadata.FINGERPRINT))) return;
        LiveSubject subject =
                LiveSubject.bind(image, png, fingerprint, saved.getByteArray("depthMask"));
        if (activeSubject != null) activeSubject.stop();
        activeSubject = subject;
        byte[] savedTrack = saved.getByteArray(DepthMetadata.VIDEO_TRACK);
        if (savedTrack != null && savedTrack.length > 0 && !activeSourceKey.isEmpty()) {
            VideoDepthTrack decoded = VideoDepthTrack.decode(savedTrack);
            activeVideoTrack = savedTrack;
            activeVideoTrackKey = activeSourceKey;
            activeVideoTrackHighFps = decoded != null && decoded.isHighFps();
            EditorVideoDepthPreview.bindTrack(savedTrack);
        }
        subject.watch(DepthEffects::updateLiveMask);
    }

    static void scan(android.content.Context editorContext, View clock, Result callback) {
        scan(editorContext, clock, callback, () -> {});
    }

    static void scan(
            android.content.Context editorContext, View clock, Result callback, Runnable finished) {
        scan(editorContext, clock, null, callback, finished);
    }

    static void scan(
            android.content.Context editorContext,
            View clock,
            View preferred,
            Result callback,
            Runnable finished) {
        final InstalledWallpaperMask.Target installed;
        final long generation = editorGeneration;
        final long request = ++scanRequest;
        detectionFailure = null;
        final View image;
        try {
            View candidate = preferred;
            if (candidate == null) {
                candidate = EditorWallpaperSource.findWallpaperView(clock.getRootView());
                if (candidate == null) candidate = editorWallpaper.get();
            }
            if (!EditorWallpaperSource.available(candidate))
                throw new IllegalStateException(
                        "Wallpaper preview is not ready. Reopen the editor and try again.");
            image = candidate;
            installed =
                    EditorWallpaperSource.isStillCrop(image)
                            ? InstalledWallpaperMask.target(image)
                            : null;
        } catch (Exception e) {
            try {
                callback.retry("Depth detection: " + e.getMessage());
            } finally {
                finished.run();
            }
            return;
        }
        LiveSubject.captureAsync(
                image,
                activeEditorData.get(),
                new LiveSubject.CaptureCallback() {
                    @Override
                    public void ready(LiveSubject.Capture snapshot) {
                        final Bitmap wallpaper = snapshot == null ? null : snapshot.bitmap();
                        final LiveSubject capture = snapshot == null ? null : snapshot.subject();
                        if (request != scanRequest || generation != editorGeneration) {
                            if (wallpaper != null && !wallpaper.isRecycled()) wallpaper.recycle();
                            finished.run();
                            return;
                        }
                        if (wallpaper == null || capture == null) {
                            try {
                                callback.retry(
                                        "Depth detection: The current wallpaper cannot be"
                                                + " scanned.");
                            } finally {
                                finished.run();
                            }
                            return;
                        }
                        runSubjectDetection(
                                editorContext,
                                wallpaper,
                                capture,
                                installed,
                                generation,
                                request,
                                callback,
                                finished);
                    }

                    @Override
                    public void failed(Exception error) {
                        try {
                            if (request == scanRequest && generation == editorGeneration) {
                                callback.retry("Depth detection: " + error.getMessage());
                            }
                        } finally {
                            finished.run();
                        }
                    }
                });
    }

    private static void runSubjectDetection(
            android.content.Context editorContext,
            Bitmap wallpaper,
            LiveSubject capture,
            InstalledWallpaperMask.Target installed,
            long generation,
            long request,
            Result callback,
            Runnable finished) {
        scanner.execute(
                () -> {
                    Bitmap prepared = null;
                    try {
                        if (request != scanRequest || generation != editorGeneration) return;
                        ClassLoader loader = editorContext.getClassLoader();
                        prepared =
                                ObjectCaptureBackend.detect(
                                        editorContext,
                                        loader,
                                        detector -> {
                                            if (request != scanRequest
                                                    || generation != editorGeneration)
                                                throw new InterruptedException(
                                                        "Editor scan superseded");
                                            Bitmap full =
                                                    MaskAlpha.detect(
                                                            detector, wallpaper, "full image");
                                            if (full == null && request == scanRequest) {
                                                Thread.sleep(60);
                                                full =
                                                        MaskAlpha.detect(
                                                                detector,
                                                                wallpaper,
                                                                "full image retry");
                                            }
                                            if (request != scanRequest
                                                    || generation != editorGeneration) {
                                                if (full != null) full.recycle();
                                                throw new InterruptedException(
                                                        "Editor scan superseded");
                                            }
                                            return capture.isCapturedFrame()
                                                    ? full
                                                    : MaskAlpha.refine(
                                                            full,
                                                            () ->
                                                                    detailMask(
                                                                            detector,
                                                                            capture,
                                                                            wallpaper));
                                        });
                        if (prepared == null
                                && installed != null
                                && request == scanRequest
                                && generation == editorGeneration)
                            prepared =
                                    InstalledWallpaperMask.find(
                                            editorContext, installed, capture, wallpaper);
                        // ObjectCaptureBackend releases all of its owned native sessions
                        // before returning. Do not overlap its SDK session with DVS init.
                        if (prepared == null && request == scanRequest && generation == editorGeneration)
                            prepared = NpuSubjectSegmenter.detectPreviewFrame(loader, wallpaper);
                        if (prepared == null)
                            throw new IllegalStateException("No subject found in this wallpaper");
                        final Bitmap readyMask = prepared;
                        byte[] mask = MaskAlpha.encode(readyMask);
                        Path outline = contour(readyMask);
                        Rect alphaBounds = MaskAlpha.bounds(readyMask);
                        final String statusText =
                                capture.isCapturedFrame()
                                        ? (NpuSubjectSegmenter.isHardwarePresent()
                                                ? "Subject detected \u00B7 live NPU tracks motion on lock screen"
                                                : "Subject detected \u00B7 captured from current frame")
                                        : "Subject detected \u00B7 follows wallpaper movement";
                        if (!scanMain.post(
                                () -> {
                                    if (generation != editorGeneration || request != scanRequest) {
                                        readyMask.recycle();
                                        return;
                                    }
                                    if (capture.global() == null) {
                                        readyMask.recycle();
                                        callback.retry(
                                                "Wallpaper preview changed during detection");
                                        return;
                                    }
                                    if (activeSubject != null) activeSubject.stop();
                                    cachedPng = mask;
                                    cachedMask = readyMask;
                                    cachedSubject = outline;
                                    cachedAlphaBounds = alphaBounds;
                                    capture.png = mask;
                                    activeSubject = capture;
                                    capture.watch(DepthEffects::updateLiveMask);
                                    callback.done(mask, statusText);
                                }))
                            throw new IllegalStateException("Editor result handler stopped");
                        prepared = null;
                    } catch (InterruptedException superseded) {
                        // A newer wallpaper or scan owns the editor result.
                    } catch (Exception | LinkageError e) {
                        android.util.Log.w(DressroomModule.TAG, "Subject detection failed", e);
                        String message = e.getMessage();
                        if ((message == null || message.isBlank()) && e.getCause() != null)
                            message = e.getCause().getMessage();
                        if (message != null && message.length() > 300)
                            message = message.substring(0, 300) + "...";
                        final String visibleMessage = "Depth detection: " + message;
                        scanMain.post(
                                () -> {
                                    if (generation == editorGeneration && request == scanRequest)
                                        callback.done(null, visibleMessage);
                                });
                    } finally {
                        if (prepared != null && !prepared.isRecycled()) prepared.recycle();
                        wallpaper.recycle();
                        scanMain.post(finished);
                    }
                });
    }

    private static Bitmap detailMask(Object detector, LiveSubject capture, Bitmap wallpaper)
            throws Exception {
        LiveSubject.Detail detail = capture.detail(wallpaper);
        try {
            Bitmap focused = MaskAlpha.detect(detector, detail.bitmap(), "visible detail");
            if (focused == null) {
                try {
                    Thread.sleep(60);
                } catch (InterruptedException ignored) {
                }
                focused = MaskAlpha.detect(detector, detail.bitmap(), "visible detail retry");
            }
            if (focused == null) return null;
            try {
                Bitmap mapped =
                        Bitmap.createBitmap(
                                wallpaper.getWidth(),
                                wallpaper.getHeight(),
                                Bitmap.Config.ARGB_8888);
                try {
                    new Canvas(mapped)
                            .drawBitmap(
                                    focused,
                                    detail.toSource(),
                                    new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
                    return mapped;
                } catch (RuntimeException | Error failure) {
                    mapped.recycle();
                    throw failure;
                }
            } finally {
                focused.recycle();
            }
        } finally {
            detail.bitmap().recycle();
        }
    }

    static View findCropView(View root) {
        return findCropView(root, true);
    }

    private static View enclosingPreviewRoot(View view) {
        if (view == null) return null;
        for (android.view.ViewParent parent = view.getParent();
                parent instanceof View group;
                parent = group.getParent()) {
            int id = group.getId();
            if (id != View.NO_ID) {
                try {
                    String name = group.getResources().getResourceEntryName(id);
                    if ("preview_single_view_root".equals(name)
                            || "lock_preview".equals(name)
                            || "home_preview".equals(name)) {
                        return group;
                    }
                } catch (android.content.res.Resources.NotFoundException ignored) {
                }
            }
        }
        return view.getRootView();
    }

    private static View findCropView(View root, boolean visible) {
        if (root == null) return null;
        View largest =
                EditorWallpaperSource.isCropView(root)
                                && !EditorWallpaperSource.isEffectOverlay(root)
                                && (!visible || EditorWallpaperSource.available(root))
                        ? root
                        : null;
        if (root instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findCropView(group.getChildAt(i), visible);
                if (found != null
                        && (largest == null
                                || (long) found.getWidth() * found.getHeight()
                                        > (long) largest.getWidth() * largest.getHeight()))
                    largest = found;
            }
        return largest;
    }

    static void requireSaveReady(Bundle profile) {
        if (profile == null
                || (!profile.getBoolean("depthEnabled") && profile.getInt("depth") != 1)) return;
        byte[] mask = profile.getByteArray("depthMask");
        boolean missing =
                (mask == null || mask.length == 0)
                        && profile.getString("depthMaskRef", "").isEmpty();
        boolean stale =
                activeSubject != null
                        && activeSubject.matches(mask)
                        && activeSubject.global() == null;
        if (sourcePending || missing || stale)
            throw new IllegalStateException(
                    detectionFailure != null
                            ? detectionFailure
                            : "Depth is not ready. Wait for subject detection, then tap Apply"
                                  + " again.");
    }

    static android.os.Bundle freezeMask(android.os.Bundle draft) {
        if (draft == null) return null;
        android.os.Bundle copy = new android.os.Bundle(draft);
        if (!copy.getBoolean("depthEnabled") && copy.getInt("depth") != 1) return copy;
        boolean stale =
                sourcePending
                        || (activeSubject != null
                                && activeSubject.matches(copy.getByteArray("depthMask"))
                                && activeSubject.global() == null);
        if (stale) {
            for (String field : DepthMetadata.BLOBS) {
                copy.remove(field);
                copy.remove(field + "Ref");
            }
            copy.remove(DepthMetadata.FINGERPRINT);
            copy.remove("depthSourceVersion");
            View image = editorWallpaper.get();
            if (image != null)
                android.widget.Toast.makeText(
                                image.getContext(),
                                ModuleStrings.getOrFallback(
                                        image.getContext(),
                                        R.string.depth_toast_not_ready,
                                        "Subject detection is not ready yet. Apply again after it finishes."),
                                android.widget.Toast.LENGTH_LONG)
                        .show();
            return copy;
        }
        byte[] png = copy.getByteArray("depthMask");
        if (activeSubject != null && activeSubject.matches(png)) {
            sourceMetadata(copy);
            png = activeSubject.png;
            Bitmap bitmap =
                    Arrays.equals(cachedPng, png)
                            ? cachedMask
                            : BitmapFactory.decodeByteArray(png, 0, png.length);
            try {
                copy.putByteArray("depthMask", activeSubject.bake(bitmap));
            } catch (Exception e) {
                throw new IllegalStateException("Could not save wallpaper depth crop", e);
            } finally {
                if (bitmap != cachedMask && bitmap != null) bitmap.recycle();
            }
        }
        return copy;
    }

    private static byte[] encodeMask(int width, int height, Bitmap subject, Rect bounds) {
        if (width <= 0 || height <= 0 || subject.isRecycled())
            throw new IllegalArgumentException("Subject image is not ready");
        int outWidth = width;
        int outHeight = height;
        Bitmap output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        try {
            Paint alpha = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            alpha.setColorFilter(
                    new android.graphics.BlendModeColorFilter(
                            android.graphics.Color.WHITE, android.graphics.BlendMode.SRC_IN));
            RectF destination = new RectF(bounds);
            destination.left *= ((float) outWidth / width);
            destination.right *= ((float) outWidth / width);
            destination.top *= ((float) outHeight / height);
            destination.bottom *= ((float) outHeight / height);
            new Canvas(output).drawBitmap(subject, null, destination, alpha);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            output.compress(Bitmap.CompressFormat.PNG, 100, bytes);
            return bytes.toByteArray();
        } finally {
            output.recycle();
        }
    }

    static Path buildContour(Bitmap mask) {
        return contour(mask);
    }

    static Path buildAlphaContour(byte[] alpha, int width, int height, int offsetX, int offsetY) {
        try {
            return DepthGeometry.simplify(
                    MaskContour.extractAlpha(alpha, width, height, offsetX, offsetY, 127.5f), .75f);
        } catch (IllegalStateException error) {
            android.util.Log.w(DressroomModule.TAG, "Alpha contour fallback", error);
            Region region = new Region();
            for (int y = 0; y < height; y++) {
                int row = y * width;
                int start = -1;
                for (int x = 0; x <= width; x++) {
                    boolean inside = x < width && (alpha[row + x] & 0xff) >= 128;
                    if (inside && start < 0) start = x;
                    if (!inside && start >= 0) {
                        region.op(
                                offsetX + start,
                                offsetY + y,
                                offsetX + x,
                                offsetY + y + 1,
                                Region.Op.UNION);
                        start = -1;
                    }
                }
            }
            return DepthGeometry.simplify(region.getBoundaryPath(), .75f);
        }
    }

    private static Path contour(Bitmap mask) {
        try {
            return DepthGeometry.simplify(MaskContour.extract(mask, 127.5f), .2f);
        } catch (IllegalStateException error) {
            android.util.Log.w(DressroomModule.TAG, "Contour fallback", error);
            Region region = new Region();
            int[] row = new int[mask.getWidth()];
            for (int y = 0; y < mask.getHeight(); y++) {
                mask.getPixels(row, 0, row.length, 0, y, row.length, 1);
                int start = -1;
                for (int x = 0; x <= row.length; x++) {
                    boolean inside = x < row.length && (row[x] >>> 24) >= 128;
                    if (inside && start < 0) start = x;
                    if (!inside && start >= 0) {
                        region.op(start, y, x, y + 1, Region.Op.UNION);
                        start = -1;
                    }
                }
            }
            return DepthGeometry.simplify(region.getBoundaryPath(), .2f);
        }
    }

    private static final Rect EMPTY_RECT = new Rect();

    private static final class Entry {
        final byte[] png;
        final Bitmap mask;
        final Path subject;
        final Rect alphaBounds;
        final LiveSubject live;
        volatile VideoDepthTrack.DecodedFrame dynamicFrame;
        volatile Bitmap dynamicMask;
        volatile Path dynamicSubject;
        volatile Rect dynamicAlphaBounds;
        volatile boolean dynamicEmpty;
        boolean dynamicProfile;
        byte[] videoTrack;
        Object identity = new Object();
        private Object lastSeenStaticIdentity = identity;
        private Object subjectToken = identity;
        final Map<Matrix, Path> paths = new java.util.LinkedHashMap<>();
        private BlurClipKey lastBlurClipKey;
        private final float[] lastBlurMatrixTmp = new float[9];
        boolean enabled;
        boolean editor;
        boolean wholeDraw;
        boolean nodeClip;
        boolean runtimeMotion;
        boolean hideOnAod, aodView;
        int wallpaperId = -1, screen;
        float previewScale = 1f, previewOriginX, previewOriginY;

        Object currentSubjectToken() {
            if (lastSeenStaticIdentity != identity) {
                lastSeenStaticIdentity = identity;
                subjectToken = identity;
            }
            return subjectToken;
        }

        BlurClipKey blurClipKeyFor(Object originalKey, Matrix transform) {
            BlurClipKey cached = lastBlurClipKey;
            if (cached != null && cached.originalKey == originalKey) {
                transform.getValues(lastBlurMatrixTmp);
                if (Arrays.equals(cached.matrixValues, lastBlurMatrixTmp)) return cached;
            }
            BlurClipKey next = new BlurClipKey(originalKey, transform);
            lastBlurClipKey = next;
            return next;
        }

        void applyDynamic(DynamicState state) {
            if (state == null) {
                dynamicFrame = null;
                dynamicMask = null;
                dynamicSubject = null;
                dynamicAlphaBounds = null;
                dynamicEmpty = false;
            } else {
                dynamicFrame = state.frame();
                dynamicMask = state.mask();
                dynamicSubject = state.subject();
                dynamicAlphaBounds = state.alphaBounds();
                dynamicEmpty = state.empty();
            }
            paths.clear();
            subjectToken = new Object();
            lastSeenStaticIdentity = identity;
        }

        Bitmap activeMask() {
            if (dynamicEmpty) return null;
            Bitmap d = dynamicMask;
            return d != null && !d.isRecycled() ? d : mask;
        }

        int activeMaskWidth() {
            if (dynamicEmpty) return 0;
            VideoDepthTrack.DecodedFrame f = dynamicFrame;
            if (f != null && dynamicMask != null && !dynamicMask.isRecycled()) {
                return f.logicalWidth();
            }
            Bitmap m = activeMask();
            return m == null ? 0 : m.getWidth();
        }

        int activeMaskHeight() {
            if (dynamicEmpty) return 0;
            VideoDepthTrack.DecodedFrame f = dynamicFrame;
            if (f != null && dynamicMask != null && !dynamicMask.isRecycled()) {
                return f.logicalHeight();
            }
            Bitmap m = activeMask();
            return m == null ? 0 : m.getHeight();
        }

        int activeMaskOffsetX() {
            if (dynamicEmpty) return 0;
            VideoDepthTrack.DecodedFrame f = dynamicFrame;
            if (f != null && dynamicMask != null && !dynamicMask.isRecycled()) {
                return f.offsetX();
            }
            return 0;
        }

        int activeMaskOffsetY() {
            if (dynamicEmpty) return 0;
            VideoDepthTrack.DecodedFrame f = dynamicFrame;
            if (f != null && dynamicMask != null && !dynamicMask.isRecycled()) {
                return f.offsetY();
            }
            return 0;
        }

        Path activeSubject() {
            if (dynamicEmpty) return null;
            VideoDepthTrack.DecodedFrame f = dynamicFrame;
            if (f != null) return f.contour();
            Path d = dynamicSubject;
            return d != null ? d : subject;
        }

        Rect activeAlphaBounds() {
            if (dynamicEmpty) return EMPTY_RECT;
            Rect d = dynamicAlphaBounds;
            return d != null ? d : alphaBounds;
        }

        Entry(byte[] png, Bitmap mask) {
            this.png = png.clone();
            this.mask = mask;
            live =
                    activeSubject != null && Arrays.equals(activeSubject.png, png)
                            ? activeSubject
                            : null;
            alphaBounds = mask == cachedMask && cachedAlphaBounds != null
                    ? cachedAlphaBounds : MaskAlpha.bounds(mask);
            if (mask == cachedMask) cachedAlphaBounds = alphaBounds;
            if (mask == cachedMask && cachedSubject != null) {
                subject = cachedSubject;
                return;
            }
            subject = contour(mask);
            if (mask == cachedMask) cachedSubject = subject;
        }
    }
}
