package dev.denver.dressroomadvanced;

import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

final class DepthBlurHooks {
    private static final Set<ClassLoader> installed =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static final ThreadLocal<Scope> current = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> fastClockSubmitting =
            ThreadLocal.withInitial(() -> false);
    private static final Set<View> verified = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<View, FastClockState> fastStates =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile boolean loggedFastClipActive;
    private static volatile boolean setClipPathLookedUp;
    private static volatile Method backgroundBlurSetClipPath;
    private static volatile boolean fallbackBlurLookedUp;
    private static volatile WidgetBlurInfo fallbackBlurInfo;
    private static volatile Method fallbackSetBlurInfo;

    static final class FastClockTarget {
        final PointF origin;
        final Path originalPath;
        final Object originalKey;

        FastClockTarget(PointF origin, Path originalPath, Object originalKey) {
            this.origin = origin;
            this.originalPath = originalPath;
            this.originalKey = originalKey;
        }
    }

    private static final class FastClockState {
        final WeakReference<View> host;
        final PointF origin;
        final Path originalPath;
        final float[] originalShape;
        final Object originalKey;
        final Object baseBlurInfo;
        final boolean editor;

        FastClockState(
                View host,
                PointF origin,
                Path originalPath,
                float[] originalShape,
                Object originalKey,
                Object baseBlurInfo,
                boolean editor) {
            this.host = new WeakReference<>(host);
            this.origin = new PointF(origin.x, origin.y);
            this.originalPath = originalPath;
            this.originalShape = originalShape;
            this.originalKey = originalKey;
            this.baseBlurInfo = baseBlurInfo;
            this.editor = editor;
        }
    }

    private static final class Scope {
        final Object strategy;
        final View clock;
        final android.widget.ImageView icon;
        final Object weather;
        ViewGroup host;
        PointF origin;
        Path originalPath;

        Scope(Object strategy, View clock, android.widget.ImageView icon, Object weather) {
            this.strategy = strategy;
            this.clock = clock;
            this.icon = icon;
            this.weather = weather;
        }
    }

    private DepthBlurHooks() {}

    static synchronized boolean ready(ClassLoader loader) {
        return installed.contains(loader);
    }

    static boolean isFastClockBlurSubmitting() {
        return Boolean.TRUE.equals(fastClockSubmitting.get());
    }

    static FastClockTarget fastClockTarget(View clock) {
        if (clock == null) return null;
        FastClockState state = fastStates.get(clock);
        if (state == null || state.originalPath == null) return null;
        View host = state.host.get();
        if (host == null || !host.isAttachedToWindow()) return null;
        if (!BlurAppearance.hasWindowDrawable(host) && state.baseBlurInfo == null) return null;
        return new FastClockTarget(state.origin, state.originalPath, state.originalKey);
    }

    static void clockBlurSubmitted(View host, Object info) {
        if (host == null || !WidgetDepthBlur.isClockBlurHost(host)) return;
        Scope scope = current.get();
        if (info == null) {
            if (scope != null && scope.clock != null) fastStates.remove(scope.clock);
            return;
        }
        if ("lock_clock_blur".equals(host.getTag()) && scope != null) {
            ClockBlurMotion.submitted(scope.clock);
        }
        if (scope == null || scope.clock == null || scope.origin == null || scope.originalPath == null) {
            return;
        }
        boolean isEditor = "lock_clock_blur_on_lockeditor".equals(host.getTag());
        FastClockState prev = fastStates.get(scope.clock);
        float[] shape = scope.originalPath.approximate(0.5f);
        boolean sameGeometry =
                prev != null
                        && prev.origin.x == scope.origin.x
                        && prev.origin.y == scope.origin.y
                        && Arrays.equals(prev.originalShape, shape);
        Object originalKey = sameGeometry ? prev.originalKey : new Object();
        Object clonedInfo = cloneBlurInfoSafe(info);
        fastStates.put(
                scope.clock,
                new FastClockState(
                        host,
                        scope.origin,
                        sameGeometry ? prev.originalPath : scope.originalPath,
                        sameGeometry ? prev.originalShape : shape,
                        originalKey,
                        clonedInfo,
                        isEditor));
        if (!sameGeometry) {
            if (isEditor) {
                EditorVideoDepthPreview.onBlurTargetUpdated();
            } else {
                BuiltInVideoDepthSync.onBlurTargetUpdated();
            }
        }
    }

    /**
     * Updates the clock blur layer's clip path synchronously inside {@code Choreographer.doFrame}
     * without invoking Samsung's full {@code setClockTextBlur()} rebuild pipeline.
     *
     * @return {@code true} if the live blur clip was updated directly, or {@code false} if the
     *     caller should fall back to {@code setClockTextBlur()}.
     */
    static boolean updateDynamicClockBlur(View clock) {
        if (clock == null) return false;
        FastClockState state = fastStates.get(clock);
        if (state == null) return false;
        View host = state.host.get();
        if (host == null || !host.isAttachedToWindow()) {
            fastStates.remove(clock);
            return false;
        }
        if (ClockBlurSync.pending(clock) || ClockBlurMotion.outgoing(clock)) return false;

        boolean hasWindowDrawable = BlurAppearance.hasWindowDrawable(host);
        if (!hasWindowDrawable && state.baseBlurInfo == null) return false;
        // Editor canvas mode (mode == 2) renders into a captured bitmap, not BackgroundBlurDrawable.
        if (state.editor && !hasWindowDrawable) return false;

        Path visible =
                DepthEffects.resolveDynamicClockBlurPath(
                        clock,
                        state.origin.x,
                        state.origin.y,
                        state.originalPath,
                        state.originalKey);
        if (visible == null) return false;

        if (visible.isEmpty()) {
            if (host.getVisibility() != View.INVISIBLE) host.setVisibility(View.INVISIBLE);
            return true;
        }
        if (host.getVisibility() != View.VISIBLE) host.setVisibility(View.VISIBLE);

        // Primary path: update BackgroundBlurDrawable.mClipPath directly (4 instructions, ~0.05 ms).
        if (hasWindowDrawable && trySetBackgroundBlurClipPath(host, visible)) {
            logFastClipOnce("BackgroundBlurDrawable.setClipPath");
            return true;
        }

        // Secondary fast path: clone SemBlurInfo with new mClipPath and invoke View.semSetBlurInfo
        // directly (bypasses ClockBlurManager / ClockBlurSync while using public SDK/TEST-API).
        if (state.baseBlurInfo != null && ensureFallbackBlur()) {
            try {
                int prevAlpha =
                        hasWindowDrawable && host.getBackground() != null
                                ? host.getBackground().getAlpha()
                                : -1;
                Object clipped = fallbackBlurInfo.clipped(state.baseBlurInfo, visible);
                fastClockSubmitting.set(true);
                try {
                    fallbackSetBlurInfo.invoke(host, clipped);
                } finally {
                    fastClockSubmitting.set(false);
                }
                if (prevAlpha >= 0
                        && prevAlpha < 255
                        && BlurAppearance.hasWindowDrawable(host)
                        && host.getBackground().getAlpha() != prevAlpha) {
                    host.getBackground().setAlpha(prevAlpha);
                }
                logFastClipOnce("SemBlurInfo.mClipPath");
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void logFastClipOnce(String mode) {
        if (!loggedFastClipActive) {
            loggedFastClipActive = true;
            android.util.Log.i(
                    DressroomModule.TAG, "Direct 60fps clock blur fast-clip active (" + mode + ")");
        }
    }

    static boolean trySetBackgroundBlurClipPath(View host, Path clip) {
        if (host == null || !BlurAppearance.hasWindowDrawable(host)) return false;
        Drawable bg = host.getBackground();
        Method setClip = resolveBackgroundBlurSetClipPath(bg.getClass());
        if (setClip == null) return false;
        try {
            setClip.invoke(bg, clip);
            return true;
        } catch (Throwable ignored) {
            backgroundBlurSetClipPath = null;
            return false;
        }
    }

    private static Method resolveBackgroundBlurSetClipPath(Class<?> drawableClass) {
        if (!setClipPathLookedUp) {
            setClipPathLookedUp = true;
            try {
                Method m = drawableClass.getDeclaredMethod("setClipPath", Path.class);
                m.setAccessible(true);
                backgroundBlurSetClipPath = m;
            } catch (Throwable ignored) {
                backgroundBlurSetClipPath = null;
            }
        }
        return backgroundBlurSetClipPath;
    }

    private static boolean ensureFallbackBlur() {
        if (!fallbackBlurLookedUp) {
            fallbackBlurLookedUp = true;
            try {
                Class<?> infoClass = Class.forName("android.view.SemBlurInfo");
                WidgetBlurInfo info = new WidgetBlurInfo(infoClass);
                if (info.supportsPathClip()) {
                    Method setter = View.class.getDeclaredMethod("semSetBlurInfo", infoClass);
                    setter.setAccessible(true);
                    fallbackBlurInfo = info;
                    fallbackSetBlurInfo = setter;
                }
            } catch (Throwable ignored) {
                fallbackBlurInfo = null;
                fallbackSetBlurInfo = null;
            }
        }
        return fallbackBlurInfo != null && fallbackSetBlurInfo != null;
    }

    private static Object cloneBlurInfoSafe(Object info) {
        if (info == null || !ensureFallbackBlur()) return null;
        try {
            return fallbackBlurInfo.copy(info);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static synchronized void install(DressroomModule module, Class<?> base) {
        ClassLoader loader = base.getClassLoader();
        WidgetDepthBlur.install(module, loader);
        if (installed.contains(loader)) return;
        java.util.List<io.github.libxposed.api.XposedInterface.HookHandle> handles =
                new java.util.ArrayList<>();
        try {
            ClockBlurBinding binding = ClockBlurBinding.resolve(base);
            Method render = binding.render, clip = binding.clip;
            Method glyphOutline = glyphOutline(render, loader);
            handles.add(module.hook(binding.host)
                    .setId("dressroom-advanced.clock-blur-handoff-host")
                    .intercept(chain -> {
                        if (!ClockBlurMotion.hasHandoff()) return chain.proceed();
                        Object strategy = chain.getThisObject();
                        View clock;
                        try {
                            clock = binding.clock(strategy);
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            return chain.proceed();
                        }
                        return ClockBlurMotion.outgoing(clock) ? null : chain.proceed();
                    }));
            handles.add(
                    module.hook(render)
                            .setId("dressroom-advanced.depth-blur-owner")
                            .intercept(
                                    chain -> {
                                        Scope previous = current.get();
                                        try {
                                            try {
                                                Object owner = chain.getThisObject();
                                                View clock = binding.clock(owner);
                                                if (clock != null)
                                                    current.set(new Scope(owner, clock,
                                                            (android.widget.ImageView) chain.getArg(0), chain.getArg(1)));
                                                else current.remove();
                                            } catch (Exception error) {
                                                current.remove();
                                                module.report(
                                                        "Blur depth owner unavailable", error);
                                            }
                                            return chain.proceed();
                                        } finally {
                                            if (previous == null) current.remove();
                                            else current.set(previous);
                                        }
                                    }));
            handles.add(
                    module.hook(binding.origin)
                            .setId("dressroom-advanced.depth-blur-host-origin")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        Scope scope = current.get();
                                        // The renderer chooses the editor or lockscreen host
                                        // after reading its options. Use that exact host.
                                        if (scope != null && scope.strategy == chain.getThisObject()
                                                && chain.getArg(0) instanceof ViewGroup host
                                                && result instanceof PointF point
                                                && Float.isFinite(point.x) && Float.isFinite(point.y)) {
                                            scope.host = host;
                                            scope.origin = UnlockBlur.hostOrigin(scope.clock, host, point);
                                        }
                                        return result;
                                    }));
            handles.add(
                    module.hook(clip)
                            .setId("dressroom-advanced.depth-native-blur-path")
                            .intercept(
                                    chain -> {
                                        Scope scope = current.get();
                                        if (scope == null || scope.origin == null) return chain.proceed();
                                        Path supplied = (Path) chain.getArg(1);
                                        Path original = UnlockBlur.liveClockPath(
                                                scope.clock, scope.origin, scope.icon, scope.weather,
                                                supplied, glyphOutline);
                                        scope.originalPath = original == null ? null : new Path(original);
                                        Path visible = original;
                                        try {
                                            MediaFullscreenExtras.clockPath(
                                                    scope.clock,
                                                    scope.origin.x,
                                                    scope.origin.y,
                                                    ClockInlineSeconds.withSecondsPath(
                                                            scope.clock, scope.origin, original));
                                            Path subject =
                                                    DepthEffects.nativeSubjectPath(
                                                            scope.clock,
                                                            scope.origin.x,
                                                            scope.origin.y);
                                            if (original != null && subject != null) {
                                                visible = DepthGeometry.subtract(original, subject);
                                                if (verified.add(scope.clock))
                                                    android.util.Log.i(
                                                            DressroomModule.TAG,
                                                            "Depth applied to native blur path: "
                                                                    + scope.clock
                                                                            .getClass()
                                                                            .getSimpleName());
                                            }
                                        } catch (RuntimeException error) {
                                            visible = original;
                                            module.report(
                                                    "Native blur depth clip unavailable", error);
                                        }
                                        // Call Samsung once, including when our optional clip
                                        // fails.
                                        return visible == supplied
                                                ? chain.proceed()
                                                : chain.proceed(
                                                        new Object[] {chain.getArg(0), visible});
                                    }));
            module.deoptimize(render);
            module.deoptimize(binding.origin);
            module.deoptimize(clip);
            module.deoptimize(binding.host);
            Method clear = binding.clear;
            handles.add(
                    module.hook(clear)
                            .setId("dressroom-advanced.media-clock-blur-clear")
                            .intercept(
                                    chain -> {
                                        Object strategy = chain.getThisObject();
                                        View clock;
                                        try {
                                            clock = binding.clock(strategy);
                                        } catch (ReflectiveOperationException | RuntimeException error) {
                                            return chain.proceed();
                                        }
                                        Object result = chain.proceed();
                                        if (clock != null) {
                                            fastStates.remove(clock);
                                            MediaFullscreenExtras.clockPath(clock, 0, 0, null);
                                        }
                                        return result;
                                    }));
            module.deoptimize(clear);
            installed.add(loader);
            android.util.Log.i(DressroomModule.TAG, "Native blur subject clipping installed");
        } catch (Exception | LinkageError error) {
            for (io.github.libxposed.api.XposedInterface.HookHandle handle : handles)
                handle.unhook();
            module.report("Native blur depth unavailable", error);
            return;
        }
        if (!module.inEditorProcess()) {
            try {
                ClockBlurMotion.installHandoff(module, ClockBlurRetryBinding.absClockView(base));
            } catch (Exception | LinkageError error) {
                module.report("Optional clock page blur handoff unavailable", error);
            }
        }
    }

    private static Method glyphOutline(Method render, ClassLoader loader) {
        try {
            Set<Method> outlines = new java.util.HashSet<>();
            for (var call : DexSignatures.body(render).calls()) {
                if (call.isStatic() || !call.parameters().isEmpty()
                        || !call.result().equals("Landroid/graphics/Path;")) continue;
                Method method = call.method(loader);
                if (method.getDeclaringClass().isInterface()) outlines.add(method);
            }
            return outlines.size() == 1 ? outlines.iterator().next() : null;
        } catch (ReflectiveOperationException | java.io.IOException ignored) {
            return null;
        }
    }
}
