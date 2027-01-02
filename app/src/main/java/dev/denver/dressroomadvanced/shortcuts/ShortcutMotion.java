package dev.denver.dressroomadvanced;

/** Animation state for one lockscreen shortcut. Every value that shapes the feel lives here. */
final class ShortcutMotion {
    /** Growth while held. The smaller one applies next to a Now Bar card. */
    static final float GROWTH = .20f, GROWTH_WITH_CARD = .15f;
    /** Opacity of the white layer over Samsung's blur at full growth. */
    static final float GLOW_ALPHA = .5f;
    /** The action runs after this long, which is also when the press spring reaches full size. */
    static final float HOLD_SECONDS = .35f;
    /** Moving further than this before the action runs cancels the press. */
    static final float CANCEL_DISTANCE_DP = 24f;

    private static final float PRESS_STIFFNESS = 300f, PRESS_DAMPING = .86f;
    private static final float RELEASE_STIFFNESS = 380f, RELEASE_DAMPING = .9f;
    private static final float CARD_STIFFNESS = 576f, CARD_DAMPING = .9f;
    /** A late frame slows the motion slightly instead of skipping part of it. */
    private static final float MAX_STEP_SECONDS = .034f;
    /** Keeps rounding errors from pushing the circle's edge into the next pixel. */
    private static final float EDGE_INSET = .02f;

    /** Damped spring solved exactly per step, so the result does not depend on refresh rate. */
    static final class Spring {
        private final float epsilon;
        float value, velocity, target;
        private float stiffness = 200f, damping = 1f;

        Spring(float value, float epsilon) {
            this.value = target = value;
            this.epsilon = epsilon;
        }

        void tune(float stiffness, float damping) {
            this.stiffness = stiffness;
            this.damping = damping;
        }

        void snap(float next) {
            value = target = next;
            velocity = 0;
        }

        boolean settled() {
            return value == target && velocity == 0;
        }

        void step(float seconds) {
            if (seconds <= 0 || settled()) return;
            double frequency = Math.sqrt(stiffness);
            double decay = damping * frequency;
            double damped = frequency * Math.sqrt(1 - damping * damping);
            double offset = value - target;
            double sine = (velocity + decay * offset) / damped;
            double envelope = Math.exp(-decay * seconds);
            double cos = Math.cos(damped * seconds), sin = Math.sin(damped * seconds);
            double next = envelope * (offset * cos + sine * sin);
            velocity = (float) (envelope * ((sine * damped - decay * offset) * cos
                    - (offset * damped + decay * sine) * sin));
            value = (float) (target + next);
            if (Math.abs(next) < epsilon && Math.abs(velocity) < epsilon * 10) snap(target);
        }
    }

    private final Spring press = new Spring(0, .002f);
    private final Spring growth = new Spring(GROWTH, .0005f);
    private float held;

    void card(boolean visible) {
        growth.tune(CARD_STIFFNESS, CARD_DAMPING);
        growth.target = visible ? GROWTH_WITH_CARD : GROWTH;
        // Nothing is showing the growth yet, so there is nothing to ease.
        if (press.settled() && press.value == 0) growth.snap(growth.target);
    }

    void press() {
        held = 0;
        press.tune(PRESS_STIFFNESS, PRESS_DAMPING);
        press.target = 1;
    }

    void release() {
        press.tune(RELEASE_STIFFNESS, RELEASE_DAMPING);
        press.target = 0;
    }

    void step(float seconds) {
        seconds = Math.max(0, Math.min(MAX_STEP_SECONDS, seconds));
        if (press.target == 1) held += seconds;
        press.step(seconds);
        growth.step(seconds);
    }

    void snap() {
        press.snap(0);
        growth.snap(growth.target);
    }

    boolean heldLongEnough() {
        return press.target == 1 && held >= HOLD_SECONDS;
    }

    boolean settled() {
        return press.settled() && growth.settled();
    }

    boolean identity() {
        return settled() && press.value == 0;
    }

    float scale() {
        return 1 + growth.value * press.value;
    }

    /**
     * The compositor only places a blur region on whole pixels, rounding outwards. Growing a whole
     * pixel on every side keeps the circle centred on the glyph, which has no such limit.
     */
    static float wholePixels(float scale, int width) {
        if (width <= 0) return scale;
        return (width + 2 * Math.round((scale - 1) * width / 2f) - EDGE_INSET) / width;
    }

    /**
     * Samsung resizes the icon a pixel at a time, which moves the glyph half a pixel sideways in
     * its circle on every other size. Using only every second size keeps it still.
     */
    static int steadySize(int size, int finalSize) {
        return size - ((size - finalSize) & 1);
    }

    /** How far the icon has travelled at this size, so its edges cannot round apart. */
    static int steadyOffset(int size, int fromSize, int finalSize, float travel) {
        return Math.round(travel * (size - fromSize) / (finalSize - fromSize));
    }

    float glowAlpha() {
        return GLOW_ALPHA * Math.max(0, Math.min(1, press.value));
    }
}
