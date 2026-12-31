package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

final class ViewGroupDrawHooks {
    private static final DrawHookLeases leases = new DrawHookLeases();
    private static boolean deoptimized;
    private static Method draw;

    static synchronized Runnable acquire(XposedModule module, int owner)
            throws ReflectiveOperationException {
        if (draw == null) draw = ViewGroup.class.getDeclaredMethod("dispatchDraw", Canvas.class);
        try (HookTransaction hooks = new HookTransaction()) {
            Runnable release = leases.acquire(owner, () -> module.hook(draw)
                    .setId("dressroom-advanced.group-draw")
                    .intercept(ViewGroupDrawHooks::dispatch)::unhook);
            hooks.add(release);
            if (owner == DrawHookLeases.CLOCK && !deoptimized) {
                module.deoptimize(draw);
                deoptimized = true;
            }
            hooks.commit();
            return release;
        }
    }

    private static Object dispatch(XposedInterface.Chain chain) throws Throwable {
        int active = leases.active();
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
