package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import android.view.View;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

final class WidgetEngine {
    static final String GRID =
            "com.samsung.android.app.facewidget.complication.ComplicationGridUIController";
    static final String SIZE =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetSizeManager";
    private final DressroomModule module;
    private final Set<ClassLoader> installed =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<Object> grids =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final ThreadLocal<Boolean> nativeMetrics = ThreadLocal.withInitial(() -> false);
    private final ThreadLocal<Boolean> suppressPaddingRefresh = ThreadLocal.withInitial(() -> false);
    private final ThreadLocal<Object> nativeArrangement = new ThreadLocal<>();

    private record RuntimeSnapshot(
            Bundle settings, int orientation, int screen, int wallpaperId) {}

    private volatile RuntimeSnapshot runtime;
    private Context context;
    private boolean refreshing;

    private static final ClassValue<java.util.Optional<Method>> sizeTableBindings =
            new ClassValue<>() {
                @Override
                protected java.util.Optional<Method> computeValue(Class<?> type) {
                    try {
                        return java.util.Optional.of(
                                NativeContract.method(type, "setUpWidgetSizeTable", void.class));
                    } catch (NoSuchMethodException absent) {
                        return java.util.Optional.empty();
                    }
                }
            };

    private record GridRefresh(Method method, boolean hasPaddingRefreshArgument) {}

    private static final ClassValue<GridRefresh> refreshBindings =
            new ClassValue<>() {
                @Override
                protected GridRefresh computeValue(Class<?> type) {
                    try {
                        try {
                            return new GridRefresh(
                                    NativeContract.method(
                                            type,
                                            "reconfigureGridLayout",
                                            void.class,
                                            boolean.class),
                                    true);
                        } catch (NoSuchMethodException ignored) {
                            return new GridRefresh(
                                    NativeContract.method(
                                            type, "reconfigureGridLayout", void.class),
                                    false);
                        }
                    } catch (ReflectiveOperationException error) {
                        throw new IllegalStateException("Unsupported native grid refresh", error);
                    }
                }
            };
    private final Set<ClassLoader> legacyProviders =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<ClassLoader> scaleInstalled =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<ClassLoader> earlyScale =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<ClassLoader> earlyGrid =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final java.util.Map<Object, Boolean> mainDisplays =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final java.util.Map<Object, Context> managerContexts =
            Collections.synchronizedMap(new WeakHashMap<>());

    WidgetEngine(DressroomModule module) {
        this.module = module;
    }

    Bundle settings(Context c) {
        if (module.editorWidgets != null) return module.editorWidgets.settings(c);
        int orientation = LayoutOrientation.current(c);
        int screen = ScreenIdentity.current();
        RuntimeSnapshot snapshot = runtime;
        if (snapshot == null || snapshot.orientation() != orientation || snapshot.screen() != screen) {
            Bundle loaded = WidgetPreferences.read(c, "");
            snapshot =
                    new RuntimeSnapshot(
                            loaded, orientation, screen, loaded.getInt("wallpaperId", -1));
            runtime = snapshot;
        }
        return snapshot.settings();
    }

    void invalidate() {
        runtime = null;
    }

    boolean wallpaperChanged(Context c) {
        RuntimeSnapshot snapshot = runtime;
        if (snapshot == null || SettingsBridge.wallpaperId(c) == snapshot.wallpaperId()) {
            return false;
        }
        invalidate();
        return true;
    }

    boolean main(Object manager) {
        if (manager == null) return false;
        try {
            Object display = Reflect.call(manager, "getWidgetDisplayType");
            if (display == null) return false;
            Boolean cached = mainDisplays.get(display);
            if (cached != null) return cached;
            boolean isMain =
                    !(Boolean) Reflect.call(display, "isCover")
                            && !(Boolean) Reflect.call(display, "isInformative");
            mainDisplays.put(display, isMain);
            return isMain;
        } catch (Exception e) {
            return false;
        }
    }

    private Bundle config(Object manager) throws ReflectiveOperationException {
        Context c = managerContexts.get(manager);
        if (c == null) {
            c =
                    (Context)
                            NativeDependency.member(
                                    manager, "context", "contextProvider");
            if (c != null) managerContexts.put(manager, c);
        }
        return settings(c);
    }

    synchronized boolean installLegacyCapacity(ClassLoader loader)
            throws ReflectiveOperationException {
        legacyProviders.add(loader);
        if (installed.contains(loader)) return true;
        if (!scaleInstalled.contains(loader)) install(loader);
        if (installed.contains(loader)) return true;
        installScale(loader, false);
        return false;
    }

    boolean earlyScaling(Object grid) {
        return earlyScale.contains(grid.getClass().getClassLoader());
    }

    boolean earlyCapacity(Object grid) {
        return earlyGrid.contains(grid.getClass().getClassLoader());
    }

    synchronized boolean installEarlyCapacity(ClassLoader loader) throws ReflectiveOperationException {
        legacyProviders.add(loader);
        if (!installed.contains(loader) && !scaleInstalled.contains(loader)) install(loader, true);
        if (!installed.contains(loader)) installScale(loader, true);
        return earlyGrid.contains(loader);
    }

    synchronized void installScale(ClassLoader loader, boolean early)
            throws ReflectiveOperationException {
        if (scaleInstalled.contains(loader) || installed.contains(loader)) return;
        Class<?> manager = Class.forName(SIZE, false, loader);
        NativeContract.field(manager, "_scaleFactor", float.class);
        Class<?> display =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetDisplayType",
                        false,
                        loader);
        Method init = NativeContract.method(manager, "init", void.class, display);
        Method padding = NativeContract.method(manager, "getPadding", float.class);
        Class<?> grid = Class.forName(GRID, false, loader);
        Method bind =
                NativeContract.method(
                        grid,
                        "setRootContainer",
                        void.class,
                        android.view.ViewGroup.class,
                        String.class,
                        display);
        refreshBindings.get(grid);
        validateLegacyGrid(grid);
        Method earlyHost = early ? OneUi80WidgetRuntime.addHost(loader) : null;
        try (HookTransaction hooks = new HookTransaction()) {
            var scale =
                    module.hook(init)
                            .setId("dressroom-advanced.85-widget-scale")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        Object instance = chain.getThisObject();
                                        if (main(instance)) {
                                            float nativeScale =
                                                    ((Number)
                                                                    Reflect.field(
                                                                            instance,
                                                                            "_scaleFactor"))
                                                            .floatValue();
                                            Reflect.set(
                                                    instance,
                                                    "_scaleFactor",
                                                    nativeScale
                                                            * config(instance)
                                                                    .getFloat("scale", 1));
                                        }
                                        return result;
                                    });
            hooks.add(scale::unhook);
            HookPreparation.deoptimize(init, module::deoptimize);
            var pad =
                    module.hook(padding)
                            .setId("dressroom-advanced.85-widget-padding-scale")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        Object instance = chain.getThisObject();
                                        if (!nativeMetrics.get()
                                                && !WidgetHostSizing.unscaled.get()
                                                && result instanceof Number value
                                                && main(instance)) {
                                            float zoom = config(instance).getFloat("scale", 1f);
                                            if (zoom != 1f) return value.floatValue() * zoom;
                                        }
                                        return result;
                                    });
            hooks.add(pad::unhook);
            HookPreparation.deoptimize(padding, module::deoptimize);
            var root =
                    module.hook(bind)
                            .setId("dressroom-advanced.85-widget-owner")
                            .intercept(
                                    chain -> {
                                        grids.add(chain.getThisObject());
                                        if (chain.getArg(0) instanceof View view)
                                            context = view.getContext().getApplicationContext();
                                        return chain.proceed();
                                    });
            hooks.add(root::unhook);
            HookPreparation.deoptimize(bind, module::deoptimize);
            installHostSizing(loader, earlyHost, handle -> hooks.add(handle::unhook));
            hooks.commit();
            WidgetHostSizing.threadSafeUnscaleLoaders.add(loader);
            scaleInstalled.add(loader);
            if (early) earlyScale.add(loader);
        }
    }

    synchronized void install(ClassLoader loader) {
        if (installed.contains(loader)) return;
        // Dressroom can discover the grid in getGrid() after its startup DEX session closed.
        // Share one scan across sizing, catalog, preview and blur setup for that provider.
        DexSignatures.cachedRun(() -> install(loader, false));
    }

    private void install(ClassLoader loader, boolean early) {
        if (installed.contains(loader)) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> size = Class.forName(SIZE, false, loader);
            Class<?> alignType =
                    Class.forName(
                            "com.samsung.android.clockpack.plugins.briefwidget.WidgetAlignType",
                            false,
                            loader);
            for (String name : new String[] {"getColumn", "getRow", "isBiggerSize"}) {
                Method m = size.getDeclaredMethod(name);
                hooks.add(
                        module.hook(m)
                                .setId("dressroom-advanced.widget-" + name)
                                .intercept(
                                        chain -> {
                                            if (!nativeMetrics.get()
                                                    && main(chain.getThisObject())) {
                                                Bundle b = config(chain.getThisObject());
                                                if (b.getBoolean("layout")) {
                                                    if (name.equals("isBiggerSize")) return true;
                                                    boolean vertical =
                                                            isVertical(
                                                                    Reflect.field(
                                                                            chain.getThisObject(),
                                                                            "widgetAlignType"));
                                                    int[] dimensions =
                                                            WidgetLayout.dimensions(
                                                                    b.getInt("columns"),
                                                                    b.getInt("rows"),
                                                                    b.getBoolean("vertical"),
                                                                    vertical);
                                                    return dimensions[
                                                            name.equals("getColumn") ? 0 : 1];
                                                }
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                HookPreparation.deoptimize(m, module::deoptimize);
            }
            Method padding = NativeContract.method(size, "getPadding", float.class);
            hooks.add(
                    module.hook(padding)
                            .setId("dressroom-advanced.widget-padding-scale")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        Object instance = chain.getThisObject();
                                        if (!nativeMetrics.get()
                                                && !WidgetHostSizing.unscaled.get()
                                                && result instanceof Number value
                                                && main(instance)) {
                                            float zoom = config(instance).getFloat("scale", 1f);
                                            if (zoom != 1f) return value.floatValue() * zoom;
                                        }
                                        return result;
                                    })
                            ::unhook);
            HookPreparation.deoptimize(padding, module::deoptimize);
            for (Method m : size.getDeclaredMethods())
                if (m.getName().equals("init") && m.getParameterCount() == 1) {
                    hooks.add(
                            module.hook(m)
                                    .setId("dressroom-advanced.widget-cell-scale")
                                    .intercept(
                                            chain -> {
                                                boolean old = nativeMetrics.get();
                                                nativeMetrics.set(true);
                                                Object manager = chain.getThisObject();
                                                Object align = null;
                                                boolean restoreAlign = false;
                                                try {
                                                    if (main(manager)
                                                            && config(manager)
                                                                    .getBoolean("layout")) {
                                                        align =
                                                                Reflect.field(
                                                                        manager, "widgetAlignType");
                                                        restoreAlign = true;
                                                        Reflect.set(
                                                                manager,
                                                                "widgetAlignType",
                                                                enumValue(alignType, "Default"));
                                                    }
                                                    Object result = chain.proceed();
                                                    if (main(chain.getThisObject())) {
                                                        Bundle b = config(chain.getThisObject());
                                                        float base =
                                                                ((Number)
                                                                                Reflect.field(
                                                                                        chain
                                                                                                .getThisObject(),
                                                                                        "_scaleFactor"))
                                                                        .floatValue();
                                                        Reflect.set(
                                                                chain.getThisObject(),
                                                                "_scaleFactor",
                                                                base * b.getFloat("scale", 1));
                                                    }
                                                    return result;
                                                } finally {
                                                    if (restoreAlign)
                                                        Reflect.set(
                                                                manager, "widgetAlignType", align);
                                                    nativeMetrics.set(old);
                                                }
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(m, module::deoptimize);
                }
            Class<?> grid = Class.forName(GRID, false, loader);
            OneUi80WidgetRuntime.grid(grid);
            Method largeScreen = NativeContract.method(grid, "isLargeScreenWidget", boolean.class);
            hooks.add(
                    module.hook(largeScreen)
                            .setId("dressroom-advanced.widget-large-screen-grid")
                            .intercept(
                                    chain -> {
                                        Object manager =
                                                Reflect.call(
                                                        chain.getThisObject(),
                                                        "getWidgetSizeManager");
                                        if (!nativeMetrics.get()
                                                && main(manager)
                                                && config(manager).getBoolean("layout")) {
                                            return true;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(largeScreen, module::deoptimize);
            if (!early && module.editorWidgets == null) {
                boolean legacy;
                try {
                    legacy =
                            ClockBinding.of(
                                            Class.forName(
                                                    "com.samsung.android.uniform.widget.clock.AbsClockView",
                                                    false,
                                                    loader))
                                    .legacy;
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    legacy = false;
                }
                final boolean legacyOrientation = legacy;
                Class<?> viewModel =
                        Class.forName(
                                "com.samsung.android.app.facewidget.complication.KeyguardComplicationViewModel",
                                false,
                                loader);
                Method update =
                        viewModel.getDeclaredMethod("updateGridLayout", alignType, boolean.class);
                hooks.add(
                        module.hook(update)
                                .setId("dressroom-advanced.native-widget-arrangement-source")
                                .intercept(
                                        chain -> {
                                            Object previous = nativeArrangement.get();
                                            nativeArrangement.set(chain.getArg(0));
                                            try {
                                                return chain.proceed();
                                            } finally {
                                                if (previous == null) nativeArrangement.remove();
                                                else nativeArrangement.set(previous);
                                            }
                                        })
                                ::unhook);
                HookPreparation.deoptimize(update, module::deoptimize);
                Class<?> layouts =
                        Class.forName(
                                "com.samsung.android.app.facewidget.complication.WidgetLayoutManager",
                                false,
                                loader);
                Method refresh = layouts.getDeclaredMethod("refreshGridLayout", alignType);
                hooks.add(
                        module.hook(refresh)
                                .setId("dressroom-advanced.runtime-widget-arrangement-capability")
                                .intercept(
                                        chain -> {
                                            Object controller =
                                                    NativeDependency.member(
                                                            chain.getThisObject(),
                                                            "complicationGridUIController");
                                            Object manager =
                                                    Reflect.call(
                                                            controller, "getWidgetSizeManager");
                                            if (!main(manager)
                                                    || !config(manager).getBoolean("layout"))
                                                return chain.proceed();
                                            Object requested = nativeArrangement.get();
                                            Object targetAlign =
                                                    requested == null ? chain.getArg(0) : requested;
                                            if (legacyOrientation)
                                                targetAlign =
                                                        enumValue(
                                                                alignType,
                                                                config(manager)
                                                                                .getBoolean(
                                                                                        "vertical")
                                                                        ? "Vertical"
                                                                        : "Default");
                                            Reflect.call(
                                                    controller, "changeAlignType", targetAlign);
                                            reflow(controller);
                                            return null;
                                        })
                                ::unhook);
                HookPreparation.deoptimize(refresh, module::deoptimize);
            }
            Method rotate = grid.getDeclaredMethod("onclickChangeWidgetAlign", alignType);
            hooks.add(
                    module.hook(rotate)
                            .setId("dressroom-advanced.native-widget-reflow")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        Object manager =
                                                Reflect.call(
                                                        chain.getThisObject(),
                                                        "getWidgetSizeManager");
                                        if (main(manager) && config(manager).getBoolean("layout"))
                                            reflow(chain.getThisObject());
                                        return result;
                                    })
                            ::unhook);
            HookPreparation.deoptimize(rotate, module::deoptimize);
            for (Method m : grid.getDeclaredMethods()) {
                if (m.getName().equals("animateOffsetX")) {
                    hooks.add(
                            module.hook(m)
                                    .setId("dressroom-advanced.widget-grid-offset")
                                    .intercept(
                                            chain -> {
                                                Object controller = chain.getThisObject();
                                                Object manager =
                                                        Reflect.call(
                                                                controller,
                                                                "getWidgetSizeManager");
                                                if (!nativeMetrics.get()
                                                        && main(manager)
                                                        && effectiveAnchor(config(manager)) != 0) {
                                                    resetGridOffset(controller);
                                                    return null;
                                                }
                                                return chain.proceed();
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(m, module::deoptimize);
                } else if (java.util.Set.of(
                                "getLockWidgetGridSize",
                                "updateGridRule",
                                "initDynamicGridLayout",
                                "updateAlignChangeLayout",
                                "updateRootContainerSize",
                                "checkAllowPosition",
                                "registerDropListener",
                                "sendAppWidgetOptions")
                        .contains(m.getName())) {
                    HookPreparation.deoptimize(m, module::deoptimize);
                }
            }
            if (!early) {
                try {
                    Class<?> animMgr =
                            Class.forName(
                                    "com.samsung.android.app.facewidget.complication.ComplicationAnimationManager",
                                    false,
                                    loader);
                    Method calcOffset =
                            NativeContract.method(
                                    animMgr,
                                    "calculateOffsetX",
                                    float.class,
                                    int.class,
                                    int.class,
                                    int.class,
                                    alignType,
                                    boolean.class);
                    hooks.add(
                            module.hook(calcOffset)
                                    .setId("dressroom-advanced.widget-grid-centering-offset")
                                    .intercept(
                                            chain -> {
                                                Object manager =
                                                        NativeDependency.member(
                                                                chain.getThisObject(),
                                                                "widgetSizeManager");
                                                if (!nativeMetrics.get() && main(manager)) {
                                                    Bundle b = config(manager);
                                                    if (effectiveAnchor(b) != 0) return 0f;
                                                    if (b.getBoolean("layout")) {
                                                        int currentGridWidth =
                                                                ((Number) chain.getArg(0))
                                                                        .intValue();
                                                        int totalGridWidth =
                                                                ((Number) chain.getArg(1))
                                                                        .intValue();
                                                        int clockGravity =
                                                                ((Number) chain.getArg(2))
                                                                        .intValue();
                                                        boolean vertical =
                                                                isVertical(chain.getArg(3));
                                                        float cellPitch =
                                                                ((Number)
                                                                                Reflect.call(
                                                                                        manager,
                                                                                        "getCellWidth"))
                                                                        .floatValue();
                                                        return WidgetLayout.customGridOffsetX(
                                                                currentGridWidth,
                                                                totalGridWidth,
                                                                clockGravity,
                                                                vertical,
                                                                cellPitch);
                                                    }
                                                }
                                                return chain.proceed();
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(calcOffset, module::deoptimize);
                    for (Method m : animMgr.getDeclaredMethods()) {
                        if (m.getName().equals("animateOffset")) HookPreparation.deoptimize(m, module::deoptimize);
                    }
                } catch (ClassNotFoundException | NoSuchMethodException missing) {
                    DressroomModule.note("Optional widget centering offset unavailable", missing);
                }
            }
            if (!early) {
                Class<?> containers = Class.forName(
                        "com.samsung.android.app.facewidget.complication.ComplicationContainerManager",
                        false, loader);
                for (Method m : containers.getDeclaredMethods())
                    if (m.getName().equals("getContainerWidth")
                            || m.getName().equals("getContainerHeight")) HookPreparation.deoptimize(m, module::deoptimize);
            }
            for (Method m : grid.getDeclaredMethods())
                if (m.getName().equals("setRootContainer") && m.getParameterCount() == 3) {
                    hooks.add(
                            module.hook(m)
                                    .setId("dressroom-advanced.widget-grid-owner")
                                    .intercept(
                                            chain -> {
                                                grids.add(chain.getThisObject());
                                                if (chain.getArg(0) instanceof View view) {
                                                    context =
                                                            view.getContext()
                                                                    .getApplicationContext();
                                                    settings(context);
                                                }
                                                Object result = chain.proceed();
                                                return result;
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(m, module::deoptimize);
                }
            installHostSizing(loader, early ? OneUi80WidgetRuntime.addHost(loader) : null,
                    handle -> hooks.add(handle::unhook));
            if (early) validateLegacyGrid(grid);
            if (early) OneUi80WidgetRuntime.grid(grid);
            if (!early) {
                try {
                    Class<?> paddingOwner =
                            Class.forName(
                                    "com.samsung.android.app.facewidget.complication.ComplicationPaddingMetricsFlowOwner",
                                    false,
                                    loader);
                    Method paddingRefresh = NativeContract.method(paddingOwner, "refresh", void.class);
                    hooks.add(
                            module.hook(paddingRefresh)
                                    .setId("dressroom-advanced.widget-padding-refresh-guard")
                                    .intercept(
                                            chain -> {
                                                if (suppressPaddingRefresh.get()) return null;
                                                return chain.proceed();
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(paddingRefresh, module::deoptimize);
                } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                }
            }
            hooks.commit();
            WidgetHostSizing.threadSafeUnscaleLoaders.add(loader);
            installed.add(loader);
            if (early) {
                earlyScale.add(loader);
                earlyGrid.add(loader);
            }
            if (!early) WidgetDepthBlur.install(module, loader);
            if (!early && module.inEditorProcess()) {
                try {
                    EditorWidgetBlur.install(module, grid);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    module.report("Optional editor widget blur unavailable", error);
                }
            }
            android.util.Log.i(
                    DressroomModule.TAG,
                    "Widget grid capacity, native rules and cell metrics hooks installed");
        } catch (Exception | LinkageError e) {
            module.report("Widget grid hooks unavailable", e);
        }
    }

    private void installHostSizing(
            ClassLoader loader,
            Method earlyHost,
            java.util.function.Consumer<io.github.libxposed.api.XposedInterface.HookHandle> own)
            throws ReflectiveOperationException {
        WidgetHostSizing.validateResize(loader);
        if (earlyHost == null) {
            installFactoryHostSizing(loader, own);
        } else {
            own.accept(module.hook(earlyHost)
                    .setId("dressroom-advanced.80-widget-host-scale")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object manager = Reflect.call(chain.getThisObject(), "getWidgetSizeManager");
                            if (!main(manager)) return result;
                            float zoom = config(manager).getFloat("scale", 1f);
                            if (zoom == 1f) return result;
                            Object info = chain.getArg(0);
                            int columns = ((Number) Reflect.call(info, "getWidth")).intValue();
                            int rows = ((Number) Reflect.call(info, "getHeight")).intValue();
                            var hosts = Set.copyOf(WidgetHostSizing.inView((View) chain.getArg(1)).values());
                            for (var host : hosts)
                                WidgetHostSizing.refresh(host, columns, rows, manager, zoom, false, true);
                            if (hosts.isEmpty())
                                WidgetHostSizing.refreshInternalView((View) chain.getArg(1), manager, zoom, false);
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            module.report("8.0 widget host scaling unavailable", error);
                        }
                        return result;
                    }));
            HookPreparation.deoptimize(earlyHost, module::deoptimize);
        }
        installWidgetOptionSizing(loader, own);
    }

    private void installFactoryHostSizing(ClassLoader loader,
            java.util.function.Consumer<io.github.libxposed.api.XposedInterface.HookHandle> own)
            throws ReflectiveOperationException {
        Method create = WidgetHostSizing.creation(loader);
        Class<?> resultType = WidgetHostSizing.creationResultClass(loader);
        var created =
                module.hook(create)
                        .setId("dressroom-advanced.widget-host-identity")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    handleWidgetCreation(chain.getThisObject(), result, resultType);
                                    return result;
                                });
        own.accept(created);
        HookPreparation.deoptimize(create, module::deoptimize);
        Method createAwait = WidgetHostSizing.creationAwait(loader);
        if (createAwait != null) {
            var createdAwait =
                    module.hook(createAwait)
                            .setId("dressroom-advanced.widget-host-identity-await")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        handleWidgetCreation(
                                                chain.getThisObject(), result, resultType);
                                        return result;
                                    });
            own.accept(createdAwait);
            HookPreparation.deoptimize(createAwait, module::deoptimize);
            Class<?> grid = Class.forName(GRID, false, loader);
            for (Method method : grid.getDeclaredMethods()) {
                if (method.getName().equals("addModuleInfoAwait")) {
                    HookPreparation.deoptimize(method, module::deoptimize);
                }
            }
        }
    }

    private void handleWidgetCreation(Object factory, Object result, Class<?> resultType) {
        if (result == null || !resultType.isInstance(result)) return;
        try {
            WidgetHostSizing.created(result);
            Object manager = Reflect.field(factory, "widgetSizeManager");
            if (main(manager)) {
                Object info = Reflect.call(result, "getWidgetInfo");
                View rootView = (View) Reflect.call(result, "getWidgetView");
                float zoom = config(manager).getFloat("scale", 1);
                boolean customLayout = config(manager).getBoolean("layout");
                var hosts = WidgetHostSizing.inView(rootView);
                for (var host : new java.util.HashSet<>(hosts.values()))
                    WidgetHostSizing.refresh(
                            host,
                            ((Number) Reflect.call(info, "getWidth")).intValue(),
                            ((Number) Reflect.call(info, "getHeight")).intValue(),
                            manager,
                            zoom,
                            customLayout);
                if (hosts.isEmpty()) {
                    WidgetHostSizing.refreshInternalView(rootView, manager, zoom, customLayout);
                }
            }
        } catch (Exception error) {
            module.report("Widget host scaling unavailable", error);
        }
    }

    private void installWidgetOptionSizing(ClassLoader loader,
            java.util.function.Consumer<io.github.libxposed.api.XposedInterface.HookHandle> own)
            throws ReflectiveOperationException {
        Class<?> sizeManager = Class.forName(SIZE, false, loader);
        Method unitSizeGetter = NativeContract.method(sizeManager, "getUnitSize", float.class);
        own.accept(
                module.hook(unitSizeGetter)
                        .setId("dressroom-advanced.widget-unscale-unit")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    if (result instanceof Number value) {
                                        return WidgetHostSizing.unscaleIfScoped(
                                                chain.getThisObject(), value.floatValue());
                                    }
                                    return result;
                                }));
        HookPreparation.deoptimize(unitSizeGetter, module::deoptimize);
        Method cellWidthGetter = NativeContract.method(sizeManager, "getCellWidth", float.class);
        own.accept(
                module.hook(cellWidthGetter)
                        .setId("dressroom-advanced.widget-unscale-cell")
                        .intercept(
                                chain -> {
                                    Object result = chain.proceed();
                                    if (result instanceof Number value) {
                                        return WidgetHostSizing.unscaleIfScoped(
                                                chain.getThisObject(), value.floatValue());
                                    }
                                    return result;
                                }));
        HookPreparation.deoptimize(cellWidthGetter, module::deoptimize);
        for (Method m : sizeManager.getDeclaredMethods()) {
            if (Set.of(
                            "unitSize",
                            "widgetWidth",
                            "widgetHeight",
                            "getWidgetSizeSpec",
                            "calculateWidgetSizeSpec")
                    .contains(m.getName())) {
                HookPreparation.deoptimize(m, module::deoptimize);
            }
        }
        Class<?> grid = Class.forName(GRID, false, loader);
        Method optionsMethod =
                NativeContract.method(
                        grid, "sendAppWidgetOptions", void.class, int.class, int.class, int.class);
        Method widthSizePx = null;
        try {
            widthSizePx =
                    NativeContract.method(
                            grid, "getWidthSizePx", android.util.SizeF.class, int.class, int.class);
        } catch (NoSuchMethodException ignored) {
        }
        Method target = widthSizePx != null ? widthSizePx : optionsMethod;
        var options =
                module.hook(target)
                        .setId("dressroom-advanced.widget-logical-viewport")
                        .intercept(
                                chain -> {
                                    if (WidgetHostSizing.unscaled.get()
                                            || WidgetHostSizing.unscaleScope.get() != null) {
                                        return chain.proceed();
                                    }
                                    Object sizes =
                                            Reflect.call(
                                                    chain.getThisObject(), "getWidgetSizeManager");
                                    float zoom =
                                            main(sizes) ? config(sizes).getFloat("scale", 1f) : 1f;
                                    if (!Float.isFinite(zoom) || zoom <= 0f || zoom == 1f) {
                                        return chain.proceed();
                                    }
                                    boolean wasUnscaled = WidgetHostSizing.unscaled.get();
                                    WidgetHostSizing.UnscaleScope prevScope =
                                            WidgetHostSizing.unscaleScope.get();
                                    try {
                                        WidgetHostSizing.unscaled.set(true);
                                        WidgetHostSizing.unscaleScope.set(
                                                new WidgetHostSizing.UnscaleScope(sizes, zoom));
                                        return chain.proceed();
                                    } finally {
                                        if (prevScope == null) {
                                            WidgetHostSizing.unscaleScope.remove();
                                        } else {
                                            WidgetHostSizing.unscaleScope.set(prevScope);
                                        }
                                        WidgetHostSizing.unscaled.set(wasUnscaled);
                                    }
                                });
        own.accept(options);
        HookPreparation.deoptimize(target, module::deoptimize);
        HookPreparation.deoptimize(optionsMethod, module::deoptimize);
        if (widthSizePx != null) {
            for (Method m : grid.getDeclaredMethods()) {
                if (m.getName().equals("access$getWidthSizePx")
                        || m.getName().equals("setUpWidgetSizeTable")) {
                    HookPreparation.deoptimize(m, module::deoptimize);
                }
            }
        }
    }

    boolean fits(Object grid, Bundle candidate) throws ReflectiveOperationException {
        Object list = Reflect.call(grid, "getModuleInfo");
        if (!(list instanceof java.util.List<?> modules)) return false;
        int[][] spans = new int[modules.size()][2];
        for (int i = 0; i < modules.size(); i++) {
            spans[i][0] = ((Number) Reflect.call(modules.get(i), "getWidth")).intValue();
            spans[i][1] = ((Number) Reflect.call(modules.get(i), "getHeight")).intValue();
        }
        return WidgetLayout.fits(candidate.getInt("columns"), candidate.getInt("rows"), spans);
    }

    void refreshAll() {
        if (refreshing) return;
        refreshing = true;
        try {
            java.util.List<Object> current;
            synchronized (grids) {
                current = new java.util.ArrayList<>(grids);
            }
            for (Object grid : current) refresh(grid);
        } finally {
            refreshing = false;
        }
    }

    void refresh(Object grid) {
        try {
            refreshChecked(grid);
        } catch (Exception e) {
            module.report("Widget grid refresh failed", e);
        }
    }

    private static int effectiveAnchor(Bundle settings) {
        return WidgetLayout.effectiveAnchor(
                settings.getInt("anchor"),
                settings.getBoolean("layout"),
                settings.getBoolean("vertical"),
                ScreenIdentity.supported());
    }

    private static void resetGridOffset(Object grid) {
        try {
            Object containerManager = NativeDependency.member(grid, "containerManager");
            Object rootObj =
                    containerManager != null
                            ? Reflect.call(containerManager, "getRootContainer")
                            : null;
            if (rootObj instanceof android.view.ViewGroup root) {
                for (int i = 0; i < root.getChildCount(); i++) {
                    View child = root.getChildAt(i);
                    if (child != null && child.getTranslationX() != 0f) {
                        child.animate().cancel();
                        child.setTranslationX(0f);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    static void invokeGridRefresh(Object grid) throws ReflectiveOperationException {
        GridRefresh refresh = refreshBindings.get(grid.getClass());
        if (refresh.hasPaddingRefreshArgument()) {
            refresh.method().invoke(grid, false);
        } else {
            refresh.method().invoke(grid);
        }
    }

    static boolean invokeSizeTableRefresh(Object grid) throws ReflectiveOperationException {
        var method = sizeTableBindings.get(grid.getClass());
        if (method.isEmpty()) return false;
        method.get().invoke(grid);
        return true;
    }

    void refreshChecked(Object grid) throws ReflectiveOperationException {
        Object manager = Reflect.call(grid, "getWidgetSizeManager");
        if (!main(manager)) return;
        Reflect.call(manager, "init", Reflect.call(manager, "getWidgetDisplayType"));
        boolean wasSuppressed = suppressPaddingRefresh.get();
        suppressPaddingRefresh.set(true);
        try {
            invokeGridRefresh(grid);
        } finally {
            suppressPaddingRefresh.set(wasSuppressed);
        }
        Bundle b = config(manager);
        if (effectiveAnchor(b) != 0) {
            resetGridOffset(grid);
        } else if (b.getBoolean("layout")) {
            try {
                Reflect.call(grid, "animateOffsetX", false);
            } catch (ReflectiveOperationException ignored) {
            }
        }
        invokeSizeTableRefresh(grid);
        notifyLegacyProviders(grid);
    }

    static void validateLegacyGrid(Class<?> grid) throws ReflectiveOperationException {
        NativeContract.method(
                grid, "forEachWidgetView", void.class, java.util.function.Consumer.class);
        NativeContract.method(
                grid, "sendAppWidgetOptions", void.class, int.class, int.class, int.class);
    }

    private void notifyLegacyProviders(Object grid) throws ReflectiveOperationException {
        var attached = WidgetHostSizing.attached(grid);
        Object current = Reflect.call(grid, "getModuleInfo");
        if (!(current instanceof java.util.List<?> items)) return;
        for (Object item : items) {
            String uri = (String) Reflect.call(item, "getUri");
            int separator = uri == null ? -1 : uri.indexOf(';');
            if (separator <= 0) continue;
            int id;
            try {
                id = Integer.parseInt(uri.substring(0, separator));
            } catch (NumberFormatException ignored) {
                continue;
            }
            var host = attached.get(id);
            if (host == null) continue;
            int columns = ((Number) Reflect.call(item, "getWidth")).intValue();
            int rows = ((Number) Reflect.call(item, "getHeight")).intValue();
            Object manager = Reflect.call(grid, "getWidgetSizeManager");
            boolean early = earlyScaling(grid);
            WidgetHostSizing.refresh(
                    host,
                    columns,
                    rows,
                    manager,
                    config(manager).getFloat("scale", 1),
                    config(manager).getBoolean("layout"),
                    early);
            Reflect.call(grid, "sendAppWidgetOptions", id, columns, rows);
        }
        Object manager = Reflect.call(grid, "getWidgetSizeManager");
        if (main(manager)) {
            Bundle settings = config(manager);
            WidgetHostSizing.refreshInternalContainers(
                    grid, manager, settings.getFloat("scale", 1), settings.getBoolean("layout"));
        }
    }

    boolean repairPositions(Object grid) throws ReflectiveOperationException {
        Object manager = Reflect.call(grid, "getWidgetSizeManager");
        if (!main(manager) || !config(manager).getBoolean("layout")) return false;
        Object current = Reflect.call(grid, "getModuleInfo");
        if (!(current instanceof java.util.List<?> items)) return false;
        boolean vertical = isVertical(Reflect.field(grid, "widgetAlignType"));
        int[][] cells = new int[items.size()][4];
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            cells[i][0] =
                    ((Number) Reflect.call(item, vertical ? "getSecondaryX" : "getX")).intValue();
            cells[i][1] =
                    ((Number) Reflect.call(item, vertical ? "getSecondaryY" : "getY")).intValue();
            cells[i][2] = ((Number) Reflect.call(item, "getWidth")).intValue();
            cells[i][3] = ((Number) Reflect.call(item, "getHeight")).intValue();
        }
        if (WidgetLayout.positionsValid(
                ((Number) Reflect.call(manager, "getColumn")).intValue(),
                ((Number) Reflect.call(manager, "getRow")).intValue(),
                cells)) return false;
        reflow(grid);
        return true;
    }

    void reflow(Object grid) throws ReflectiveOperationException {
        if (!OneUi80WidgetRuntime.grid(grid.getClass()).reflow(grid))
            throw new IllegalStateException(
                    "Samsung could not fit these widgets. Increase the grid size.");
    }

    static boolean isVertical(Object align) throws ReflectiveOperationException {
        return align != null && Boolean.TRUE.equals(Reflect.call(align, "isVertical"));
    }

    static Object savedAlignment(Object grid, boolean vertical)
            throws ReflectiveOperationException {
        Class<?> type =
                Class.forName(
                        "com.samsung.android.clockpack.plugins.briefwidget.WidgetAlignType",
                        false,
                        grid.getClass().getClassLoader());
        NativeContract.field(grid.getClass(), "widgetAlignType", type);
        return enumValue(type, vertical ? "Vertical" : "Default");
    }

    static Object enumValue(Class<?> type, String name) {
        for (Object value : type.getEnumConstants())
            if (((Enum<?>) value).name().equals(name)) return value;
        throw new IllegalArgumentException("Missing native enum " + name);
    }
}
