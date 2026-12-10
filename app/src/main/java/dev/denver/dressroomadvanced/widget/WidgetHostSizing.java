package dev.denver.dressroomadvanced;

import android.appwidget.AppWidgetHostView;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

final class WidgetHostSizing {
    private WidgetHostSizing() {}

    private static final String CONTAINER =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer";
    static final ThreadLocal<Boolean> unscaled = ThreadLocal.withInitial(() -> false);

    record UnscaleScope(Object manager, float divisor) {}

    static final ThreadLocal<UnscaleScope> unscaleScope = new ThreadLocal<>();
    static final Set<ClassLoader> threadSafeUnscaleLoaders =
            Collections.synchronizedSet(Collections.newSetFromMap(new java.util.WeakHashMap<>()));
    private static final Map<AppWidgetHostView, Float> appliedZoom =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final Map<View, Float> appliedInternalZoom =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final Map<AppWidgetHostView, Integer> savedIds =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());

    static float unscaleIfScoped(Object manager, float value) {
        UnscaleScope scope = unscaleScope.get();
        if (scope != null
                && scope.manager() == manager
                && Float.isFinite(scope.divisor())
                && scope.divisor() > 0f
                && scope.divisor() != 1f) {
            return value / scope.divisor();
        }
        return value;
    }

    static java.lang.reflect.Method creation(ClassLoader loader)
            throws ReflectiveOperationException {
        String base = "com.samsung.android.app.facewidget.complication.ComplicationWidgetFactory";
        Class<?> factory = Class.forName(base, false, loader),
                result = Class.forName(base + "$WidgetCreationResult", false, loader);
        Class<?> info =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.clock.module.ModuleInfo",
                        false,
                        loader);
        Class<?> display =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetDisplayType",
                        false,
                        loader);
        Class<?> background =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetBackgroundInfo",
                        false,
                        loader);
        Class<?> facade =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.appwidget.IAppWidgetFacade",
                        false,
                        loader);
        NativeContract.method(result, "getDbWidgetId", int.class);
        NativeContract.method(result, "getWidgetView", View.class);
        NativeContract.field(
                factory, "widgetSizeManager", Class.forName(WidgetEngine.SIZE, false, loader));
        try {
            return NativeContract.method(
                    factory, "createWidget", result, info, display, background, facade);
        } catch (NoSuchMethodException legacyMissing) {
            return NativeContract.method(
                    factory,
                    "createWidget",
                    result,
                    android.content.Context.class,
                    info,
                    display,
                    background,
                    facade);
        }
    }

    static Class<?> creationResultClass(ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(
                "com.samsung.android.app.facewidget.complication.ComplicationWidgetFactory$WidgetCreationResult",
                false,
                loader);
    }

    static java.lang.reflect.Method creationAwait(ClassLoader loader)
            throws ReflectiveOperationException {
        String base = "com.samsung.android.app.facewidget.complication.ComplicationWidgetFactory";
        Class<?> factory = Class.forName(base, false, loader);
        Class<?> info =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.clock.module.ModuleInfo",
                        false,
                        loader);
        Class<?> display =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetDisplayType",
                        false,
                        loader);
        Class<?> background =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetBackgroundInfo",
                        false,
                        loader);
        Class<?> facade =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.appwidget.IAppWidgetFacade",
                        false,
                        loader);
        for (java.lang.reflect.Method candidate : factory.getDeclaredMethods()) {
            if (candidate.isBridge()
                    || !candidate.getName().equals("createWidgetAwait")
                    || candidate.getReturnType() != Object.class) continue;
            Class<?>[] params = candidate.getParameterTypes();
            if (params.length == 6
                    && params[0] == android.content.Context.class
                    && params[1] == info
                    && params[2] == display
                    && params[3] == background
                    && params[4] == facade
                    && params[5].isInterface()) {
                return candidate;
            }
            if (params.length == 5
                    && params[0] == info
                    && params[1] == display
                    && params[2] == background
                    && params[3] == facade
                    && params[4].isInterface()) {
                return candidate;
            }
        }
        return null;
    }

    static void created(Object result) throws ReflectiveOperationException {
        if (result == null) return;
        int savedId = ((Number) Reflect.call(result, "getDbWidgetId")).intValue();
        Map<Integer, AppWidgetHostView> hosts = new HashMap<>();
        collect((View) Reflect.call(result, "getWidgetView"), hosts);
        for (AppWidgetHostView host : hosts.values()) savedIds.put(host, savedId);
    }

    static void validate(ClassLoader loader) throws ReflectiveOperationException {
        creation(loader);
        validateResize(loader);
    }

    static void validateResize(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> manager = Class.forName(WidgetEngine.SIZE, false, loader);
        Class<?> spec =
                Class.forName(
                        "com.samsung.android.app.facewidget.complication.WidgetSizeSpec",
                        false,
                        loader);
        try {
            NativeContract.method(manager, "calculateWidgetSizeSpec", spec, int.class, int.class);
        } catch (NoSuchMethodException reference) {
            try {
                if (!legacyProvider(loader)) throw reference;
                NativeContract.method(manager, "getWidgetSizeSpec", spec, int.class, int.class);
            } catch (NoSuchMethodException oldestMissing) {
                OneUi9AodBlur.widgetSizing(loader, spec);
            }
        }
        Class<?> type = Class.forName(CONTAINER, false, loader);
        NativeContract.field(
                type, "widgetSizeManager", Class.forName(WidgetEngine.SIZE, false, loader));
        NativeContract.method(type, "initConfigurationValues", void.class);
        NativeContract.method(type, "setCellRoundLayoutParams", void.class, View.class);
    }

    static Map<Integer, AppWidgetHostView> attached(Object grid)
            throws ReflectiveOperationException {
        Map<Integer, AppWidgetHostView> hosts = new HashMap<>();
        java.util.function.Consumer<View> collect = view -> collect(view, hosts);
        Reflect.call(grid, "forEachWidgetView", collect);
        return hosts;
    }

    static Map<Integer, AppWidgetHostView> inView(View root) {
        Map<Integer, AppWidgetHostView> hosts = new HashMap<>();
        collect(root, hosts);
        return hosts;
    }

    private static void collect(View view, Map<Integer, AppWidgetHostView> hosts) {
        if (view instanceof AppWidgetHostView host) {
            hosts.put(host.getAppWidgetId(), host);
            Integer savedId = savedIds.get(host);
            if (savedId != null && savedId != Integer.MIN_VALUE) hosts.put(savedId, host);
            return;
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), hosts);
    }

    static void refresh(AppWidgetHostView host, int columns, int rows, Object manager, float zoom)
            throws ReflectiveOperationException {
        refresh(host, columns, rows, manager, zoom, false);
    }

    static void refresh(
            AppWidgetHostView host,
            int columns,
            int rows,
            Object manager,
            float zoom,
            boolean force)
            throws ReflectiveOperationException {
        refresh(host, columns, rows, manager, zoom, force, false);
    }

    static void refresh(
            AppWidgetHostView host, int columns, int rows, Object manager, float zoom,
            boolean force, boolean early) throws ReflectiveOperationException {
        // A saved custom grid can arrive after 8.5 created the host with stock metrics.
        // Its viewport must be refreshed even when the user's zoom is exactly 100%.
        if (!force && zoom == 1 && !appliedZoom.containsKey(host)) return;
        boolean threadSafe =
                threadSafeUnscaleLoaders.contains(manager.getClass().getClassLoader());
        float scaled =
                threadSafe ? 0f : ((Number) Reflect.field(manager, "_scaleFactor")).floatValue();
        boolean wasUnscaled = unscaled.get();
        UnscaleScope previousScope = unscaleScope.get();
        AppWidgetHostView prevSizingHost = AllLockscreenWidgets.activeSizingHost.get();
        Object spec;
        try {
            AllLockscreenWidgets.activeSizingHost.set(host);
            unscaled.set(true);
            if (threadSafe) {
                unscaleScope.set(new UnscaleScope(manager, zoom));
            } else {
                Reflect.set(manager, "_scaleFactor", scaled / zoom);
            }
            if (early) {
                spec = earlyViewport(host, manager, columns, rows);
            } else try {
                spec = Reflect.call(manager, "calculateWidgetSizeSpec", columns, rows);
            } catch (NoSuchMethodException reference) {
                try {
                    // Older 8.5 providers calculate the viewport directly in this getter.
                    // The modern getter is conditional, so it must retain the static fallback.
                    if (!legacyProvider(manager.getClass().getClassLoader())) throw reference;
                    spec = Reflect.call(manager, "getWidgetSizeSpec", columns, rows);
                } catch (NoSuchMethodException oldestMissing) {
                    ClassLoader loader = manager.getClass().getClassLoader();
                    Class<?> specType =
                            Class.forName(
                                    "com.samsung.android.app.facewidget.complication.WidgetSizeSpec",
                                    false,
                                    loader);
                    var method = OneUi9AodBlur.widgetSizing(loader, specType);
                    method.setAccessible(true);
                    spec =
                            method.invoke(
                                    null,
                                    host.getContext(),
                                    columns,
                                    rows,
                                    Reflect.call(manager, "unitSize", columns),
                                    Reflect.call(manager, "unitSize", rows),
                                    false);
                }
                if (spec == null)
                    throw new ReflectiveOperationException(
                            "Native widget size spec is unavailable");
            }
        } finally {
            if (threadSafe) {
                if (previousScope == null) unscaleScope.remove();
                else unscaleScope.set(previousScope);
            } else {
                Reflect.set(manager, "_scaleFactor", scaled);
            }
            unscaled.set(wasUnscaled);
            if (prevSizingHost == null) AllLockscreenWidgets.activeSizingHost.remove();
            else AllLockscreenWidgets.activeSizingHost.set(prevSizingHost);
        }
        spec =
                Reflect.call(
                        spec,
                        "copy",
                        number(spec, "getPxWidth"),
                        number(spec, "getPxHeight"),
                        number(spec, "getScaleX") * zoom,
                        number(spec, "getScaleY") * zoom);
        refreshHostSizeManager(host, manager);
        if (hasNativeResize(host, spec)) {
            Reflect.call(host, "setResizeScale", spec);
            host.requestLayout();
        } else {
            ViewGroup.LayoutParams params = host.getLayoutParams();
            params.width = (int) number(spec, "getPxWidth");
            params.height = (int) number(spec, "getPxHeight");
            host.setLayoutParams(params);
            host.setPivotX(
                    host.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? params.width : 0);
            host.setPivotY(0);
            host.setScaleX(number(spec, "getScaleX"));
            host.setScaleY(number(spec, "getScaleY"));
        }
        if (zoom == 1) appliedZoom.remove(host);
        else appliedZoom.put(host, zoom);
        if (!(host.getParent() instanceof ViewGroup container)) return;
        refreshContainer(container, manager);
    }

    static void refreshContainer(ViewGroup container, Object manager)
            throws ReflectiveOperationException {
        if (container == null
                || manager == null
                || !container.getClass().getName().equals(CONTAINER)) {
            return;
        }
        Object backgroundManager = Reflect.field(container, "widgetSizeManager");
        syncSizeManager(backgroundManager, manager);
        Reflect.call(container, "initConfigurationValues");
        ViewGroup.LayoutParams params = container.getLayoutParams();
        if (params != null
                && (params.width != ViewGroup.LayoutParams.MATCH_PARENT
                        || params.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
            params.width = ((Number) Reflect.field(container, "containerCellWidth")).intValue();
            params.height = ((Number) Reflect.field(container, "containerCellHeight")).intValue();
            container.setLayoutParams(params);
        }
        int padding = ((Number) Reflect.field(container, "padding")).intValue();
        container.setPadding(padding, padding, padding, padding);
        float radius = ((Number) Reflect.field(container, "radius")).floatValue();
        for (String name : new String[] {"blurView", "dimView", "previewDimView"}) {
            Object child = Reflect.field(container, name);
            if (!(child instanceof View view)) continue;
            if (!"dimView".equals(name)) {
                Reflect.call(container, "setCellRoundLayoutParams", view);
            }
            if (view.getBackground() instanceof GradientDrawable shape)
                shape.setCornerRadius(radius);
        }
        boolean musicExpanded = false;
        try {
            musicExpanded = Boolean.TRUE.equals(Reflect.field(container, "musicExpandState"));
        } catch (ReflectiveOperationException ignored) {
        }
        if (!musicExpanded) {
            try {
                float darkAmount = ((Number) Reflect.field(container, "darkAmount")).floatValue();
                Reflect.call(container, "refreshBlur", darkAmount);
            } catch (ReflectiveOperationException ignored) {
            }
        }
    }

    static void refreshInternalView(View root, Object manager, float zoom, boolean force)
            throws ReflectiveOperationException {
        if (root == null || manager == null) return;
        java.util.List<ViewGroup> containers = new java.util.ArrayList<>();
        findInternalContainers(root, containers);
        for (ViewGroup container : containers) {
            if (!force && zoom == 1f && !appliedInternalZoom.containsKey(container)) continue;
            refreshContainer(container, manager);
            float radius = ((Number) Reflect.field(container, "radius")).floatValue();
            Object blurView = optionalField(container, "blurView");
            Object dimView = optionalField(container, "dimView");
            Object previewDimView = optionalField(container, "previewDimView");
            for (int i = 0; i < container.getChildCount(); i++) {
                View child = container.getChildAt(i);
                if (child == null
                        || child == blurView
                        || child == dimView
                        || child == previewDimView) {
                    continue;
                }
                if (child instanceof InternalAodWidgets.InternalTileFitLayout fit) {
                    fit.setCornerRadius(radius);
                    fit.requestLayout();
                    continue;
                }
                child.resetPivot();
                child.setScaleX(zoom);
                child.setScaleY(zoom);
            }
            if (zoom == 1f) appliedInternalZoom.remove(container);
            else appliedInternalZoom.put(container, zoom);
        }
    }

    static void refreshInternalContainers(
            Object grid, Object manager, float zoom, boolean force)
            throws ReflectiveOperationException {
        if (grid == null || manager == null) return;
        java.util.List<View> views = new java.util.ArrayList<>();
        java.util.function.Consumer<View> collector = views::add;
        Reflect.call(grid, "forEachWidgetView", collector);
        for (View view : views) refreshInternalView(view, manager, zoom, force);
    }

    private static void findInternalContainers(View view, java.util.List<ViewGroup> out) {
        if (view == null) return;
        if (CONTAINER.equals(view.getClass().getName()) && view instanceof ViewGroup group) {
            if (!containsAppWidgetHost(group)) out.add(group);
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                findInternalContainers(group.getChildAt(i), out);
            }
        }
    }

    private static boolean containsAppWidgetHost(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof AppWidgetHostView) return true;
            if (child instanceof ViewGroup nested && containsAppWidgetHost(nested)) return true;
        }
        return false;
    }

    private static Object optionalField(Object owner, String name) {
        try {
            return Reflect.field(owner, name);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Object earlyViewport(AppWidgetHostView host, Object manager, int columns, int rows)
            throws ReflectiveOperationException {
        Object viewport = Reflect.call(manager, "getWidgetSizeSpec", columns, rows);
        if (Boolean.TRUE.equals(Reflect.call(manager, "needScale"))) return viewport;
        boolean wrapped = host.getParent() instanceof View parent
                && parent.getClass().getName().equals(CONTAINER);
        float inset = wrapped ? number(manager, "getPadding") * 2f : 0f;
        return Reflect.call(viewport, "copy",
                Math.max(1f, number(manager, "widgetWidth", columns) - inset),
                Math.max(1f, number(manager, "widgetHeight", rows) - inset), 1f, 1f);
    }

    private static boolean legacyProvider(ClassLoader loader) throws ClassNotFoundException {
        return ClockBinding.of(
                        Class.forName(
                                "com.samsung.android.uniform.widget.clock.AbsClockView",
                                false,
                                loader))
                .legacy;
    }

    private static void syncSizeManager(Object targetManager, Object sourceManager)
            throws ReflectiveOperationException {
        if (targetManager == null || sourceManager == null) return;
        try {
            Object align = Reflect.field(sourceManager, "widgetAlignType");
            if (align != null) Reflect.set(targetManager, "widgetAlignType", align);
        } catch (ReflectiveOperationException ignored) {
        }
        Object displayType = Reflect.call(sourceManager, "getWidgetDisplayType");
        if (displayType == null) displayType = Reflect.call(targetManager, "getWidgetDisplayType");
        Reflect.call(targetManager, "init", displayType);
    }

    private static void refreshHostSizeManager(View host, Object sourceManager)
            throws ReflectiveOperationException {
        if (sourceManager == null) return;
        Class<?> managerType = sourceManager.getClass();
        for (Class<?> cursor = host.getClass();
                cursor != null && cursor != Object.class;
                cursor = cursor.getSuperclass()) {
            try {
                Object hostManager = NativeContract.findField(cursor, null, managerType).get(host);
                if (hostManager != null) {
                    syncSizeManager(hostManager, sourceManager);
                }
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
    }

    private static boolean hasNativeResize(View host, Object spec) {
        try {
            NativeContract.method(host.getClass(), "setResizeScale", void.class, spec.getClass());
            return true;
        } catch (NoSuchMethodException legacy) {
            return false;
        }
    }

    private static float number(Object owner, String method, Object... arguments)
            throws ReflectiveOperationException {
        return ((Number) Reflect.call(owner, method, arguments)).floatValue();
    }
}
