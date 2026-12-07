package dev.denver.dressroomadvanced;

public final class ManualClockStretchTest {
    private static int checks;

    private static void ratio(float actual, float expected) {
        if (Math.abs(actual - expected) > .00001f || !Float.isFinite(actual))
            throw new AssertionError(actual + " != " + expected);
        checks++;
    }

    private static void rejected(int minimum, int target, int padding, float scale) {
        if (Float.isFinite(ManualClockStretch.heightRatio(minimum, target, padding, scale)))
            throw new AssertionError("Invalid measurement accepted");
        checks++;
    }

    public static void main(String[] args) {
        ratio(ManualClockStretch.heightRatio(120, 120, 20, 1f), 1f);
        ratio(ManualClockStretch.heightRatio(120, 220, 20, 1f), 2f);
        ratio(ManualClockStretch.heightRatio(110, 210, 20, .5f), 2f);
        ratio(ManualClockStretch.heightRatio(240, 440, 20, 2f), 2f);
        ratio(ManualClockStretch.heightRatio(100, 333, 0, 1f), 3.33f);
        for (int height = 50; height < 400; height += 7) {
            float previous = 0f;
            for (int target = height; target < height * 3; target += 13) {
                float actual = ManualClockStretch.heightRatio(height, target, 8, .75f);
                ratio(actual, (target - 6f) / (height - 6f));
                if (actual < previous) throw new AssertionError("Non-monotonic manual stretch");
                previous = actual;
            }
        }
        rejected(0, 100, 0, 1f);
        rejected(100, 0, 0, 1f);
        rejected(20, 200, 20, 1f);
        rejected(100, 20, 20, 1f);
        rejected(100, 200, -1, 1f);
        rejected(100, 200, 0, 0f);
        rejected(100, 200, 0, -1f);
        rejected(100, 200, 1, Float.NaN);
        rejected(100, 200, 1, Float.POSITIVE_INFINITY);
        rejected(100, 200, Integer.MAX_VALUE, Float.MAX_VALUE);
        System.out.println("Manual Clock Style height ratios: " + checks + " checks passed");
    }
}
