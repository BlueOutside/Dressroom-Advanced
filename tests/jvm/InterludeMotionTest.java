package dev.denver.dressroomadvanced;

import dev.denver.dressroomadvanced.lyrics.InterludeMotion;

public final class InterludeMotionTest {
    private static int checks;
    private static void near(float actual, float expected, String message) {
        if (Math.abs(actual - expected) > .0001f) throw new AssertionError(message + ": " + actual);
        checks++;
    }
    public static void main(String[] args) {
        near(InterludeMotion.entryAlpha(0, 0), 0, "Entry start");
        near(InterludeMotion.entryAlpha(375, 0), .25f, "750ms accelerating entry midpoint");
        near(InterludeMotion.entryAlpha(750, 0), 1, "First dot completion");
        near(InterludeMotion.entryAlpha(49, 1), 0, "Second dot delay");
        near(InterludeMotion.entryAlpha(99, 2), 0, "Third dot delay");
        near(InterludeMotion.entryAlpha(850, 2), 1, "Third dot completion");
        for (int time = 0; time <= 3900; time += 100)
            near(InterludeMotion.breathScale(time, 3900), 1, "Short gap must not force a breath");
        near(InterludeMotion.breathScale(0, 8000), 1, "Breath start");
        near(InterludeMotion.breathScale(2000, 8000), 1.2f, "Native breath peak");
        near(InterludeMotion.breathScale(4000, 8000), 1, "Full-cycle boundary");
        near(InterludeMotion.breathScale(8000, 8000), 1, "Breath completion");
        near(InterludeMotion.breathScale(1999, 8000), InterludeMotion.breathScale(2001, 8000), "No peak discontinuity");
        near(InterludeMotion.breathScale(3999, 8000), InterludeMotion.breathScale(4001, 8000), "No repeat discontinuity");
        System.out.println("Source-traced interlude entry and breath: " + checks + " checks passed");
    }
}
