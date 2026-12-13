package dev.denver.dressroomadvanced.lyrics;

/**
 * Pure lyrics page timing and styling math, kept free of {@code android.*} so the karaoke rules run
 * under JVM contract tests instead of only on the lock screen.
 */
public final class LyricsTiming {
    /** Upper bound of the distance blur applied to lines away from the current one. */
    public static final float MAX_DISTANCE_BLUR_DP = 10.5f;
    /** Scale used for the tiny parenthesised second voice inside a single lyric line. */
    public static final float BACKGROUND_ASIDE_SCALE = 0.72f;

    private static final float DISTANCE_BLUR_SLOPE_DP = 2.1f;
    private static final float DISTANCE_BLUR_NEAR_DEDUCTION = 0.15f;

    private LyricsTiming() {}

    /**
     * Distance blur for a row that is not the active line, in dp.
     *
     * <p>Grows with the distance from the focused line so further verses recede, while the active
     * line and manual browsing stay crisp.
     */
    public static float distanceBlurDp(float distance, float focus, float browseMix) {
        float curve =
                Math.min(
                        MAX_DISTANCE_BLUR_DP,
                        Math.max(0f, distance - DISTANCE_BLUR_NEAR_DEDUCTION)
                                * DISTANCE_BLUR_SLOPE_DP);
        float preserved = Math.max(0f, Math.min(1f, focus));
        float browsing = Math.max(0f, Math.min(1f, browseMix));
        return curve * (1f - preserved) * (1f - 0.75f * browsing);
    }

    /**
     * Karaoke fill for one row. A finished line reads as fully sung, so its last word never keeps
     * creeping after the vocal is over, and it stops being the current line at its end.
     */
    public static float rowProgress(LyricLine line, long positionMs) {
        if (line == null) return 0f;
        if (positionMs < line.timestampMs()) return 0f;
        if (positionMs >= line.endTimestampMs()) return 1f;
        return line.progressAt(positionMs);
    }
}
