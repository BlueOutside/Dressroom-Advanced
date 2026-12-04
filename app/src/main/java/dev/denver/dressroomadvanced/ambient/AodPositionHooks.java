package dev.denver.dressroomadvanced;

import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Observe completed native dispatch. Never register/replace Samsung's component listeners. */
final class AodPositionHooks {
    private static final Set<ClassLoader> installed = Collections.newSetFromMap(new WeakHashMap<>());
    private AodPositionHooks() {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        try {
            var binding = AodPositionContract.select(DexSignatures.find(loader, AodPositionContract.ANCHORS));
            Method all = binding.all().method(loader), one = binding.one().method(loader);
            Field context = contextField(all.getDeclaringClass());
            try (HookTransaction hooks = new HookTransaction()) {
                for (Method method : new Method[]{all, one}) {
                    var handle = module.hook(method).setId("dressroom-advanced.native-aod-position-" + method.getParameterCount())
                            .intercept(chain -> {
                                Object result = chain.proceed();
                                try {
                                    Integer display = displayId(context, chain.getThisObject());
                                    AodPositionUpdates.changed(loader, display);
                                } catch (RuntimeException | LinkageError error) {
                                    DressroomModule.note("Native AOD position observation", error);
                                }
                                return result;
                            });
                    hooks.add(handle::unhook);
                    module.deoptimize(method);
                }
                hooks.commit(); installed.add(loader);
                android.util.Log.i(DressroomModule.TAG, "Native AOD position dispatch installed");
            }
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | LinkageError unavailable) {
            DressroomModule.note("Optional native AOD position dispatch", unavailable);
        }
    }

    private static Field contextField(Class<?> owner) {
        try { return NativeContract.findField(owner, null, Context.class); }
        catch (NoSuchFieldException ambiguous) { return null; }
    }

    private static Integer displayId(Field field, Object manager) {
        if (field == null) return null;
        try {
            if (field.get(manager) instanceof Context context && context.getDisplay() != null)
                return context.getDisplay().getDisplayId();
        } catch (IllegalAccessException | RuntimeException unavailable) { /* Not every Context is display-aware. */ }
        return null;
    }
}
