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
    private static final Paint erasePath = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static byte[] cachedPng;
    private static Bitmap cachedMask;
    private static Bitmap cachedDraw;
    private static Path cachedSubject;
    private static Rect cachedAlphaBounds;
    private static boolean cachedPrepared;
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
        final Matrix mask = new Matrix();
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
        erase.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        erasePath.setColor(0xFFFFFFFF);
        erasePath.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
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
                                                        if (entry == null
                                                                || entry.mask == null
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
                                                            eraseSubject(canvas, entry, mask);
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
                                                        if (entry == null
                                                                || entry.mask == null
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
                                                            eraseSubject(canvas, entry, mask);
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
                                                        if (entry == null
                                                                || entry.mask == null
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
                                                            eraseSubject(canvas, entry, mask);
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
        Rect subjectBounds = entry.currentBounds();
        if (subjectBounds.isEmpty()) return null;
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
        bounds.set(subjectBounds);
        local.mapRect(bounds);
        // Check against the incoming canvas clip. Grid content can exceed the view bounds.
        return canvas.quickReject(bounds) ? null : local;
    }

    /** Cuts the subject out of the clock, following the video frame when a track drives it. */
    private static void eraseSubject(Canvas canvas, Entry entry, Matrix transform) {
        if (entry.dynamicEmpty) return;
        if (entry.dynamicFrame != null) {
            Path visible = entry.transformedOutline(transform);
            if (visible != null) canvas.drawPath(visible, erasePath);
            return;
        }
        if (entry.mask != null) canvas.drawBitmap(entry.mask, entry.maskMatrix(transform), erase);
    }

    static void apply(View view, boolean enabled, byte[] png) {
        apply(view, enabled, png, false, false);
    }

    static void apply(
            View view, boolean enabled, byte[] png, boolean hideOnAod, boolean aodView) {
        if (!enabled || png == null || png.length == 0) {
            ClockContentClip.watch(view, false);
            DepthViewMotion.watch(view, false);
            if (entries.remove(view) != null) {
                syncDrawHooks();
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
            Bitmap source;
            if (Arrays.equals(cachedPng, png) && cachedMask != null) source = cachedMask;
            else {
                source = BitmapFactory.decodeByteArray(png, 0, png.length);
                cachedPng = source == null ? null : png;
                cachedMask = source;
                cachedDraw = null;
                cachedSubject = null;
                cachedAlphaBounds = null;
                cachedPrepared = false;
            }
            if (source == null) {
                ClockContentClip.watch(view, false);
                DepthViewMotion.watch(view, false);
                if (entries.remove(view) != null) {
                    syncDrawHooks();
                    view.invalidate();
                    refreshNativeBlur(view);
                }
                return;
            }
            if (!cachedPrepared) {
                cachedPrepared = true;
                if (cachedAlphaBounds == null) cachedAlphaBounds = MaskAlpha.bounds(source);
                cachedDraw = alphaMask(source, cachedAlphaBounds);
                if (cachedSubject == null) cachedSubject = contour(source);
            }
            if (cachedDraw == null || cachedAlphaBounds.isEmpty()) {
                ClockContentClip.watch(view, false);
                DepthViewMotion.watch(view, false);
                if (entries.remove(view) != null) {
                    syncDrawHooks();
                    view.invalidate();
                    refreshNativeBlur(view);
                }
                return;
            }
            entry =
                    new Entry(
                            png,
                            cachedDraw,
                            source.getWidth(),
                            source.getHeight(),
                            cachedAlphaBounds.left,
                            cachedAlphaBounds.top,
                            cachedAlphaBounds,
                            cachedSubject);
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

    /** True while a depth-enabled editor clock preview is on screen. */
    static boolean hasActiveEditorView() {
        synchronized (entries) {
            for (Map.Entry<View, Entry> item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (entry == null || !entry.editor || !entry.enabled) continue;
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow() && view.isShown()) return true;
            }
        }
        return false;
    }

    static void refreshEditorClock(View view) {
        if (!isEditorClock(view)) return;
        view.invalidate();
        // Native blur lives outside the clock's normal draw pass. Its matte can be
        // unchanged while Samsung has replaced the underlying blur owner.
        refreshNativeBlur(view);
    }

    /**
     * Samsung rebuilds its whole clock blur matte on {@code setClockTextBlur}, which costs tens of
     * milliseconds. Depth asks for it whenever the subject moved, which on an unlock sweep is every
     * frame, so space the rebuilds out and let the last request land after the motion stops.
     */
    private static final long BLUR_REFRESH_INTERVAL_MS = 120L;

    private static volatile long nextBlurRefreshMs;

    private static void refreshNativeBlur(View view) {
        if (withoutNativeBlur.contains(view.getClass())
                || !isClockView(view) || !blurRefreshPending.add(view)) return;
        java.lang.ref.WeakReference<View> reference = new java.lang.ref.WeakReference<>(view);
        long now = android.os.SystemClock.uptimeMillis();
        long delay = Math.max(0L, nextBlurRefreshMs - now);
        nextBlurRefreshMs = now + delay + BLUR_REFRESH_INTERVAL_MS;
        Runnable rebuild =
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
                };
        if (delay == 0L) view.post(rebuild);
        else view.postDelayed(rebuild, delay);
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
        return e == null || subjectSuppressed(view, e) ? null : e.identity;
    }

    static Path localSubjectPath(View view) {
        Entry entry = inheritedSubject(view);
        if (entry == null
                || entry.currentBounds().isEmpty()
                || (entry.editor && sourcePending)
                || subjectSuppressed(view, entry))
            return null;
        Matrix global = new Matrix(), local = new Matrix();
        view.transformMatrixToGlobal(global);
        if (!global.invert(local)) return null;
        Matrix transform = subjectTransform(view, entry, 0, 0);
        if (transform == null) return null;
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            RectF bounds = new RectF(entry.currentBounds());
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
        RectF source = scratch.sourceRect;
        source.set(0, 0, entry.sourceWidth(), entry.sourceHeight());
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
        Path outline = entry.currentSubject();
        if (outline == null) return null;
        Path cached = entry.paths.get(transform);
        if (cached != null) return cached;
        Path subject = new Path(outline);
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

    static void resetEditor() {
        detectionFailure = null;
        EditorWallpaperSource.reset();
        editorGeneration++;
        scanRequest++;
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
            view.invalidate();
        }
        observeEditorRoot(view.getRootView());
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

    static void clearEditorSubject() {
        cancelScan();
        clearVideoTrack();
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
    private static volatile long bakeRequest;

    static void sourceKey(String key, boolean effectApplied, Object editorData, boolean still) {
        String normalized = key == null ? "" : key;
        if (!normalized.equals(activeSourceKey)) clearVideoTrack();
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

    /** True while the editor preview shows a still wallpaper rather than a video or live one. */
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

    /** Keeps a finished bake for the current source and hands it to the editor preview. */
    static void attachVideoTrack(String sourceKey, byte[] trackBytes) {
        if (sourceKey == null || sourceKey.isEmpty() || trackBytes == null || trackBytes.length == 0)
            return;
        if (!sourceKey.equals(activeSourceKey)) return;
        activeVideoTrack = trackBytes;
        activeVideoTrackKey = sourceKey;
        EditorVideoDepthPreview.bindTrack(trackBytes);
    }

    static void clearVideoTrack() {
        bakeRequest++;
        activeVideoTrack = null;
        activeVideoTrackKey = "";
        EditorVideoDepthPreview.clearTrack();
        BuiltInVideoDepthSync.clearAll();
        for (View view : new java.util.ArrayList<>(entries.keySet())) {
            Entry entry = entries.get(view);
            if (entry == null || (entry.dynamicFrame == null && !entry.dynamicEmpty)) continue;
            entry.clearDynamic();
            view.invalidate();
        }
    }

    /**
     * Bakes the video track for the current wallpaper on the scan thread, dropping the work when
     * the editor moves on to another source or starts another scan.
     */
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

    /** Binds the baked track a runtime profile carries to the clock that is showing it. */
    static void bindVideoTrack(View view, byte[] trackBytes) {
        if (view == null) return;
        Entry entry = entries.get(view);
        if (entry == null || entry.editor || !entry.runtimeMotion) return;
        if (trackBytes == null || trackBytes.length == 0) {
            if (entry.videoTrack == null && entry.dynamicFrame == null && !entry.dynamicEmpty)
                return;
            entry.videoTrack = null;
            entry.clearDynamic();
            BuiltInVideoDepthSync.bindTrack(entry.screen, -1, null);
            view.invalidate();
            return;
        }
        entry.videoTrack = trackBytes;
        BuiltInVideoDepthSync.bindTrack(entry.screen, entry.wallpaperId, trackBytes);
    }

    /** Applies the baked frame the wallpaper is showing right now. */
    static void applyRuntimeFrame(int screen, VideoDepthTrack.DecodedFrame frame) {
        pushDynamicFrame(frame, screen, false);
    }

    static void applyEditorFrame(VideoDepthTrack.DecodedFrame frame) {
        pushDynamicFrame(frame, -1, true);
    }

    /** Drops the baked frame from the editor preview and returns its clocks to the still mask. */
    static void clearEditorFrame() {
        java.util.ArrayList<View> targets = new java.util.ArrayList<>();
        synchronized (entries) {
            for (Map.Entry<View, Entry> item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (entry == null || !entry.editor) continue;
                if (entry.dynamicFrame == null && !entry.dynamicEmpty) continue;
                entry.clearDynamic();
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow()) targets.add(view);
            }
        }
        for (View view : targets) {
            localPaths.remove(view);
            view.invalidate();
            if (isClockView(view)) refreshNativeBlur(view);
        }
    }

    private static void pushDynamicFrame(
            VideoDepthTrack.DecodedFrame frame, int screen, boolean editor) {
        java.util.ArrayList<View> targets = new java.util.ArrayList<>();
        synchronized (entries) {
            for (Map.Entry<View, Entry> item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (entry == null || !entry.enabled || entry.editor != editor) continue;
                if (!editor && screen >= 0 && entry.screen != screen) continue;
                if (frame == null) {
                    if (!entry.dynamicEmpty && entry.dynamicFrame == null) continue;
                    entry.setDynamicEmpty();
                } else {
                    if (entry.dynamicFrame == frame) continue;
                    entry.setDynamicFrame(frame);
                }
                View view = item.getKey();
                if (view != null && view.isAttachedToWindow()) targets.add(view);
            }
        }
        for (View view : targets) {
            Entry entry = entries.get(view);
            if (entry != null && entry.wholeDraw) {
                localPaths.remove(view);
                view.invalidate();
            } else {
                invalidateTree(view);
            }
            if (entry != null && entry.nodeClip) WidgetContentClip.refresh(view);
            if (isClockView(view)) refreshNativeBlur(view);
        }
    }

    static boolean effectApplied() {
        return activeEffectApplied;
    }

    static View wallpaper(View clock) {
        View image = findCropView(clock.getRootView());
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
            activeVideoTrack = savedTrack;
            activeVideoTrackKey = activeSourceKey;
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
        final Bitmap wallpaper;
        final LiveSubject capture;
        final InstalledWallpaperMask.Target installed;
        final long generation = editorGeneration;
        final long request = ++scanRequest;
        detectionFailure = null;
        try {
            View image = preferred;
            if (image == null) {
                image = findCropView(clock.getRootView());
                if (image == null) image = editorWallpaper.get();
            }
            if (!EditorWallpaperSource.available(image))
                throw new IllegalStateException(
                        "Wallpaper preview is not ready. Reopen the editor and try again.");
            installed = InstalledWallpaperMask.target(image);
            LiveSubject.Capture snapshot = LiveSubject.capture(image);
            wallpaper = snapshot.bitmap();
            capture = snapshot.subject();
            if (wallpaper == null)
                throw new IllegalStateException("The current wallpaper cannot be scanned.");
        } catch (Exception e) {
            try {
                callback.retry("Depth detection: " + e.getMessage());
            } finally {
                finished.run();
            }
            return;
        }
        scanner.execute(
                () -> {
                    Bitmap prepared = null;
                    try {
                        if (request != scanRequest || generation != editorGeneration) return;
                        ClassLoader loader = editorContext.getClassLoader();
                        prepared = ObjectCaptureBackend.detect(editorContext, loader, detector -> {
                            if (request != scanRequest || generation != editorGeneration)
                                throw new InterruptedException("Editor scan superseded");
                            Bitmap full = MaskAlpha.detect(detector, wallpaper, "full image");
                            if (full == null && request == scanRequest) {
                                Thread.sleep(60);
                                full = MaskAlpha.detect(detector, wallpaper, "full image retry");
                            }
                            if (request != scanRequest || generation != editorGeneration) {
                                if (full != null) full.recycle();
                                throw new InterruptedException("Editor scan superseded");
                            }
                            return MaskAlpha.refine(full, () -> detailMask(detector, capture, wallpaper));
                        });
                        if (prepared == null && request == scanRequest && generation == editorGeneration)
                            prepared = InstalledWallpaperMask.find(editorContext, installed, capture, wallpaper);
                        if (prepared == null)
                            throw new IllegalStateException("No subject found in this wallpaper");
                        final Bitmap readyMask = prepared;
                        byte[] mask = MaskAlpha.encode(readyMask);
                        Path outline = contour(readyMask);
                        Rect alphaBounds = MaskAlpha.bounds(readyMask);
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
                                    cachedDraw = null;
                                    cachedPrepared = false;
                                    capture.png = mask;
                                    activeSubject = capture;
                                    capture.watch(DepthEffects::updateLiveMask);
                                    callback.done(
                                            mask,
                                            "Subject detected · follows" + " wallpaper movement");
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

    /**
     * Keeps the subject box as one alpha byte per pixel, so the per-frame erase samples a small
     * matte instead of a full-frame ARGB copy of it.
     */
    private static Bitmap alphaMask(Bitmap source, Rect bounds) {
        if (source == null || source.isRecycled() || bounds == null || bounds.isEmpty()) return null;
        int width = bounds.width(), height = bounds.height();
        byte[] alpha = new byte[width * height];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            source.getPixels(row, 0, width, bounds.left, bounds.top + y, width, 1);
            int offset = y * width;
            for (int x = 0; x < width; x++) alpha[offset + x] = (byte) (row[x] >>> 24);
        }
        Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8);
        int rowBytes = out.getRowBytes();
        if (rowBytes == width) {
            out.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(alpha));
        } else {
            // Padded rows are legal for ALPHA_8, so copy row by row into the padded stride.
            byte[] padded = new byte[rowBytes * height];
            for (int y = 0; y < height; y++) {
                System.arraycopy(alpha, y * width, padded, y * rowBytes, width);
            }
            out.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(padded));
        }
        return out;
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

    private static final Rect noBounds = new Rect();

    private static final class Entry {
        final byte[] png;
        final Bitmap mask;
        final int frameWidth, frameHeight;
        final int maskOffsetX, maskOffsetY;
        final Path subject;
        final Rect alphaBounds;
        final LiveSubject live;
        Object identity = new Object();
        final Map<Matrix, Path> paths = new java.util.LinkedHashMap<>();
        volatile VideoDepthTrack.DecodedFrame dynamicFrame;
        volatile boolean dynamicEmpty;
        byte[] videoTrack;
        private VideoDepthTrack.DecodedFrame outlineFrame;
        private final float[] outlineMatrix = new float[9];
        private final float[] scratchMatrix = new float[9];
        private Path outlinePath;
        boolean enabled;
        boolean editor;
        boolean wholeDraw;
        boolean nodeClip;
        boolean runtimeMotion;
        boolean hideOnAod, aodView;
        int wallpaperId = -1, screen;
        float previewScale = 1f, previewOriginX, previewOriginY;

        /** Follows the baked video frame the wallpaper is showing, or the still when paused. */
        void setDynamicFrame(VideoDepthTrack.DecodedFrame frame) {
            if (frame == dynamicFrame && !dynamicEmpty) return;
            dynamicFrame = frame;
            dynamicEmpty = false;
            forgetOutline();
        }

        /** Marks a video frame that carries no subject, so the clock draws untouched. */
        void setDynamicEmpty() {
            if (dynamicEmpty) return;
            dynamicFrame = null;
            dynamicEmpty = true;
            forgetOutline();
        }

        void clearDynamic() {
            if (dynamicFrame == null && !dynamicEmpty) return;
            dynamicFrame = null;
            dynamicEmpty = false;
            forgetOutline();
        }

        private void forgetOutline() {
            paths.clear();
            outlineFrame = null;
            outlinePath = null;
            identity = new Object();
        }

        Rect currentBounds() {
            if (dynamicEmpty) return noBounds;
            VideoDepthTrack.DecodedFrame frame = dynamicFrame;
            return frame == null ? alphaBounds : frame.bounds();
        }

        int sourceWidth() {
            VideoDepthTrack.DecodedFrame frame = dynamicFrame;
            return frame == null ? frameWidth : frame.coordWidth();
        }

        int sourceHeight() {
            VideoDepthTrack.DecodedFrame frame = dynamicFrame;
            return frame == null ? frameHeight : frame.coordHeight();
        }

        /** Places the cropped matte where it sat inside {@code transform}'s frame. */
        Matrix maskMatrix(Matrix transform) {
            Matrix out = drawScratch.get().mask;
            out.set(transform);
            out.preTranslate(maskOffsetX, maskOffsetY);
            return out;
        }

        Path currentSubject() {
            if (dynamicEmpty) return null;
            VideoDepthTrack.DecodedFrame frame = dynamicFrame;
            if (frame == null) return subject;
            return frame.path();
        }

        /** The current outline mapped onto the screen, reused while the frame and matrix hold. */
        Path transformedOutline(Matrix transform) {
            Path outline = currentSubject();
            if (outline == null || transform == null) return null;
            VideoDepthTrack.DecodedFrame frame = dynamicFrame;
            transform.getValues(scratchMatrix);
            if (outlinePath != null
                    && outlineFrame == frame
                    && java.util.Arrays.equals(scratchMatrix, outlineMatrix)) return outlinePath;
            Path visible = new Path(outline);
            visible.transform(transform);
            System.arraycopy(scratchMatrix, 0, outlineMatrix, 0, 9);
            outlineFrame = frame;
            outlinePath = visible;
            return visible;
        }

        Entry(
                byte[] png,
                Bitmap mask,
                int frameWidth,
                int frameHeight,
                int maskOffsetX,
                int maskOffsetY,
                Rect alphaBounds,
                Path subject) {
            this.png = png.clone();
            this.mask = mask;
            this.frameWidth = Math.max(1, frameWidth);
            this.frameHeight = Math.max(1, frameHeight);
            this.maskOffsetX = maskOffsetX;
            this.maskOffsetY = maskOffsetY;
            this.alphaBounds = alphaBounds;
            this.subject = subject;
            live =
                    activeSubject != null && Arrays.equals(activeSubject.png, png)
                            ? activeSubject
                            : null;
        }
    }
}
