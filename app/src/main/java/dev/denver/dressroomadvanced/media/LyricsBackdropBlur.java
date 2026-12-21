package dev.denver.dressroomadvanced;

import android.graphics.RenderEffect;
import android.graphics.Shader;

/** Neutral Samsung blur shared by video and local-image lyrics backdrops. */
public final class LyricsBackdropBlur {
    public static final float RADIUS_PX = 120f;

    private LyricsBackdropBlur() {}

    public static RenderEffect create(float radius, int width, int height) {
        try {
            Class<?> type = Class.forName("com.samsung.android.graphics.RenderEffectImageFilter");
            Object samsung = type.getConstructor().newInstance();
            type.getMethod("setBlurRadius", float.class).invoke(samsung, radius);
            RenderEffect effect = (RenderEffect) type.getMethod("build", int.class, int.class)
                    .invoke(samsung, Math.max(1, width), Math.max(1, height));
            if (effect != null) return effect;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Same neutral radius when Samsung's optional image filter is unavailable.
        }
        return RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP);
    }
}
