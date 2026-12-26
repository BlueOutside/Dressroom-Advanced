package dev.denver.dressroomadvanced;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * One UI 9.5 adapter for {@code FaceWidgetClockPage}'s primary {@code AbsClockView} field.
 *
 * <p>In One UI 9.5, {@code FaceWidgetClockPage} declares both {@code AbsClockView V} and a
 * subclass field (e.g. {@code aod.vy4 W}), causing {@link NativeContract#findField} to throw
 * {@code Ambiguous fields}. Preferring the exact {@code AbsClockView} type resolves the primary
 * clock field cleanly while keeping One UI 9 behavior intact.
 */
final class OneUi95MediaClockPage {

    private OneUi95MediaClockPage() {}

    static Field resolveClockField(Class<?> page, Class<?> baseClockClass)
            throws NoSuchFieldException {
        try {
            return NativeContract.findField(page, null, baseClockClass);
        } catch (NoSuchFieldException ambiguous) {
            Field exactMatch = null;
            for (Class<?> current = page; current != null; current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    if (field.getType().equals(baseClockClass)) {
                        if (exactMatch != null) {
                            throw ambiguous;
                        }
                        field.setAccessible(true);
                        exactMatch = field;
                    }
                }
                if (exactMatch != null) {
                    return exactMatch;
                }
            }
            throw ambiguous;
        }
    }
}
