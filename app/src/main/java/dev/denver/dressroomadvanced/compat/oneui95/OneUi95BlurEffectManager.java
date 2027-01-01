package dev.denver.dressroomadvanced;

import android.content.Context;
import java.lang.reflect.Field;

/**
 * One UI 9.5 adapter for {@code BlurEffectManager}'s {@link Context} field in
 * {@code AODService_v80.apk}, where {@code context} may be renamed or removed.
 */
final class OneUi95BlurEffectManager {

    private OneUi95BlurEffectManager() {}

    static Field resolveContextField(Class<?> manager) {
        try {
            return NativeContract.field(manager, "context", Context.class);
        } catch (NoSuchFieldException renamed) {
            try {
                return NativeContract.findField(manager, null, Context.class);
            } catch (NoSuchFieldException absent) {
                // AODService_v80 on One UI 9.5 removed the Context field;
                // LiveWallpaperBlur falls back to resolveAppContext().
                return null;
            }
        }
    }
}
