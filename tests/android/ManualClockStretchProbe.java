package dev.denver.dressroomadvanced;

import android.graphics.Rect;
import android.os.Bundle;
import java.util.List;

public final class ManualClockStretchProbe {
    private static int checks;
    public static final class Font {
        boolean supported = true;
        public boolean isStretchableFont() { return supported; }
    }
    public static final class Data {
        final Font font = new Font();
        boolean supported;
        public boolean getStretchable() { return supported; }
        public Font getClockFontData() { return font; }
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    public static void main(String[] args) throws Exception {
        List<Rect> min = List.of(new Rect(0, 0, 50, 120), new Rect(50, 0, 100, 120));
        List<Rect> target = List.of(new Rect(0, 0, 50, 220), new Rect(50, 0, 100, 320));
        List<Float> heights = ManualClockStretch.heights(min, target, 20, 1f);
        check(heights.equals(List.of(2f, 3f)), "Independent glyph heights need native calculator");
        check(min.get(0).height() == 120 && target.get(0).height() == 220,
                "Manual calculation changed native rectangles");
        check(ManualClockStretch.heights(min, List.of(target.get(0)), 20, 1f) == null,
                "Mismatched glyph count accepted");
        check(ManualClockStretch.heights(null, target, 20, 1f) == null, "Missing minimum accepted");
        check(ManualClockStretch.heights(min, target, 120, 1f) == null, "Zero glyph body accepted");
        Data data = new Data();
        Bundle saved = new Bundle();
        saved.putBoolean("manual", true);
        saved.putFloatArray("manualHeights", new float[] {2f, 3f});
        check(!ManualClockStretch.restorable(data, saved), "Untagged unsupported provider enabled");
        saved.putBoolean(ManualClockStretch.CLOCK_STYLE, true);
        check(ManualClockStretch.restorable(data, saved), "Manual Clock Style profile did not restore");
        data.font.supported = false;
        check(!ManualClockStretch.restorable(data, saved), "Unsupported font inherited manual stretch");
        data.font.supported = true;
        saved.putFloatArray("manualHeights", new float[] {Float.NaN});
        check(!ManualClockStretch.restorable(data, saved), "Corrupt manual profile restored");
        saved.putFloatArray("manualHeights", new float[] {2f});
        saved.putBoolean("manual", false);
        check(!ManualClockStretch.restorable(data, saved), "Disabled manual stretch restored");
        data.supported = true;
        check(ManualClockStretch.restorable(data, null), "Native AOD stretch support changed");
        System.out.println("Manual Clock Style editor restoration: " + checks + " checks passed");
    }
}
