package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;
import android.view.View;

/** Real Android resource cache checks with synthetic host configurations. No saved state is changed. */
public final class LocalizationResourcesProbe {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void set(String name, Object value) throws Exception {
        var field = AppLanguage.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    private static Object get(String name) throws Exception {
        var field = AppLanguage.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Resources hostResources(Context base, Configuration config) {
        return base.createConfigurationContext(config).getResources();
    }

    static void run(Context base, AndroidProbeActivity.Scene scene) throws Exception {
        checks = 0;
        Object previousRefresh = get("nextRefresh");
        Object previousSelection = get("hostSelection");
        var moduleInfoField = ModuleStrings.class.getDeclaredField("moduleInfo");
        moduleInfoField.setAccessible(true);
        android.content.pm.ApplicationInfo previousModuleInfo =
                (android.content.pm.ApplicationInfo) moduleInfoField.get(null);
        try {
            // This process-local fixture does not contact the settings provider or alter app language.
            set("nextRefresh", Long.MAX_VALUE);
            set("hostSelection", LocaleList.getEmptyLocaleList());
            Configuration configuration = new Configuration(base.getResources().getConfiguration());
            configuration.setLocales(LocaleList.forLanguageTags("en"));
            Resources[] host = {hostResources(base, configuration)};
            Context context = new ContextWrapper(base) {
                @Override public String getPackageName() { return "localization.test.host"; }
                @Override public Resources getResources() { return host[0]; }
                @Override public Context createPackageContext(String pkg, int flags) { return base; }
            };
            ModuleStrings.setModuleInfo(null);
            Resources first = ModuleStrings.resources(context);
            check(first != null, "Module resources must resolve in a foreign host");
            check(first == ModuleStrings.resources(context), "Unchanged configuration reuses the cache");

            configuration.fontScale = 1.65f;
            host[0] = hostResources(base, configuration);
            Resources large = ModuleStrings.resources(context);
            check(large != first && Math.abs(large.getConfiguration().fontScale - 1.65f) < .001f,
                    "Font scale invalidates cached resources");

            configuration.uiMode = (configuration.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                    | Configuration.UI_MODE_NIGHT_YES;
            configuration.densityDpi += 40;
            host[0] = hostResources(base, configuration);
            Resources night = ModuleStrings.resources(context);
            check(night != large && night.getConfiguration().densityDpi == configuration.densityDpi,
                    "Density invalidates cached resources");
            check((night.getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES, "Host night mode is retained");

            configuration.setLocales(LocaleList.forLanguageTags("ar"));
            host[0] = hostResources(base, configuration);
            Resources arabic = ModuleStrings.resources(context);
            check("ar".equals(arabic.getConfiguration().getLocales().get(0).getLanguage()),
                    "System default follows host locales");
            View panel = new View(context);
            scene.attach(panel, 80, 40);
            ModuleStrings.applyLayoutDirection(panel);
            check(panel.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL,
                    "Module-created panels adopt RTL");

            set("hostSelection", LocaleList.forLanguageTags("en"));
            Resources english = ModuleStrings.resources(context);
            check(english != arabic && "en".equals(ModuleStrings.localeOf(context).getLanguage()),
                    "Explicit app language overrides the host and invalidates the cache");
            ModuleStrings.applyLayoutDirection(panel);
            check(panel.getLayoutDirection() == View.LAYOUT_DIRECTION_LTR,
                    "Explicit English restores module panel direction");
            check(host[0].getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL,
                    "Module localization never mutates host resources");
            System.out.println("PASS LocalizationResourcesProbe: " + checks + " checks");
        } finally {
            set("nextRefresh", previousRefresh);
            set("hostSelection", previousSelection);
            ModuleStrings.setModuleInfo(previousModuleInfo);
        }
    }
}
