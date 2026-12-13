package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;
import android.view.View;

import java.util.IllegalFormatException;
import java.util.Locale;

/**
 * Resolves localized strings from this module's own APK resources in both module activities and
 * hooked host processes (Dressroom, SystemUI, AOD, ClockPack), tracking host locale changes and
 * falling back cleanly in JVM contract tests.
 */
public final class ModuleStrings {
    static final String MODULE_PACKAGE = "dev.denver.dressroomadvanced";

    private static final Object LOCK = new Object();
    private static volatile ApplicationInfo moduleInfo;
    private static Configuration cachedConfiguration;
    private static Resources cachedResources;

    private ModuleStrings() {}

    static void setModuleInfo(ApplicationInfo info) {
        moduleInfo = info;
        synchronized (LOCK) {
            cachedResources = null;
            cachedConfiguration = null;
        }
    }

    public static Resources resources(Context context) {
        if (context == null) return null;
        try {
            if (MODULE_PACKAGE.equals(context.getPackageName())) {
                return context.getResources();
            }
            Resources hostResources = context.getResources();
            if (hostResources == null) return null;
            Configuration configuration = new Configuration(hostResources.getConfiguration());
            LocaleList selected = AppLanguage.hostLocales(context);
            if (selected != null && !selected.isEmpty()) configuration.setLocales(selected);
            synchronized (LOCK) {
                if (cachedResources != null && configuration.equals(cachedConfiguration)) {
                    return cachedResources;
                }
            }
            Resources resolved = loadModuleResources(context, configuration);
            if (resolved != null) {
                synchronized (LOCK) {
                    cachedResources = resolved;
                    cachedConfiguration = new Configuration(configuration);
                }
            }
            return resolved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Resources loadModuleResources(Context host, Configuration configuration) {
        try {
            Context pkgCtx =
                    host.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
            if (configuration != null) {
                Context localized = pkgCtx.createConfigurationContext(configuration);
                if (localized != null && localized.getResources() != null) {
                    return localized.getResources();
                }
            }
            return pkgCtx.getResources();
        } catch (Throwable ignored) {
        }
        ApplicationInfo info = moduleInfo;
        if (info != null) {
            try {
                Resources base = host.getPackageManager().getResourcesForApplication(info);
                // Never update a shared host/framework Resources instance in place.
                return new Resources(base.getAssets(), host.getResources().getDisplayMetrics(),
                        configuration);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static String get(Context context, int resId) {
        return getOrFallback(context, resId, "");
    }

    /** Apply the module language direction only to UI created by the module. */
    public static void applyLayoutDirection(View view) {
        if (view == null) return;
        Resources res = resources(view.getContext());
        if (res == null) return;
        view.setLayoutDirection(res.getConfiguration().getLayoutDirection());
        view.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
    }

    public static String get(Context context, int resId, Object... args) {
        return getOrFallback(context, resId, "", args);
    }

    public static String getOrFallback(Context context, int resId, String fallback) {
        Resources res = resources(context);
        if (res != null && resId != 0) {
            try {
                return res.getString(resId);
            } catch (Throwable ignored) {
            }
        }
        return fallback == null ? "" : fallback;
    }

    public static String getOrFallback(
            Context context, int resId, String fallback, Object... args) {
        String template = getOrFallback(context, resId, fallback);
        return formatSafely(localeOf(context), template, args);
    }

    public static String quantity(
            Context context, int pluralsResId, int count, String fallback, Object... args) {
        Resources res = resources(context);
        if (res != null && pluralsResId != 0) {
            try {
                String template = res.getQuantityString(pluralsResId, count);
                return formatSafely(localeOf(context), template, args);
            } catch (Throwable ignored) {
            }
        }
        return formatSafely(localeOf(context), fallback == null ? "" : fallback, args);
    }

    static Locale localeOf(Context context) {
        if (context != null) {
            try {
                Resources res = resources(context);
                if (res != null) {
                    LocaleList locales = res.getConfiguration().getLocales();
                    if (locales != null && !locales.isEmpty()) {
                        return locales.get(0);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return Locale.getDefault();
    }

    static String formatSafely(Locale locale, String template, Object... args) {
        if (template == null) return "";
        if (args == null || args.length == 0) return template;
        try {
            return String.format(locale == null ? Locale.getDefault() : locale, template, args);
        } catch (IllegalFormatException error) {
            return template;
        }
    }
}
