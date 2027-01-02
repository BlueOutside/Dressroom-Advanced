package dev.denver.dressroomadvanced;

import java.util.Arrays;

public final class ShortcutMotionTest {
    private static int checks;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static void near(float actual, float expected, float tolerance, String message) {
        check(Math.abs(actual - expected) <= tolerance, message + ": " + actual);
    }

    private static void run(ShortcutMotion motion, float seconds, int rate) {
        for (int i = 0; i < Math.round(seconds * rate); i++) motion.step(1f / rate);
    }

    public static void main(String[] args) {
        longPress();
        cardWhileHeld();
        refreshRates();
        for (int glyph : new int[] {60, 61}) {
            steady(150, 119, 21, glyph);
            steady(119, 150, -21, glyph);
            steady(200, 159, 28, glyph);
            steady(150, 118, 16, glyph);
        }
        heldCircle();
        check(Arrays.asList(ExtrasPreferences.FLAGS).contains(ShortcutInteractions.LONG_PRESS_KEY),
                "Long press is off until enabled");
        System.out.println("Lockscreen shortcut motion: " + checks + " checks passed");
    }

    private static void longPress() {
        ShortcutMotion motion = new ShortcutMotion();
        motion.card(false);
        motion.press();
        run(motion, ShortcutMotion.HOLD_SECONDS - .02f, 120);
        check(!motion.heldLongEnough(), "No action before the hold completes");
        run(motion, .03f, 120);
        check(motion.heldLongEnough(), "Action after the hold completes");
        near(motion.scale(), 1.2f, .004f, "Fully grown when the action runs");
        near(motion.glowAlpha(), .5f, .01f, "Overlay reaches half opacity");
        run(motion, 1, 120);
        check(motion.settled() && !motion.identity(), "Stays grown without more frames");
        near(motion.scale(), 1.2f, .0001f, "Held size");
        motion.release();
        check(!motion.heldLongEnough(), "Released press cannot act");
        run(motion, 1.5f, 120);
        check(motion.identity() && motion.glowAlpha() == 0, "Returns to the original");

        motion.press();
        run(motion, .1f, 120);
        motion.release();
        run(motion, 1, 120);
        check(!motion.heldLongEnough() && motion.identity(), "A tap does nothing");
        motion.press();
        motion.step(1 / 120f);
        check(!motion.heldLongEnough(), "Hold time restarts with each press");
    }

    private static void cardWhileHeld() {
        ShortcutMotion motion = new ShortcutMotion();
        motion.press();
        run(motion, 1, 120);
        float before = motion.scale();
        motion.card(true);
        near(motion.scale(), before, 0, "A card must not make the held icon jump");
        run(motion, 1, 120);
        near(motion.scale(), 1.15f, .0001f, "Held size beside a card");
        motion.release();
        run(motion, 1.5f, 120);
        motion.press();
        run(motion, 1, 120);
        near(motion.scale(), 1.15f, .0001f, "New press beside a card");
    }

    /** Samsung's resize: one spring each for size, left and top, all cut to whole pixels. */
    private static void steady(int from, int to, float travelY, int glyph) {
        ShortcutMotion.Spring progress = new ShortcutMotion.Spring(0, .0001f);
        progress.tune(200, .6f);
        progress.target = 1;
        float travelX = from - to;
        double stock = Double.NaN, kept = Double.NaN;
        int stockMoves = 0, keptMoves = 0, nearest = Integer.MAX_VALUE;
        for (int i = 0; i < 90; i++) {
            progress.step(1 / 120f);
            int raw = (int) (from + (to - from) * progress.value);
            int size = ShortcutMotion.steadySize(raw, to);
            int left = ShortcutMotion.steadyOffset(size, from, to, travelX);
            check(raw - size == 0 || raw - size == 1, "Stays on Samsung's size");
            check(Math.abs(left + size - from) <= 0, "Right icon keeps its outer edge");
            check(Math.abs(ShortcutMotion.steadyOffset(size, from, to, travelY)
                    - travelY * progress.value) <= 2, "Stays on Samsung's path");
            double before = offCentre(raw, glyph), after = offCentre(size, glyph);
            if (i > 0 && before != stock) stockMoves++;
            if (i > 0 && after != kept) keptMoves++;
            stock = before;
            kept = after;
            nearest = Math.min(nearest, Math.abs(size - to));
        }
        check(stockMoves > 5, "Samsung's sizes move the glyph: " + stockMoves);
        check(keptMoves == 0, "Glyph stays still in its circle: " + keptMoves);
        check(nearest == 0, "Reaches the final size");
        check(ShortcutMotion.steadySize(to, to) == to
                && ShortcutMotion.steadyOffset(to, from, to, travelY) == Math.round(travelY),
                "Ends exactly on Samsung's layout");
    }

    /** ImageView centres a fixed-size glyph on whole pixels. */
    private static double offCentre(int size, int glyph) {
        return Math.round((size - glyph) * .5f) + glyph / 2. - size / 2.;
    }

    /** The compositor rounds the circle outwards to whole pixels. */
    private static void heldCircle() {
        for (int width : new int[] {117, 118, 150}) {
            ShortcutMotion motion = new ShortcutMotion();
            motion.press();
            double centre = 200 + width / 2., last = 0;
            for (int i = 0; i < 90; i++) {
                motion.step(1 / 120f);
                float scale = ShortcutMotion.wholePixels(motion.scale(), width);
                double left = Math.floor(centre - scale * width / 2);
                double right = Math.ceil(centre + scale * width / 2);
                check((left + right) / 2 == centre, "Circle and glyph share one centre");
                check(right - left >= last, "Growth never steps back");
                last = right - left;
            }
        }
    }

    private static void refreshRates() {
        ShortcutMotion slow = new ShortcutMotion(), fast = new ShortcutMotion();
        slow.press();
        fast.press();
        run(slow, .2f, 60);
        run(fast, .2f, 120);
        near(slow.scale(), fast.scale(), .0002f, "Same size at 60 and 120 Hz");
        ShortcutMotion late = new ShortcutMotion();
        late.press();
        late.step(2);
        check(late.scale() < 1.1f && !late.heldLongEnough(),
                "A stalled frame must not skip the animation");
    }
}
