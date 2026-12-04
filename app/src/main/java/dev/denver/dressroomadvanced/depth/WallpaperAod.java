package dev.denver.dressroomadvanced;

import android.content.Context;

final class WallpaperAod {
    static final String CLOCK_BLUR = "keepAodClockBlur";
    static final String MAIN = "aod_show_lockscreen_wallpaper";
    static final String COVER = "aod_show_cover_screen_wallpaper";
    private static Boolean fullscreen;

    private WallpaperAod() {}

    static boolean supported() {
        int version = PlatformGate.oneUiVersion();
        return version >= 90000 && version < 100000 && fullscreenSupported();
    }

    static synchronized boolean fullscreenSupported() {
        if (fullscreen != null) return fullscreen;
        try {
            Class<?> feature = Class.forName("com.samsung.android.feature.SemFloatingFeature");
            Object instance = feature.getMethod("getInstance").invoke(null);
            return fullscreen = (Integer) Reflect.call(
                    instance, "getInt", "SEC_FLOATING_FEATURE_LCD_CONFIG_AOD_FULLSCREEN") > 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return fullscreen = false;
        }
    }

    static boolean shown(Context context) {
        if (!supported()) return false;
        return AodCoordinator.snapshot(context, AodState.UNKNOWN_DISPLAY, ScreenIdentity.current())
                .wallpaperOr(false);
    }
}
