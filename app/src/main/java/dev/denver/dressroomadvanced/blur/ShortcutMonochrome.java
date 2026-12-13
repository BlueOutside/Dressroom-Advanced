package dev.denver.dressroomadvanced;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Preserves frosted glass monochrome lockscreen shortcuts when custom icon packs are active, and
 * optionally extends the style to any app shipping an AdaptiveIcon monochrome layer.
 */
final class ShortcutMonochrome {
    static final String KEY = "shortcutMonochrome";
    static final int MODE_OFF = 0;
    static final int MODE_DEFAULT = 1;
    static final int MODE_ALL = 2;

    static final String SHORTCUT_ICON_METADATA = "com.samsung.keyguard.shortcut.icon";
    static final String SETTING_ACTIVE_ICON_PACKAGE = "current_sec_appicon_theme_package";

    private static final int RASTER_SIZE = 256;
    private static final int TARGET_SIZE = 192;
    private static final float TARGET_FILL_RATIO = 0.72f;
    private static final float MAX_UPSCALE_RATIO = 2.2f;
    private static final int ALPHA_THRESHOLD = 16;
    private static final int MAX_GLYPH_CACHE = 24;

    private static final Set<String> LIVE_ICON_PACKAGES =
            Set.of(
                    "com.samsung.android.calendar",
                    "com.android.calendar",
                    "com.sec.android.app.clockpackage");
    private static final Set<String> AR_SHORTCUT_PACKAGES =
            Set.of(
                    "com.samsung.android.aremoji",
                    "com.sec.android.mimage.avatarstickers");

    enum Action {
        LEAVE_UNTOUCHED,
        USE_METADATA,
        USE_STOCK_MONOCHROME
    }

    record GlyphFit(float dstLeft, float dstTop, float dstRight, float dstBottom) {}

    record ResolvedGlyph(Drawable metadataDrawable, Bitmap normalizedBitmap, boolean normalizedAdaptive) {
        Drawable toDrawable(Resources res) {
            if (normalizedAdaptive && normalizedBitmap != null) {
                return new BitmapDrawable(res, normalizedBitmap);
            }
            if (metadataDrawable != null) {
                Drawable.ConstantState state = metadataDrawable.getConstantState();
                return state != null ? state.newDrawable(res).mutate() : metadataDrawable.mutate();
            }
            return null;
        }
    }

    private static final Map<String, Bitmap> glyphCache =
            new LinkedHashMap<>(MAX_GLYPH_CACHE + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    return size() > MAX_GLYPH_CACHE;
                }
            };

    private static final ThreadLocal<Boolean> BYPASS_ICON_PACK = new ThreadLocal<>();
    private static final ThreadLocal<ResolvedGlyph> PENDING_GLYPH = new ThreadLocal<>();

    private static boolean systemUiInstalled;
    private static volatile int lastObservedMode = -1;
    private static volatile boolean featureEverActive;
    private static volatile WeakReference<Object> shortcutManagerRef = new WeakReference<>(null);
    private static volatile Method updateShortcutsMethod;
    private static volatile Field managerContextField;
    private static volatile boolean extrasListenerRegistered;

    private ShortcutMonochrome() {}

    static int clampMode(int value) {
        return Math.max(MODE_OFF, Math.min(MODE_ALL, value));
    }

    static int mode(Bundle b) {
        return b == null ? MODE_OFF : clampMode(b.getInt(KEY, MODE_OFF));
    }

    static int mode(Context c) {
        return c == null ? MODE_OFF : mode(RuntimeExtras.get(c));
    }

    static boolean isLiveIconPackage(String pkg) {
        return pkg != null && LIVE_ICON_PACKAGES.contains(pkg);
    }

    static boolean isArShortcutPackage(String pkg) {
        return pkg != null && AR_SHORTCUT_PACKAGES.contains(pkg);
    }

    static Action decideAction(
            int mode,
            boolean hasMetadata,
            boolean isLiveIcon,
            boolean hasActiveIconPack,
            boolean hasStockMonochrome,
            boolean isArShortcut) {
        int clamped = clampMode(mode);
        if (clamped == MODE_OFF || isArShortcut) return Action.LEAVE_UNTOUCHED;
        if (hasMetadata) return Action.USE_METADATA;
        if (isLiveIcon) {
            if (!hasActiveIconPack) return Action.LEAVE_UNTOUCHED;
            return hasStockMonochrome ? Action.USE_STOCK_MONOCHROME : Action.LEAVE_UNTOUCHED;
        }
        if (clamped == MODE_ALL && hasStockMonochrome) return Action.USE_STOCK_MONOCHROME;
        return Action.LEAVE_UNTOUCHED;
    }

    static GlyphFit computeGlyphFit(
            int srcSize, int minX, int minY, int maxX, int maxY, int targetSize) {
        if (srcSize <= 0 || targetSize <= 0) return null;
        if (minX < 0 || minY < 0 || maxX < minX || maxY < minY) return null;
        if (maxX >= srcSize || maxY >= srcSize) return null;
        float bboxW = (maxX - minX) + 1f;
        float bboxH = (maxY - minY) + 1f;
        float span = Math.max(bboxW, bboxH);
        if (span <= 0f) return null;
        float desiredScale = (targetSize * TARGET_FILL_RATIO) / span;
        float baseScale = (float) targetSize / (float) srcSize;
        float scale = Math.min(desiredScale, baseScale * MAX_UPSCALE_RATIO);
        float dstW = bboxW * scale;
        float dstH = bboxH * scale;
        float dstLeft = (targetSize - dstW) * 0.5f;
        float dstTop = (targetSize - dstH) * 0.5f;
        return new GlyphFit(dstLeft, dstTop, dstLeft + dstW, dstTop + dstH);
    }

    static boolean isRealIconPackActive(Context context) {
        if (context == null) return false;
        try {
            String pkg =
                    Settings.System.getString(
                            context.getContentResolver(), SETTING_ACTIVE_ICON_PACKAGE);
            return pkg != null && !pkg.isEmpty();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static ActivityInfo resolveActivityOrReceiverMeta(PackageManager pm, ComponentName cn) {
        if (pm == null || cn == null) return null;
        PackageManager.ComponentInfoFlags flags =
                PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA);
        try {
            return pm.getActivityInfo(cn, flags);
        } catch (PackageManager.NameNotFoundException ignored) {
        } catch (RuntimeException ignored) {
        }
        try {
            return pm.getReceiverInfo(cn, flags);
        } catch (PackageManager.NameNotFoundException ignored) {
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    static Resources resourcesForApp(PackageManager pm, String pkg, int userId)
            throws PackageManager.NameNotFoundException {
        if (userId >= 0) {
            try {
                Method byUser =
                        PackageManager.class.getMethod(
                                "getResourcesForApplicationAsUser", String.class, int.class);
                Object res = byUser.invoke(pm, pkg, userId);
                if (res instanceof Resources typed) return typed;
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return pm.getResourcesForApplication(pkg);
    }

    static Drawable resolveMetadataIcon(Context context, ComponentName cn, int userId) {
        if (context == null || cn == null) return null;
        PackageManager pm = context.getPackageManager();
        ActivityInfo info = resolveActivityOrReceiverMeta(pm, cn);
        if (info == null || info.metaData == null) return null;
        int resId = info.metaData.getInt(SHORTCUT_ICON_METADATA);
        if (resId == 0) return null;
        try {
            Resources res = resourcesForApp(pm, cn.getPackageName(), userId);
            return res.getDrawable(resId, null);
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
            return null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Drawable loadDrawableAtHighDensity(Resources res, int resId) {
        if (res == null || resId == 0) return null;
        try {
            Drawable d = res.getDrawableForDensity(resId, DisplayMetrics.DENSITY_XXXHIGH, null);
            if (d != null) return d;
        } catch (RuntimeException ignored) {
        }
        try {
            return res.getDrawable(resId, null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static AdaptiveIconDrawable unwrapAdaptive(Drawable d) {
        int guard = 0;
        while (d instanceof DrawableWrapper wrapper && guard++ < 4) {
            Drawable inner = wrapper.getDrawable();
            if (inner == null || inner == d) break;
            d = inner;
        }
        return d instanceof AdaptiveIconDrawable adaptive ? adaptive : null;
    }

    private static Bitmap extractStockMonochromeBitmap(
            Context context, ComponentName cn, int userId) {
        if (context == null || cn == null) return null;
        return extractStockMonochromeBitmap(context, cn.getPackageName(), cn, userId);
    }

    /** Reuses the raw-APK fallback so icon packs cannot hide an app's monochrome layer. */
    static Bitmap appMonochromeBitmap(Context context, String pkg, int userId) {
        if (context == null || pkg == null || pkg.isEmpty()) return null;
        return extractStockMonochromeBitmap(
                context, pkg, resolveLaunchComponent(context, pkg, null), userId);
    }

    private static Bitmap extractStockMonochromeBitmap(
            Context context, String pkg, ComponentName cn, int userId) {
        PackageManager pm = context.getPackageManager();
        long versionCode = 0L;
        ApplicationInfo appInfo = null;
        try {
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0));
            if (pi != null) {
                versionCode = pi.getLongVersionCode();
                appInfo = pi.applicationInfo;
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        String cacheKey = pkg + "/" + (cn == null ? "" : cn.getClassName()) + "@u" + userId + ":" + versionCode;
        synchronized (glyphCache) {
            Bitmap cached = glyphCache.get(cacheKey);
            if (cached != null) return cached;
        }

        ActivityInfo info = resolveActivityOrReceiverMeta(pm, cn);
        if (appInfo == null && info != null) appInfo = info.applicationInfo;
        if (appInfo == null) {
            try {
                appInfo = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0));
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            }
        }
        int iconRes = info != null ? info.getIconResource() : 0;
        if (iconRes == 0 && appInfo != null) iconRes = appInfo.icon;
        if (iconRes == 0) return null;

        Drawable mono = null;
        try {
            Resources appRes = resourcesForApp(pm, pkg, userId);
            AdaptiveIconDrawable adaptive = unwrapAdaptive(loadDrawableAtHighDensity(appRes, iconRes));
            if (adaptive != null) mono = adaptive.getMonochrome();
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }

        Bitmap normalized = mono != null ? normalizeMonochromeGlyph(context.getResources(), mono) : null;
        if (normalized == null && appInfo != null && appInfo.sourceDir != null) {
            normalized =
                    extractMonochromeFromRawApk(context.getResources(), appInfo, iconRes);
        }
        if (normalized != null) {
            synchronized (glyphCache) {
                glyphCache.put(cacheKey, normalized);
            }
        }
        return normalized;
    }

    private static Bitmap extractMonochromeFromRawApk(
            Resources hostRes, ApplicationInfo appInfo, int iconRes) {
        AssetManager rawAssets = null;
        try {
            Constructor<AssetManager> ctor = AssetManager.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            rawAssets = ctor.newInstance();
            Method addPath = AssetManager.class.getMethod("addAssetPath", String.class);
            int cookie = (Integer) addPath.invoke(rawAssets, appInfo.sourceDir);
            if (cookie == 0) return null;
            if (appInfo.splitSourceDirs != null) {
                for (String split : appInfo.splitSourceDirs) {
                    if (split != null) addPath.invoke(rawAssets, split);
                }
            }
            Constructor<Resources> resCtor =
                    Resources.class.getConstructor(
                            AssetManager.class, DisplayMetrics.class, Configuration.class);
            Resources rawRes =
                    resCtor.newInstance(
                            rawAssets, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
            AdaptiveIconDrawable adaptive =
                    unwrapAdaptive(loadDrawableAtHighDensity(rawRes, iconRes));
            Drawable mono = adaptive != null ? adaptive.getMonochrome() : null;
            return mono != null ? normalizeMonochromeGlyph(hostRes, mono) : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (rawAssets != null) {
                try {
                    rawAssets.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private static Bitmap normalizeMonochromeGlyph(Resources res, Drawable mono) {
        if (res == null || mono == null) return null;
        Bitmap src = Bitmap.createBitmap(RASTER_SIZE, RASTER_SIZE, Bitmap.Config.ARGB_8888);
        try {
            Canvas srcCanvas = new Canvas(src);
            Drawable copy =
                    mono.getConstantState() != null
                            ? mono.getConstantState().newDrawable(res).mutate()
                            : mono.mutate();
            copy.setBounds(0, 0, RASTER_SIZE, RASTER_SIZE);
            copy.draw(srcCanvas);

            int[] pixels = new int[RASTER_SIZE * RASTER_SIZE];
            src.getPixels(pixels, 0, RASTER_SIZE, 0, 0, RASTER_SIZE, RASTER_SIZE);
            int minX = RASTER_SIZE;
            int minY = RASTER_SIZE;
            int maxX = -1;
            int maxY = -1;
            for (int y = 0; y < RASTER_SIZE; y++) {
                int row = y * RASTER_SIZE;
                for (int x = 0; x < RASTER_SIZE; x++) {
                    int alpha = (pixels[row + x] >>> 24) & 0xFF;
                    if (alpha >= ALPHA_THRESHOLD) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            GlyphFit fit = computeGlyphFit(RASTER_SIZE, minX, minY, maxX, maxY, TARGET_SIZE);
            if (fit == null) return null;

            Bitmap out = Bitmap.createBitmap(TARGET_SIZE, TARGET_SIZE, Bitmap.Config.ARGB_8888);
            out.setDensity(res.getDisplayMetrics().densityDpi);
            Canvas outCanvas = new Canvas(out);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            paint.setColorFilter(new BlendModeColorFilter(Color.WHITE, BlendMode.SRC_IN));
            Rect srcRect = new Rect(minX, minY, maxX + 1, maxY + 1);
            RectF dstRect = new RectF(fit.dstLeft, fit.dstTop, fit.dstRight, fit.dstBottom);
            outCanvas.drawBitmap(src, srcRect, dstRect, paint);
            return out;
        } catch (RuntimeException ignored) {
            return null;
        } finally {
            src.recycle();
        }
    }

    static ResolvedGlyph resolveForComponent(
            Context context,
            ComponentName cn,
            int userId,
            int mode,
            boolean hasActiveIconPack) {
        if (context == null || cn == null) return null;
        String pkg = cn.getPackageName();
        if (pkg == null || pkg.isEmpty()) return null;
        boolean arShortcut = isArShortcutPackage(pkg);
        int clamped = clampMode(mode);
        if (clamped == MODE_OFF || arShortcut) return null;

        Drawable metadata = resolveMetadataIcon(context, cn, userId);
        boolean liveIcon = isLiveIconPackage(pkg);
        Action preliminary =
                decideAction(
                        clamped,
                        metadata != null,
                        liveIcon,
                        hasActiveIconPack,
                        true,
                        arShortcut);
        if (preliminary == Action.LEAVE_UNTOUCHED) return null;
        if (preliminary == Action.USE_METADATA) {
            return new ResolvedGlyph(metadata, null, false);
        }
        Bitmap monoBitmap = extractStockMonochromeBitmap(context, cn, userId);
        Action finalAction =
                decideAction(
                        clamped,
                        false,
                        liveIcon,
                        hasActiveIconPack,
                        monoBitmap != null,
                        arShortcut);
        if (finalAction == Action.USE_STOCK_MONOCHROME && monoBitmap != null) {
            return new ResolvedGlyph(null, monoBitmap, true);
        }
        return null;
    }

    static ComponentName resolveLaunchComponent(Context context, String pkg, String activity) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (activity != null && !activity.isEmpty()) return new ComponentName(pkg, activity);
        if (context == null) return null;
        try {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
            return launch != null ? launch.getComponent() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static void clearGlyphCache() {
        synchronized (glyphCache) {
            glyphCache.clear();
        }
    }

    static synchronized void installSystemUi(DressroomModule module, ClassLoader loader) {
        if (systemUiInstalled) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> settingsHelperClass =
                    Class.forName("com.android.systemui.util.SettingsHelper", false, loader);
            Method getActiveIconPackage =
                    NativeContract.method(settingsHelperClass, "getActiveIconPackage", String.class);
            hooks.add(
                    module.hook(getActiveIconPackage)
                            .setId("dressroom-advanced.shortcut-bypass-icon-pack")
                            .intercept(
                                    chain ->
                                            Boolean.TRUE.equals(BYPASS_ICON_PACK.get())
                                                    ? null
                                                    : chain.proceed())
                            ::unhook);

            Class<?> managerClass =
                    Class.forName(
                            "com.android.systemui.statusbar.KeyguardShortcutManager",
                            false,
                            loader);
            Field mgrCtxField = NativeContract.field(managerClass, "context", Context.class);
            managerContextField = mgrCtxField;
            Method updateShortcuts =
                    NativeContract.method(managerClass, "updateShortcuts", void.class);
            updateShortcutsMethod = updateShortcuts;
            hooks.add(
                    module.hook(updateShortcuts)
                            .setId("dressroom-advanced.shortcut-manager-capture")
                            .intercept(
                                    chain -> {
                                        captureManager(chain.getThisObject(), mgrCtxField);
                                        return chain.proceed();
                                    })
                            ::unhook);

            try {
                Class<?> cbClass =
                        Class.forName(
                                "com.android.systemui.statusbar.KeyguardShortcutManager$ShortcutCallback",
                                false,
                                loader);
                Method initShortcut =
                        NativeContract.method(managerClass, "initShortcut", void.class, cbClass);
                hooks.add(
                        module.hook(initShortcut)
                                .setId("dressroom-advanced.shortcut-init-capture")
                                .intercept(
                                        chain -> {
                                            captureManager(chain.getThisObject(), mgrCtxField);
                                            return chain.proceed();
                                        })
                                ::unhook);
            } catch (ReflectiveOperationException ignored) {
            }

            if (hasClass(
                    loader,
                    "com.android.systemui.keyguard.data.quickaffordance.KeyguardShortcutAppsConfig")) {
                installModernSystemUi(module, loader, hooks, getActiveIconPackage);
            } else {
                installLegacySystemUi(module, loader, hooks, managerClass, mgrCtxField, getActiveIconPackage);
            }

            installAffordanceViewSync(module, loader, hooks);

            if (!extrasListenerRegistered) {
                extrasListenerRegistered = true;
                RuntimeExtras.listen(
                        () -> {
                            Object mgr = shortcutManagerRef.get();
                            Field ctxF = managerContextField;
                            Method refresh = updateShortcutsMethod;
                            if (mgr == null || ctxF == null || refresh == null) return;
                            try {
                                Context ctx = (Context) ctxF.get(mgr);
                                int nextMode = mode(ctx);
                                if (nextMode == lastObservedMode) return;
                                lastObservedMode = nextMode;
                                if (nextMode != MODE_OFF) featureEverActive = true;
                                clearGlyphCache();
                                new Handler(Looper.getMainLooper())
                                        .post(
                                                () -> {
                                                    try {
                                                        refresh.invoke(mgr);
                                                    } catch (ReflectiveOperationException
                                                            | RuntimeException ignored) {
                                                    }
                                                });
                            } catch (IllegalAccessException | RuntimeException ignored) {
                            }
                        });
            }

            hooks.commit();
            systemUiInstalled = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            module.report("Optional lockscreen shortcut monochrome unavailable", unavailable);
        }
    }

    private static void installModernSystemUi(
            DressroomModule module,
            ClassLoader loader,
            HookTransaction hooks,
            Method getActiveIconPackage)
            throws ReflectiveOperationException {
        Class<?> appsConfigClass =
                Class.forName(
                        "com.android.systemui.keyguard.data.quickaffordance.KeyguardShortcutAppsConfig",
                        false,
                        loader);
        Class<?> shortcutDataClass =
                Class.forName(
                        "com.android.systemui.keyguard.data.KeyguardShortcutData", false, loader);
        Class<?> stylerClass =
                Class.forName("com.android.systemui.keyguard.KeyguardShortcutIconStyler", false, loader);

        Field cfgCtxField = NativeContract.field(appsConfigClass, "context", Context.class);
        Field cfgDataField =
                NativeContract.field(appsConfigClass, "shortcutData", shortcutDataClass);
        Field cfgSettingsField = findFieldByName(appsConfigClass, "settingsHelper");
        Field cfgUserInteractorField = findOptionalFieldByName(appsConfigClass, "selectedUserInteractor");
        Field cfgUserTrackerField = findOptionalFieldByName(appsConfigClass, "userTracker");

        Field dataComponentField =
                NativeContract.field(shortcutDataClass, "componentName", ComponentName.class);
        Field dataMonoField =
                NativeContract.field(shortcutDataClass, "isMonotoneIcon", boolean.class);
        Field dataPaddingField =
                NativeContract.field(shortcutDataClass, "iconPadding", float.class);

        Method updateShortcutData =
                NativeContract.method(appsConfigClass, "updateShortcutData", void.class);
        hooks.add(
                module.hook(updateShortcutData)
                        .setId("dressroom-advanced.shortcut-apps-update")
                        .intercept(
                                chain -> {
                                    Object self = chain.getThisObject();
                                    Context ctx = (Context) cfgCtxField.get(self);
                                    Object data = cfgDataField.get(self);
                                    ComponentName cn =
                                            data != null
                                                    ? (ComponentName) dataComponentField.get(data)
                                                    : null;
                                    int currentMode = mode(ctx);
                                    if (ctx != null) lastObservedMode = currentMode;
                                    if (currentMode != MODE_OFF) featureEverActive = true;
                                    if (currentMode == MODE_OFF || cn == null) {
                                        return chain.proceed();
                                    }
                                    boolean hasPack =
                                            readHasActiveIconPack(
                                                    cfgSettingsField.get(self),
                                                    getActiveIconPackage,
                                                    ctx);
                                    int userId =
                                            readSelectedUserId(
                                                    self,
                                                    cfgUserInteractorField,
                                                    cfgUserTrackerField);
                                    ResolvedGlyph resolved =
                                            resolveForComponent(
                                                    ctx, cn, userId, currentMode, hasPack);
                                    if (resolved == null) return chain.proceed();

                                    Boolean prevBypass = BYPASS_ICON_PACK.get();
                                    ResolvedGlyph prevGlyph = PENDING_GLYPH.get();
                                    BYPASS_ICON_PACK.set(Boolean.TRUE);
                                    PENDING_GLYPH.set(resolved);
                                    try {
                                        Object result = chain.proceed();
                                        dataMonoField.setBoolean(data, true);
                                        dataPaddingField.setFloat(data, 0.0f);
                                        return result;
                                    } finally {
                                        restoreThreadLocal(BYPASS_ICON_PACK, prevBypass);
                                        restoreThreadLocal(PENDING_GLYPH, prevGlyph);
                                    }
                                })
                        ::unhook);

        Method convertAppDrawable = findConvertAppDrawableMethod(stylerClass);
        Field stylerCtxField = NativeContract.field(stylerClass, "context", Context.class);
        hooks.add(
                module.hook(convertAppDrawable)
                        .setId("dressroom-advanced.shortcut-styler-convert")
                        .intercept(
                                chain -> {
                                    ResolvedGlyph pending = PENDING_GLYPH.get();
                                    if (pending == null) return chain.proceed();
                                    Object[] args = cloneArgs(chain);
                                    Context ctx = (Context) stylerCtxField.get(chain.getThisObject());
                                    Drawable replacement =
                                            pending.toDrawable(
                                                    ctx != null ? ctx.getResources() : null);
                                    if (replacement != null) args[0] = replacement;
                                    args[3] = Boolean.TRUE;
                                    args[6] = 0.0f;
                                    if (pending.normalizedAdaptive && args.length > 7) {
                                        args[7] = Boolean.FALSE;
                                    }
                                    Boolean prevBypass = BYPASS_ICON_PACK.get();
                                    BYPASS_ICON_PACK.set(Boolean.TRUE);
                                    try {
                                        return chain.proceed(args);
                                    } finally {
                                        restoreThreadLocal(BYPASS_ICON_PACK, prevBypass);
                                    }
                                })
                        ::unhook);
    }

    private static void installLegacySystemUi(
            DressroomModule module,
            ClassLoader loader,
            HookTransaction hooks,
            Class<?> managerClass,
            Field mgrCtxField,
            Method getActiveIconPackage)
            throws ReflectiveOperationException {
        Class<?> shortcutDataClass =
                Class.forName(
                        "com.android.systemui.statusbar.KeyguardShortcutManager$ShortcutData",
                        false,
                        loader);
        Field shortcutsDataField = findFieldByName(managerClass, "shortcutsData");
        Field settingsField = findFieldByName(managerClass, "settingsHelper");
        Field userInteractorField = findOptionalFieldByName(managerClass, "selectedUserInteractor");
        Field userTrackerField = findOptionalFieldByName(managerClass, "userTracker");
        Field brightnessField = findOptionalFieldByName(managerClass, "wallpaperBrightness");
        Field reduceTransField = findOptionalFieldByName(managerClass, "isReduceTransparencyEnabled");

        Field dataComponentField =
                NativeContract.field(shortcutDataClass, "componentName", ComponentName.class);

        Method scaleIconMethod = findMethodWithParams(managerClass, "scaleIcon", Bitmap.class, boolean.class);
        Method circleBitmapMethod = findMethodWithParams(managerClass, "getCircleBitmap", Bitmap.class, float.class);
        Method supportBlurMethod = findOptionalMethod(managerClass, "isSupportBlur");

        Method accessIsMono =
                managerClass.getDeclaredMethod("access$isMonotoneIconRequired", managerClass, int.class);
        accessIsMono.setAccessible(true);
        hooks.add(
                module.hook(accessIsMono)
                        .setId("dressroom-advanced.shortcut-80-is-mono")
                        .intercept(
                                chain -> {
                                    Object mgr = chain.getArg(0);
                                    int slot = ((Number) chain.getArg(1)).intValue();
                                    ResolvedGlyph resolved =
                                            resolveLegacySlot(
                                                    mgr,
                                                    slot,
                                                    mgrCtxField,
                                                    shortcutsDataField,
                                                    dataComponentField,
                                                    settingsField,
                                                    getActiveIconPackage,
                                                    userInteractorField,
                                                    userTrackerField);
                                    return resolved != null ? Boolean.TRUE : chain.proceed();
                                })
                        ::unhook);

        Method accessGetIcon =
                managerClass.getDeclaredMethod(
                        "access$getShortcutIcon",
                        managerClass,
                        ActivityInfo.class,
                        boolean.class,
                        int.class);
        accessGetIcon.setAccessible(true);
        hooks.add(
                module.hook(accessGetIcon)
                        .setId("dressroom-advanced.shortcut-80-get-icon")
                        .intercept(
                                chain -> {
                                    Object mgr = chain.getArg(0);
                                    boolean isPanel = Boolean.TRUE.equals(chain.getArg(2));
                                    int slot = ((Number) chain.getArg(3)).intValue();
                                    ResolvedGlyph resolved =
                                            resolveLegacySlot(
                                                    mgr,
                                                    slot,
                                                    mgrCtxField,
                                                    shortcutsDataField,
                                                    dataComponentField,
                                                    settingsField,
                                                    getActiveIconPackage,
                                                    userInteractorField,
                                                    userTrackerField);
                                    if (resolved == null) return chain.proceed();
                                    if (!resolved.normalizedAdaptive) {
                                        Boolean prevBypass = BYPASS_ICON_PACK.get();
                                        BYPASS_ICON_PACK.set(Boolean.TRUE);
                                        try {
                                            return chain.proceed();
                                        } finally {
                                            restoreThreadLocal(BYPASS_ICON_PACK, prevBypass);
                                        }
                                    }
                                    Context ctx = (Context) mgrCtxField.get(mgr);
                                    Drawable glyphDrawable =
                                            resolved.toDrawable(
                                                    ctx != null ? ctx.getResources() : null);
                                    if (glyphDrawable == null) return chain.proceed();
                                    return renderLegacyMonochromeIcon(
                                            mgr,
                                            ctx,
                                            glyphDrawable,
                                            isPanel,
                                            scaleIconMethod,
                                            circleBitmapMethod,
                                            brightnessField,
                                            reduceTransField,
                                            supportBlurMethod);
                                })
                        ::unhook);
    }

    private static Drawable renderLegacyMonochromeIcon(
            Object mgr,
            Context ctx,
            Drawable src,
            boolean isPanel,
            Method scaleIconMethod,
            Method circleBitmapMethod,
            Field brightnessField,
            Field reduceTransField,
            Method supportBlurMethod) {
        if (ctx == null || src == null) return src;
        try {
            int size = 256;
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            bmp.setDensity(ctx.getResources().getDisplayMetrics().densityDpi);
            Canvas c = new Canvas(bmp);
            src.setBounds(0, 0, size, size);
            src.draw(c);

            if (scaleIconMethod != null) {
                bmp = (Bitmap) scaleIconMethod.invoke(mgr, bmp, false);
            }
            if (circleBitmapMethod != null) {
                bmp = (Bitmap) circleBitmapMethod.invoke(mgr, bmp, 0.0f);
            }
            BitmapDrawable result = new BitmapDrawable(ctx.getResources(), bmp);
            if (!isPanel) {
                int brightness = brightnessField != null ? brightnessField.getInt(mgr) : 0;
                boolean reduce = reduceTransField != null && reduceTransField.getBoolean(mgr);
                boolean supportBlur =
                        supportBlurMethod == null
                                || Boolean.TRUE.equals(supportBlurMethod.invoke(mgr));
                int color = (brightness > 95 || reduce) ? -16711422 : -328961;
                if (supportBlur) {
                    result.mutate().setColorFilter(new BlendModeColorFilter(color, BlendMode.SRC_ATOP));
                }
            }
            return result;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return src;
        }
    }

    private static ResolvedGlyph resolveLegacySlot(
            Object mgr,
            int slot,
            Field mgrCtxField,
            Field shortcutsDataField,
            Field dataComponentField,
            Field settingsField,
            Method getActiveIconPackage,
            Field userInteractorField,
            Field userTrackerField)
            throws IllegalAccessException {
        if (mgr == null || slot < 0 || slot >= 2) return null;
        Context ctx = (Context) mgrCtxField.get(mgr);
        int currentMode = mode(ctx);
        if (ctx != null) lastObservedMode = currentMode;
        if (currentMode != MODE_OFF) featureEverActive = true;
        if (currentMode == MODE_OFF) return null;
        Object arr = shortcutsDataField.get(mgr);
        if (arr == null || slot >= Array.getLength(arr)) return null;
        Object data = Array.get(arr, slot);
        if (data == null) return null;
        ComponentName cn = (ComponentName) dataComponentField.get(data);
        if (cn == null) return null;
        boolean hasPack =
                readHasActiveIconPack(settingsField.get(mgr), getActiveIconPackage, ctx);
        int userId = readSelectedUserId(mgr, userInteractorField, userTrackerField);
        return resolveForComponent(ctx, cn, userId, currentMode, hasPack);
    }

    private static void installAffordanceViewSync(
            DressroomModule module, ClassLoader loader, HookTransaction hooks) {
        try {
            Class<?> affordanceClass =
                    Class.forName(
                            "com.android.systemui.statusbar.KeyguardSecAffordanceView",
                            false,
                            loader);
            Method setImageDrawable =
                    NativeContract.method(affordanceClass, "setImageDrawable", void.class, Drawable.class);
            Method setFgCircleColor =
                    NativeContract.method(affordanceClass, "setForegroundCircleColor", void.class);
            Method updateBgBlur =
                    NativeContract.method(affordanceClass, "updateBgBlur", void.class, boolean.class);
            Field stateControllerField =
                    findOptionalFieldByName(affordanceClass, "mKeyguardStateController");
            Method isVisibleMethod =
                    stateControllerField != null
                            ? stateControllerField.getType().getMethod("isVisible")
                            : null;
            hooks.add(
                    module.hook(setImageDrawable)
                            .setId("dressroom-advanced.shortcut-affordance-sync")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        Object view = chain.getThisObject();
                                        if (view instanceof android.view.View v) {
                                            if (featureEverActive || mode(v.getContext()) != MODE_OFF) {
                                                try {
                                                    setFgCircleColor.invoke(view);
                                                    boolean visible = false;
                                                    if (stateControllerField != null
                                                            && isVisibleMethod != null) {
                                                        Object sc = stateControllerField.get(view);
                                                        visible =
                                                                sc != null
                                                                        && Boolean.TRUE.equals(
                                                                                isVisibleMethod
                                                                                        .invoke(
                                                                                                sc));
                                                    }
                                                    updateBgBlur.invoke(view, visible);
                                                    v.invalidate();
                                                } catch (ReflectiveOperationException
                                                        | RuntimeException ignored) {
                                                }
                                            }
                                        }
                                        return result;
                                    })
                            ::unhook);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private static void captureManager(Object manager, Field ctxField) {
        if (manager == null) return;
        shortcutManagerRef = new WeakReference<>(manager);
        try {
            Context ctx = (Context) ctxField.get(manager);
            if (ctx != null && lastObservedMode < 0) {
                lastObservedMode = mode(ctx);
                if (lastObservedMode != MODE_OFF) featureEverActive = true;
            }
        } catch (IllegalAccessException | RuntimeException ignored) {
        }
    }

    private static boolean readHasActiveIconPack(
            Object settingsHelper, Method getActiveIconPackage, Context ctx) {
        if (settingsHelper != null && getActiveIconPackage != null) {
            Boolean prev = BYPASS_ICON_PACK.get();
            BYPASS_ICON_PACK.set(Boolean.FALSE);
            try {
                Object val = getActiveIconPackage.invoke(settingsHelper);
                return val instanceof String s && !s.isEmpty();
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            } finally {
                restoreThreadLocal(BYPASS_ICON_PACK, prev);
            }
        }
        return isRealIconPackActive(ctx);
    }

    private static int readSelectedUserId(
            Object owner, Field interactorField, Field trackerField) {
        try {
            if (interactorField != null) {
                Object interactor = interactorField.get(owner);
                if (interactor != null) {
                    Method m = interactor.getClass().getMethod("getSelectedUserId");
                    Object val = m.invoke(interactor);
                    if (val instanceof Number n) return n.intValue();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            if (trackerField != null) {
                Object tracker = trackerField.get(owner);
                if (tracker != null) {
                    Method m = tracker.getClass().getMethod("getUserId");
                    Object val = m.invoke(tracker);
                    if (val instanceof Number n) return n.intValue();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return -1;
    }

    private static Method findConvertAppDrawableMethod(Class<?> stylerClass)
            throws NoSuchMethodException {
        for (Method m : stylerClass.getDeclaredMethods()) {
            if (!m.getName().equals("convertAppDrawable")) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length >= 8
                    && params[0] == Drawable.class
                    && params[1] == boolean.class
                    && params[2] == String.class
                    && params[3] == boolean.class
                    && params[4] == boolean.class
                    && params[5] == int.class
                    && params[6] == float.class
                    && params[7] == boolean.class) {
                m.setAccessible(true);
                return m;
            }
        }
        throw new NoSuchMethodException(
                "Missing convertAppDrawable on " + stylerClass.getName());
    }

    private static Field findFieldByName(Class<?> owner, String name) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Field findOptionalFieldByName(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method findMethodWithParams(Class<?> owner, String name, Class<?>... params) {
        try {
            Method m = owner.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Method findOptionalMethod(Class<?> owner, String name, Class<?>... params) {
        try {
            Method m = owner.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Object[] cloneArgs(
            io.github.libxposed.api.XposedInterface.Chain chain) {
        int count = chain.getArgs().size();
        Object[] out = new Object[count];
        for (int i = 0; i < count; i++) out[i] = chain.getArg(i);
        return out;
    }

    private static <T> void restoreThreadLocal(ThreadLocal<T> tl, T prev) {
        if (prev == null) tl.remove();
        else tl.set(prev);
    }

    private static boolean hasClass(ClassLoader loader, String name) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
