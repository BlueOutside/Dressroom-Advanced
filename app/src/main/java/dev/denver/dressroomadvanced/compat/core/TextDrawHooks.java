package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.widget.TextView;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

/** Apply depth to the completed glyph, including any fullscreen artwork paint. */
final class TextDrawHooks {
    private static final SharedDrawHook hook =
            new SharedDrawHook("dressroom-advanced.text-draw", DrawHookLeases.MEDIA);
    private static Method draw;

    static Runnable acquireMedia(DressroomModule module) throws ReflectiveOperationException {
        return acquire(module, DrawHookLeases.MEDIA);
    }

    static synchronized Runnable acquire(XposedModule module, int owner)
            throws ReflectiveOperationException {
        if (draw == null) draw = TextView.class.getDeclaredMethod("onDraw", Canvas.class);
        return hook.acquire(module, owner, draw, TextDrawHooks::dispatch);
    }

    private static Object dispatch(XposedInterface.Chain chain) throws Throwable {
        int active = hook.active();
        boolean media = (active & DrawHookLeases.MEDIA) != 0;
        return (active & DrawHookLeases.DEPTH) != 0
                ? DepthEffects.drawText(chain, media) : drawContent(chain, media);
    }

    static Object drawContent(XposedInterface.Chain chain, boolean media) throws Throwable {
        return media ? MediaClockContrast.drawText(chain) : chain.proceed();
    }
}
