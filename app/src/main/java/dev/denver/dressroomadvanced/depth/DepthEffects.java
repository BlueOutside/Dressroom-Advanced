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
        default void waitingForTrim(String message) { retry(message); }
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
                                                                || (entry.nodeClip && !entry.ambientDraw && !transitioning(view))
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
                                                            eraseSubject(canvas, view, entry, mask);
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
                                                            eraseSubject(canvas, view, entry, mask);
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
                                                            eraseSubject(canvas, view, entry, mask);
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
        if (entry.currentBounds().isEmpty()) return null;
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
        bounds.set(entry.currentBounds());
        local.mapRect(bounds);
        // Check against the incoming canvas clip. Grid content can exceed the view bounds.
        return canvas.quickReject(bounds) ? null : local;
    }

    private static void eraseSubject(Canvas canvas, View view, Entry entry, Matrix transform) {
        if (entry.dynamicEmpty) return;
        VideoDepthTrack.DecodedFrame frame = entry.dynamicFrame;
        int previous=erase.getAlpha();erase.setAlpha(Math.round(previous*cutStrength(view)));
        try {
            if (frame == null) canvas.drawBitmap(entry.mask, transform, erase);
            else frame.draw(canvas,transform,erase,drawScratch.get().mask);
        } finally {erase.setAlpha(previous);}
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
            VideoDepthBlur.release(view);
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
        if (entry.editor && hasVideoTrackForCurrentSource() && changed)
            EditorVideoDepthPreview.refresh();
        if (changed || aodChanged) {
            view.invalidate();
            refreshNativeBlur(view);
        }
    }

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

    private static void refreshNativeBlur(View view) {
        boolean depth = hasSubject(view);
        if (depth && VideoDepthBlur.refresh(view)) return;
        if (!depth) VideoDepthBlur.release(view);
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

    static boolean dynamicSubject(View clock) {
        Entry entry = inheritedSubject(clock);
        return entry != null && (entry.videoTrack != null || entry.dynamicFrame != null || entry.dynamicEmpty
                || !graphicalSource(clock,entry).isEmpty()
                || (entry.editor && hasVideoTrackForCurrentSource()));
    }

    static boolean viewMotionChanged(View view) {
        if (!hasVisibleSubject(view)) return false;
        Entry entry = entries.get(view);
        if (entry != null && !entry.nativePosition.update(view, entry.identity, null)) return false;
        invalidateTree(view);
        if (entry != null && entry.nodeClip) WidgetDepthBlur.clipWidgets(view, true);
        if (isClockView(view)) refreshNativeBlur(view);
        else WidgetDepthBlur.mediaChanged(view);
        return true;
    }

    static int nativePositionChanged(View window) {
        int changed = 0;
        java.util.ArrayList<Map.Entry<View, Entry>> snapshot;
        synchronized (entries) { snapshot = new java.util.ArrayList<>(entries.entrySet()); }
        for (var item : snapshot) {
            View view = item.getKey(); Entry entry = item.getValue();
            if (entry == null || !entry.enabled || entry.editor || !entry.runtimeMotion
                    || !view.isAttachedToWindow() || !view.isShown() || view.getRootView() != window) continue;
            if (viewMotionChanged(view)) changed++;
        }
        return changed;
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
        Entry entry = entries.get(view);
        if (entry != null && entry.widgetRoot) {
            entry.lastDarkAmount = dozing ? 1f : 0f;
            entry.ambientDraw = dozing && !dynamicSubject(view);
        }
        GraphicalDepthClient.visibilityChanged();
        refreshAodState(view);
    }

    static boolean viewDozing(View view) {
        if (dozingViews.isEmpty()) return false;
        for (View current = view;
                current != null;
                current = current.getParent() instanceof View parent ? parent : null)
            if (dozingViews.contains(current)) return true;
        return false;
    }

    static boolean ambientWidgetDraw(View view) {
        Entry entry = inheritedSubject(view);
        return entry != null && entry.ambientDraw;
    }

    // Widget movement may start before setDozing and outlast the clock's
    // transition. Follow the widget controller's own progress in both directions.
    static void widgetDarkAmount(View root, float amount) {
        Entry entry = entries.get(root);
        if (entry == null || !entry.widgetRoot || entry.editor || !Float.isFinite(amount)
                || !entry.enabled || dynamicSubject(root)) return;
        boolean draw = amount > 0 || viewDozing(root);
        if (entry.ambientDraw == draw && entry.lastDarkAmount == amount) return;
        entry.lastDarkAmount = amount;
        entry.ambientDraw = draw;
        entry.identity = new Object();
        root.invalidate();
    }

    private static boolean aodSuppressed(View view, Entry entry) {
        if (!entry.editor && entry.hideOnAod && DepthAodBlend.amount(view)!=null)
            return cutStrength(view)<=0;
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

    static float cutStrength(View view) {
        Entry entry=inheritedSubject(view);
        if(entry==null || !entry.enabled)return 0;
        if(entry.editor)return 1;
        if(mediaSuspended(view) || (entry.runtimeMotion && !WallpaperMotion.visible(entry.screen)))return 0;
        if(!entry.hideOnAod)return 1;
        Float amount=DepthAodBlend.amount(view);
        if(amount!=null)return DepthAodBlend.strength(amount);
        return DepthSourcePolicy.suppressedOnAod(WallpaperMotion.interactive(),true,entry.aodView,viewDozing(view))?0:1;
    }

    static boolean transitioning(View view) {float strength=cutStrength(view);return strength>0 && strength<1;}

    static void aodBlendChanged(View root) {
        java.util.ArrayList<Map.Entry<View, Entry>> snapshot;
        synchronized (entries) {
            snapshot = new java.util.ArrayList<>(entries.entrySet());
        }
        for(var item:snapshot) {
            View view=item.getKey();Entry entry=item.getValue();
            if(entry==null || entry.editor || !entry.enabled || !entry.hideOnAod || view.getRootView()!=root)continue;
            entry.identity=new Object();
            invalidateTree(view);
            if(entry.nodeClip)WidgetDepthBlur.clipWidgets(view,hasVisibleSubject(view));
            if(isClockView(view))refreshNativeBlur(view);else WidgetDepthBlur.mediaChanged(view);
        }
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
        GraphicalDepthClient.visibilityChanged();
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
        View viewport=entry.editorViewport.get();
        if(entry.editor && !graphicalSource(clock,entry).isEmpty() && viewport!=null
                && viewport.getWidth()>0 && viewport.getHeight()>0) {
            // The wallpaper stays anchored to its preview surface when the clock is dragged.
            // A clock-position-derived origin would move the subject together with the clock.
            Matrix transform=scratch.transform;transform.reset();viewport.transformMatrixToGlobal(transform);
            transform.preScale((float)viewport.getWidth()/entry.sourceWidth(),(float)viewport.getHeight()/entry.sourceHeight());
            transform.postTranslate(-hostX,-hostY);
            return transform;
        }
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
        if (entry.live != null && entry.dynamicFrame == null && !entry.dynamicEmpty) {
            transform = entry.live.global();
            if (transform == null) return null;
            transform.postTranslate(-hostX, -hostY);
        } else if (entry.runtimeMotion && !entry.editor && !OneUi95AodDepth.isAodActive(clock, entry.aodView) && graphicalSource(clock, entry).isEmpty()) {
            // Work in wallpaper screen coordinates before moving into the blur host.
            transform.postTranslate(hostX, hostY);
            WallpaperMotion.transform(transform, entry.wallpaperId, entry.screen, width, height);
            transform.postTranslate(-hostX, -hostY);
        }
        if (!entry.editor && OneUi95AodDepth.isAodActive(clock, entry.aodView)) {
            OneUi95AodDepth.applyAodMaskCompensation(transform, screenWidth, screenHeight, hostX, hostY);
        }
        return transform;
    }

    private static Path screenSubjectPath(View clock, Entry entry, float hostX, float hostY) {
        return screenSubjectPath(entry, subjectTransform(clock, entry, hostX, hostY));
    }

    private static Path screenSubjectPath(Entry entry, Matrix transform) {
        if (transform == null) return null;
        Path cached = entry.paths.get(transform);
        if (cached != null) return cached;
        Path outline = entry.currentSubject();
        if (outline == null) return null;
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
        boolean affected = false;
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (!entry.enabled || !entry.runtimeMotion || entry.editor
                        || (!entry.hideOnAod && !entry.widgetRoot)) continue;
                View view = item.getKey();
                if (view != null && (view == root || isDescendant(view, root))) {
                    entry.identity = new Object();
                    affected = true;
                }
            }
        }
        // Wallpaper visibility has its own motion callback. A doze flag alone
        // must not restart native blur on a clock with no AOD depth change.
        if (affected) notifyMotionRoot(root);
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
        activeGraphicalSource = "";
        GraphicalDepthClient.clearEditor();
        detectionFailure = null;
        EditorWallpaperSource.reset();
        clearVideoTrack();
        editorGeneration++;
        scanRequest++;
        bakeRequest++;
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
                                VideoDepthBlur.release(item.getKey());
                                ClockContentClip.watch(item.getKey(), false);
                                DepthViewMotion.watch(item.getKey(), false);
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
        editorWidgetDepth = null;
        editorWidgetMask = null;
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
            boolean dynamic = currentGraphicalSource() || hasVideoTrackForCurrentSource();
            if(currentGraphicalSource() && entry.editorViewport.get()==null)
                entry.editorViewport=new java.lang.ref.WeakReference<>(EditorWallpaperSource.findPreviewContainer(view.getRootView()));
            entry.wholeDraw = isClockView(view);
            if(entry.wholeDraw) DepthViewMotion.watch(view, dynamic);
            entry.nodeClip = false;
            ClockContentClip.watch(view, false);
            entry.previewScale = editorScale;
            entry.previewOriginX = editorOriginX;
            entry.previewOriginY = editorOriginY;
            if (hasVideoTrackForCurrentSource() && entry.dynamicFrame == null && !entry.dynamicEmpty)
                EditorVideoDepthPreview.refresh();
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

    private static final java.util.Set<View> pendingWidgetRetries =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    static void applyWidgets(View clock, boolean enabled, byte[] png, boolean editor) {
        if (clock == null) return;
        View root = clock.getRootView();
        if (root == null) return;
        View widgets = find(root, editor ? "widget_item_preview" : "grid_layout");
        if (widgets == null || widgets == clock || (widgets.getWidth() == 0 && widgets.getHeight() == 0)) {
            if (enabled && pendingWidgetRetries.add(clock)) {
                clock.post(() -> {
                    pendingWidgetRetries.remove(clock);
                    if (!clock.isAttachedToWindow()) return;
                    View retryRoot = clock.getRootView();
                    if (retryRoot == null) return;
                    View retryWidgets = find(retryRoot, editor ? "widget_item_preview" : "grid_layout");
                    if (retryWidgets == null || retryWidgets == clock) return;
                    if (editor) applyEditorWidgets(retryWidgets, true, png);
                    else applyWidgetRoot(retryWidgets, true, png);
                });
            }
            if (widgets == null || widgets == clock) return;
        }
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
        boolean active = entry != null && entry.enabled;
        boolean separate = ScreenIdentity.supported();
        if (entry != null) {
            entry.widgetRoot = true;
            entry.nodeClip = separate && active && WidgetContentClip.supported();
            entry.ambientDraw = active && !dynamicSubject(widgets)
                    && (viewDozing(widgets) || entry.lastDarkAmount > 0);
        }
        if (separate) {
            WidgetDepthBlur.clipWidgets(widgets, active && !subjectSuppressed(widgets, entry));
        } else {
            WidgetContentClip.apply(widgets, false);
        }
        // Even when the grid cuts its own canvas, the separate SemBlur
        // backgrounds must be remapped as the child surfaces move.
        WidgetDepthBlur.watch(widgets, active || WidgetMediaOcclusion.active(widgets));
        if (active) WidgetDepthBlur.mediaChanged(widgets);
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
        GraphicalDepthClient.cancelScan();
        detectionFailure = null;
        scanRequest++;
        bakeRequest++;
    }

    static void clearEditorSubject() {
        activeGraphicalSource = "";
        GraphicalDepthClient.clearEditor();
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
    private static volatile String activeGraphicalSource = "";
    private static volatile byte[] activeGraphicalMask;
    private static final Map<View, String> graphicalSources = new WeakHashMap<>();

    static void graphicalReady(String source, byte[] mask) { activeGraphicalSource = source; activeGraphicalMask = mask; }
    static boolean currentGraphicalSource() { return !GraphicalDepthScene.source(currentEditorData()).isEmpty(); }
    static boolean graphicalTarget(View view) {
        return inheritedSubject(view) != null || (currentGraphicalSource() && hasActiveEditorView());
    }
    static void graphicalBinding(View view, String source) {
        if (source == null || source.isEmpty()) graphicalSources.remove(view); else graphicalSources.put(view, source);
    }
    private static String graphicalSource(View view, Entry entry) {
        if (entry.editor) return activeGraphicalSource;
        for (View current = view; current != null; current = current.getParent() instanceof View parent ? parent : null) {
            String source = graphicalSources.get(current);
            if (source != null) return source;
        }
        return "";
    }
    static void applyGraphicalFrame(String source, boolean editor, int screen, VideoDepthTrack.DecodedFrame frame) {
        pushDynamicFrame(frame, screen, editor, source);
    }
    private static volatile boolean activeEffectApplied;
    private static volatile boolean activeStillSource = true;
    private static volatile java.lang.ref.WeakReference<Object> activeEditorData =
            new java.lang.ref.WeakReference<>(null);
    private static volatile byte[] activeVideoTrack;
    private static volatile String activeVideoTrackKey = "";
    private static volatile long bakeRequest;
    private static volatile long preparingVideoRequest = -1;
    private static String freshVideoStamp = "";

    static boolean videoPreparing() { return preparingVideoRequest == bakeRequest; }
    static void freshVideoPreparation() {
        String path = videoPath();
        freshVideoStamp = path.isEmpty() ? "" : VideoDepthPolicy.fileStamp(path);
    }

    static void sourceKey(String key, boolean effectApplied, Object editorData, boolean still) {
        String normalized = key == null ? "" : key;
        if (!normalized.equals(activeSourceKey)) {
            activeGraphicalSource = "";
            GraphicalDepthClient.clearEditor();
            clearVideoTrack();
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

    static void sourceKey(String key, boolean effectApplied) {
        sourceKey(key, effectApplied, null, true);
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
        videoProgress = null;
        VideoDepthBlur.clear();
        EditorVideoDepthPreview.clearTrack();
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
    static void submitVideoBake(android.content.Context context, String path, int width, int height,
            VideoDepthBaker.Progress callback, Runnable finished) {
        final long generation = editorGeneration, scan = scanRequest, request = ++bakeRequest;
        final String inputStamp = VideoDepthPolicy.fileStamp(path);
        final boolean fresh = inputStamp.equals(freshVideoStamp);
        freshVideoStamp = "";
        preparingVideoRequest = request;
        scanner.execute(() -> {
            java.util.function.BooleanSupplier cancelled = () -> generation != editorGeneration
                    || scan != scanRequest || request != bakeRequest
                    || !inputStamp.equals(VideoDepthPolicy.fileStamp(path));
            boolean[] delivered = {false};
            java.util.function.Consumer<Runnable> deliver = action -> {
                delivered[0] = true;
                scanMain.post(() -> {
                    if (cancelled.getAsBoolean()) {
                        if (preparingVideoRequest == request) preparingVideoRequest = -1;
                        finished.run();
                    } else {
                        if (preparingVideoRequest == request) preparingVideoRequest = -1;
                        action.run();
                    }
                });
            };
            try {
                if (cancelled.getAsBoolean()) return;
                VideoDepthBaker.bakeSync(context, path, width, height, fresh, cancelled, new VideoDepthBaker.Progress() {
                    public void onStage(String stage) {
                        if (!cancelled.getAsBoolean()) scanMain.post(() -> {
                            if (!cancelled.getAsBoolean()) callback.onStage(stage);
                        });
                    }
                    public void onProgress(int done, int total) {
                        if (!cancelled.getAsBoolean()) scanMain.post(() -> {
                            if (!cancelled.getAsBoolean()) callback.onProgress(done, total);
                        });
                    }
                    public void onComplete(byte[] bytes, int count, int duration) {
                        deliver.accept(() -> callback.onComplete(bytes, count, duration));
                    }
                    public void onSkipped(String reason) { deliver.accept(() -> callback.onSkipped(reason)); }
                    public void onWaitingForTrim(String reason) { deliver.accept(() -> callback.onWaitingForTrim(reason)); }
                });
            } finally {
                if (cancelled.getAsBoolean() || !delivered[0]) scanMain.post(() -> {
                    if (preparingVideoRequest == request) preparingVideoRequest = -1;
                    finished.run();
                });
            }
        });
    }

    /** Binds the baked track a runtime profile carries to the clock or widgets showing it. */
    private static final Map<View, Integer> videoScreens = new WeakHashMap<>();
    private static boolean hasOtherVideoOwner(View excluded, int screen) {
        synchronized (entries) {
            for (var item : entries.entrySet()) {
                View other = item.getKey();
                Entry entry = item.getValue();
                if (other == excluded || entry == null || entry.editor || !entry.runtimeMotion) continue;
                if (entry.screen == screen && entry.videoTrack != null && entry.videoTrack.length > 0)
                    return true;
            }
        }
        return false;
    }

    static void bindVideoTrack(View view, byte[] trackBytes) {
        if (view == null) return;
        Entry entry = entries.get(view);
        if (entry == null) {
            Integer screen = videoScreens.remove(view);
            if (screen != null && !hasOtherVideoOwner(view, screen))
                BuiltInVideoDepthSync.bindTrack(screen, -1, null);
            return;
        }
        if (entry.editor || !entry.runtimeMotion) return;
        if (trackBytes == null || trackBytes.length == 0) {
            if (entry.videoTrack == null && !videoScreens.containsKey(view))
                return;
            entry.videoTrack = null;
            videoScreens.remove(view);
            entry.clearDynamic();
            if (!hasOtherVideoOwner(view, entry.screen))
                BuiltInVideoDepthSync.bindTrack(entry.screen, -1, null);
            view.invalidate();
            return;
        }
        if (entry.videoTrack != trackBytes) entry.setDynamicEmpty();
        entry.videoTrack = trackBytes;
        videoScreens.put(view, entry.screen);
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
        pushDynamicFrame(frame, screen, editor, null);
    }
    private static void pushDynamicFrame(
            VideoDepthTrack.DecodedFrame frame, int screen, boolean editor, String graphical) {
        java.util.ArrayList<View> targets = new java.util.ArrayList<>();
        synchronized (entries) {
            for (Map.Entry<View, Entry> item : entries.entrySet()) {
                Entry entry = item.getValue();
                if (entry == null || !entry.enabled || entry.editor != editor) continue;
                String graphicalSource = graphicalSource(item.getKey(), entry);
                if (graphical == null ? !graphicalSource.isEmpty() : !graphical.equals(graphicalSource)) continue;
                if (!editor && screen >= 0 && entry.screen != screen) continue;
                if (frame == null) {
                    if (entry.dynamicEmpty) continue;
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
            else WidgetDepthBlur.mediaChanged(view);
        }
    }

    static boolean effectApplied() {
        return activeEffectApplied;
    }

    static View wallpaper(View clock) {
        if (!currentStillSource()) return EditorWallpaperSource.findWallpaperView(clock.getRootView());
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
        if (!activeStillSource && GraphicalDepthScene.ownsMask(activeGraphicalSource,
                GraphicalDepthScene.source(currentEditorData()), activeGraphicalMask, png)) return png;
        if (!activeStillSource && hasVideoTrackForCurrentSource() && png != null) return png;
        return activeSubject != null && activeSubject.matches(png) && activeSubject.global() != null
                ? activeSubject.png
                : null;
    }

    static void sourceMetadata(Bundle settings) {
        String graphical = GraphicalDepthScene.source(currentEditorData());
        if (!activeStillSource && !activeGraphicalSource.isEmpty() && activeGraphicalSource.equals(graphical)) {
            DepthMetadata.clearVideo(settings);
            settings.remove(DepthMetadata.SOURCE); settings.remove(DepthMetadata.SOURCE + "Ref");
            settings.remove(DepthMetadata.FINGERPRINT); settings.remove("depthSourceVersion");
            settings.putString(DepthMetadata.GRAPHICAL, graphical);
            return;
        }
        settings.remove(DepthMetadata.GRAPHICAL);
        if (!activeStillSource && hasVideoTrackForCurrentSource()) {
            settings.putByteArray(DepthMetadata.VIDEO_TRACK, activeVideoTrack);
            settings.putBoolean(DepthMetadata.DYNAMIC, true);
            settings.putString(DepthMetadata.VIDEO_SOURCE, VideoDepthPolicy.fileStamp(videoPath()));
            return;
        }
        if (activeSubject != null && activeSubject.matches(settings.getByteArray("depthMask"))) {
            settings.putInt("depthSourceVersion", 2);
            settings.putString(DepthMetadata.FINGERPRINT, activeSubject.fingerprint);
            settings.putByteArray(DepthMetadata.SOURCE, activeSubject.png);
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
        if (!currentStillSource()) {
            if (currentGraphicalSource()) {
                GraphicalDepthClient.scan(clock, callback, finished);
                return;
            }
            scanVideo(editorContext, clock, callback, finished);
            return;
        }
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

    private static void scanVideo(android.content.Context context, View clock, Result callback, Runnable finished) {
        java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable finishOnce = () -> { if (completed.compareAndSet(false, true)) finished.run(); };
        if (VideoDepthBaker.pendingEdit(currentEditorData())) {
            try { callback.waitingForTrim("Waiting for Samsung to finish the trimmed video..."); }
            finally { finishOnce.run(); }
            return;
        }
        String path = VideoDepthBaker.resolveVideoPath(currentEditorData());
        if (path.isEmpty()) {
            callback.done(null, "Depth requires a readable local video for full-quality frame preparation");
            finishOnce.run(); return;
        }
        View surface = EditorWallpaperSource.findPreviewContainer(clock.getRootView());
        if (surface == null) surface = wallpaper(clock);
        int width = surface == null ? 0 : surface.getWidth(), height = surface == null ? 0 : surface.getHeight();
        if (width <= 0 || height <= 0) {
            callback.retry("Wallpaper preview is not measured yet"); finishOnce.run(); return;
        }
        final String key = currentSourceKey();
        sourcePending = true;
        submitVideoBake(context, path, width, height, new VideoDepthBaker.Progress() {
            public void onStage(String stage) {
                videoProgress = stage;
                if (videoProgressListener != null) videoProgressListener.accept(stage);
            }
            public void onProgress(int done, int total) {
                // This is progress, not a new detection request. Apply remains blocked until complete.
                videoProgress = "Preparing full-quality video depth (" + done + "/" + total + ")...";
                if (videoProgressListener != null) videoProgressListener.accept(videoProgress);
            }
            public void onComplete(byte[] bytes, int count, int duration) {
                try {
                    if (!key.equals(currentSourceKey())) return;
                    // A small representative mask is only the profile's activation token. Runtime
                    // cuts come from the full-resolution track, never this placeholder.
                    Bitmap token = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                    byte[] png;
                    try { png = MaskAlpha.encode(token); } finally { token.recycle(); }
                    attachVideoTrack(key, bytes);
                    videoProgress = null;
                    callback.done(png, "Video depth ready (" + count + " full-quality frames)");
                } finally { finishOnce.run(); }
            }
            public void onWaitingForTrim(String reason) {
                videoProgress = reason;
                try { callback.waitingForTrim(reason); } finally { finishOnce.run(); }
            }
            public void onSkipped(String reason) {
                videoProgress = null;
                try { callback.done(null, "Video depth: " + reason); } finally { finishOnce.run(); }
            }
        }, finishOnce);
    }
    private static String videoProgress;
    private static java.util.function.Consumer<String> videoProgressListener;
    static void videoProgressListener(java.util.function.Consumer<String> listener) { videoProgressListener = listener; }
    static String videoPath() { return currentStillSource() ? "" : VideoDepthBaker.resolveVideoPath(currentEditorData()); }
    static byte[] restoreVideo(Bundle profile) {
        byte[] track = profile == null ? null : profile.getByteArray(DepthMetadata.VIDEO_TRACK);
        if (track == null || !VideoDepthPolicy.fileStamp(videoPath()).equals(profile.getString(DepthMetadata.VIDEO_SOURCE, ""))
                || VideoDepthTimeline.decode(track) == null) return null;
        attachVideoTrack(currentSourceKey(), track);
        return profile.getByteArray("depthMask");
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
        if (profile.getBoolean(DepthMetadata.DYNAMIC) && profile.getByteArray(DepthMetadata.VIDEO_TRACK) == null
                && profile.getString(DepthMetadata.VIDEO_TRACK + "Ref", "").isEmpty())
            throw new IllegalStateException(videoProgress == null ? "Video depth is not ready. Detect the video subject first." : videoProgress);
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

    private static final class Entry {
        final ViewGeometry nativePosition = new ViewGeometry();
        final byte[] png;
        volatile VideoDepthTrack.DecodedFrame dynamicFrame;
        volatile boolean dynamicEmpty;
        byte[] videoTrack;
        void setDynamicFrame(VideoDepthTrack.DecodedFrame frame) {
            dynamicFrame = frame; dynamicEmpty = false; paths.clear(); identity = new Object();
        }
        void setDynamicEmpty() {
            dynamicFrame = null; dynamicEmpty = true; paths.clear(); identity = new Object();
        }
        void clearDynamic() {
            dynamicFrame = null; dynamicEmpty = false; paths.clear(); identity = new Object();
        }
        Rect currentBounds() { return dynamicEmpty ? new Rect() : dynamicFrame == null ? alphaBounds : dynamicFrame.bounds(); }
        int sourceWidth() { return dynamicFrame == null ? mask.getWidth() : dynamicFrame.coordWidth(); }
        int sourceHeight() { return dynamicFrame == null ? mask.getHeight() : dynamicFrame.coordHeight(); }
        Path currentSubject() { return dynamicEmpty ? null : dynamicFrame == null ? subject : dynamicFrame.path(); }
        final Bitmap mask;
        final Path subject;
        final Rect alphaBounds;
        final LiveSubject live;
        Object identity = new Object();
        final Map<Matrix, Path> paths = new java.util.LinkedHashMap<>();
        boolean enabled;
        boolean editor;
        boolean wholeDraw;
        boolean nodeClip;
        boolean widgetRoot;
        boolean ambientDraw;
        float lastDarkAmount;
        boolean runtimeMotion;
        java.lang.ref.WeakReference<View> editorViewport=new java.lang.ref.WeakReference<>(null);
        boolean hideOnAod, aodView;
        int wallpaperId = -1, screen;
        float previewScale = 1f, previewOriginX, previewOriginY;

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
