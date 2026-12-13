package dev.denver.dressroomadvanced;

import android.content.pm.ApplicationInfo;
import dalvik.system.PathClassLoader;
import java.lang.reflect.Method;
import java.util.Map;

/** Loads native metadata/DTOs in an isolated app_process, never SystemUI's live singleton graph. */
public final class NativeBatteryCardProbe {
    private static int checks;
    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
        checks++;
    }
    private static ApplicationInfo application(Object packages, String name) throws Exception {
        return (ApplicationInfo) Reflect.call(packages, "getApplicationInfo", name, 0L, 0);
    }
    public static void main(String[] args) throws Exception {
        Object packages = Class.forName("android.app.AppGlobals").getMethod("getPackageManager").invoke(null);
        ApplicationInfo provider = application(packages, "com.samsung.android.app.aodservice");
        if (provider == null) provider = application(packages, "com.samsung.android.app.clockpack");
        if (provider == null) throw new IllegalStateException("No installed native clock provider");
        ApplicationInfo systemUi = application(packages, "com.android.systemui");
        String path = args.length > 0 ? args[0] : provider.sourceDir;
        if (systemUi != null) path += java.io.File.pathSeparator + systemUi.sourceDir;
        ClassLoader loader = new PathClassLoader(path, NativeBatteryCardProbe.class.getClassLoader());
        Class<?> owner = Class.forName("com.samsung.android.app.facewidget.domain.NowBarItemManager", false, loader);
        Class<?> card = Class.forName("com.samsung.android.app.facewidget.presentation.NowBarBatteryCardView", false, loader);
        Class<?> data = Class.forName("com.samsung.android.uniform.widget.battery.BatteryData", false, loader);
        Class<?> item = Class.forName("com.android.systemui.plugins.keyguardstatusview.NowBarItem", false, loader);
        var binding = NativeBatteryCardBinding.resolve(owner, card, data, item);
        check(binding != null, "Real installed provider resolves without instantiating the card or manager");
        Object first = data.getConstructor().newInstance();
        data.getMethod("setBatteryLevel", int.class).invoke(first, 73);
        Method copy = null;
        for (Method method : data.getDeclaredMethods()) {
            if (method.getName().equals("clone") && method.getParameterCount() == 0
                    && method.getReturnType() == data && !method.isBridge()) copy = method;
        }
        check(copy != null, "Real native data has a typed independent-copy API");
        Object snapshot = copy.invoke(first);
        check(snapshot != first && data.isInstance(snapshot), "Native copy does not share the original DTO");
        Object nativeItem = item.getConstructor().newInstance();
        binding.setPayload(nativeItem, snapshot);
        check(item.getMethod("getObject").invoke(nativeItem) == snapshot, "Real typed payload reaches NowBarItem");
        NativeNowBarCapabilities.nativeBindings(loader, item, true);
        var states = NativeNowBarCapabilities.class.getDeclaredField("states"); states.setAccessible(true);
        Object state = ((Map<?, ?>) states.get(null)).get(loader);
        var battery = state.getClass().getDeclaredField("battery"); battery.setAccessible(true);
        check(battery.getBoolean(state), "A supported real typed API is advertised instead of hidden");
        System.out.println("NativeBatteryCardProbe: " + checks + " checks passed (" + provider.packageName + ")");
    }
}
