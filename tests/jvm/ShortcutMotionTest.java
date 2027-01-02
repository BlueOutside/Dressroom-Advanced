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
        resize();
        longPress();
        cardWhileHeld();
        refreshRates();
        steady(150 / 118f, 16, 118, .2f);
        steady(118 / 150f, -16, 150, 0);
        steady(151 / 117f, 17, 117, 0);
        check(Arrays.asList(ExtrasPreferences.FLAGS).contains(ShortcutInteractions.LONG_PRESS_KEY),
                "Long press is off until enabled");
        check(Arrays.asList(ExtrasPreferences.DEFAULT_TRUE_FLAGS)
                .contains(ShortcutInteractions.RESIZE_KEY), "Centred resize is on by default");
        System.out.println("Lockscreen shortcut motion: " + checks + " checks passed");
    }

    private static void resize() {
        // 50dp to 39dp at density 3: the left icon's centre moves 16px out and 10px down.
        float from = 150 / 118f;
        ShortcutMotion motion = new ShortcutMotion();
        motion.resize(from, 16, -10);
        near(motion.scale(), from, 0, "First frame keeps the old size");
        near(motion.x(), 16, 0, "First frame keeps the old centre");
        boolean sizeLeads = true;
        for (int i = 0; i < 24; i++) {
            motion.step(1 / 120f);
            float size = (motion.sizeScale() - 1) / (from - 1);
            sizeLeads &= size <= motion.x() / 16 + .001f;
            check(motion.sizeScale() > .97f, "Shrinking must not visibly undershoot");
        }
        check(sizeLeads, "The icon shrinks before it travels");
        run(motion, 1.5f, 120);
        check(motion.identity(), "Resize ends on Samsung's layout");

        motion.resize(118 / 150f, -16, 10);
        motion.step(1 / 60f);
        motion.step(1 / 60f);
        float size = (motion.sizeScale() - 1) / (118 / 150f - 1);
        check(motion.x() / -16 < size, "The icon travels before it grows back");
        run(motion, 1.5f, 120);
        check(motion.identity(), "Growing back ends on Samsung's layout");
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

    /** What the compositor shows: whole pixels, rounded outwards, and never moving backwards. */
    private static void steady(float from, float fromX, int width, float pressed) {
        ShortcutMotion motion = new ShortcutMotion();
        if (pressed > 0) {
            motion.press();
            run(motion, 1, 120);
            motion.card(true);
        }
        motion.resize(from, fromX, 0);
        double centre = 200 + width / 2., lastSize = 0, lastX = 0;
        boolean concentric = true, oneWay = true;
        int moved = 0;
        for (int i = 1; i <= 60; i++) {
            motion.step(1 / 120f);
            float scale = ShortcutMotion.wholePixels(motion.scale(), width);
            int x = Math.round(motion.x());
            double left = Math.floor(centre + x - scale * width / 2);
            double right = Math.ceil(centre + x + scale * width / 2);
            concentric &= (left + right) / 2 == centre + x;
            if (i > 1) {
                oneWay &= (right - left - lastSize) * (from - 1) <= 0
                        && (x - lastX) * fromX <= 0;
                if (right - left != lastSize || x != lastX) moved = i;
            }
            lastSize = right - left;
            lastX = x;
        }
        check(concentric, "Circle and glyph share one centre");
        check(oneWay, "No twitch or overshoot while resizing");
        check(moved / 120f < .32f, "No slow crawl at the end: " + moved);
    }

    private static void refreshRates() {
        ShortcutMotion slow = new ShortcutMotion(), fast = new ShortcutMotion();
        slow.resize(1.27f, 16, -10);
        fast.resize(1.27f, 16, -10);
        run(slow, .2f, 60);
        run(fast, .2f, 120);
        near(slow.scale(), fast.scale(), .0002f, "Same size at 60 and 120 Hz");
        near(slow.x(), fast.x(), .005f, "Same position at 60 and 120 Hz");
        ShortcutMotion late = new ShortcutMotion();
        late.resize(1.27f, 16, -10);
        late.step(2);
        check(late.sizeScale() > 1.05f, "A stalled frame must not skip the animation");
    }
}
