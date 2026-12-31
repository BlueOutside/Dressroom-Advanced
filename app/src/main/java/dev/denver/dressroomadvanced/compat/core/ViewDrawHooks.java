package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.view.View;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

/** Share the framework fallback for editor software capture and whole-clock depth. */
final class ViewDrawHooks {
    private static final SharedDrawHook hook =
            new SharedDrawHook("dressroom-advanced.view-draw", DrawHookLeases.CAPTURE);
    private static Method draw;

    static synchronized Runnable acquire(XposedModule module, int owner)
            throws ReflectiveOperationException {
        if (draw == null) draw = View.class.getDeclaredMethod("draw", Canvas.class);
        return hook.acquire(module, owner, draw, ViewDrawHooks::dispatch);
    }

    private static Object dispatch(XposedInterface.Chain chain) throws Throwable {
        int active = hook.active();
        if ((active & DrawHookLeases.CAPTURE) != 0 && EditorBlurCapture.drawRoot(chain))
            return null;
        return (active & DrawHookLeases.DEPTH) != 0
                ? DepthEffects.drawClock(chain) : chain.proceed();
    }
}
