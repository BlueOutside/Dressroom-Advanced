package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import android.view.View;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Observed native Labs paths, independent of charging state or current AppSearch documents. */
final class NativeNowBarCapabilities {
    static final String BATTERY = "labsBattery", CONTACT = "labsContact",
            FINANCE = "labsFinance", COMMUTE = "labsCommute", SPORTS = "labsSports",
            NAVER = "labsNaver", GEMINI = "labsGemini", BUDS = "labsBuds";
    static final String[] FLAGS = {BATTERY, CONTACT, FINANCE, COMMUTE, SPORTS, NAVER, GEMINI, BUDS};
    private static final Map<ClassLoader, State> states = new WeakHashMap<>();
    private static final class State {
        final Set<String> hooks = new HashSet<>();
        boolean settingsChecked, nativeChecked, battery, contact, gemini, buds;
        long nextReport;
    }
    private NativeNowBarCapabilities() {}

    private static State state(ClassLoader loader) {
        return states.computeIfAbsent(loader, ignored -> new State());
    }

    static synchronized void hooked(ClassLoader loader, String id) {
        if (id.startsWith("dressroom-advanced.labs-")) state(loader).hooks.add(id);
    }

    static synchronized void consumer(ClassLoader loader, String owner, Set<String> anchors) {
        State state = state(loader);
        // Match actual consumers, rather than a key merely registered by SettingsHelper.
        if (owner.endsWith("/AppSearchDBHelper;") && anchors.contains("gemini_space_commute_recap")) {
            state.gemini = true;
        }
        if (owner.endsWith("/FaceWidgetMusicViewModel;") && anchors.contains("buds_enable")) {
            state.buds = true;
        }
    }

    static synchronized void settingsChecked(ClassLoader loader) { state(loader).settingsChecked = true; }

    static synchronized void nativeBindings(ClassLoader loader, Class<?> item, boolean batteryData) {
        State state = state(loader);
        state.nativeChecked = true;
        boolean writable = itemApi(item);
        state.contact = writable && renderer(loader, "NowBarContactCardView");
        state.battery = writable && batteryData && renderer(loader, "NowBarBatteryCardView");
    }

    private static boolean itemApi(Class<?> item) {
        if (item == null) return false;
        try {
            item.getConstructor();
            for (String name : new String[]{"setNotiID", "setNowBarKey", "setNowBarPackage",
                    "setPrimaryInfo", "setNowbarPrimaryInfo"}) item.getMethod(name, String.class);
            item.getMethod("setNowBarViewStyle", int.class);
            item.getMethod("setExtraData", Bundle.class);
            return true;
        } catch (ReflectiveOperationException | LinkageError unavailable) { return false; }
    }

    private static boolean renderer(ClassLoader loader, String simpleName) {
        try {
            // Metadata only: never initialize Samsung classes during module startup.
            return View.class.isAssignableFrom(Class.forName(
                    "com.samsung.android.app.facewidget.presentation." + simpleName, false, loader));
        } catch (ClassNotFoundException | LinkageError unavailable) { return false; }
    }

    static boolean hookSupport(Set<String> hooks, String feature) {
        String prefix = "dressroom-advanced.labs-";
        boolean list = hooks.contains(prefix + "ongoing-list");
        boolean search = hooks.contains(prefix + "google-search-gate");
        return switch (feature) {
            case FINANCE -> list && search && hooks.contains(prefix + "finance-enabled");
            case COMMUTE -> list && search && hooks.contains(prefix + "commute-enabled")
                    && hooks.contains(prefix + "commute-policy");
            case SPORTS -> list && search && hooks.contains(prefix + "filtered-ongoing-list");
            case NAVER -> list && hooks.contains(prefix + "naver-sports-support");
            default -> false;
        };
    }

    static synchronized void publish(Context context, ClassLoader loader) {
        // The manager can expose an AOD package context inside SystemUI. Read the actual
        // Application only after the native live-stack callback has completed.
        Context owner = AodTweaksRuntime.application();
        if (owner == null && context != null) owner = context.getApplicationContext();
        if (owner == null || !"com.android.systemui".equals(owner.getPackageName())) return;
        State state = state(loader);
        if (!state.settingsChecked) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now < state.nextReport) return;
        state.nextReport = now + 60_000L;
        Bundle snapshot = new Bundle();
        snapshot.putBoolean(BATTERY, state.nativeChecked && state.battery);
        snapshot.putBoolean(CONTACT, state.nativeChecked && state.contact);
        for (String feature : new String[]{FINANCE, COMMUTE, SPORTS, NAVER}) {
            snapshot.putBoolean(feature, hookSupport(state.hooks, feature));
        }
        snapshot.putBoolean(GEMINI, state.gemini);
        snapshot.putBoolean(BUDS, state.buds);
        RuntimeDiagnostics.nowBar(owner, snapshot);
    }

    static boolean current(String observedModule, long observedAod, long observedSystemUi,
            String module, long aod, long systemUi) {
        return current(observedModule, observedAod, 0, observedSystemUi, module, aod, 0, systemUi);
    }

    static boolean current(String observedModule, long observedAod, long observedClock, long observedSystemUi,
            String module, long aod, long clock, long systemUi) {
        return module != null && !"Unknown".equals(module) && module.equals(observedModule)
                && (aod > 0 || clock > 0) && systemUi > 0 && observedAod == aod
                && observedClock == clock && observedSystemUi == systemUi;
    }

    static long packageCode(Context context, String name) {
        try { return context.getPackageManager().getPackageInfo(name, 0).getLongVersionCode(); }
        catch (android.content.pm.PackageManager.NameNotFoundException absent) { return 0; }
    }

    static Bundle read(Context context) {
        Bundle value = RuntimeDiagnostics.read(context).getBundle("nowbar");
        if (value == null) return null;
        try {
            var pm = context.getPackageManager();
            var module = pm.getPackageInfo(context.getPackageName(), 0);
            long aod = packageCode(context, "com.samsung.android.app.aodservice");
            long clock = packageCode(context, "com.samsung.android.app.clockpack");
            long systemUi = packageCode(context, "com.android.systemui");
            return current(value.getString("module", "Unknown"), value.getLong("aodCode"),
                    value.getLong("clockCode"), value.getLong("systemUiCode"),
                    module.versionName + " (" + module.getLongVersionCode() + ")",
                    aod, clock, systemUi) ? value : null;
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) { return null; }
    }
}
