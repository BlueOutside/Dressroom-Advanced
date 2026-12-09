package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Exposes Samsung's built-in internal AOD tiles (Date, Time, Notifications, Battery)
 * in the main lockscreen widget picker and bridges them into SharedAppWidgetFacade.
 */
final class InternalAodWidgets {
    static final String KEY = "internalAodWidgets";

    static final Set<String> INTERNAL_COMPONENTS =
            Set.of(
                    "com.samsung.android.app.aodservice/InformativeDate1x1Tile",
                    "com.samsung.android.app.aodservice/InformativeDate2x1Tile",
                    "com.samsung.android.app.aodservice/InformativeNoti1x1Tile",
                    "com.samsung.android.app.aodservice/InformativeNoti2x1Tile",
                    "com.samsung.android.app.aodservice/InformativeAnalogTime2x2Tile",
                    "com.samsung.android.app.aodservice/InformativeDigitalTime2x1Tile",
                    "com.samsung.android.app.aodservice/InformativeTimeDate2x1Tile",
                    "com.samsung.android.app.aodservice/InformativeBattery1x1Tile",
                    "com.samsung.android.app.aodservice/InformativeDualTime2x1Tile",
                    "com.samsung.android.app.aodservice/InformativeDualTime2x2Tile");

    private static final String I_APP_WIDGET_FACADE =
            "com.samsung.android.clockpack.plugins.appwidget.IAppWidgetFacade";
    private static final String SHARED_WIDGET_INFO =
            "com.samsung.android.clockpack.plugins.appwidget.SharedWidgetInfo";
    private static final String WIDGET_DISPLAY_TYPE =
            "com.samsung.android.clockpack.plugins.briefwidget.WidgetDisplayType";
    private static final String WIDGET_BACKGROUND_INFO =
            "com.samsung.android.clockpack.plugins.briefwidget.WidgetBackgroundInfo";
    private static final String BACKGROUND_DECORATOR =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetBackgroundDecorator";
    private static final String WIDGET_FACTORY =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetFactory";
    private static final String HOST_CONTAINER =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer";

    private record TileTintApi(Method setWhiteWallpaper, Method tintColor) {
        static final TileTintApi NONE = new TileTintApi(null, null);
    }

    private static final Set<ClassLoader> installed =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Map<Context, Object> tileControllers =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Class<?>, TileTintApi> tintApiCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context lastContext;
    private static Boolean lastEnabled;
    private static boolean observing;

    private InternalAodWidgets() {}

    static boolean isInternalTile(String componentName) {
        return componentName != null && INTERNAL_COMPONENTS.contains(componentName);
    }

    static boolean shouldSkipWidgetId(int widgetId) {
        return widgetId == Integer.MIN_VALUE;
    }

    static boolean allowSubGridModule(
            boolean lockScreen, boolean internalEnabled, boolean twoRowAllowed, int callIndex) {
        if (!lockScreen || !internalEnabled) return false;
        if (twoRowAllowed) return callIndex >= 0;
        return callIndex >= 1;
    }

    static boolean isWhiteWallpaperValue(Object brightness) {
        if (brightness instanceof Boolean b) return b;
        if (brightness instanceof Integer i) return i > 0;
        if (brightness instanceof Number n) return n.floatValue() >= 0.5f;
        return false;
    }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (loader == null || installed.contains(loader)) return;
        boolean editor = module.inEditorProcess();
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> facadeIface = Class.forName(I_APP_WIDGET_FACADE, false, loader);
            Class<?> widgetInfo = Class.forName(SHARED_WIDGET_INFO, false, loader);
            Class<?> displayType = Class.forName(WIDGET_DISPLAY_TYPE, false, loader);
            Class<?> backgroundInfo = Class.forName(WIDGET_BACKGROUND_INFO, false, loader);
            Method getComponentName = NativeContract.method(widgetInfo, "getComponentName", String.class);
            Method isCover = NativeContract.method(displayType, "isCover", boolean.class);

            Class<?> sharedFacade = resolveSharedFacade(loader, facadeIface);
            TileControllerContract tileContract = resolveTileController(loader);

            Method enable = NativeContract.method(sharedFacade, "enable", int.class, String.class);
            hooks.add(
                    module.hook(enable)
                            .setId("dressroom-advanced.internal-widget-enable")
                            .intercept(
                                    chain -> {
                                        if (chain.getArg(0) instanceof String name
                                                && isInternalTile(name)) {
                                            Context aodCtx = extractAodContext(chain.getThisObject());
                                            observe(aodCtx, editor);
                                            if (aodCtx != null
                                                    && RuntimeExtras.enabled(aodCtx, KEY)) {
                                                return Integer.MIN_VALUE;
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(enable);

            Method getHostView =
                    NativeContract.method(
                            sharedFacade,
                            "getHostViewByProvider",
                            View.class,
                            widgetInfo,
                            displayType);
            hooks.add(
                    module.hook(getHostView)
                            .setId("dressroom-advanced.internal-widget-host-view")
                            .intercept(
                                    chain -> {
                                        Object info = chain.getArg(0);
                                        Object display = chain.getArg(1);
                                        if (info != null && display != null) {
                                            String name = (String) getComponentName.invoke(info);
                                            boolean cover = Boolean.TRUE.equals(isCover.invoke(display));
                                            if (!cover && isInternalTile(name)) {
                                                Context aodCtx =
                                                        extractAodContext(chain.getThisObject());
                                                observe(aodCtx, editor);
                                                if (aodCtx != null
                                                        && RuntimeExtras.enabled(aodCtx, KEY)) {
                                                    return createTileView(
                                                            aodCtx, name, tileContract);
                                                }
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(getHostView);

            Method disable = NativeContract.method(sharedFacade, "disable", void.class, int.class);
            hooks.add(
                    module.hook(disable)
                            .setId("dressroom-advanced.internal-widget-disable")
                            .intercept(
                                    chain -> {
                                        if (chain.getArg(0) instanceof Number id
                                                && shouldSkipWidgetId(id.intValue())) {
                                            return null;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(disable);

            Method rebind =
                    NativeContract.method(
                            sharedFacade, "reAllocateAndBindWidget", void.class, widgetInfo);
            hooks.add(
                    module.hook(rebind)
                            .setId("dressroom-advanced.internal-widget-rebind")
                            .intercept(
                                    chain -> {
                                        Object info = chain.getArg(0);
                                        if (info != null
                                                && isInternalTile(
                                                        (String) getComponentName.invoke(info))) {
                                            return null;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(rebind);

            hookOptionalBundleUpdate(
                    module,
                    hooks,
                    sharedFacade,
                    "updateAppSizesBundle",
                    "dressroom-advanced.internal-widget-sizes-bundle");
            hookOptionalBundleUpdate(
                    module,
                    hooks,
                    sharedFacade,
                    "updateAppWidgetOption",
                    "dressroom-advanced.internal-widget-options-bundle");

            installAsyncHostCreator(
                    module,
                    hooks,
                    loader,
                    facadeIface,
                    widgetInfo,
                    displayType,
                    getComponentName,
                    isCover,
                    tileContract,
                    editor);
            installBackgroundTinter(
                    module, hooks, loader, widgetInfo, displayType, backgroundInfo);

            hooks.commit();
            installed.add(loader);
            if (!editor && !observing) {
                observing = true;
                RuntimeExtras.listen(InternalAodWidgets::onExtrasChanged);
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional internal AOD widgets unavailable", error);
        }
    }

    private record TileControllerContract(Constructor<?> ctor, Method createView) {}

    private static Class<?> resolveSharedFacade(ClassLoader loader, Class<?> facadeIface)
            throws ReflectiveOperationException, IOException {
        Set<Class<?>> matches = new LinkedHashSet<>();
        for (DexSignatures.Body body : DexSignatures.find(loader, Set.of("SharedAppWidgetFacade"))) {
            Class<?> owner = body.loadOwner(loader);
            if (!owner.isInterface() && facadeIface.isAssignableFrom(owner)) {
                matches.add(owner);
            }
        }
        if (matches.size() != 1) {
            throw new NoSuchMethodException(
                    "Expected unique SharedAppWidgetFacade, found " + matches.size());
        }
        return matches.iterator().next();
    }

    private static TileControllerContract resolveTileController(ClassLoader loader)
            throws ReflectiveOperationException, IOException {
        Set<Class<?>> matches = new LinkedHashSet<>();
        for (DexSignatures.Body body :
                DexSignatures.find(loader, Set.of("LockscreenInternalTileContentController"))) {
            Class<?> owner = body.loadOwner(loader);
            if (!owner.isInterface() && !Modifier.isAbstract(owner.getModifiers())) {
                matches.add(owner);
            }
        }
        if (matches.size() != 1) {
            throw new NoSuchMethodException(
                    "Expected unique LockscreenInternalTileContentController, found "
                            + matches.size());
        }
        Class<?> controllerClass = matches.iterator().next();
        Constructor<?> ctor = controllerClass.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        Method createView = null;
        for (Method m : controllerClass.getDeclaredMethods()) {
            if (m.isBridge()
                    || Modifier.isStatic(m.getModifiers())
                    || m.getReturnType() != ViewGroup.class
                    || m.getParameterCount() != 1
                    || m.getParameterTypes()[0] != String.class) {
                continue;
            }
            if (createView != null) {
                throw new NoSuchMethodException(
                        "Ambiguous tile creator on " + controllerClass.getName());
            }
            createView = m;
        }
        if (createView == null) {
            throw new NoSuchMethodException(
                    "Missing tile creator on " + controllerClass.getName());
        }
        createView.setAccessible(true);
        return new TileControllerContract(ctor, createView);
    }

    private static void hookOptionalBundleUpdate(
            DressroomModule module,
            HookTransaction hooks,
            Class<?> sharedFacade,
            String name,
            String hookId) {
        try {
            Method m = NativeContract.method(sharedFacade, name, void.class, int.class, Bundle.class);
            hooks.add(
                    module.hook(m)
                            .setId(hookId)
                            .intercept(
                                    chain -> {
                                        if (chain.getArg(0) instanceof Number id
                                                && shouldSkipWidgetId(id.intValue())) {
                                            return null;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(m);
        } catch (NoSuchMethodException ignored) {
        }
    }

    private static void installAsyncHostCreator(
            DressroomModule module,
            HookTransaction hooks,
            ClassLoader loader,
            Class<?> facadeIface,
            Class<?> widgetInfo,
            Class<?> displayType,
            Method getComponentName,
            Method isCover,
            TileControllerContract tileContract,
            boolean editor) {
        try {
            Class<?> factory = Class.forName(WIDGET_FACTORY, false, loader);
            Method createViewAwait = null;
            for (Method m : factory.getDeclaredMethods()) {
                if (!m.isBridge()
                        && m.getName().equals("createWidgetViewAwait")
                        && m.getReturnType() == Object.class
                        && m.getParameterCount() == 7
                        && m.getParameterTypes()[6].isInterface()) {
                    createViewAwait = m;
                    break;
                }
            }
            if (createViewAwait == null) return;
            String infoDesc = "L" + widgetInfo.getName().replace('.', '/') + ";";
            String displayDesc = "L" + displayType.getName().replace('.', '/') + ";";
            String facadeDesc = "L" + facadeIface.getName().replace('.', '/') + ";";
            String factoryDesc = "L" + factory.getName().replace('.', '/') + ";";
            Method matchedAwaitCreator = null;
            for (DexSignatures.Call call : DexSignatures.body(createViewAwait).calls()) {
                if (call.isStatic()
                        || call.owner().equals(facadeDesc)
                        || call.owner().equals(factoryDesc)
                        || !call.result().equals("Ljava/lang/Object;")
                        || call.parameters().size() != 3
                        || !call.parameters().get(0).equals(infoDesc)
                        || !call.parameters().get(1).equals(displayDesc)) {
                    continue;
                }
                Method candidate = call.method(loader);
                if (matchedAwaitCreator != null && !matchedAwaitCreator.equals(candidate)) {
                    return;
                }
                matchedAwaitCreator = candidate;
            }
            if (matchedAwaitCreator == null) return;
            hooks.add(
                    module.hook(matchedAwaitCreator)
                            .setId("dressroom-advanced.internal-widget-host-view-await")
                            .intercept(
                                    chain -> {
                                        Object info = chain.getArg(0);
                                        Object display = chain.getArg(1);
                                        if (widgetInfo.isInstance(info)
                                                && displayType.isInstance(display)) {
                                            String name = (String) getComponentName.invoke(info);
                                            boolean cover =
                                                    Boolean.TRUE.equals(isCover.invoke(display));
                                            if (!cover && isInternalTile(name)) {
                                                Context aodCtx =
                                                        extractAodContext(chain.getThisObject());
                                                observe(aodCtx, editor);
                                                if (aodCtx != null
                                                        && RuntimeExtras.enabled(aodCtx, KEY)) {
                                                    return createTileView(
                                                            aodCtx, name, tileContract);
                                                }
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(matchedAwaitCreator);
            module.deoptimize(createViewAwait);
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError ignored) {
        }
    }

    private static void installBackgroundTinter(
            DressroomModule module,
            HookTransaction hooks,
            ClassLoader loader,
            Class<?> widgetInfo,
            Class<?> displayType,
            Class<?> backgroundInfo) {
        try {
            Class<?> decorator = Class.forName(BACKGROUND_DECORATOR, false, loader);
            try {
                Method apply;
                try {
                    apply =
                            NativeContract.method(
                                    decorator,
                                    "applyBackground",
                                    View.class,
                                    View.class,
                                    widgetInfo,
                                    backgroundInfo,
                                    displayType);
                } catch (NoSuchMethodException legacy3Arg) {
                    apply =
                            NativeContract.method(
                                    decorator,
                                    "applyBackground",
                                    View.class,
                                    View.class,
                                    widgetInfo,
                                    backgroundInfo);
                }
                hooks.add(
                        module.hook(apply)
                                .setId("dressroom-advanced.internal-widget-tint-apply")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getArg(0) instanceof View tileView) {
                                                tintTile(tileView, chain.getArg(2));
                                            }
                                            return result;
                                        })
                                ::unhook);
                module.deoptimize(apply);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }

            try {
                Class<?> container = Class.forName(HOST_CONTAINER, false, loader);
                Method update;
                try {
                    update =
                            NativeContract.method(
                                    decorator,
                                    "updateBackground",
                                    void.class,
                                    container,
                                    backgroundInfo,
                                    displayType);
                } catch (NoSuchMethodException legacy2Arg) {
                    update =
                            NativeContract.method(
                                    decorator,
                                    "updateBackground",
                                    void.class,
                                    container,
                                    backgroundInfo);
                }
                hooks.add(
                        module.hook(update)
                                .setId("dressroom-advanced.internal-widget-tint-update")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getArg(0) instanceof ViewGroup group) {
                                                Object bgInfo = chain.getArg(1);
                                                for (int i = 0; i < group.getChildCount(); i++) {
                                                    tintTile(group.getChildAt(i), bgInfo);
                                                }
                                            }
                                            return result;
                                        })
                                ::unhook);
                module.deoptimize(update);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        } catch (ClassNotFoundException | RuntimeException ignored) {
        }
    }

    private static void tintTile(View view, Object backgroundInfo) {
        if (view == null || backgroundInfo == null) return;
        TileTintApi api = resolveTintApi(view.getClass());
        if (api == TileTintApi.NONE) return;
        int clockColor;
        try {
            Object raw = Reflect.call(backgroundInfo, "getClockColor");
            if (!(raw instanceof Number number)) return;
            clockColor = number.intValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return;
        }
        boolean whiteWallpaper = false;
        try {
            whiteWallpaper =
                    isWhiteWallpaperValue(Reflect.call(backgroundInfo, "getWallpaperBrightness"));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            api.setWhiteWallpaper().invoke(view, whiteWallpaper);
            api.tintColor().invoke(view, clockColor);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static TileTintApi resolveTintApi(Class<?> viewClass) {
        TileTintApi cached = tintApiCache.get(viewClass);
        if (cached != null) return cached;
        TileTintApi resolved = TileTintApi.NONE;
        for (Class<?> cursor = viewClass;
                cursor != null && cursor != FrameLayout.class && FrameLayout.class.isAssignableFrom(cursor);
                cursor = cursor.getSuperclass()) {
            Method setWhite;
            try {
                setWhite = cursor.getDeclaredMethod("setWhiteWallpaper", boolean.class);
            } catch (NoSuchMethodException ignored) {
                continue;
            }
            Method tint = null;
            boolean ambiguous = false;
            for (Method m : cursor.getDeclaredMethods()) {
                if (Modifier.isAbstract(m.getModifiers())
                        && !Modifier.isStatic(m.getModifiers())
                        && m.getReturnType() == void.class
                        && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == int.class) {
                    if (tint != null) {
                        ambiguous = true;
                        break;
                    }
                    tint = m;
                }
            }
            if (!ambiguous && tint != null) {
                setWhite.setAccessible(true);
                tint.setAccessible(true);
                resolved = new TileTintApi(setWhite, tint);
            }
            break;
        }
        tintApiCache.put(viewClass, resolved);
        return resolved;
    }

    private static View createTileView(
            Context aodContext, String componentName, TileControllerContract tileContract) {
        try {
            Object controller;
            synchronized (tileControllers) {
                controller = tileControllers.get(aodContext);
                if (controller == null) {
                    controller = tileContract.ctor().newInstance(aodContext);
                    tileControllers.put(aodContext, controller);
                }
            }
            return (View) tileContract.createView().invoke(controller, componentName);
        } catch (Throwable error) {
            DressroomModule.note("Optional internal AOD tile instantiation failed", error);
            return null;
        }
    }

    private static Context extractAodContext(Object owner) {
        if (owner == null) return null;
        for (Class<?> cursor = owner.getClass();
                cursor != null && cursor != Object.class;
                cursor = cursor.getSuperclass()) {
            for (Field field : cursor.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    if (field.get(owner) instanceof Context ctx) return ctx;
                } catch (IllegalAccessException | RuntimeException ignored) {
                }
            }
        }
        try {
            Object unwrapped = NativeDependency.unwrapSupplier(owner, "context", Context.class);
            if (unwrapped instanceof Context ctx) return ctx;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return null;
    }

    private static synchronized void observe(Context aodContext, boolean editor) {
        if (editor || aodContext == null) return;
        Context app = aodContext.getApplicationContext();
        lastContext = app != null ? app : aodContext;
        if (lastEnabled == null) {
            lastEnabled = RuntimeExtras.enabled(lastContext, KEY);
        }
    }

    private static void onExtrasChanged() {
        Context ctx = lastContext;
        if (ctx == null) return;
        boolean enabled = RuntimeExtras.enabled(ctx, KEY);
        boolean changed;
        synchronized (InternalAodWidgets.class) {
            changed = lastEnabled != null && lastEnabled != enabled;
            lastEnabled = enabled;
        }
        if (changed) RuntimeWidgetHooks.rebuildAllWidgets();
    }
}
