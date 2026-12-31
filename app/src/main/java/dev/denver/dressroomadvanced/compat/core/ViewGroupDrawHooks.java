package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

final class ViewGroupDrawHooks {
    private static final SharedDrawHook hook =
            new SharedDrawHook("dressroom-advanced.group-draw", DrawHookLeases.CLOCK);
    private static Method draw;

    static synchronized Runnable acquire(XposedModule module, int owner)
            throws ReflectiveOperationException {
        if (draw == null) draw = ViewGroup.class.getDeclaredMethod("dispatchDraw", Canvas.class);
        return hook.acquire(module, owner, draw, ViewGroupDrawHooks::dispatch);
    }

    private static Object dispatch(XposedInterface.Chain chain) throws Throwable {
        int active = hook.active();
        boolean clock = (active & DrawHookLeases.CLOCK) != 0;
        View view = clock ? (View) chain.getThisObject() : null;
        if (clock) ClockBlurContinuity.beforeDraw(view);
        Object result = (active & DrawHookLeases.DEPTH) != 0
                ? DepthEffects.dispatchDraw(chain) : chain.proceed();
        // Rebuild glyphs only after the depth layer has restored the canvas.
        if (clock) ClockBlurSync.drawn(view);
        return result;
    }
}
