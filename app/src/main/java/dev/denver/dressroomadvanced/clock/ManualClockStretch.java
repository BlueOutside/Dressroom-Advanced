package dev.denver.dressroomadvanced;

import android.graphics.Rect;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;

/** Manual glyph heights do not need a wallpaper detector or a position suggester. */
final class ManualClockStretch {
    static final String CLOCK_STYLE = "manualClockStyle";

    private ManualClockStretch() {}

    static boolean clockStyle(Object renderer) {
        return renderer != null && ClockBinding.of(renderer).clockStyle;
    }

    static boolean supported(Object data, Object renderer) throws ReflectiveOperationException {
        if (data == null) return false;
        boolean nativeSupported = Boolean.TRUE.equals(Reflect.call(data, "getStretchable"));
        if (nativeSupported) return true;
        if (!clockStyle(renderer) || !stretchFont(data)) return false;
        try {
            Class<?> extension = Class.forName(
                    "com.samsung.android.clockpack.plugins.clock.extension.FontExtension",
                    false, renderer.getClass().getClassLoader());
            return extension.isInstance(renderer);
        } catch (ClassNotFoundException unavailable) {
            return false;
        }
    }

    static boolean restorable(Object data, Bundle profile) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(Reflect.call(data, "getStretchable"))
                || profile != null && profile.getBoolean(CLOCK_STYLE)
                        && profile.getBoolean("manual") && stretchFont(data)
                        && SavedStretch.heights(profile.getFloatArray("manualHeights")) != null;
    }

    private static boolean stretchFont(Object data) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(Reflect.call(
                Reflect.call(data, "getClockFontData"), "isStretchableFont"));
    }

    /** Same padding-adjusted ratio as Samsung's calculateStretchHeightList. */
    static float heightRatio(int minimum, int target, int padding, float scale) {
        if (padding < 0 || !Float.isFinite(scale) || scale <= 0f) return Float.NaN;
        float inset = padding * scale;
        float base = minimum - inset, requested = target - inset;
        if (!Float.isFinite(inset) || base <= 0f || requested <= 0f) return Float.NaN;
        float ratio = requested / base;
        return Float.isFinite(ratio) && ratio > 0f ? ratio : Float.NaN;
    }

    static List<Float> heights(List<Rect> minimum, List<Rect> target, int padding, float scale) {
        if (minimum == null || target == null || minimum.isEmpty() || minimum.size() > 12
                || minimum.size() != target.size()) return null;
        ArrayList<Float> result = new ArrayList<>(minimum.size());
        for (int i = 0; i < minimum.size(); i++) {
            Rect low = minimum.get(i), high = target.get(i);
            if (low == null || high == null) return null;
            float ratio = heightRatio(low.height(), high.height(), padding, scale);
            if (!Float.isFinite(ratio)) return null;
            result.add(ratio);
        }
        return result;
    }
}
