package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unlocks all installed Samsung and third-party AppWidgets in the lockscreen widget picker,
 * preserves colorful widget artwork, fixes non-standard span sizing, supplies complete options
 * bundles, and supports click-to-configure across One UI 8.0, 8.5, 9.0, and 9.5.
 */
final class AllLockscreenWidgets {
    static final String KEY = "allLockscreenWidgets";
    static final int PROXY_ID_BASE = 50000;
    static final int PROXY_ID_LIMIT = 99999;

    enum WidgetStyle {
        NATIVE_MONOTONE,
        SAMSUNG_COLORFUL,
        STANDARD_ANDROID
    }

    private static final int HOST_HOME = 1;
    private static final int HOST_LOCK_AND_AOD = 2;
    private static final int HOST_ALL = 0x37;
    private static final int MONOTONE_STYLE = 2;
    private static final int WIDGET_FEATURE_HIDE_FROM_PICKER = 2;
    private static final int CATEGORY_KEYGUARD_COMPLICATION = 8192;
    private static final int[] EXTRA_PROVIDER_CATEGORIES = {8192, 2048, 4096, 512, 2, 1};
    private static final int[] SEM_SIZE_BITS = {1, 2, 4, 8, 16, 32};

    private static final String I_APP_WIDGET_FACADE =
            "com.samsung.android.clockpack.plugins.appwidget.IAppWidgetFacade";
    private static final String I_TILE_CONTENT =
            "com.samsung.android.clockpack.plugins.tile.ITileContent";
    private static final String SHARED_WIDGET_INFO =
            "com.samsung.android.clockpack.plugins.appwidget.SharedWidgetInfo";
    private static final String WIDGET_FACTORY =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetFactory";
    private static final String BACKGROUND_DECORATOR =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetBackgroundDecorator";
    private static final String WIDGET_DIM_INFO =
            "com.samsung.android.clockpack.plugins.briefwidget.WidgetDimInfo";
    private static final String WIDGET_SIZE_SPEC =
            "com.samsung.android.app.facewidget.complication.WidgetSizeSpec";

    private static final Set<ClassLoader> installed =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Object> proxyTiles =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Map<Object, Integer> previewCornerRadii =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Integer, String> proxyComponentsById = new ConcurrentHashMap<>();
    private static final AtomicBoolean platformHooksInstalled = new AtomicBoolean(false);
    static final ThreadLocal<AppWidgetHostView> activeSizingHost = new ThreadLocal<>();
    private static final ThreadLocal<AppWidgetHostView> recentHostView = new ThreadLocal<>();

    private static volatile Context lastContext;
    private static Boolean lastEnabled;
    private static boolean observing;
    private static final Set<ClassLoader> deferred = Collections.newSetFromMap(new WeakHashMap<>());

    private static Field colorfulBundleField;
    private static Field monotoneBundleField;
    private static Field legacyBundleField;
    private static Field semConfigureField;
    private static Field targetCellWidthField;
    private static Field targetCellHeightField;
    private static Field previewLayoutField;
    private static volatile boolean providerFieldsResolved;

    private AllLockscreenWidgets() {}

    // --- Pure JVM-testable contracts ---

    static int parseHexBitmask(String raw) {
        if (raw == null) return 0;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return 0;
        if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
            trimmed = trimmed.substring(2);
        }
        if (trimmed.isEmpty()) return 0;
        try {
            return Integer.parseInt(trimmed, 16);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static int parseResourceId(String raw) {
        if (raw == null) return 0;
        String trimmed = raw.trim();
        if (trimmed.startsWith("@")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty()) return 0;
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static List<int[]> spansFromWidgetSizeMask(int mask) {
        List<int[]> spans = new ArrayList<>();
        if ((mask & 1) != 0) spans.add(new int[] {1, 1});
        if ((mask & 2) != 0) spans.add(new int[] {2, 1});
        if ((mask & 4) != 0) spans.add(new int[] {4, 1});
        if ((mask & 8) != 0) spans.add(new int[] {2, 2});
        if ((mask & 16) != 0) spans.add(new int[] {4, 2});
        if ((mask & 32) != 0) spans.add(new int[] {4, 4});
        return spans;
    }

    static int spanToSemWidgetSize(int cellW, int cellH) {
        if (cellW == 1 && cellH == 1) return 1;
        if (cellW == 2 && cellH == 1) return 2;
        if ((cellW == 3 || cellW == 4) && cellH == 1) return 4;
        if (cellW == 2 && cellH == 2) return 8;
        if ((cellW == 3 || cellW == 4) && cellH == 2) return 16;
        if (cellW == 4 && (cellH == 3 || cellH == 4)) return 32;
        if (cellH <= 1) {
            return cellW <= 1 ? 1 : (cellW == 2 ? 2 : 4);
        }
        if (cellW <= 2) return 8;
        return cellH <= 2 ? 16 : 32;
    }

    static String layoutKeyForSize(boolean preview, int sizeBit) {
        String suffix =
                switch (sizeBit) {
                    case 1 -> "Tiny";
                    case 2 -> "Small";
                    case 4 -> "WideSmall";
                    case 8 -> "Medium";
                    case 16 -> "Large";
                    case 32 -> "ExtraLarge";
                    default -> null;
                };
        if (suffix == null) return null;
        return (preview ? "previewLayout" : "initialLayout") + suffix;
    }

    static List<int[]> deriveAndroidSpans(
            int targetCellW,
            int targetCellH,
            int minWidthDp,
            int minHeightDp,
            int resizeMode,
            int minResizeWidthDp,
            int minResizeHeightDp) {
        int w;
        int h;
        if (targetCellW > 0 && targetCellH > 0) {
            w = clamp(targetCellW, 1, 4);
            h = clamp(targetCellH, 1, 4);
        } else {
            w = clamp((int) Math.ceil((Math.max(0, minWidthDp) + 30f) / 70f), 1, 4);
            h = clamp((int) Math.ceil((Math.max(0, minHeightDp) + 30f) / 70f), 1, 4);
        }
        List<int[]> spans = new ArrayList<>(2);
        boolean resizeVertical = (resizeMode & AppWidgetProviderInfo.RESIZE_VERTICAL) != 0;
        if (h > 1 && resizeVertical && minResizeHeightDp > 0 && minResizeHeightDp <= 80) {
            spans.add(new int[] {w, 1});
        }
        spans.add(new int[] {w, h});
        return spans;
    }

    static WidgetStyle classifyWidgetStyle(
            boolean hasMonotoneBundle,
            int monotoneTargetHost,
            int monotoneSizeMask,
            boolean hasColorfulBundle,
            int colorfulSizeMask,
            boolean hasLegacyBundle,
            int legacyStyle,
            int legacyTargetHost,
            int widgetCategory,
            int cellW,
            int cellH) {
        int effectiveMonoHost = monotoneTargetHost == 0 ? HOST_ALL : monotoneTargetHost;
        int sizeBit = exactSizeBit(cellW, cellH);
        if (hasMonotoneBundle && (effectiveMonoHost & HOST_LOCK_AND_AOD) != 0) {
            if (sizeBit == 0 || monotoneSizeMask == 0 || (monotoneSizeMask & sizeBit) != 0) {
                return WidgetStyle.NATIVE_MONOTONE;
            }
            if (hasColorfulBundle && (colorfulSizeMask & sizeBit) != 0) {
                return WidgetStyle.SAMSUNG_COLORFUL;
            }
            return WidgetStyle.NATIVE_MONOTONE;
        }
        int effectiveLegacyHost = legacyTargetHost == 0 ? HOST_ALL : legacyTargetHost;
        if (hasLegacyBundle
                && (legacyStyle & MONOTONE_STYLE) != 0
                && (effectiveLegacyHost & HOST_LOCK_AND_AOD) != 0) {
            return WidgetStyle.NATIVE_MONOTONE;
        }
        if (!hasColorfulBundle && (widgetCategory & CATEGORY_KEYGUARD_COMPLICATION) != 0) {
            return WidgetStyle.NATIVE_MONOTONE;
        }
        if (hasColorfulBundle) {
            return WidgetStyle.SAMSUNG_COLORFUL;
        }
        return WidgetStyle.STANDARD_ANDROID;
    }

    static int bestCategoryForUnlocked(int widgetCategory) {
        if ((widgetCategory & HOST_HOME) != 0) return HOST_HOME;
        if ((widgetCategory & 2) != 0) return 2;
        return widgetCategory != 0 ? widgetCategory : HOST_HOME;
    }

    static boolean isStandardMonotoneSpan(int cellW, int cellH) {
        return (cellW == 1 && cellH == 1)
                || (cellW == 2 && cellH == 1)
                || (cellW == 2 && cellH == 2)
                || (cellW == 4 && cellH == 2);
    }

    static float[] computeUnlockedSizeSpec(
            int viewW, int viewH, float minTargetWpx, float minTargetHpx) {
        if (viewW <= 0 || viewH <= 0) {
            return new float[] {Math.max(1f, viewW), Math.max(1f, viewH), 1f, 1f};
        }
        float ratioW =
                (Float.isFinite(minTargetWpx) && minTargetWpx > 0f)
                        ? Math.max(1f, minTargetWpx / viewW)
                        : 1f;
        float ratioH =
                (Float.isFinite(minTargetHpx) && minTargetHpx > 0f)
                        ? Math.max(1f, minTargetHpx / viewH)
                        : 1f;
        float scaleUp = Math.min(2.5f, Math.max(ratioW, ratioH));
        float scale = 1f / scaleUp;
        return new float[] {viewW * scaleUp, viewH * scaleUp, scale, scale};
    }

    static float[] computeNonStandardMonotoneSizeSpec(
            int cellW, int cellH, int viewW, int viewH, float density) {
        int w = Math.max(1, cellW);
        int h = Math.max(1, cellH);
        float d = (Float.isFinite(density) && density > 0f) ? density : 3f;
        float targetW = ((w - 1) * 20 + w * 45) * d;
        float targetH = ((h - 1) * 20 + h * 45) * d;
        return computeUnlockedSizeSpec(viewW, viewH, targetW, targetH);
    }

    static int pickerSpanSize(int[] itemWidths, int position) {
        if (itemWidths == null || position < 0 || position >= itemWidths.length) return 3;
        int w = itemWidths[position];
        if (w >= 3) return 6;
        int bucket = w <= 1 ? 1 : 2;
        int runStart = position;
        while (runStart > 0) {
            int prev = itemWidths[runStart - 1];
            if (prev >= 3) break;
            int prevBucket = prev <= 1 ? 1 : 2;
            if (prevBucket != bucket) break;
            runStart--;
        }
        int runEnd = position + 1;
        while (runEnd < itemWidths.length) {
            int next = itemWidths[runEnd];
            if (next >= 3) break;
            int nextBucket = next <= 1 ? 1 : 2;
            if (nextBucket != bucket) break;
            runEnd++;
        }
        int runLen = runEnd - runStart;
        int idx = position - runStart;
        if (bucket == 1) {
            int rem = runLen % 3;
            if (rem == 0) rem = 3;
            if (idx < runLen - rem) return 2;
            return 6 / rem;
        }
        int rem = runLen % 2;
        if (rem == 0) rem = 2;
        if (idx < runLen - rem) return 3;
        return 6 / rem;
    }

    static int nextProxyId(Set<Integer> usedIds, int cursor) {
        for (int candidate = Math.max(PROXY_ID_BASE, cursor);
                candidate <= PROXY_ID_LIMIT;
                candidate++) {
            if (usedIds == null || !usedIds.contains(candidate)) {
                return candidate;
            }
        }
        return -1;
    }

    private static int exactSizeBit(int cellW, int cellH) {
        if (cellW == 1 && cellH == 1) return 1;
        if (cellW == 2 && cellH == 1) return 2;
        if (cellW == 4 && cellH == 1) return 4;
        if (cellW == 2 && cellH == 2) return 8;
        if (cellW == 4 && cellH == 2) return 16;
        if (cellW == 4 && cellH == 4) return 32;
        return 0;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    // --- Runtime / Editor hook installation ---

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (loader == null) return;
        if (installed.contains(loader)) {
            if (!platformHooksInstalled.get()) installPlatformHooks(module);
            return;
        }
        boolean editor = module.inEditorProcess();
        if (!editor) {
            if (!observing) {
                RuntimeExtras.listen(() -> onExtrasChanged(module));
                observing = true;
            }
            Boolean enabled = RuntimeExtras.observedFlag(KEY);
            if (shouldDefer(editor, enabled)) {
                if (deferred.add(loader))
                    android.util.Log.i(DressroomModule.TAG, "All lockscreen widgets deferred");
                lastEnabled = false;
                return;
            }
        }
        installNow(module, loader, editor);
    }

    static boolean shouldDefer(boolean editor, Boolean enabled) {
        return !editor && Boolean.FALSE.equals(enabled);
    }

    private static void installNow(DressroomModule module, ClassLoader loader, boolean editor) {
        installPlatformHooks(module);
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> facadeIface = Class.forName(I_APP_WIDGET_FACADE, false, loader);
            Class<?> tileIface = Class.forName(I_TILE_CONTENT, false, loader);
            Class<?> sharedFacade = resolveSharedFacade(loader, facadeIface);

            installFacadeHooks(module, hooks, loader, sharedFacade, tileIface, editor);
            installColorPreservationHooks(module, hooks, loader);
            installWidgetSizeSpecHooks(module, hooks, loader, editor);

            hooks.commit();
            installed.add(loader);
            deferred.remove(loader);
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional all lockscreen widgets unavailable", error);
        }
    }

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

    private static void installPlatformHooks(DressroomModule module) {
        if (!platformHooksInstalled.compareAndSet(false, true)) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Method updateOptions =
                    AppWidgetManager.class.getDeclaredMethod(
                            "updateAppWidgetOptions", int.class, Bundle.class);
            hooks.add(
                    module.hook(updateOptions)
                            .setId("dressroom-advanced.all-widgets-options")
                            .intercept(
                                    chain -> {
                                        if (!(chain.getThisObject() instanceof AppWidgetManager awm)) {
                                            return chain.proceed();
                                        }
                                        int widgetId =
                                                chain.getArg(0) instanceof Number n
                                                        ? n.intValue()
                                                        : -1;
                                        Bundle options =
                                                chain.getArg(1) instanceof Bundle b ? b : null;
                                        if (widgetId <= 0
                                                || options == null
                                                || InternalAodWidgets.shouldSkipWidgetId(widgetId)) {
                                            return chain.proceed();
                                        }
                                        Context ctx = lastContext;
                                        if (ctx == null) ctx = extractManagerContext(awm);
                                        if (ctx == null || !RuntimeExtras.enabled(ctx, KEY)) {
                                            return chain.proceed();
                                        }
                                        if (!isComplicationOptionsBundle(options)) {
                                            return chain.proceed();
                                        }
                                        AppWidgetProviderInfo info;
                                        try {
                                            info = awm.getAppWidgetInfo(widgetId);
                                        } catch (RuntimeException ignored) {
                                            return chain.proceed();
                                        }
                                        if (info == null) return chain.proceed();
                                        int cellW =
                                                options.getInt(
                                                        "semAppWidgetColumnSpan",
                                                        readTargetCellWidth(info));
                                        int cellH =
                                                options.getInt(
                                                        "semAppWidgetRowSpan",
                                                        readTargetCellHeight(info));
                                        Bundle patched =
                                                patchOptionsBundle(options, info, cellW, cellH);
                                        if (patched != null) {
                                            return chain.proceed(
                                                    new Object[] {widgetId, patched});
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(updateOptions, module::deoptimize);

            Method createView =
                    AppWidgetHost.class.getDeclaredMethod(
                            "createView",
                            Context.class,
                            int.class,
                            AppWidgetProviderInfo.class);
            hooks.add(
                    module.hook(createView)
                            .setId("dressroom-advanced.all-widgets-initial-layout")
                            .intercept(
                                    chain -> {
                                        if (chain.getArg(0) instanceof Context ctx
                                                && chain.getArg(2)
                                                        instanceof AppWidgetProviderInfo info
                                                && info.initialLayout == 0
                                                && RuntimeExtras.enabled(ctx, KEY)) {
                                            int w = readTargetCellWidth(info);
                                            int h = readTargetCellHeight(info);
                                            int fallbackLayout = resolveFallbackInitialLayout(info, w, h);
                                            if (fallbackLayout != 0) {
                                                AppWidgetProviderInfo cloned = info.clone();
                                                cloned.initialLayout = fallbackLayout;
                                                return chain.proceed(
                                                        new Object[] {ctx, chain.getArg(1), cloned});
                                            }
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            HookPreparation.deoptimize(createView, module::deoptimize);

            hooks.commit();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            platformHooksInstalled.set(false);
            DressroomModule.note("Optional platform AppWidget hooks unavailable", error);
        }
    }

    private static void installFacadeHooks(
            DressroomModule module,
            HookTransaction hooks,
            ClassLoader loader,
            Class<?> sharedFacade,
            Class<?> tileIface,
            boolean editor)
            throws ReflectiveOperationException {
        Method getWidgetList = NativeContract.method(sharedFacade, "getWidgetList", List.class);
        Method getTileId = NativeContract.method(tileIface, "getId", int.class);
        Method getTileComp = NativeContract.method(tileIface, "getComponentName", String.class);
        Method getTilePkg = NativeContract.method(tileIface, "getContentPackageName", String.class);
        Method getTileWidth = NativeContract.method(tileIface, "getTargetCellWidth", int.class);
        Method getTileHeight = NativeContract.method(tileIface, "getTargetCellHeight", int.class);
        Method getTileInfo =
                NativeContract.method(
                        tileIface, "getWidgetProviderInfo", AppWidgetProviderInfo.class);

        hooks.add(
                module.hook(getWidgetList)
                        .setId("dressroom-advanced.all-widgets-list")
                        .intercept(
                                chain -> {
                                    Object raw = chain.proceed();
                                    if (!(raw instanceof List<?> nativeList)) return raw;
                                    Context aodCtx =
                                            InternalAodWidgets.extractAodContext(
                                                    chain.getThisObject());
                                    observe(aodCtx, editor);
                                    if (aodCtx == null || !RuntimeExtras.enabled(aodCtx, KEY)) {
                                        return raw;
                                    }
                                    return appendUnlockedWidgets(
                                            aodCtx,
                                            tileIface,
                                            nativeList,
                                            getTileId,
                                            getTileComp,
                                            getTilePkg,
                                            getTileWidth,
                                            getTileHeight,
                                            getTileInfo);
                                })
                        ::unhook);
        HookPreparation.deoptimize(getWidgetList, module::deoptimize);

        Method enableTile = NativeContract.method(sharedFacade, "enable", int.class, tileIface);
        Method enableName = NativeContract.method(sharedFacade, "enable", int.class, String.class);
        hooks.add(
                module.hook(enableTile)
                        .setId("dressroom-advanced.all-widgets-enable")
                        .intercept(
                                chain -> {
                                    Object tile = chain.getArg(0);
                                    if (tile != null && isUnlockedProxy(tile, getTileId)) {
                                        Object rawComp = getTileComp.invoke(tile);
                                        if (rawComp instanceof String comp && !comp.isEmpty()) {
                                            return enableName.invoke(chain.getThisObject(), comp);
                                        }
                                    }
                                    return chain.proceed();
                                })
                        ::unhook);
        HookPreparation.deoptimize(enableTile, module::deoptimize);

        installConfigActivityHook(module, hooks, loader, sharedFacade);
        try {
            Class<?> widgetInfoClass = Class.forName(SHARED_WIDGET_INFO, false, loader);
            Class<?> displayType =
                    Class.forName(
                            "com.samsung.android.clockpack.plugins.briefwidget.WidgetDisplayType",
                            false,
                            loader);
            Method getHostView =
                    NativeContract.method(
                            sharedFacade,
                            "getHostViewByProvider",
                            View.class,
                            widgetInfoClass,
                            displayType);
            hooks.add(
                    module.hook(getHostView)
                            .setId("dressroom-advanced.all-widgets-capture-host")
                            .intercept(
                                    chain -> {
                                        observe(
                                                InternalAodWidgets.extractAodContext(
                                                        chain.getThisObject()),
                                                editor);
                                        Object result = chain.proceed();
                                        if (result instanceof AppWidgetHostView host) {
                                            recentHostView.set(host);
                                        }
                                        return result;
                                    })
                            ::unhook);
            HookPreparation.deoptimize(getHostView, module::deoptimize);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static void installConfigActivityHook(
            DressroomModule module,
            HookTransaction hooks,
            ClassLoader loader,
            Class<?> sharedFacade) {
        try {
            Class<?> widgetInfoClass = Class.forName(SHARED_WIDGET_INFO, false, loader);
            Method getWidgetId = NativeContract.method(widgetInfoClass, "getWidgetId", int.class);
            Method getWidth = NativeContract.method(widgetInfoClass, "getWidth", int.class);
            Method getHeight = NativeContract.method(widgetInfoClass, "getHeight", int.class);
            for (Method method : sharedFacade.getDeclaredMethods()) {
                if (method.isBridge() || Modifier.isStatic(method.getModifiers())) continue;
                if (!method.getName().equals("startConfigActivity")
                        || method.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length < 2
                        || params[0] != Activity.class
                        || params[1] != widgetInfoClass) {
                    continue;
                }
                hooks.add(
                        module.hook(method)
                                .setId("dressroom-advanced.all-widgets-config")
                                .intercept(
                                        chain -> {
                                            if (chain.getArg(0) instanceof Activity activity
                                                    && chain.getArg(1) != null
                                                    && RuntimeExtras.enabled(activity, KEY)) {
                                                Object widgetInfo = chain.getArg(1);
                                                int widgetId =
                                                        ((Number) getWidgetId.invoke(widgetInfo))
                                                                .intValue();
                                                if (InternalAodWidgets.shouldSkipWidgetId(
                                                        widgetId)) {
                                                    return null;
                                                }
                                                int w =
                                                        ((Number) getWidth.invoke(widgetInfo))
                                                                .intValue();
                                                int h =
                                                        ((Number) getHeight.invoke(widgetInfo))
                                                                .intValue();
                                                AppWidgetProviderInfo info =
                                                        widgetId > 0
                                                                ? AppWidgetManager.getInstance(
                                                                                activity)
                                                                        .getAppWidgetInfo(widgetId)
                                                                : null;
                                                if (info != null
                                                        && classifyProvider(info, w, h)
                                                                != WidgetStyle.NATIVE_MONOTONE) {
                                                    ComponentName config =
                                                            resolveConfigureComponent(info);
                                                    if (config != null) {
                                                        Intent intent =
                                                                new Intent(
                                                                        AppWidgetManager
                                                                                .ACTION_APPWIDGET_CONFIGURE);
                                                        intent.putExtra(
                                                                AppWidgetManager
                                                                        .EXTRA_APPWIDGET_ID,
                                                                widgetId);
                                                        intent.addFlags(
                                                                Intent.FLAG_ACTIVITY_NEW_TASK
                                                                        | Intent
                                                                                .FLAG_ACTIVITY_CLEAR_TOP);
                                                        intent.setComponent(config);
                                                        try {
                                                            activity.startActivity(intent);
                                                            return null;
                                                        } catch (RuntimeException ignored) {
                                                        }
                                                    }
                                                }
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                HookPreparation.deoptimize(method, module::deoptimize);
                break;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional widget config hook unavailable", error);
        }
    }

    private static void installColorPreservationHooks(
            DressroomModule module, HookTransaction hooks, ClassLoader loader) {
        try {
            Class<?> decorator = Class.forName(BACKGROUND_DECORATOR, false, loader);
            for (Method method : decorator.getDeclaredMethods()) {
                if (method.isBridge() || Modifier.isStatic(method.getModifiers())) continue;
                String name = method.getName();
                Class<?>[] params = method.getParameterTypes();
                if (method.getReturnType() != void.class || params.length != 2) continue;
                if (name.equals("updateWidgetColor")
                        && View.class.isAssignableFrom(params[0])
                        && params[1] == int.class) {
                    hooks.add(
                            module.hook(method)
                                    .setId("dressroom-advanced.all-widgets-skip-update-color")
                                    .intercept(
                                            chain -> {
                                                if (chain.getArg(0) instanceof AppWidgetHostView h
                                                        && shouldPreserveColors(h)) {
                                                    return null;
                                                }
                                                return chain.proceed();
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(method, module::deoptimize);
                } else if (name.equals("updateWidgetPreviewBgColor")
                        && params[0].getName().equals(WIDGET_DIM_INFO)
                        && View.class.isAssignableFrom(params[1])) {
                    hooks.add(
                            module.hook(method)
                                    .setId("dressroom-advanced.all-widgets-skip-preview-bg")
                                    .intercept(
                                            chain -> {
                                                if (chain.getArg(1) instanceof AppWidgetHostView h
                                                        && shouldPreserveColors(h)) {
                                                    return null;
                                                }
                                                return chain.proceed();
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(method, module::deoptimize);
                }
            }
        } catch (ClassNotFoundException | RuntimeException error) {
            DressroomModule.note("Optional widget background decorator color hooks unavailable", error);
        }

        try {
            Set<String> anchors = Set.of("applyAppWidgetColorFilter", "setAppWidgetColorFilter: color=");
            for (DexSignatures.Body body : DexSignatures.find(loader, anchors)) {
                if (!body.result().equals("V")) continue;
                Method method = body.method(loader);
                Class<?>[] params = method.getParameterTypes();
                boolean isStatic = Modifier.isStatic(method.getModifiers());
                if (body.anchors().containsKey("applyAppWidgetColorFilter")
                        && isStatic
                        && params.length == 2
                        && AppWidgetHostView.class.isAssignableFrom(params[0])
                        && params[1] == int.class) {
                    hooks.add(
                            module.hook(method)
                                    .setId("dressroom-advanced.all-widgets-skip-color-filter")
                                    .intercept(
                                            chain -> {
                                                if (chain.getArg(0) instanceof AppWidgetHostView h
                                                        && shouldPreserveColors(h)) {
                                                    return null;
                                                }
                                                return chain.proceed();
                                            })
                                    ::unhook);
                    HookPreparation.deoptimize(method, module::deoptimize);
                } else if (body.anchors().containsKey("setAppWidgetColorFilter: color=")) {
                    if (!isStatic
                            && AppWidgetHostView.class.isAssignableFrom(method.getDeclaringClass())
                            && params.length >= 1
                            && params[0] == int.class) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.all-widgets-skip-legacy-color-filter")
                                        .intercept(
                                                chain -> {
                                                    if (chain.getThisObject()
                                                                    instanceof AppWidgetHostView h
                                                            && shouldPreserveColors(h)) {
                                                        return null;
                                                    }
                                                    return chain.proceed();
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(method, module::deoptimize);
                    } else if (isStatic
                            && params.length >= 2
                            && AppWidgetHostView.class.isAssignableFrom(params[0])
                            && params[1] == int.class) {
                        hooks.add(
                                module.hook(method)
                                        .setId("dressroom-advanced.all-widgets-skip-static-color-filter")
                                        .intercept(
                                                chain -> {
                                                    if (chain.getArg(0) instanceof AppWidgetHostView h
                                                            && shouldPreserveColors(h)) {
                                                        return null;
                                                    }
                                                    return chain.proceed();
                                                })
                                        ::unhook);
                        HookPreparation.deoptimize(method, module::deoptimize);
                    }
                }
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional low-level AppWidget color filter hook unavailable", error);
        }
    }

    private static void installWidgetSizeSpecHooks(
            DressroomModule module, HookTransaction hooks, ClassLoader loader, boolean editor) {
        try {
            Class<?> factory = Class.forName(WIDGET_FACTORY, false, loader);
            try {
                Method create = WidgetHostSizing.creation(loader);
                hooks.add(
                        module.hook(create)
                                .setId("dressroom-advanced.all-widgets-create-scope")
                                .intercept(
                                        chain -> {
                                            AppWidgetHostView prevRecent = recentHostView.get();
                                            recentHostView.remove();
                                            try {
                                                return chain.proceed();
                                            } finally {
                                                if (prevRecent == null) recentHostView.remove();
                                                else recentHostView.set(prevRecent);
                                            }
                                        })
                                ::unhook);
                HookPreparation.deoptimize(create, module::deoptimize);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
            for (Method method : factory.getDeclaredMethods()) {
                if (method.isBridge()
                        || Modifier.isStatic(method.getModifiers())
                        || !method.getName().equals("decorateHostView")
                        || method.getReturnType() != View.class) {
                    continue;
                }
                int viewIdx = findParamIndex(method.getParameterTypes(), View.class);
                if (viewIdx < 0) continue;
                hooks.add(
                        module.hook(method)
                                .setId("dressroom-advanced.all-widgets-decorate-host")
                                .intercept(
                                        chain -> {
                                            AppWidgetHostView prev = activeSizingHost.get();
                                            Object arg = chain.getArg(viewIdx);
                                            if (arg instanceof AppWidgetHostView host) {
                                                observe(host.getContext(), editor);
                                                activeSizingHost.set(host);
                                            }
                                            try {
                                                return chain.proceed();
                                            } finally {
                                                if (prev == null) activeSizingHost.remove();
                                                else activeSizingHost.set(prev);
                                            }
                                        })
                                ::unhook);
                HookPreparation.deoptimize(method, module::deoptimize);
            }
        } catch (ClassNotFoundException | RuntimeException ignored) {
        }

        try {
            Class<?> specClass = Class.forName(WIDGET_SIZE_SPEC, false, loader);
            Constructor<?> specCtor =
                    specClass.getDeclaredConstructor(
                            float.class, float.class, float.class, float.class);
            specCtor.setAccessible(true);

            try {
                Method staticSpec = OneUi9AodBlur.widgetSizing(loader, specClass);
                hooks.add(
                        module.hook(staticSpec)
                                .setId("dressroom-advanced.all-widgets-size-spec-modern")
                                .intercept(
                                        chain -> {
                                            boolean isPreview =
                                                    Boolean.TRUE.equals(chain.getArg(5));
                                            if (isPreview) return chain.proceed();
                                            if (!(chain.getArg(0) instanceof Context ctx)
                                                    || !RuntimeExtras.enabled(ctx, KEY)) {
                                                return chain.proceed();
                                            }
                                            int cellW = ((Number) chain.getArg(1)).intValue();
                                            int cellH = ((Number) chain.getArg(2)).intValue();
                                            int viewW = ((Number) chain.getArg(3)).intValue();
                                            int viewH = ((Number) chain.getArg(4)).intValue();
                                            AppWidgetHostView host = activeSizingHost.get();
                                            if (host == null) host = recentHostView.get();
                                            if (host != null && shouldPreserveColors(host)) {
                                                float[] minPx =
                                                        resolveMinTargetPx(
                                                                ctx, host.getAppWidgetInfo());
                                                float[] s =
                                                        computeUnlockedSizeSpec(
                                                                viewW, viewH, minPx[0], minPx[1]);
                                                return specCtor.newInstance(
                                                        s[0], s[1], s[2], s[3]);
                                            }
                                            if (!isStandardMonotoneSpan(cellW, cellH)) {
                                                float density =
                                                        ctx.getResources().getDisplayMetrics()
                                                                .density;
                                                float[] s =
                                                        computeNonStandardMonotoneSizeSpec(
                                                                cellW, cellH, viewW, viewH, density);
                                                return specCtor.newInstance(
                                                        s[0], s[1], s[2], s[3]);
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                HookPreparation.deoptimize(staticSpec, module::deoptimize);
                return;
            } catch (ReflectiveOperationException ignored) {
            }

            Class<?> sizeManagerClass = Class.forName(WidgetEngine.SIZE, false, loader);
            Method legacySpec = null;
            for (String candidateName :
                    new String[] {"calculateWidgetSizeSpec", "getWidgetSizeSpec"}) {
                try {
                    legacySpec =
                            NativeContract.method(
                                    sizeManagerClass, candidateName, specClass, int.class, int.class);
                    break;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (legacySpec != null) {
                hooks.add(
                        module.hook(legacySpec)
                                .setId("dressroom-advanced.all-widgets-size-spec-legacy")
                                .intercept(
                                        chain -> {
                                            AppWidgetHostView host = activeSizingHost.get();
                                            if (host == null) host = recentHostView.get();
                                            if (host == null || !shouldPreserveColors(host)) {
                                                return chain.proceed();
                                            }
                                            Context ctx = host.getContext();
                                            if (ctx == null || !RuntimeExtras.enabled(ctx, KEY)) {
                                                return chain.proceed();
                                            }
                                            int cellW = ((Number) chain.getArg(0)).intValue();
                                            int cellH = ((Number) chain.getArg(1)).intValue();
                                            Object manager = chain.getThisObject();
                                            int viewW = measureCellDimension(manager, true, cellW);
                                            int viewH = measureCellDimension(manager, false, cellH);
                                            if (viewW <= 0 || viewH <= 0) return chain.proceed();
                                            float[] minPx =
                                                    resolveMinTargetPx(ctx, host.getAppWidgetInfo());
                                            float[] s =
                                                    computeUnlockedSizeSpec(
                                                            viewW, viewH, minPx[0], minPx[1]);
                                            return specCtor.newInstance(s[0], s[1], s[2], s[3]);
                                        })
                                ::unhook);
                HookPreparation.deoptimize(legacySpec, module::deoptimize);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            DressroomModule.note("Optional unlocked widget sizing spec unavailable", error);
        }
    }

    private static int findParamIndex(Class<?>[] params, Class<?> target) {
        for (int i = 0; i < params.length; i++) {
            if (params[i] == target) return i;
        }
        return -1;
    }

    private static int measureCellDimension(Object sizeManager, boolean width, int cells) {
        if (sizeManager == null) return 0;
        try {
            Object raw = Reflect.call(sizeManager, "unitSize", cells);
            if (raw instanceof Number n && n.intValue() > 0) return n.intValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            Object raw =
                    Reflect.call(sizeManager, width ? "widgetWidth" : "widgetHeight", cells);
            if (raw instanceof Number n && n.intValue() > 0) return n.intValue();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return 0;
    }

    private static float[] resolveMinTargetPx(Context ctx, AppWidgetProviderInfo info) {
        if (ctx == null || info == null) return new float[] {0f, 0f};
        float density = ctx.getResources().getDisplayMetrics().density;
        if (!Float.isFinite(density) || density <= 0f) density = 3f;
        float minWdp = 0f;
        float minHdp = 0f;
        if (info.resizeMode != AppWidgetProviderInfo.RESIZE_NONE) {
            if (info.minResizeWidth > 0 && info.minResizeWidth < 600) {
                minWdp = info.minResizeWidth;
            }
            if (info.minResizeHeight > 0 && info.minResizeHeight < 600) {
                minHdp = info.minResizeHeight;
            }
        } else {
            if (info.minWidth > 0) minWdp = Math.min(400, info.minWidth);
            if (info.minHeight > 0) minHdp = Math.min(400, info.minHeight);
        }
        return new float[] {minWdp * density, minHdp * density};
    }

    // --- Widget list injection & preview rendering ---

    private static List<Object> appendUnlockedWidgets(
            Context aodCtx,
            Class<?> tileIface,
            List<?> nativeList,
            Method getTileId,
            Method getTileComp,
            Method getTilePkg,
            Method getTileWidth,
            Method getTileHeight,
            Method getTileInfo)
            throws ReflectiveOperationException {
        Set<Integer> usedIds = new LinkedHashSet<>();
        Set<String> visibleNativeKeys = new LinkedHashSet<>();
        for (Object item : nativeList) {
            if (item == null) continue;
            if (getTileId.invoke(item) instanceof Number idNum) {
                usedIds.add(idNum.intValue());
            }
            String comp = getTileComp.invoke(item) instanceof String s ? s : null;
            if (comp == null || comp.isEmpty()) continue;
            int w = getTileWidth.invoke(item) instanceof Number wn ? wn.intValue() : 1;
            int h = getTileHeight.invoke(item) instanceof Number hn ? hn.intValue() : 1;
            String pkg = getTilePkg.invoke(item) instanceof String ps ? ps : "";
            AppWidgetProviderInfo info =
                    getTileInfo.invoke(item) instanceof AppWidgetProviderInfo pi ? pi : null;
            boolean isInternal = "com.samsung.android.app.aodservice".equals(pkg);
            boolean visibleInPicker =
                    isInternal
                            || (info != null
                                    && (info.widgetFeatures & WIDGET_FEATURE_HIDE_FROM_PICKER)
                                            == 0);
            if (visibleInPicker) {
                visibleNativeKeys.add(comp + "|" + w + "x" + h);
            }
        }

        List<AppWidgetProviderInfo> providers = queryAllProviders(aodCtx);
        if (providers.isEmpty()) {
            @SuppressWarnings("unchecked")
            List<Object> unchanged = (List<Object>) nativeList;
            return unchanged;
        }

        List<Object> out = new ArrayList<>(nativeList);
        int idCursor = PROXY_ID_BASE;
        for (AppWidgetProviderInfo info : providers) {
            if (info == null || info.provider == null) continue;
            String pkg = info.provider.getPackageName();
            if ("com.samsung.android.app.aodservice".equals(pkg)) continue;

            List<int[]> spans = extractProviderSpans(info);
            String comp = info.provider.flattenToString();
            for (int[] span : spans) {
                int cellW = span[0];
                int cellH = span[1];
                String key = comp + "|" + cellW + "x" + cellH;
                if (visibleNativeKeys.contains(key)) continue;

                int allocatedId = nextProxyId(usedIds, idCursor);
                if (allocatedId < 0) {
                    return out;
                }
                usedIds.add(allocatedId);
                idCursor = allocatedId + 1;
                proxyComponentsById.put(allocatedId, comp);

                AppWidgetProviderInfo cloned = info.clone();
                cloned.widgetFeatures &= ~WIDGET_FEATURE_HIDE_FROM_PICKER;
                writeTargetCellSize(cloned, cellW, cellH);

                Object proxy =
                        createWidgetTileProxy(tileIface, aodCtx, allocatedId, comp, pkg, cloned, cellW, cellH);
                proxyTiles.add(proxy);
                out.add(proxy);
            }
        }
        return out;
    }

    private static List<AppWidgetProviderInfo> queryAllProviders(Context ctx) {
        LinkedHashMap<ComponentName, AppWidgetProviderInfo> byComponent = new LinkedHashMap<>();
        AppWidgetManager awm = AppWidgetManager.getInstance(ctx);
        if (awm == null) return Collections.emptyList();
        UserHandle user = Process.myUserHandle();
        boolean gotAllCategories = false;
        try {
            Method m =
                    AppWidgetManager.class.getDeclaredMethod(
                            "getInstalledProvidersForProfile",
                            int.class,
                            UserHandle.class,
                            String.class);
            m.setAccessible(true);
            gotAllCategories |= collectProviders(m.invoke(awm, 0xFFFF, user, null), byComponent);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        if (!gotAllCategories) {
            for (int cat : EXTRA_PROVIDER_CATEGORIES) {
                try {
                    Method m =
                            AppWidgetManager.class.getDeclaredMethod(
                                    "getInstalledProvidersForProfile",
                                    int.class,
                                    UserHandle.class,
                                    String.class);
                    m.setAccessible(true);
                    collectProviders(m.invoke(awm, cat, user, null), byComponent);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    break;
                }
            }
        }
        try {
            Method m = AppWidgetManager.class.getDeclaredMethod("getInstalledProviders", int.class);
            m.setAccessible(true);
            collectProviders(m.invoke(awm, 0xFFFF), byComponent);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            collectProviders(awm.getInstalledProviders(), byComponent);
        } catch (RuntimeException ignored) {
        }
        return new ArrayList<>(byComponent.values());
    }

    private static boolean collectProviders(
            Object rawList, Map<ComponentName, AppWidgetProviderInfo> out) {
        if (!(rawList instanceof List<?> list) || list.isEmpty()) return false;
        boolean added = false;
        for (Object item : list) {
            if (item instanceof AppWidgetProviderInfo info && info.provider != null) {
                out.putIfAbsent(info.provider, info);
                added = true;
            }
        }
        return added;
    }

    private static List<int[]> extractProviderSpans(AppWidgetProviderInfo info) {
        Bundle colorful = readProviderBundle(info, true);
        Bundle monotone = readProviderBundle(info, false);
        Bundle legacy = readLegacyBundle(info);
        int combinedMask = 0;
        if (colorful != null) {
            combinedMask |= parseHexBitmask(colorful.getString("widgetSize"));
        }
        if (monotone != null) {
            combinedMask |= parseHexBitmask(monotone.getString("widgetSize"));
        }
        if (legacy != null) {
            combinedMask |= parseHexBitmask(legacy.getString("widgetSize"));
        }
        if (combinedMask != 0) {
            List<int[]> fromMask = spansFromWidgetSizeMask(combinedMask);
            if (!fromMask.isEmpty()) return fromMask;
        }
        return deriveAndroidSpans(
                readTargetCellWidth(info),
                readTargetCellHeight(info),
                info.minWidth,
                info.minHeight,
                info.resizeMode,
                info.minResizeWidth,
                info.minResizeHeight);
    }

    private static Object createWidgetTileProxy(
            Class<?> tileIface,
            Context aodCtx,
            int proxyId,
            String componentName,
            String pkg,
            AppWidgetProviderInfo clonedInfo,
            int cellW,
            int cellH) {
        String label = resolveProviderLabel(aodCtx, clonedInfo);
        ComponentName configComponent = resolveConfigureComponent(clonedInfo);
        int initialLayoutId = resolveFallbackInitialLayout(clonedInfo, cellW, cellH);
        int previewLayoutId = resolvePreviewLayoutId(clonedInfo, cellW, cellH);
        return Proxy.newProxyInstance(
                tileIface.getClassLoader(),
                new Class<?>[] {tileIface},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (name) {
                            case "equals" ->
                                    proxy == (args != null && args.length > 0 ? args[0] : null);
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> "UnlockedWidgetProxy(" + componentName + " " + cellW + "x" + cellH + ")";
                            default -> null;
                        };
                    }
                    return switch (name) {
                        case "getId" -> proxyId;
                        case "getWidgetId" -> Integer.MIN_VALUE;
                        case "getComponentName" -> componentName;
                        case "getParentComponentName" -> "";
                        case "getContentPackageName" -> pkg;
                        case "getTile", "getDescription" -> label;
                        case "getTargetCellWidth" -> cellW;
                        case "getTargetCellHeight" -> cellH;
                        case "getWidgetProviderInfo" -> clonedInfo;
                        case "getConfigureComponent", "getLockscreenConfigureComponent" ->
                                configComponent;
                        case "getSemConfigureComponent" -> readSemConfigure(clonedInfo);
                        case "getConfigureDisplay" -> "";
                        case "getConfigureActivity" ->
                                configComponent != null ? configComponent.getClassName() : null;
                        case "getInitialLayoutId" -> initialLayoutId;
                        case "getLoadingPreviewLayoutId" -> previewLayoutId;
                        case "getSettingPreviewImgId" -> clonedInfo.previewImage;
                        case "getTileType" -> 1;
                        case "isAllowedWidget" -> true;
                        case "isSupportConfigActivitySize" -> configComponent != null;
                        case "isSemConfigure" -> configComponent == null && readSemConfigure(clonedInfo) != null;
                        case "getAppIcon" -> {
                            Context iconCtx =
                                    args != null && args.length > 0 && args[0] instanceof Context c
                                            ? c
                                            : aodCtx;
                            yield loadProviderAppIcon(iconCtx, clonedInfo, pkg);
                        }
                        case "getRealPreview" -> {
                            if (args != null
                                    && args.length >= 3
                                    && args[2] instanceof Number r
                                    && r.intValue() > 0) {
                                previewCornerRadii.put(proxy, r.intValue());
                            }
                            yield null;
                        }
                        case "getPreviewLayout" -> renderUnlockedPreview(
                                proxy,
                                aodCtx,
                                clonedInfo,
                                pkg,
                                label,
                                cellW,
                                cellH,
                                previewLayoutId,
                                initialLayoutId,
                                args);
                        default -> defaultReturnValue(method.getReturnType());
                    };
                });
    }

    private static View renderUnlockedPreview(
            Object proxy,
            Context aodCtx,
            AppWidgetProviderInfo info,
            String pkg,
            String label,
            int cellW,
            int cellH,
            int previewLayoutId,
            int initialLayoutId,
            Object[] args) {
        ViewGroup container =
                args != null && args.length > 0 && args[0] instanceof ViewGroup vg ? vg : null;
        Context hostCtx = container != null ? container.getContext() : aodCtx;
        boolean forceDark = args != null && args.length >= 2 && args[1] instanceof Boolean b && b;
        int bgColor = InternalAodWidgets.previewBackgroundColor(hostCtx, forceDark);
        Integer radiusObj = previewCornerRadii.get(proxy);
        float radius = radiusObj != null && radiusObj > 0 ? radiusObj.floatValue() : 0f;

        float d = hostCtx.getResources().getDisplayMetrics().density;
        if (!Float.isFinite(d) || d <= 0f) d = 3f;
        int natW = Math.max(1, Math.round((cellW * 76 + Math.max(0, cellW - 1) * 12) * d));
        int natH = Math.max(1, Math.round((cellH * 76 + Math.max(0, cellH - 1) * 12) * d));

        if (previewLayoutId != 0) {
            View inflated = inflateRemoteLayout(hostCtx, pkg, previewLayoutId);
            if (inflated != null) {
                return wrapPreviewCard(hostCtx, inflated, natW, natH, radius, bgColor);
            }
        }

        try {
            Drawable previewImg = info.loadPreviewImage(hostCtx, 0);
            if (previewImg != null) {
                ImageView img = new ImageView(hostCtx);
                img.setScaleType(ImageView.ScaleType.FIT_CENTER);
                img.setImageDrawable(previewImg);
                int pad = Math.round(6 * d);
                img.setPadding(pad, pad, pad, pad);
                return wrapRoundedImagePreview(hostCtx, img, radius, bgColor);
            }
        } catch (Throwable ignored) {
        }

        if (initialLayoutId != 0) {
            View inflated = inflateRemoteLayout(hostCtx, pkg, initialLayoutId);
            if (inflated != null) {
                return wrapPreviewCard(hostCtx, inflated, natW, natH, radius, bgColor);
            }
        }

        return buildIconLabelFallbackPreview(hostCtx, info, pkg, label, radius, bgColor, d);
    }

    private static View inflateRemoteLayout(Context hostCtx, String pkg, int layoutId) {
        try {
            FrameLayout dummyParent = new FrameLayout(hostCtx);
            return new RemoteViews(pkg, layoutId).apply(hostCtx, dummyParent);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View wrapPreviewCard(
            Context hostCtx, View content, int natW, int natH, float radius, int bgColor) {
        InternalAodWidgets.PreviewFitLayout fit =
                new InternalAodWidgets.PreviewFitLayout(
                        hostCtx, content, natW, natH, radius, bgColor);
        fit.setLayoutParams(
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER));
        return fit;
    }

    private static View wrapRoundedImagePreview(
            Context hostCtx, View child, float radius, int bgColor) {
        FrameLayout wrapper =
                new FrameLayout(hostCtx) {
                    @Override
                    public boolean onInterceptTouchEvent(MotionEvent ev) {
                        return true;
                    }
                };
        wrapper.setBackgroundColor(bgColor);
        wrapper.setOutlineProvider(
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
                                    InternalAodWidgets.effectiveCornerRadius(w, h, radius));
                        }
                    }
                });
        wrapper.setClipToOutline(true);
        wrapper.addView(
                child,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER));
        wrapper.setLayoutParams(
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER));
        return wrapper;
    }

    private static View buildIconLabelFallbackPreview(
            Context hostCtx,
            AppWidgetProviderInfo info,
            String pkg,
            String label,
            float radius,
            int bgColor,
            float density) {
        LinearLayout box = new LinearLayout(hostCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        int pad = Math.round(6 * density);
        box.setPadding(pad, pad, pad, pad);

        Drawable icon = loadProviderAppIcon(hostCtx, info, pkg);
        if (icon != null) {
            ImageView iconView = new ImageView(hostCtx);
            iconView.setImageDrawable(icon);
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconSize = Math.round(32 * density);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconSize, iconSize);
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            box.addView(iconView, ilp);
        }

        TextView title = new TextView(hostCtx);
        title.setText(label);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(
                bgColor == InternalAodWidgets.PREVIEW_BG_DARK ? 0xFFF5F5F5 : 0xFF1F1F1F);
        LinearLayout.LayoutParams tlp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Math.round(3 * density);
        box.addView(title, tlp);

        return wrapRoundedImagePreview(hostCtx, box, radius, bgColor);
    }

    private static Drawable loadProviderAppIcon(
            Context ctx, AppWidgetProviderInfo info, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pkg != null && !pkg.isEmpty()) {
                return pm.getApplicationIcon(pkg);
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        try {
            return info.loadIcon(ctx, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveProviderLabel(Context ctx, AppWidgetProviderInfo info) {
        try {
            String label = info.loadLabel(ctx.getPackageManager());
            if (label != null && !label.isEmpty()) return label;
        } catch (Throwable ignored) {
        }
        return info.provider != null ? info.provider.getShortClassName() : "";
    }

    // --- Provider bundle & options helpers ---

    private static boolean isUnlockedProxy(Object tile, Method getTileId) {
        if (proxyTiles.contains(tile)) return true;
        try {
            if (getTileId.invoke(tile) instanceof Number n) {
                return proxyComponentsById.containsKey(n.intValue());
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return false;
    }

    private static boolean shouldPreserveColors(AppWidgetHostView host) {
        if (host == null) return false;
        Context ctx = host.getContext();
        if (ctx == null || !RuntimeExtras.enabled(ctx, KEY)) return false;
        AppWidgetProviderInfo info = host.getAppWidgetInfo();
        if (info == null) return false;
        return classifyProvider(info, readTargetCellWidth(info), readTargetCellHeight(info))
                != WidgetStyle.NATIVE_MONOTONE;
    }

    private static WidgetStyle classifyProvider(AppWidgetProviderInfo info, int cellW, int cellH) {
        Bundle mono = readProviderBundle(info, false);
        Bundle color = readProviderBundle(info, true);
        Bundle legacy = readLegacyBundle(info);
        int monoHost = mono != null ? parseHexBitmask(mono.getString("targetHost")) : 0;
        int monoSize = mono != null ? parseHexBitmask(mono.getString("widgetSize")) : 0;
        int colorSize = color != null ? parseHexBitmask(color.getString("widgetSize")) : 0;
        int legacyStyle = legacy != null ? parseHexBitmask(legacy.getString("widgetStyle")) : 0;
        int legacyHost = legacy != null ? parseHexBitmask(legacy.getString("targetHost")) : 0;
        return classifyWidgetStyle(
                mono != null,
                monoHost,
                monoSize,
                color != null,
                colorSize,
                legacy != null,
                legacyStyle,
                legacyHost,
                info.widgetCategory,
                cellW,
                cellH);
    }

    private static boolean isComplicationOptionsBundle(Bundle options) {
        return options.containsKey("semHostType")
                || options.containsKey("semWidgetStyle")
                || options.containsKey("appWidgetSizes")
                || options.containsKey("semAppWidgetColumnSpan");
    }

    private static Bundle patchOptionsBundle(
            Bundle options, AppWidgetProviderInfo info, int cellW, int cellH) {
        WidgetStyle style = classifyProvider(info, cellW, cellH);
        Bundle patched = null;

        int existingSemSize = options.getInt("semWidgetSize", 0);
        if (existingSemSize == 0 && cellW > 0 && cellH > 0) {
            patched = new Bundle(options);
            patched.putInt("semWidgetSize", spanToSemWidgetSize(cellW, cellH));
        }

        if (style == WidgetStyle.NATIVE_MONOTONE) {
            return patched;
        }

        if (patched == null) patched = new Bundle(options);
        patched.putInt("appWidgetCategory", bestCategoryForUnlocked(info.widgetCategory));
        if (style == WidgetStyle.SAMSUNG_COLORFUL) {
            patched.putInt("semWidgetStyle", 1);
        }

        boolean hasBounds =
                patched.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) > 0
                        && patched.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) > 0;
        ArrayList<SizeF> sizes =
                patched.getParcelableArrayList("appWidgetSizes", SizeF.class);
        if (!hasBounds || (sizes != null && !sizes.isEmpty())) {
            float wDp = 0f;
            float hDp = 0f;
            if (sizes != null && !sizes.isEmpty() && sizes.get(0) != null) {
                wDp = sizes.get(0).getWidth();
                hDp = sizes.get(0).getHeight();
            }
            if (!Float.isFinite(wDp) || wDp <= 0f || !Float.isFinite(hDp) || hDp <= 0f) {
                int cw = Math.max(1, cellW);
                int ch = Math.max(1, cellH);
                wDp = cw * 74f + (cw - 1) * 12f;
                hDp = ch * 74f + (ch - 1) * 12f;
            }
            int roundW = Math.max(1, Math.round(wDp));
            int roundH = Math.max(1, Math.round(hDp));
            patched.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, roundW);
            patched.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, roundW);
            patched.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, roundH);
            patched.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, roundH);
        }
        return patched;
    }

    private static ComponentName resolveConfigureComponent(AppWidgetProviderInfo info) {
        if (info == null || info.provider == null) return null;
        String pkg = info.provider.getPackageName();
        Bundle colorful = readProviderBundle(info, true);
        if (colorful != null) {
            String cfg = colorful.getString("configure");
            if (cfg != null && !cfg.isEmpty()) {
                return resolveRelativeComponent(pkg, cfg);
            }
        }
        if (info.configure != null) return info.configure;
        ComponentName sem = readSemConfigure(info);
        if (sem != null) return sem;
        Bundle legacy = readLegacyBundle(info);
        if (legacy != null) {
            for (String key :
                    new String[] {"configureHomeScreen2x2", "configureCoverScreen2x2"}) {
                String cfg = legacy.getString(key);
                if (cfg != null && !cfg.isEmpty()) {
                    return resolveRelativeComponent(pkg, cfg);
                }
            }
        }
        return null;
    }

    private static ComponentName resolveRelativeComponent(String pkg, String className) {
        if (className.startsWith(".")) {
            return new ComponentName(pkg, pkg + className);
        }
        if (className.contains("/")) {
            ComponentName unflat = ComponentName.unflattenFromString(className);
            if (unflat != null) return unflat;
        }
        return new ComponentName(pkg, className);
    }

    private static int resolvePreviewLayoutId(AppWidgetProviderInfo info, int cellW, int cellH) {
        int id = resolvePerSizeLayoutId(info, true, cellW, cellH);
        if (id != 0) return id;
        ensureProviderFields();
        if (previewLayoutField != null) {
            try {
                int pv = previewLayoutField.getInt(info);
                if (pv != 0) return pv;
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return 0;
    }

    private static int resolveFallbackInitialLayout(AppWidgetProviderInfo info, int cellW, int cellH) {
        int id = resolvePerSizeLayoutId(info, false, cellW, cellH);
        if (id != 0) return id;
        return info != null ? info.initialLayout : 0;
    }

    private static int resolvePerSizeLayoutId(
            AppWidgetProviderInfo info, boolean preview, int cellW, int cellH) {
        if (info == null) return 0;
        int sizeBit = spanToSemWidgetSize(cellW, cellH);
        String key = layoutKeyForSize(preview, sizeBit);
        for (Bundle bundle :
                new Bundle[] {
                    readProviderBundle(info, true),
                    readProviderBundle(info, false),
                    readLegacyBundle(info)
                }) {
            if (bundle == null) continue;
            if (key != null) {
                int id = parseResourceId(bundle.getString(key));
                if (id != 0) return id;
            }
            for (int bit : SEM_SIZE_BITS) {
                String fallbackKey = layoutKeyForSize(preview, bit);
                if (fallbackKey == null) continue;
                int id = parseResourceId(bundle.getString(fallbackKey));
                if (id != 0) return id;
            }
        }
        return 0;
    }

    private static void ensureProviderFields() {
        if (providerFieldsResolved) return;
        synchronized (AllLockscreenWidgets.class) {
            if (providerFieldsResolved) return;
            colorfulBundleField = optionalField(AppWidgetProviderInfo.class, "hidden_semColorfulAppWidgetInfo");
            monotoneBundleField = optionalField(AppWidgetProviderInfo.class, "hidden_semMonotoneAppWidgetInfo");
            legacyBundleField = optionalField(AppWidgetProviderInfo.class, "hidden_semLegacyAppWidgetInfo");
            semConfigureField = optionalField(AppWidgetProviderInfo.class, "semConfigure");
            targetCellWidthField = optionalField(AppWidgetProviderInfo.class, "targetCellWidth");
            targetCellHeightField = optionalField(AppWidgetProviderInfo.class, "targetCellHeight");
            previewLayoutField = optionalField(AppWidgetProviderInfo.class, "previewLayout");
            providerFieldsResolved = true;
        }
    }

    private static Field optionalField(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Bundle readProviderBundle(AppWidgetProviderInfo info, boolean colorful) {
        ensureProviderFields();
        Field f = colorful ? colorfulBundleField : monotoneBundleField;
        if (info == null || f == null) return null;
        try {
            return f.get(info) instanceof Bundle b ? b : null;
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    private static Bundle readLegacyBundle(AppWidgetProviderInfo info) {
        ensureProviderFields();
        if (info == null || legacyBundleField == null) return null;
        try {
            return legacyBundleField.get(info) instanceof Bundle b ? b : null;
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    private static ComponentName readSemConfigure(AppWidgetProviderInfo info) {
        ensureProviderFields();
        if (info == null || semConfigureField == null) return null;
        try {
            return semConfigureField.get(info) instanceof ComponentName cn ? cn : null;
        } catch (IllegalAccessException | RuntimeException ignored) {
            return null;
        }
    }

    private static int readTargetCellWidth(AppWidgetProviderInfo info) {
        ensureProviderFields();
        if (info == null || targetCellWidthField == null) return 0;
        try {
            return targetCellWidthField.getInt(info);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return 0;
        }
    }

    private static int readTargetCellHeight(AppWidgetProviderInfo info) {
        ensureProviderFields();
        if (info == null || targetCellHeightField == null) return 0;
        try {
            return targetCellHeightField.getInt(info);
        } catch (IllegalAccessException | RuntimeException ignored) {
            return 0;
        }
    }

    private static void writeTargetCellSize(AppWidgetProviderInfo info, int w, int h) {
        ensureProviderFields();
        try {
            if (targetCellWidthField != null) targetCellWidthField.setInt(info, w);
            if (targetCellHeightField != null) targetCellHeightField.setInt(info, h);
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
    }

    private static Context extractManagerContext(AppWidgetManager manager) {
        return Reflect.firstInstance(manager, Context.class);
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

    private static synchronized void observe(Context aodContext, boolean editor) {
        if (aodContext == null) return;
        Context app = aodContext.getApplicationContext();
        lastContext = app != null ? app : aodContext;
        if (editor) return;
        if (lastEnabled == null) {
            lastEnabled = RuntimeExtras.enabled(lastContext, KEY);
        }
    }

    private static void onExtrasChanged(DressroomModule module) {
        Boolean enabled = RuntimeExtras.observedFlag(KEY);
        if (enabled == null) return; // A provider retry will notify again.
        boolean changed;
        synchronized (AllLockscreenWidgets.class) {
            changed = lastEnabled != null && !lastEnabled.equals(enabled);
            lastEnabled = enabled;
            if (enabled && !deferred.isEmpty()) {
                // Resolve once on first use, before any queued grid rebuild. Preserve hook order
                // on later toggles, and let a failed provider retry on the next settings change.
                long started = android.os.SystemClock.uptimeMillis();
                int before = deferred.size();
                DexSignatures.cachedRun(() -> {
                    for (ClassLoader loader : new ArrayList<>(deferred))
                        installNow(module, loader, false);
                });
                if (deferred.size() < before) {
                    changed = true;
                    android.util.Log.i(DressroomModule.TAG, "Deferred widget setup elapsedMs="
                            + (android.os.SystemClock.uptimeMillis() - started));
                }
            }
        }
        if (changed) RuntimeWidgetHooks.rebuildAllWidgets();
    }
}
