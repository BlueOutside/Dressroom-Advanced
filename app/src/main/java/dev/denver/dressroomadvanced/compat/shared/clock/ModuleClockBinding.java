package dev.denver.dressroomadvanced;

import android.view.View;
import android.view.ViewParent;
import java.lang.reflect.Field;
import java.util.List;

/** Optional module wrapper: the native installation method proves which clock it owns. */
final class ModuleClockBinding {
    static final String MODULE = "Lcom/samsung/android/uniform/widget/clock/ModuleClockView;";
    static final String BASE = "Lcom/samsung/android/uniform/widget/clock/AbsClockView;";
    static final String CLOCK = "Lcom/samsung/android/clockpack/plugins/clock/ClockView;";
    private static final ClassValue<ModuleClockBinding> bindings = new ClassValue<>() {
        @Override protected ModuleClockBinding computeValue(Class<?> type) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                if (!DexSignatures.descriptor(current).equals(MODULE)) continue;
                try {
                    ClassLoader loader = current.getClassLoader();
                    Class<?> clock = Class.forName(javaName(CLOCK), false, loader);
                    var method = current.getDeclaredMethod("setClockType", int.class, clock);
                    return new ModuleClockBinding(select(DexSignatures.body(method)).field(loader));
                } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | LinkageError error) {
                    DressroomModule.note("Optional module clock renderer unavailable", error);
                    return new ModuleClockBinding(null);
                }
            }
            return new ModuleClockBinding(null);
        }
    };
    private final Field renderer;

    private ModuleClockBinding(Field renderer) { this.renderer = renderer; }

    static DexSignatures.Member select(DexSignatures.Body body) throws ReflectiveOperationException {
        if (!body.owner().equals(MODULE) || !body.name().equals("setClockType")
                || !body.parameters().equals(List.of("I", CLOCK)) || !body.result().equals("V")
                || (body.access() & 8) != 0)
            throw new NoSuchMethodException("Unverified module clock installation");
        return body.uniqueWrite(MODULE, BASE, null);
    }

    static void prepare(ClassLoader loader) {
        try {
            bindings.get(Class.forName(javaName(MODULE), false, loader));
        } catch (ClassNotFoundException ignored) { /* Older providers have no module wrapper. */ }
        catch (RuntimeException | LinkageError error) {
            DressroomModule.note("Optional module clock preparation unavailable", error);
        }
    }

    private static String javaName(String descriptor) {
        return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    static View renderer(View clock) {
        if (clock == null) return null;
        Field field = bindings.get(clock.getClass()).renderer;
        if (field == null) return clock;
        try {
            if (field.get(clock) instanceof View inner && inner != clock) {
                for (ViewParent parent = inner.getParent(); parent != null;
                        parent = parent.getParent())
                    if (parent == clock) return inner;
            }
        } catch (IllegalAccessException | RuntimeException ignored) { }
        return clock;
    }
}
