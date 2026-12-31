package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.view.View;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

/** Share the framework fallback for editor software capture and whole-clock depth. */
final class ViewDrawHooks {
    private static final DrawHookLeases leases = new DrawHookLeases();
    private static Method draw;

    static synchronized Runnable acquire(XposedModule module, int owner)
            throws ReflectiveOperationException {
        if (draw == null) draw = View.class.getDeclaredMethod("draw", Canvas.class);
        try (HookTransaction hooks = new HookTransaction()) {
            Runnable release = leases.acquire(owner, () -> module.hook(draw)
                    .setId("dressroom-advanced.view-draw")
                    .intercept(ViewDrawHooks::dispatch)::unhook);
            hooks.add(release);
            if (owner == DrawHookLeases.CAPTURE)
                HookPreparation.deoptimize(draw, module::deoptimize);
            hooks.commit();
            return release;
        }
    }

    private static Object dispatch(XposedInterface.Chain chain) throws Throwable {
        int active = leases.active();
        if ((active & DrawHookLeases.CAPTURE) != 0 && EditorBlurCapture.drawRoot(chain))
            return null;
        return (active & DrawHookLeases.DEPTH) != 0
                ? DepthEffects.drawClock(chain) : chain.proceed();
    }
}
