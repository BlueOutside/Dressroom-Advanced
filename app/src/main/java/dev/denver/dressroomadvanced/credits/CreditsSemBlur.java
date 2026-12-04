package dev.denver.dressroomadvanced;

import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** Samsung's own window blur. Stable framework API names, resolved once per scene. */
final class CreditsSemBlur {
    private final Constructor<?> constructor;
    private final Method radius, preset, corners, bitmap, build, submit;
    private CreditsSemBlur() throws ReflectiveOperationException {
        Class<?> info = Class.forName("android.view.SemBlurInfo");
        Class<?> builder = Class.forName("android.view.SemBlurInfo$Builder");
        constructor = builder.getConstructor(int.class);
        radius = builder.getMethod("setRadius", int.class);
        preset = builder.getMethod("setColorCurvePreset", int.class);
        corners = builder.getMethod("setBackgroundCornerRadius", float.class);
        bitmap = builder.getMethod("setBitmap", android.graphics.Bitmap.class);
        build = builder.getMethod("build");
        submit = View.class.getMethod("semSetBlurInfo", info);
    }
    static CreditsSemBlur create(Context context) {
        try {
            if (Settings.System.getInt(context.getContentResolver(), "accessibility_reduce_transparency", 0) != 0
                    || Settings.Global.getInt(context.getContentResolver(), "disable_window_blurs", 0) != 0)
                return null;
            WindowManager manager = context.getSystemService(WindowManager.class);
            if ((manager == null || !manager.isCrossWindowBlurEnabled()) && !samsungWindowBlur()) {
                return null;
            }
            return new CreditsSemBlur();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            android.util.Log.w("DressroomCredits", "Samsung blur binding unavailable", error);
            return null;
        }
    }
    private static boolean samsungWindowBlur() {
        try {
            return Class.forName("com.samsung.android.rune.CoreRune")
                    .getField("FW_WINDOW_BLUR_SUPPORTED").getBoolean(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            try {
                Class<?> feature = Class.forName("com.samsung.android.feature.SemFloatingFeature");
                Object instance = feature.getMethod("getInstance").invoke(null);
                return Boolean.TRUE.equals(feature.getMethod("getBoolean", String.class).invoke(instance,
                        "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_3D_SURFACE_TRANSITION_FLAG"));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return false;
            }
        }
    }
    boolean apply(View view, int blurRadius, float cornerRadius) {
        try {
            Object builder = constructor.newInstance(0);
            // Same dark appearance preset as My Devices' BaseFragment.setupBackground.
            preset.invoke(builder, 135);
            radius.invoke(builder, blurRadius);
            corners.invoke(builder, cornerRadius);
            submit.invoke(view, build.invoke(builder));
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            android.util.Log.w("DressroomCredits", "Samsung blur unavailable", error);
            return false;
        }
    }
    boolean applyCaptured(View view, android.graphics.Bitmap image, int blurRadius) {
        return applyCaptured(view, image, blurRadius, true);
    }
    boolean applyCaptured(View view, android.graphics.Bitmap image, int blurRadius, boolean backdropTint) {
        try {
            Object builder = constructor.newInstance(1);
            bitmap.invoke(builder, image);
            if (backdropTint) preset.invoke(builder, 135);
            radius.invoke(builder, blurRadius);
            submit.invoke(view, build.invoke(builder));
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            android.util.Log.w("DressroomCredits", "Samsung wallpaper blur unavailable", error);
            return false;
        }
    }
    void clear(View view) {
        try { submit.invoke(view, new Object[] {null}); }
        catch (ReflectiveOperationException | RuntimeException ignored) { }
    }
}
