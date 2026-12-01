package dev.denver.dressroomadvanced;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;

/** Keep the editor's enabled blur available while its preview is being manipulated. */
final class EditorClockBlurAvailability {
    private static final ThreadLocal<Boolean> checking = new ThreadLocal<>();
    private static boolean installed;
    private static Context context;

    static void install(DressroomModule module, ClassLoader loader)
            throws ReflectiveOperationException, java.io.IOException {
        if (installed || !module.inEditorProcess()) return;
        String anchor = "onClockInternalAnimationStateChanged: running=";
        Class<?> callback;
        try { callback = Class.forName(
                "com.samsung.android.clockpack.plugins.clock.extension.ClockBlurExtensionCallback",
                false, loader); }
        catch (ClassNotFoundException olderEditor) { return; }
        Set<Method> readers = new LinkedHashSet<>();
        for (var body : DexSignatures.find(loader, Set.of(anchor))) {
            if (!body.anchors().containsKey(anchor)) continue;
            Class<?> type = body.method(loader).getDeclaringClass();
            if (callback.isAssignableFrom(type)) readers.add(type.getDeclaredMethod("isClockBlurAvailable"));
        }
        if (readers.isEmpty()) return; // Older providers keep their existing lifecycle.
        if (readers.size() != 1) throw new NoSuchMethodException("Ambiguous editor clock blur callback");
        Method available = readers.iterator().next();
        Set<Method> idle = new LinkedHashSet<>();
        boolean enabledCheck = false;
        for (var call : DexSignatures.body(available).calls()) {
            if (!call.result().equals("Z") || !call.parameters().isEmpty()) continue;
            if (call.owner().equals("Lcom/samsung/android/lockscreen/editor/item/domain/entity/item/clock/ClockData;")) {
                if (call.name().equals("isBlurEffectEnabled")) enabledCheck = true;
                else idle.add(call.method(loader));
            } else if (call.owner().equals("Lcom/samsung/android/lockscreen/editor/item/domain/entity/preview/PreviewState;")) {
                idle.add(call.method(loader));
            }
        }
        if (!enabledCheck || idle.size() != 2)
            throw new NoSuchMethodException("Editor blur callback no longer has two idle gates");
        try (HookTransaction hooks = new HookTransaction()) {
            for (Method gate : idle) {
                hooks.add(module.hook(gate).setId("dressroom-advanced.editor-live-blur-idle")
                        .intercept(chain -> Boolean.TRUE.equals(checking.get()) ? true : chain.proceed())::unhook);
                module.deoptimize(gate);
            }
            hooks.add(module.hook(available).setId("dressroom-advanced.editor-live-clock-availability")
                    .intercept(chain -> {
                        if (context == null) context = (Context) Class.forName("android.app.ActivityThread")
                                .getMethod("currentApplication").invoke(null);
                        if (context == null || !BlurAppearance.liveWindowBlurAllowed(context)) return chain.proceed();
                        Boolean previous = checking.get();
                        checking.set(true);
                        try { return chain.proceed(); }
                        finally { if (previous == null) checking.remove(); else checking.set(previous); }
                    })::unhook);
            module.deoptimize(available);
            hooks.commit();
            installed = true;
            android.util.Log.i(DressroomModule.TAG, "Editor live clock blur availability installed");
        }
    }
}
