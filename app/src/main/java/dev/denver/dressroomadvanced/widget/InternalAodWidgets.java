package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Outline;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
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
    private static final String I_TILE_CONTENT =
            "com.samsung.android.clockpack.plugins.tile.ITileContent";
    private static final String CUSTOM_TILE_BACKGROUND =
            "com.samsung.android.uniform.widget.CustomTileBackgroundView";
    private static final String WIDGET_DIM_INFO =
            "com.samsung.android.clockpack.plugins.briefwidget.WidgetDimInfo";
    private static final String WIDGET_TYPE =
            "com.samsung.android.clockpack.plugins.briefwidget.WidgetType";
    private static final float DEFAULT_ONE_SIZE_DP = 76f;
    private static final float DEFAULT_TWO_SIZE_DP = 160f;
    private static final float DEFAULT_CORNER_RADIUS_RATIO = 0.3243f;
    static final int PREVIEW_BG_LIGHT = 0x14000000;
    static final int PREVIEW_BG_DARK = 0x1FFFFFFF;

    private record TileTintApi(Method setWhiteWallpaper, Method tintColor) {
        static final TileTintApi NONE = new TileTintApi(null, null);
    }

    private static final Set<ClassLoader> installed =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Map<Context, Object> tileControllers =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Class<?>, TileTintApi> tintApiCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Integer> previewCornerRadii =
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

    static float fitScale(int availW, int availH, int naturalW, int naturalH) {
        if (availW <= 0 || availH <= 0 || naturalW <= 0 || naturalH <= 0) return 1f;
        return Math.min((float) availW / naturalW, (float) availH / naturalH);
    }

    static float centerOffset(int avail, int natural, float scale) {
        return (avail - natural * scale) * 0.5f;
    }

    static float effectiveCornerRadius(int width, int height, float explicitRadius) {
        int minSide = Math.min(width, height);
        if (minSide <= 0) return 0f;
        float maxRadius = minSide * 0.5f;
        float raw =
                (Float.isFinite(explicitRadius) && explicitRadius > 0f)
                        ? explicitRadius
                        : minSide * DEFAULT_CORNER_RADIUS_RATIO;
        return Math.max(0f, Math.min(raw, maxRadius));
    }

    static boolean isLockscreenDisplayName(String displayName) {
        return "LockComplication".equals(displayName);
    }

    static int previewBackgroundColorForState(
            boolean darkMode, boolean highContrast, boolean forceDark) {
        return (darkMode || highContrast || forceDark) ? PREVIEW_BG_DARK : PREVIEW_BG_LIGHT;
    }

    static View unwrapTile(View view) {
        return view instanceof InternalTileFitLayout fit ? fit.tileView() : view;
    }

    static final class InternalTileFitLayout extends FrameLayout {
        private final View content;
        private final int naturalWidth;
        private final int naturalHeight;
        private float cornerRadius;

        InternalTileFitLayout(
                Context context,
                View content,
                int naturalWidth,
                int naturalHeight,
                float cornerRadius,
                Integer backgroundColor) {
            super(context);
            this.content = content;
            this.naturalWidth = Math.max(1, naturalWidth);
            this.naturalHeight = Math.max(1, naturalHeight);
            this.cornerRadius =
                    (Float.isFinite(cornerRadius) && cornerRadius > 0f) ? cornerRadius : 0f;
            setClipChildren(false);
            setClipToPadding(false);
            setOutlineProvider(
                    new ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, Outline outline) {
                            int w = view.getWidth();
                            int h = view.getHeight();
                            if (w > 0 && h > 0) {
                                outline.setRoundRect(
                                        0,
                                        0,
                                        w,
                                        h,
                                        effectiveCornerRadius(
                                                w, h, InternalTileFitLayout.this.cornerRadius));
                            }
                        }
                    });
            setClipToOutline(true);
            if (backgroundColor != null) {
                setBackgroundColor(backgroundColor);
            }
            addView(content, new FrameLayout.LayoutParams(this.naturalWidth, this.naturalHeight));
        }

        View tileView() {
            return content;
        }

        void setCornerRadius(float radius) {
            float clamped = (Float.isFinite(radius) && radius > 0f) ? radius : 0f;
            if (Math.abs(this.cornerRadius - clamped) > 0.01f) {
                this.cornerRadius = clamped;
                invalidateOutline();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int availW =
                    MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                            ? naturalWidth
                            : MeasureSpec.getSize(widthMeasureSpec);
            int availH =
                    MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED
                            ? naturalHeight
                            : MeasureSpec.getSize(heightMeasureSpec);
            content.measure(
                    MeasureSpec.makeMeasureSpec(naturalWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(naturalHeight, MeasureSpec.EXACTLY));
            setMeasuredDimension(availW, availH);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int availW = right - left;
            int availH = bottom - top;
            content.layout(0, 0, naturalWidth, naturalHeight);
            float scale = fitScale(availW, availH, naturalWidth, naturalHeight);
            content.setPivotX(0f);
            content.setPivotY(0f);
            content.setScaleX(scale);
            content.setScaleY(scale);
            content.setTranslationX(centerOffset(availW, naturalWidth, scale));
            content.setTranslationY(centerOffset(availH, naturalHeight, scale));
        }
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
            Method getWidth = NativeContract.method(widgetInfo, "getWidth", int.class);
            Method getHeight = NativeContract.method(widgetInfo, "getHeight", int.class);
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
                                                    int cellW =
                                                            ((Number) getWidth.invoke(info))
                                                                    .intValue();
                                                    int cellH =
                                                            ((Number) getHeight.invoke(info))
                                                                    .intValue();
                                                    return createTileView(
                                                            aodCtx,
                                                            name,
                                                            cellW,
                                                            cellH,
                                                            tileContract);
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
                    getWidth,
                    getHeight,
                    isCover,
                    tileContract,
                    editor);
            installBackgroundTinter(
                    module, hooks, loader, widgetInfo, displayType, backgroundInfo);
            installPreviewHooks(module, hooks, loader);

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
            Method getWidth,
            Method getHeight,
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
                                                    int cellW =
                                                            ((Number) getWidth.invoke(info))
                                                                    .intValue();
                                                    int cellH =
                                                            ((Number) getHeight.invoke(info))
                                                                    .intValue();
                                                    return createTileView(
                                                            aodCtx,
                                                            name,
                                                            cellW,
                                                            cellH,
                                                            tileContract);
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
                                            if (chain.getArg(0) instanceof View widgetView) {
                                                if (widgetView instanceof InternalTileFitLayout fit) {
                                                    fit.setCornerRadius(readContainerRadius(result));
                                                }
                                                tintTile(widgetView, chain.getArg(2));
                                                if (widgetView instanceof InternalTileFitLayout) {
                                                    ensurePreviewDimBackground(
                                                            result, chain.getArg(2));
                                                }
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
                                                float radius = readContainerRadius(group);
                                                boolean hasInternal = false;
                                                for (int i = 0; i < group.getChildCount(); i++) {
                                                    View child = group.getChildAt(i);
                                                    if (child instanceof InternalTileFitLayout fit) {
                                                        fit.setCornerRadius(radius);
                                                        hasInternal = true;
                                                    }
                                                    tintTile(child, bgInfo);
                                                }
                                                if (hasInternal) {
                                                    ensurePreviewDimBackground(group, bgInfo);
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

    private static Class<?> resolveTileContent(ClassLoader loader, Class<?> tileIface)
            throws ReflectiveOperationException, IOException {
        Set<Class<?>> matches = new LinkedHashSet<>();
        for (DexSignatures.Body body : DexSignatures.find(loader, Set.of("TileContent"))) {
            Class<?> owner = body.loadOwner(loader);
            if (!owner.isInterface()
                    && !Modifier.isAbstract(owner.getModifiers())
                    && tileIface.isAssignableFrom(owner)) {
                matches.add(owner);
            }
        }
        if (matches.size() != 1) {
            throw new NoSuchMethodException(
                    "Expected unique TileContent, found " + matches.size());
        }
        return matches.iterator().next();
    }

    private static void installPreviewHooks(
            DressroomModule module, HookTransaction hooks, ClassLoader loader) {
        try {
            Class<?> tileIface = Class.forName(I_TILE_CONTENT, false, loader);
            Class<?> tileContentClass = resolveTileContent(loader, tileIface);
            Method getComponentName =
                    NativeContract.method(tileIface, "getComponentName", String.class);
            Method getTargetCellWidth =
                    NativeContract.method(tileIface, "getTargetCellWidth", int.class);
            Method getTargetCellHeight =
                    NativeContract.method(tileIface, "getTargetCellHeight", int.class);

            Method realPreview = null;
            for (Method m : tileContentClass.getDeclaredMethods()) {
                if (m.isBridge()
                        || Modifier.isStatic(m.getModifiers())
                        || !m.getName().equals("getRealPreview")
                        || m.getReturnType() != View.class) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if ((params.length == 3
                                || (params.length == 4
                                        && params[3].getName().equals(WIDGET_TYPE)))
                        && params[0] == Context.class
                        && params[1] == int.class
                        && params[2] == int.class) {
                    realPreview = m;
                    break;
                }
            }
            if (realPreview != null) {
                hooks.add(
                        module.hook(realPreview)
                                .setId("dressroom-advanced.internal-widget-real-preview-radius")
                                .intercept(
                                        chain -> {
                                            Object self = chain.getThisObject();
                                            if (self != null
                                                    && chain.getArg(2) instanceof Number r
                                                    && r.intValue() > 0) {
                                                String name =
                                                        (String) getComponentName.invoke(self);
                                                if (isInternalTile(name)) {
                                                    previewCornerRadii.put(self, r.intValue());
                                                }
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                module.deoptimize(realPreview);
            }

            for (Method m : tileContentClass.getDeclaredMethods()) {
                if (m.isBridge()
                        || Modifier.isStatic(m.getModifiers())
                        || !m.getName().equals("getPreviewLayout")
                        || m.getReturnType() != View.class) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length < 1 || params[0] != ViewGroup.class) {
                    continue;
                }
                boolean hasWidgetType =
                        params.length >= 2 && params[params.length - 1] != boolean.class;
                boolean hasDarkArg = params.length >= 2 && params[1] == boolean.class;
                hooks.add(
                        module.hook(m)
                                .setId(
                                        "dressroom-advanced.internal-widget-preview-layout-"
                                                + params.length)
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (!(result instanceof View preview)
                                                    || preview instanceof InternalTileFitLayout) {
                                                return result;
                                            }
                                            Object self = chain.getThisObject();
                                            if (self == null) return result;
                                            String name = (String) getComponentName.invoke(self);
                                            if (!isInternalTile(name)) return result;
                                            if (hasWidgetType
                                                    && !isLockscreenWidgetType(
                                                            chain.getArg(params.length - 1))) {
                                                return result;
                                            }
                                            ViewGroup container =
                                                    chain.getArg(0) instanceof ViewGroup vg
                                                            ? vg
                                                            : null;
                                            Context hostCtx =
                                                    container != null
                                                            ? container.getContext()
                                                            : null;
                                            if (hostCtx == null
                                                    || !RuntimeExtras.enabled(hostCtx, KEY)) {
                                                return result;
                                            }
                                            boolean forceDark =
                                                    hasDarkArg
                                                            && Boolean.TRUE.equals(chain.getArg(1));
                                            int cellW =
                                                    ((Number) getTargetCellWidth.invoke(self))
                                                            .intValue();
                                            int cellH =
                                                    ((Number) getTargetCellHeight.invoke(self))
                                                            .intValue();
                                            Context aodCtx = extractAodContext(self);
                                            if (aodCtx == null) aodCtx = preview.getContext();
                                            return wrapPreviewView(
                                                    hostCtx,
                                                    aodCtx,
                                                    preview,
                                                    cellW,
                                                    cellH,
                                                    previewCornerRadii.get(self),
                                                    forceDark);
                                        })
                                ::unhook);
                module.deoptimize(m);
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional internal AOD widget preview hooks unavailable", error);
        }
    }

    private static View wrapPreviewView(
            Context hostCtx,
            Context aodCtx,
            View preview,
            int cellW,
            int cellH,
            Integer cornerRadius,
            boolean forceDark) {
        View rootModule = findRootModule(preview, aodCtx);
        int[] natural = resolveNaturalSize(aodCtx, rootModule, cellW, cellH);
        stripBakedBackground(rootModule);
        int bgColor = previewBackgroundColor(hostCtx, forceDark);
        float radius = cornerRadius != null && cornerRadius > 0 ? cornerRadius.floatValue() : 0f;
        InternalTileFitLayout fit =
                new InternalTileFitLayout(hostCtx, preview, natural[0], natural[1], radius, bgColor);
        fit.setLayoutParams(
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER));
        return fit;
    }

    private static int previewBackgroundColor(Context hostCtx, boolean forceDark) {
        boolean darkMode =
                (hostCtx.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        boolean highContrast = false;
        try {
            String theme =
                    Settings.System.getString(
                            hostCtx.getContentResolver(), "current_sec_active_themepackage");
            highContrast = theme != null && theme.contains("High_contrast_theme");
        } catch (RuntimeException ignored) {
        }
        return previewBackgroundColorForState(darkMode, highContrast, forceDark);
    }

    private static void tintTile(View view, Object backgroundInfo) {
        View target = unwrapTile(view);
        if (target == null || backgroundInfo == null) return;
        TileTintApi api = resolveTintApi(target.getClass());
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
            api.setWhiteWallpaper().invoke(target, whiteWallpaper);
            api.tintColor().invoke(target, clockColor);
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
            Context aodContext,
            String componentName,
            int cellW,
            int cellH,
            TileControllerContract tileContract) {
        try {
            Object controller;
            synchronized (tileControllers) {
                controller = tileControllers.get(aodContext);
                if (controller == null) {
                    controller = tileContract.ctor().newInstance(aodContext);
                    tileControllers.put(aodContext, controller);
                }
            }
            View rawTile = (View) tileContract.createView().invoke(controller, componentName);
            if (rawTile == null) return null;
            View rootModule = findRootModule(rawTile, aodContext);
            int[] natural = resolveNaturalSize(aodContext, rootModule, cellW, cellH);
            stripBakedBackground(rootModule);
            InternalTileFitLayout fit =
                    new InternalTileFitLayout(
                            aodContext, rawTile, natural[0], natural[1], 0f, null);
            fit.setLayoutParams(
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER));
            return fit;
        } catch (Throwable error) {
            DressroomModule.note("Optional internal AOD tile instantiation failed", error);
            return null;
        }
    }

    private static View findRootModule(View root, Context aodCtx) {
        if (root == null) return null;
        int rootId = 0;
        if (aodCtx != null) {
            rootId =
                    aodCtx.getResources()
                            .getIdentifier("common_root_module", "id", aodCtx.getPackageName());
            if (rootId == 0) {
                rootId =
                        aodCtx.getResources()
                                .getIdentifier(
                                        "common_root_module",
                                        "id",
                                        "com.samsung.android.app.aodservice");
            }
        }
        if (rootId == 0 && root.getContext() != null) {
            rootId =
                    root.getContext()
                            .getResources()
                            .getIdentifier(
                                    "common_root_module",
                                    "id",
                                    root.getContext().getPackageName());
        }
        if (rootId != 0) {
            View found = root.findViewById(rootId);
            if (found != null) return found;
        }
        View customBg = findByClassName(root, CUSTOM_TILE_BACKGROUND);
        if (customBg != null) return customBg;
        return findFirstSizedChild(root, root);
    }

    private static View findByClassName(View view, String className) {
        if (view == null) return null;
        if (className.equals(view.getClass().getName())) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByClassName(group.getChildAt(i), className);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findFirstSizedChild(View view, View root) {
        if (view == null) return null;
        if (view != root) {
            ViewGroup.LayoutParams lp = view.getLayoutParams();
            if (lp != null && lp.width > 0 && lp.height > 0) return view;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findFirstSizedChild(group.getChildAt(i), root);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void stripBakedBackground(View rootModule) {
        if (rootModule == null) return;
        rootModule.setBackground(null);
        if (CUSTOM_TILE_BACKGROUND.equals(rootModule.getClass().getName())) {
            rootModule.setWillNotDraw(true);
        }
    }

    private static int[] resolveNaturalSize(
            Context aodCtx, View rootModule, int cellW, int cellH) {
        if (rootModule != null && rootModule.getLayoutParams() != null) {
            ViewGroup.LayoutParams lp = rootModule.getLayoutParams();
            if (lp.width > 0 && lp.height > 0) {
                return new int[] {lp.width, lp.height};
            }
        }
        float density =
                aodCtx != null
                        ? aodCtx.getResources().getDisplayMetrics().density
                        : 3f;
        int one = Math.round(DEFAULT_ONE_SIZE_DP * density);
        int two = Math.round(DEFAULT_TWO_SIZE_DP * density);
        if (aodCtx != null) {
            int oneId =
                    aodCtx.getResources()
                            .getIdentifier(
                                    "common_clock_informative_module_one_size",
                                    "dimen",
                                    aodCtx.getPackageName());
            if (oneId == 0) {
                oneId =
                        aodCtx.getResources()
                                .getIdentifier(
                                        "common_clock_informative_module_one_size",
                                        "dimen",
                                        "com.samsung.android.app.aodservice");
            }
            if (oneId != 0) {
                int px = aodCtx.getResources().getDimensionPixelOffset(oneId);
                if (px > 0) one = px;
            }
            int twoId =
                    aodCtx.getResources()
                            .getIdentifier(
                                    "common_clock_informative_module_two_size",
                                    "dimen",
                                    aodCtx.getPackageName());
            if (twoId == 0) {
                twoId =
                        aodCtx.getResources()
                                .getIdentifier(
                                        "common_clock_informative_module_two_size",
                                        "dimen",
                                        "com.samsung.android.app.aodservice");
            }
            if (twoId != 0) {
                int px = aodCtx.getResources().getDimensionPixelOffset(twoId);
                if (px > 0) two = px;
            }
        }
        return new int[] {cellW >= 2 ? two : one, cellH >= 2 ? two : one};
    }

    private static boolean isLockscreenWidgetType(Object widgetType) {
        if (widgetType == null) return false;
        try {
            Object display = Reflect.call(widgetType, "getDisplay");
            return display instanceof Enum<?> e && isLockscreenDisplayName(e.name());
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private static float readContainerRadius(Object container) {
        if (container == null || !HOST_CONTAINER.equals(container.getClass().getName())) return 0f;
        try {
            Object raw = Reflect.field(container, "radius");
            return raw instanceof Number n ? n.floatValue() : 0f;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 0f;
        }
    }

    private static void ensurePreviewDimBackground(Object container, Object bgInfo) {
        if (container == null
                || bgInfo == null
                || !HOST_CONTAINER.equals(container.getClass().getName())
                || !WIDGET_DIM_INFO.equals(bgInfo.getClass().getName())) {
            return;
        }
        try {
            if (!Boolean.TRUE.equals(Reflect.call(bgInfo, "isPreview"))) return;
            int clockColor = ((Number) Reflect.call(bgInfo, "getClockColor")).intValue();
            double brightness =
                    ((Number) Reflect.call(bgInfo, "getWallpaperBrightness")).doubleValue();
            Reflect.call(container, "addDimBackground", clockColor, brightness);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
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
