package dev.denver.dressroomadvanced;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Outline;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Exposes Samsung's built-in internal AOD tiles (Date, Time, Notifications, Battery)
 * in the main lockscreen widget picker and bridges them into SharedAppWidgetFacade.
 */
final class InternalAodWidgets {
    static final String KEY = "internalAodWidgets";
    static final int BATTERY_1X1_ID = 100029;
    static final int DUAL_TIME_2X1_ID = 100030;
    static final int DUAL_TIME_2X2_ID = 100031;
    static final int SYNTHETIC_WIDGET_ID_MIN = 1_800_000_000;
    static final int SYNTHETIC_WIDGET_ID_MAX = 1_899_999_999;
    private static final int SYNTHETIC_WIDGET_ID_SPAN =
            SYNTHETIC_WIDGET_ID_MAX - SYNTHETIC_WIDGET_ID_MIN + 1;
    private static final AtomicInteger syntheticIdCounter =
            new AtomicInteger(
                    (int) (((System.currentTimeMillis() * 131L) ^ System.nanoTime()) & 0x03FFFFFFL));

    private record ExtraTileSpec(
            int id,
            String componentName,
            int cellW,
            int cellH,
            String previewLayoutRes,
            String liveLayoutRes,
            String labelRes,
            String fallbackLabelRes,
            String defaultLabel,
            boolean dualTime) {}

    private static final List<ExtraTileSpec> EXTRA_TILES =
            List.of(
                    new ExtraTileSpec(
                            BATTERY_1X1_ID,
                            "com.samsung.android.app.aodservice/InformativeBattery1x1Tile",
                            1,
                            1,
                            "common_layout_clock_informative_module_battery_1x1_preview",
                            "common_layout_clock_informative_module_battery_1x1",
                            "common_internal_tile_name_battery",
                            null,
                            "Battery",
                            false),
                    new ExtraTileSpec(
                            DUAL_TIME_2X1_ID,
                            "com.samsung.android.app.aodservice/InformativeDualTime2x1Tile",
                            2,
                            1,
                            null,
                            "common_layout_clock_informative_module_dual_time_2x1",
                            "common_internal_tile_name_dual_time",
                            "common_internal_tile_name_time",
                            "Dual clock",
                            true),
                    new ExtraTileSpec(
                            DUAL_TIME_2X2_ID,
                            "com.samsung.android.app.aodservice/InformativeDualTime2x2Tile",
                            2,
                            2,
                            null,
                            "common_layout_clock_informative_module_dual_time_2x2",
                            "common_internal_tile_name_dual_time",
                            "common_internal_tile_name_time",
                            "Dual clock",
                            true));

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
    private static final String GRID_UI_CONTROLLER =
            "com.samsung.android.app.facewidget.complication.ComplicationGridUIController";
    private static final String WIDGET_COLOR_MANAGER =
            "com.samsung.android.app.facewidget.complication.WidgetColorManager";
    static final int REDUCE_TRANSPARENCY_LIGHT_TEXT = 0xFFFAFAFA;
    static final int REDUCE_TRANSPARENCY_DARK_TEXT = 0xFF010102;
    static final double WHITE_WALLPAPER_BRIGHTNESS_THRESHOLD = 70.0d;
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
    private static final Set<ClassLoader> editorCatalogs =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private record CatalogContext(Field repository, Field context) {}
    private static final Map<Class<?>, CatalogContext> catalogContexts =
            new java.util.concurrent.ConcurrentHashMap<>();

    static boolean catalogAvailable(ClassLoader provider) {
        return provider != null && editorCatalogs.contains(provider);
    }

    static boolean hasPickerFilters(List<DexSignatures.Call> calls, String mode) {
        int filters = 0;
        boolean clearsInternal = false;
        for (DexSignatures.Call call : calls) {
            if (call.owner().equals(mode) && call.name().equals("isSubGridModule")
                    && call.parameters().isEmpty() && call.result().equals("Z")) filters++;
            if (filters == 2 && call.name().equals("clear") && call.parameters().isEmpty()
                    && (call.owner().equals("Ljava/util/List;")
                            || call.owner().equals("Ljava/util/ArrayList;"))) clearsInternal = true;
        }
        return filters == 2 && clearsInternal;
    }

    private static boolean enabled(DressroomModule module, Context context) {
        return module.inEditorProcess() ? module.editorExtras.internalWidgetsEnabled(context)
                : RuntimeExtras.enabled(context, KEY);
    }

    static Set<String> registeredTiles(List<DexSignatures.Body> bodies) {
        // Samsung populates the controller's factory map in its Context constructor.
        // The same names also occur in unrelated metadata and cover-screen code.
        Set<String> tiles = new LinkedHashSet<>();
        for (DexSignatures.Body body : bodies) {
            if (!body.name().equals("<init>")
                    || !body.parameters().equals(List.of("Landroid/content/Context;"))) continue;
            for (String component : body.anchors().keySet())
                if (isInternalTile(component)) tiles.add(component);
        }
        return Set.copyOf(tiles);
    }
    private static final Map<Context, Object> tileControllers =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Class<?>, TileTintApi> tintApiCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Integer> previewCornerRadii =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile Context lastContext;
    private static Boolean lastEnabled;
    private static boolean observing;
    private static volatile List<Object> lastDualTimeTiles = Collections.emptyList();

    private InternalAodWidgets() {}

    static boolean includeDualTimeTile(int cellHeight, boolean twoRowAllowed) {
        return cellHeight <= 1 || twoRowAllowed;
    }

    static List<Object> capturedDualTimeTiles(boolean twoRowAllowed) {
        List<Object> current = lastDualTimeTiles;
        if (current.isEmpty()) return Collections.emptyList();
        List<Object> filtered = new ArrayList<>(current.size());
        for (Object tile : current) {
            if (tile == null) continue;
            try {
                Object rawH = Reflect.call(tile, "getTargetCellHeight");
                int h = rawH instanceof Number n ? n.intValue() : 1;
                if (includeDualTimeTile(h, twoRowAllowed)) {
                    filtered.add(tile);
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return filtered;
    }

    static boolean isInternalTile(String componentName) {
        return componentName != null && INTERNAL_COMPONENTS.contains(componentName);
    }

    static int allocateSyntheticWidgetId() {
        return SYNTHETIC_WIDGET_ID_MIN
                + Math.floorMod(syntheticIdCounter.getAndIncrement(), SYNTHETIC_WIDGET_ID_SPAN);
    }

    static boolean isSyntheticWidgetId(int widgetId) {
        return widgetId >= SYNTHETIC_WIDGET_ID_MIN && widgetId <= SYNTHETIC_WIDGET_ID_MAX;
    }

    static boolean shouldSkipWidgetId(int widgetId) {
        return widgetId == Integer.MIN_VALUE || isSyntheticWidgetId(widgetId);
    }

    static int[] filterHostWidgetIds(int[] widgetIds) {
        if (widgetIds == null || widgetIds.length == 0) {
            return widgetIds;
        }
        int keepCount = 0;
        for (int id : widgetIds) {
            if (!shouldSkipWidgetId(id)) {
                keepCount++;
            }
        }
        if (keepCount == widgetIds.length) {
            return widgetIds;
        }
        int[] filtered = new int[keepCount];
        int out = 0;
        for (int id : widgetIds) {
            if (!shouldSkipWidgetId(id)) {
                filtered[out++] = id;
            }
        }
        return filtered;
    }

    static boolean allowSubGridModule(
            boolean lockScreen, boolean internalEnabled, boolean twoRowAllowed, int callIndex) {
        if (!lockScreen || !internalEnabled) return false;
        if (twoRowAllowed) return callIndex >= 0;
        return callIndex >= 1;
    }

    static boolean isWhiteWallpaperValue(Object brightness) {
        if (brightness instanceof Boolean b) return b;
        if (brightness instanceof Number n) {
            return n.doubleValue() > WHITE_WALLPAPER_BRIGHTNESS_THRESHOLD;
        }
        return false;
    }

    static int opaqueWidgetColor(int color) {
        return (color & 0x00FFFFFF) | 0xFF000000;
    }

    static boolean isDarkContentColor(int color) {
        int r = (color >>> 16) & 0xFF;
        int g = (color >>> 8) & 0xFF;
        int b = color & 0xFF;
        return (299 * r + 587 * g + 114 * b) < 128_000;
    }

    static int blendOpaqueRgb(int fromArgb, int toArgb, float t) {
        float clamped = Float.isFinite(t) ? Math.max(0f, Math.min(1f, t)) : 0f;
        int fr = (fromArgb >>> 16) & 0xFF;
        int fg = (fromArgb >>> 8) & 0xFF;
        int fb = fromArgb & 0xFF;
        int tr = (toArgb >>> 16) & 0xFF;
        int tg = (toArgb >>> 8) & 0xFF;
        int tb = toArgb & 0xFF;
        int r = Math.round(fr + (tr - fr) * clamped);
        int g = Math.round(fg + (tg - fg) * clamped);
        int b = Math.round(fb + (tb - fb) * clamped);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static int reduceTransparencyTextColor(boolean whiteWallpaper, float darkAmount) {
        if (whiteWallpaper) return REDUCE_TRANSPARENCY_LIGHT_TEXT;
        return blendOpaqueRgb(
                REDUCE_TRANSPARENCY_DARK_TEXT, REDUCE_TRANSPARENCY_LIGHT_TEXT, darkAmount);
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

    static class InternalTileFitLayout extends FrameLayout {
        private final View content;
        private final int naturalWidth;
        private final int naturalHeight;
        private float cornerRadius;
        private boolean hasRequestedClockColor;
        private int requestedClockColor;
        private boolean hasLastWhiteWallpaper;
        private boolean lastWhiteWallpaper;
        private boolean hasAppliedTint;
        private int appliedTintColor;
        private boolean appliedWhiteWallpaper;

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

        void recordRequestedClockColor(int clockColor) {
            this.requestedClockColor = opaqueWidgetColor(clockColor);
            this.hasRequestedClockColor = true;
        }

        boolean hasRequestedClockColor() {
            return hasRequestedClockColor;
        }

        int requestedClockColor() {
            return requestedClockColor;
        }

        void recordWhiteWallpaper(boolean whiteWallpaper) {
            this.lastWhiteWallpaper = whiteWallpaper;
            this.hasLastWhiteWallpaper = true;
        }

        boolean hasWhiteWallpaper() {
            return hasLastWhiteWallpaper;
        }

        boolean lastWhiteWallpaper() {
            return lastWhiteWallpaper;
        }

        boolean shouldApplyTint(int color, boolean whiteWallpaper) {
            int opaque = opaqueWidgetColor(color);
            return !hasAppliedTint
                    || appliedTintColor != opaque
                    || appliedWhiteWallpaper != whiteWallpaper;
        }

        void markAppliedTint(int color, boolean whiteWallpaper) {
            this.appliedTintColor = opaqueWidgetColor(color);
            this.appliedWhiteWallpaper = whiteWallpaper;
            this.hasAppliedTint = true;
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

    static final class PreviewFitLayout extends InternalTileFitLayout {
        PreviewFitLayout(
                Context context,
                View content,
                int naturalWidth,
                int naturalHeight,
                float cornerRadius,
                Integer backgroundColor) {
            super(context, content, naturalWidth, naturalHeight, cornerRadius, backgroundColor);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            return true;
        }
    }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (loader == null || installed.contains(loader)) return;
        boolean editor = module.inEditorProcess();
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> facadeIface = Class.forName(I_APP_WIDGET_FACADE, false, loader);
            Class<?> widgetInfo = Class.forName(SHARED_WIDGET_INFO, false, loader);
            Class<?> displayType = Class.forName(WIDGET_DISPLAY_TYPE, false, loader);
            // The picker needs tinting immediately. Runtime installs it only when a real
            // internal view is about to leave either Samsung host factory.
            Runnable prepareTint = editor ? null : new Runnable() {
                private boolean ready;

                @Override public synchronized void run() {
                    if (ready) return;
                    try (HookTransaction tint = new HookTransaction()) {
                        installBackgroundTinter(module, tint, loader, widgetInfo, displayType,
                                Class.forName(WIDGET_BACKGROUND_INFO, false, loader));
                        tint.commit();
                        ready = true;
                    } catch (ClassNotFoundException | RuntimeException | LinkageError error) {
                        DressroomModule.note("Optional internal tile colors unavailable", error);
                    }
                }
            };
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
                                                    && enabled(module, aodCtx)) {
                                                return allocateSyntheticWidgetId();
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(enable, module::deoptimize);

            Class<?> tileIface = Class.forName(I_TILE_CONTENT, false, loader);
            Method getTileComp = NativeContract.method(tileIface, "getComponentName", String.class);
            Method enableTile =
                    NativeContract.method(sharedFacade, "enable", int.class, tileIface);
            hooks.add(
                    module.hook(enableTile)
                            .setId("dressroom-advanced.internal-widget-enable-tile")
                            .intercept(
                                    chain -> {
                                        if (chain.getArg(0) != null
                                                && getTileComp.invoke(chain.getArg(0))
                                                        instanceof String name
                                                && isInternalTile(name)) {
                                            Context aodCtx =
                                                    extractAodContext(chain.getThisObject());
                                            observe(aodCtx, editor);
                                            if (aodCtx != null
                                                    && enabled(module, aodCtx)) {
                                                return allocateSyntheticWidgetId();
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(enableTile, module::deoptimize);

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
                                                        && enabled(module, aodCtx)) {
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
                                                            tileContract,
                                                            prepareTint);
                                                }
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(getHostView, module::deoptimize);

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
            HookPreparation.deoptimize(disable, module::deoptimize);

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
            HookPreparation.deoptimize(rebind, module::deoptimize);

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

            Method changeHostIds =
                    NativeContract.method(
                            sharedFacade, "changeHostIds", void.class, int[].class, int.class);
            hooks.add(
                    module.hook(changeHostIds)
                            .setId("dressroom-advanced.internal-widget-change-host-ids")
                            .intercept(
                                    chain -> {
                                        if (chain.getArg(0) instanceof int[] ids) {
                                            int[] filtered = filterHostWidgetIds(ids);
                                            if (filtered != ids) {
                                                if (filtered.length == 0) {
                                                    return null;
                                                }
                                                return chain.proceed(
                                                        new Object[] {filtered, chain.getArg(1)});
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(changeHostIds, module::deoptimize);

            try {
                Method initOption =
                        NativeContract.method(
                                sharedFacade,
                                "sendAppWidgetInitOption",
                                void.class,
                                int.class,
                                int.class);
                hooks.add(
                        module.hook(initOption)
                                .setId("dressroom-advanced.internal-widget-init-option")
                                .intercept(
                                        chain -> {
                                            if (chain.getArg(0) instanceof Number id
                                                    && shouldSkipWidgetId(id.intValue())) {
                                                return null;
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                HookPreparation.deoptimize(initOption, module::deoptimize);
            } catch (NoSuchMethodException ignored) {
            }

            try {
                Method hostListener =
                        NativeContract.method(
                                sharedFacade,
                                "setHostViewListener",
                                void.class,
                                int.class,
                                View.class);
                hooks.add(
                        module.hook(hostListener)
                                .setId("dressroom-advanced.internal-widget-host-listener")
                                .intercept(
                                        chain -> {
                                            if ((chain.getArg(0) instanceof Number id
                                                            && shouldSkipWidgetId(id.intValue()))
                                                    || !(chain.getArg(1)
                                                            instanceof AppWidgetHostView)) {
                                                return null;
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                HookPreparation.deoptimize(hostListener, module::deoptimize);
            } catch (NoSuchMethodException ignored) {
            }

            installProviderHiddenGuard(module, hooks, loader);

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
                    editor,
                    prepareTint);
            if (editor) {
                installBackgroundTinter(module, hooks, loader, widgetInfo, displayType,
                        Class.forName(WIDGET_BACKGROUND_INFO, false, loader));
                installPreviewHooks(module, hooks, loader);
            }
            boolean catalog = installExtraTiles(module, hooks, loader, sharedFacade, tileContract, editor);

            hooks.commit();
            installed.add(loader);
            if (editor && catalog) editorCatalogs.add(loader);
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
            HookPreparation.deoptimize(m, module::deoptimize);
        } catch (NoSuchMethodException ignored) {
        }
    }

    private static void installProviderHiddenGuard(
            DressroomModule module, HookTransaction hooks, ClassLoader loader) {
        try {
            for (DexSignatures.Body body :
                    DexSignatures.find(loader, Set.of("isProviderHidden "))) {
                if (!body.result().equals("Z")
                        || !body.parameters().equals(List.of("I", "Ljava/lang/String;"))) {
                    continue;
                }
                Method hiddenMethod = body.method(loader);
                hooks.add(
                        module.hook(hiddenMethod)
                                .setId("dressroom-advanced.internal-widget-provider-hidden")
                                .intercept(
                                        chain -> {
                                            if ((chain.getArg(0) instanceof Number id
                                                            && isSyntheticWidgetId(id.intValue()))
                                                    || (chain.getArg(1) instanceof String comp
                                                            && isInternalTile(comp))) {
                                                Context aodCtx =
                                                        extractAodContext(chain.getThisObject());
                                                if (aodCtx == null
                                                        || enabled(module, aodCtx)) {
                                                    return false;
                                                }
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                HookPreparation.deoptimize(hiddenMethod, module::deoptimize);
            }
        } catch (ReflectiveOperationException
                | IOException
                | RuntimeException
                | LinkageError ignored) {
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
            boolean editor,
            Runnable prepareTint) {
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
                                                        && enabled(module, aodCtx)) {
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
                                                            tileContract,
                                                            prepareTint);
                                                }
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(matchedAwaitCreator, module::deoptimize);
            HookPreparation.deoptimize(createViewAwait, module::deoptimize);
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
                                                tintTile(widgetView, chain.getArg(2), result);
                                                if (widgetView instanceof InternalTileFitLayout) {
                                                    ensurePreviewDimBackground(
                                                            result, chain.getArg(2));
                                                }
                                            }
                                            return result;
                                        })
                                ::unhook);
                HookPreparation.deoptimize(apply, module::deoptimize);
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
                                                    tintTile(child, bgInfo, group);
                                                }
                                                if (hasInternal) {
                                                    ensurePreviewDimBackground(group, bgInfo);
                                                }
                                            }
                                            return result;
                                        })
                                ::unhook);
                HookPreparation.deoptimize(update, module::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }

            try {
                Class<?> gridCtrl = Class.forName(GRID_UI_CONTROLLER, false, loader);
                Method updateClockColor =
                        NativeContract.method(gridCtrl, "updateClockColor", void.class, int.class);
                hooks.add(
                        module.hook(updateClockColor)
                                .setId("dressroom-advanced.internal-widget-tint-clock-color")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getArg(0) instanceof Integer color
                                                    && chain.getThisObject() != null) {
                                                applyClockColorToGrid(chain.getThisObject(), color);
                                            }
                                            return result;
                                        })
                                ::unhook);
                HookPreparation.deoptimize(updateClockColor, module::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }

            try {
                Class<?> gridCtrl = Class.forName(GRID_UI_CONTROLLER, false, loader);
                for (Method m : gridCtrl.getDeclaredMethods()) {
                    if (m.isSynthetic() || !"reapplyClockColorIfChanged".equals(m.getName())) {
                        continue;
                    }
                    int paramCount = m.getParameterCount();
                    if (paramCount == 0
                            || (paramCount == 1
                                    && (m.getParameterTypes()[0] == int.class
                                            || View.class.isAssignableFrom(
                                                    m.getParameterTypes()[0])))) {
                        hooks.add(
                                module.hook(m)
                                        .setId(
                                                "dressroom-advanced.internal-widget-tint-reapply-clock-color")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getThisObject() != null) {
                                                        handleReapplyClockColor(
                                                                chain.getThisObject(),
                                                                paramCount == 1
                                                                        ? chain.getArg(0)
                                                                        : null);
                                                    }
                                                    return result;
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(m, module::deoptimize);
                    }
                }
            } catch (ClassNotFoundException | RuntimeException ignored) {
            }

            try {
                Class<?> colorManager = Class.forName(WIDGET_COLOR_MANAGER, false, loader);
                Method updateWidgetColor =
                        NativeContract.method(colorManager, "updateWidgetColor", void.class);
                hooks.add(
                        module.hook(updateWidgetColor)
                                .setId("dressroom-advanced.internal-widget-tint-color-manager")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getThisObject() != null) {
                                                try {
                                                    Object colorObj =
                                                            Reflect.field(
                                                                    chain.getThisObject(),
                                                                    "clockColor");
                                                    Object ctrl =
                                                            NativeDependency.member(
                                                                    chain.getThisObject(),
                                                                    "complicationGridUIController",
                                                                    "complicationGridUIControllerProvider");
                                                    if (colorObj instanceof Number colorNum
                                                            && ctrl != null) {
                                                        applyClockColorToGrid(
                                                                ctrl, colorNum.intValue());
                                                    }
                                                } catch (ReflectiveOperationException
                                                        | RuntimeException ignored) {
                                                }
                                            }
                                            return result;
                                        })
                                ::unhook);
                HookPreparation.deoptimize(updateWidgetColor, module::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }

            try {
                Class<?> container = Class.forName(HOST_CONTAINER, false, loader);
                Method updateReduceTransparency =
                        NativeContract.method(
                                container,
                                "updateComplicationContentColorForReduceTransparency",
                                void.class);
                hooks.add(
                        module.hook(updateReduceTransparency)
                                .setId("dressroom-advanced.internal-widget-tint-reduce-transparency")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getThisObject() instanceof View host) {
                                                tintContainerForReduceTransparency(host);
                                            }
                                            return result;
                                        })
                                ::unhook);
                HookPreparation.deoptimize(updateReduceTransparency, module::deoptimize);
                try {
                    HookPreparation.deoptimize(
                            NativeContract.method(
                                    container,
                                    "applyReducedTransparencyBackground",
                                    void.class,
                                    float.class), module::deoptimize);
                } catch (NoSuchMethodException ignored) {
                }
                try {
                    HookPreparation.deoptimize(
                            NativeContract.method(
                                    container,
                                    "setReduceTransparencyEnabled",
                                    void.class,
                                    boolean.class), module::deoptimize);
                } catch (NoSuchMethodException ignored) {
                }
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
                HookPreparation.deoptimize(realPreview, module::deoptimize);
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
                                                    || !enabled(module, hostCtx)) {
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
                HookPreparation.deoptimize(m, module::deoptimize);
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional internal AOD widget preview hooks unavailable", error);
        }
    }

    static View wrapPreviewView(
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
                new PreviewFitLayout(hostCtx, preview, natural[0], natural[1], radius, bgColor);
        fit.setLayoutParams(
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER));
        return fit;
    }

    static int previewBackgroundColor(Context hostCtx, boolean forceDark) {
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

    private static void applyClockColorToGrid(Object gridCtrl, int clockColor) {
        try {
            Reflect.call(
                    gridCtrl,
                    "forEachWidgetView",
                    (java.util.function.Consumer<View>)
                            view -> tintContainerClockColor(view, clockColor));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static void handleReapplyClockColor(Object gridCtrl, Object arg0) {
        try {
            Object rawColor = Reflect.field(gridCtrl, "clockColor");
            if (!(rawColor instanceof Number colorNum)) return;
            int color = colorNum.intValue();
            if (arg0 instanceof View container) {
                tintContainerClockColor(container, color);
            } else {
                int effective = arg0 instanceof Number argNum ? argNum.intValue() : color;
                applyClockColorToGrid(gridCtrl, effective);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static boolean isContainerReduceTransparency(View container) {
        if (container == null) return false;
        try {
            return Boolean.TRUE.equals(Reflect.field(container, "reduceTransparencyEnabled"));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private static float readContainerDarkAmount(View container) {
        if (container == null) return 0f;
        try {
            Object raw = Reflect.field(container, "darkAmount");
            if (raw instanceof Number n) return n.floatValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return 0f;
    }

    private static boolean readContainerWhiteWallpaper(View container, boolean fallback) {
        if (container == null) return fallback;
        try {
            Object white = Reflect.field(container, "localColorWhiteWallpaper");
            if (white instanceof Boolean b) return b;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Object brightness = Reflect.field(container, "lastWallpaperBrightness");
            if (brightness != null) return isWhiteWallpaperValue(brightness);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return fallback;
    }

    private static void tintTileColor(View view, int color, boolean whiteWallpaper) {
        View target = unwrapTile(view);
        if (target == null) return;
        TileTintApi api = resolveTintApi(target.getClass());
        if (api == TileTintApi.NONE) return;
        int opaqueColor = opaqueWidgetColor(color);
        InternalTileFitLayout fit = view instanceof InternalTileFitLayout f ? f : null;
        if (fit != null && !fit.shouldApplyTint(opaqueColor, whiteWallpaper)) return;
        try {
            api.setWhiteWallpaper().invoke(target, whiteWallpaper);
            api.tintColor().invoke(target, opaqueColor);
            if (fit != null) {
                fit.markAppliedTint(opaqueColor, whiteWallpaper);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static void tintContainerClockColor(View container, int clockColor) {
        if (container instanceof InternalTileFitLayout fit) {
            applyTileClockColor(container, fit, clockColor);
        } else if (container instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (group.getChildAt(i) instanceof InternalTileFitLayout fit)
                    applyTileClockColor(container, fit, clockColor);
            }
        }
    }

    private static void applyTileClockColor(
            View container, InternalTileFitLayout fit, int clockColor) {
        int opaque = opaqueWidgetColor(clockColor);
        fit.recordRequestedClockColor(opaque);
        boolean white = readContainerWhiteWallpaper(container,
                fit.hasWhiteWallpaper() ? fit.lastWhiteWallpaper() : isDarkContentColor(opaque));
        int target = isContainerReduceTransparency(container)
                ? reduceTransparencyTextColor(white, readContainerDarkAmount(container)) : opaque;
        tintTileColor(fit, target, white);
    }

    private static void tintContainerForReduceTransparency(View container) {
        if (!(container instanceof ViewGroup group)) return;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!(child instanceof InternalTileFitLayout fit)) continue;
            boolean reduceTransparency = isContainerReduceTransparency(container);
            float darkAmount = reduceTransparency ? readContainerDarkAmount(container) : 0f;
            if (!fit.hasRequestedClockColor()) {
                try {
                    Object lastColor = Reflect.field(container, "lastClockColor");
                    if (lastColor instanceof Number n) {
                        fit.recordRequestedClockColor(n.intValue());
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                }
            }
            boolean fallbackWhite =
                    fit.hasWhiteWallpaper()
                            ? fit.lastWhiteWallpaper()
                            : (fit.hasRequestedClockColor()
                                    && isDarkContentColor(fit.requestedClockColor()));
            boolean whiteWallpaper = readContainerWhiteWallpaper(container, fallbackWhite);
            if (reduceTransparency) {
                tintTileColor(
                        fit,
                        reduceTransparencyTextColor(whiteWallpaper, darkAmount),
                        whiteWallpaper);
            } else if (fit.hasRequestedClockColor()) {
                tintTileColor(fit, fit.requestedClockColor(), whiteWallpaper);
            }
        }
    }

    private static void tintTile(View view, Object backgroundInfo, Object containerObj) {
        View target = unwrapTile(view);
        if (target == null || backgroundInfo == null) return;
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
        if (view instanceof InternalTileFitLayout fit) {
            fit.recordRequestedClockColor(clockColor);
            fit.recordWhiteWallpaper(whiteWallpaper);
        }
        View container = containerObj instanceof View cv ? cv : null;
        if (container != null && isContainerReduceTransparency(container)) {
            boolean effectiveWhite = readContainerWhiteWallpaper(container, whiteWallpaper);
            tintTileColor(
                    view,
                    reduceTransparencyTextColor(effectiveWhite, readContainerDarkAmount(container)),
                    effectiveWhite);
            return;
        }
        tintTileColor(view, opaqueWidgetColor(clockColor), whiteWallpaper);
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
            TileControllerContract tileContract,
            Runnable prepareTint) {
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
            if (prepareTint != null) prepareTint.run();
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

    private static boolean installExtraTiles(
            DressroomModule module,
            HookTransaction hooks,
            ClassLoader loader,
            Class<?> sharedFacade,
            TileControllerContract tileContract,
            boolean editor) {
        try {
            Class<?> tileIface = Class.forName(I_TILE_CONTENT, false, loader);
            Method getWidgetList = NativeContract.method(sharedFacade, "getWidgetList", List.class);
            bindCatalogContext(sharedFacade, getWidgetList);
            Method getTileComp = NativeContract.method(tileIface, "getComponentName", String.class);
            Set<String> registered = editor
                    ? registeredTiles(DexSignatures.findInClass(
                            tileContract.ctor().getDeclaringClass(), INTERNAL_COMPONENTS))
                    : INTERNAL_COMPONENTS;
            if (registered.isEmpty()) return false;
            hooks.add(
                    module.hook(getWidgetList)
                            .setId("dressroom-advanced.internal-widget-extra-list")
                            .intercept(
                                    chain -> {
                                        Object raw = chain.proceed();
                                        if (!(raw instanceof List<?> list)) return raw;
                                        Context aodCtx = extractAodContext(chain.getThisObject());
                                        observe(aodCtx, editor);
                                        if (editor && installed.contains(loader)) {
                                            if (aodCtx == null) editorCatalogs.remove(loader);
                                            else editorCatalogs.add(loader);
                                        }
                                        if (aodCtx == null || !enabled(module, aodCtx)) {
                                            lastDualTimeTiles = Collections.emptyList();
                                            return raw;
                                        }
                                        Set<String> existing = new LinkedHashSet<>();
                                        List<Object> dualTiles = new ArrayList<>(2);
                                        for (Object item : list) {
                                            if (item == null) continue;
                                            Object compObj = getTileComp.invoke(item);
                                            if (compObj instanceof String comp) {
                                                existing.add(comp);
                                                if (comp.contains("InformativeDualTime")) {
                                                    dualTiles.add(item);
                                                }
                                            }
                                        }
                                        List<Object> out = new ArrayList<>(list);
                                        for (ExtraTileSpec spec : EXTRA_TILES) {
                                            if (!registered.contains(spec.componentName())) continue;
                                            if (existing.contains(spec.componentName())) continue;
                                            Object proxy =
                                                    createExtraTileProxy(
                                                            tileIface,
                                                            aodCtx,
                                                            spec,
                                                            tileContract);
                                            out.add(proxy);
                                            if (spec.dualTime()) {
                                                dualTiles.add(proxy);
                                            }
                                        }
                                        lastDualTimeTiles =
                                                dualTiles.isEmpty()
                                                        ? Collections.emptyList()
                                                        : Collections.unmodifiableList(dualTiles);
                                        return out;
                                    })
                            ::unhook);
            HookPreparation.deoptimize(getWidgetList, module::deoptimize);
            return true;
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional extra internal AOD tiles unavailable", error);
            return false;
        }
    }

    private static Object createExtraTileProxy(
            Class<?> tileIface,
            Context aodCtx,
            ExtraTileSpec spec,
            TileControllerContract tileContract) {
        String label = resolveExtraTileLabel(aodCtx, spec);
        return Proxy.newProxyInstance(
                tileIface.getClassLoader(),
                new Class<?>[] {tileIface},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (name) {
                            case "equals" -> proxy == (args != null && args.length > 0 ? args[0] : null);
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> "InternalTileProxy(" + spec.componentName() + ")";
                            default -> null;
                        };
                    }
                    return switch (name) {
                        case "getId" -> spec.id();
                        case "getWidgetId" -> Integer.MIN_VALUE;
                        case "getComponentName" -> spec.componentName();
                        case "getParentComponentName", "getConfigureDisplay", "getConfigureActivity" -> "";
                        case "getContentPackageName" -> "com.samsung.android.app.aodservice";
                        case "getTile", "getDescription" -> label;
                        case "getTargetCellWidth" -> spec.cellW();
                        case "getTargetCellHeight" -> spec.cellH();
                        case "getTileType" -> 0;
                        case "getLoadingPreviewLayoutId", "getSettingPreviewImgId", "getInitialLayoutId" -> 0;
                        case "isAllowedWidget" -> true;
                        case "isMultipleChildItem", "isSecureItem", "isSendVisibilityCallbackItem",
                                "isFullScreenFrontSubDisplayWidget", "isSemConfigure",
                                "isSupportConfigActivitySize" -> false;
                        case "getRealPreview" -> {
                            if (args != null && args.length >= 3 && args[2] instanceof Number r && r.intValue() > 0) {
                                previewCornerRadii.put(proxy, r.intValue());
                            }
                            yield null;
                        }
                        case "getPreviewLayout" -> renderExtraTilePreview(
                                proxy, aodCtx, spec, tileContract, args);
                        default -> defaultReturnValue(method.getReturnType());
                    };
                });
    }

    private static View renderExtraTilePreview(
            Object proxy,
            Context aodCtx,
            ExtraTileSpec spec,
            TileControllerContract tileContract,
            Object[] args) {
        ViewGroup container =
                args != null && args.length > 0 && args[0] instanceof ViewGroup vg ? vg : null;
        Context hostCtx = container != null ? container.getContext() : aodCtx;
        boolean forceDark = args != null && args.length >= 2 && args[1] instanceof Boolean b && b;
        boolean darkPreview = previewBackgroundColor(hostCtx, forceDark) == PREVIEW_BG_DARK;
        View view = null;
        if (spec.previewLayoutRes() != null) {
            int layoutId =
                    aodCtx.getResources()
                            .getIdentifier(
                                    spec.previewLayoutRes(),
                                    "layout",
                                    "com.samsung.android.app.aodservice");
            if (layoutId == 0) {
                layoutId =
                        aodCtx.getResources()
                                .getIdentifier(spec.previewLayoutRes(), "layout", aodCtx.getPackageName());
            }
            if (layoutId != 0) {
                try {
                    view = LayoutInflater.from(aodCtx).inflate(layoutId, null, false);
                } catch (Throwable ignored) {
                }
            }
        }
        if (view == null) {
            try {
                Object controller;
                synchronized (tileControllers) {
                    controller = tileControllers.get(aodCtx);
                    if (controller == null) {
                        controller = tileContract.ctor().newInstance(aodCtx);
                        tileControllers.put(aodCtx, controller);
                    }
                }
                Object raw = tileContract.createView().invoke(controller, spec.componentName());
                if (raw instanceof View v) {
                    view = v;
                    TileTintApi tintApi = resolveTintApi(v.getClass());
                    if (tintApi != TileTintApi.NONE) {
                        tintApi.setWhiteWallpaper().invoke(v, !darkPreview);
                        tintApi.tintColor().invoke(v, darkPreview ? 0xFFFFFFFF : 0xFF252525);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (view == null && spec.liveLayoutRes() != null) {
            int layoutId =
                    aodCtx.getResources()
                            .getIdentifier(
                                    spec.liveLayoutRes(),
                                    "layout",
                                    "com.samsung.android.app.aodservice");
            if (layoutId != 0) {
                try {
                    view = LayoutInflater.from(aodCtx).inflate(layoutId, null, false);
                } catch (Throwable ignored) {
                }
            }
        }
        if (view == null) return null;
        return wrapPreviewView(
                hostCtx,
                aodCtx,
                view,
                spec.cellW(),
                spec.cellH(),
                previewCornerRadii.get(proxy),
                forceDark);
    }

    private static String resolveExtraTileLabel(Context aodCtx, ExtraTileSpec spec) {
        for (String resName : new String[] {spec.labelRes(), spec.fallbackLabelRes()}) {
            if (resName == null) continue;
            int id =
                    aodCtx.getResources()
                            .getIdentifier(resName, "string", "com.samsung.android.app.aodservice");
            if (id == 0) {
                id = aodCtx.getResources().getIdentifier(resName, "string", aodCtx.getPackageName());
            }
            if (id != 0) {
                try {
                    String s = aodCtx.getResources().getString(id);
                    if (s != null && !s.isEmpty()) return s;
                } catch (RuntimeException ignored) {
                }
            }
        }
        return spec.defaultLabel();
    }

    private static Object defaultReturnValue(Class<?> returnType) {
        if (returnType == boolean.class) return false;
        if (returnType == int.class) return 0;
        if (returnType == long.class) return 0L;
        if (returnType == float.class) return 0f;
        if (returnType == double.class) return 0d;
        if (returnType == String.class) return "";
        return null;
    }

    // On 8.0 the facade delegates getWidgetList to a repository holding the Context.
    // Bind once, and only follow a unique repository read by that exact method.
    private static void bindCatalogContext(Class<?> facade, Method list) {
        try {
            for (Field field : facade.getDeclaredFields())
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() == Context.class)
                    return;
            var reads = DexSignatures.body(list).reads();
            String owner = DexSignatures.descriptor(facade);
            Set<CatalogContext> paths = new LinkedHashSet<>();
            for (var read : reads) {
                var member = read.field();
                if (!owner.equals(member.owner())
                        || reads.stream().noneMatch(r -> r.field().owner().equals(member.type())))
                    continue;
                Field repository = member.field(facade.getClassLoader());
                for (Field field : repository.getType().getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType() != Context.class)
                        continue;
                    field.setAccessible(true);
                    paths.add(new CatalogContext(repository, field));
                }
            }
            if (paths.size() == 1) catalogContexts.put(facade, paths.iterator().next());
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError unavailable) {
            DressroomModule.note("Optional widget catalog context unavailable", unavailable);
        }
    }

    static Context extractAodContext(Object owner) {
        if (owner == null) return null;
        CatalogContext path = catalogContexts.get(owner.getClass());
        if (path != null) {
            try {
                Object repository = path.repository().get(owner);
                if (repository != null && path.context().get(repository) instanceof Context ctx)
                    return ctx;
            } catch (IllegalAccessException | RuntimeException ignored) {
                // Continue with direct and supplier-backed providers.
            }
        }
        Context direct = Reflect.firstInstance(owner, Context.class);
        if (direct != null) return direct;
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
