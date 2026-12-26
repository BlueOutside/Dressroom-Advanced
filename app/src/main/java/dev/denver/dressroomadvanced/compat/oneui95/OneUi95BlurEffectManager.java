package dev.denver.dressroomadvanced;

import android.content.Context;
import java.lang.reflect.Field;

/**
 * One UI 9.5 adapter for {@code BlurEffectManager}'s {@link Context} field in
 * {@code AODService_v80.apk}, where {@code context} may be renamed or obfuscated.
 */
final class OneUi95BlurEffectManager {

    private OneUi95BlurEffectManager() {}

    static Field resolveContextField(Class<?> manager) throws NoSuchFieldException {
        try {
            return NativeContract.field(manager, "context", Context.class);
        } catch (NoSuchFieldException renamed) {
            return NativeContract.findField(manager, null, Context.class);
        }
    }
}
