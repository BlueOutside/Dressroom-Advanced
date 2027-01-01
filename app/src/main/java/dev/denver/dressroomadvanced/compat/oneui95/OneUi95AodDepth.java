package dev.denver.dressroomadvanced;

import android.graphics.Matrix;
import android.view.View;

/**
 * One UI 9.5 AOD depth helper.
 *
 * <p>During AOD/Doze, the lockscreen wallpaper is static (no parallax/motion) and One UI 9.5
 * applies a subtle Doze inset/scale on the AOD wallpaper layer. Skipping {@link WallpaperMotion}
 * and compensating the 1.5% center scale keeps the depth mask aligned with the hat and nose
 * without interfering with burn-in protection.
 */
final class OneUi95AodDepth {

    private static final float AOD_MASK_SCALE_COMPENSATION = 1.015f;

    private OneUi95AodDepth() {}

    static boolean isAodActive(View view, boolean entryAodView) {
        if (entryAodView) return true;
        try {
            Float doze = DepthAodBlend.amount(view);
            return doze != null && doze > 0.5f;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    static void applyAodMaskCompensation(
            Matrix transform, float screenWidth, float screenHeight, float hostX, float hostY) {
        transform.postScale(
                AOD_MASK_SCALE_COMPENSATION,
                AOD_MASK_SCALE_COMPENSATION,
                screenWidth * 0.5f - hostX,
                screenHeight * 0.5f - hostY);
    }
}
