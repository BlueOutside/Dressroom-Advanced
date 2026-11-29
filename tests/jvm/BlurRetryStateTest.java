package dev.denver.dressroomadvanced;

public final class BlurRetryStateTest {
    private static int checks;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        BlurRetryState state = new BlurRetryState();
        Object clock = new Object(), other = new Object();
        check(state.current(clock) == null, "Unobserved native work gained a ticket");
        check(!state.accepts(null), "Missing ticket accepted");
        BlurRetryState.Ticket first = state.begin(clock);
        BlurRetryState.Ticket queued = state.current(clock);
        BlurRetryState.Ticket independent = state.begin(other);
        check(state.accepts(first) && state.accepts(queued), "Current retry rejected");
        BlurRetryState.Ticket second = state.begin(clock);
        check(!state.accepts(first) && !state.accepts(queued), "Older request survived replacement");
        check(state.accepts(second), "Replacement request rejected");
        check(state.accepts(independent), "Another clock invalidated");
        state.cancel(clock);
        check(!state.accepts(second), "Detached or disabled clock retained retry");
        check(state.current(clock) == null, "Cancellation retained pending request");
        BlurRetryState.Ticket reattached = state.begin(clock);
        check(!state.accepts(second), "Reattach revived an old request");
        check(state.accepts(reattached), "Reattached clock rejected new request");
        state.cancel(clock);
        state.cancel(clock);
        check(!state.accepts(reattached), "Repeated cancellation revived retry");
        BlurRetryState.Ticket retired = state.begin(new Object());
        retired.owner().clear();
        check(!state.accepts(retired), "Retired manager accepted retry");
        check(state.accepts(independent), "Retirement leaked into another clock");
        check(
                ClockBlurRetries.shouldRetainReadySurface(true, true, true),
                "Ready live window-blur surface did not defer pre-draw submission");
        check(
                !ClockBlurRetries.shouldRetainReadySurface(false, true, true),
                "Already-drawn glyphs deferred unnecessarily");
        check(
                !ClockBlurRetries.shouldRetainReadySurface(true, false, true),
                "Missing retry ticket retained pre-draw skip");
        check(
                !ClockBlurRetries.shouldRetainReadySurface(true, true, false),
                "Unready initial blur surface lost Samsung's initial submission");

        check(
                ClockBlurMotion.keepBlurActive(false, true, true),
                "Active doze motion with live blur dropped mIsBlurActive");
        check(
                !ClockBlurMotion.keepBlurActive(false, true, false),
                "Wake motion before blur enable forced mIsBlurActive prematurely");
        check(
                ClockBlurMotion.keepBlurActive(true, false, false),
                "Settled wallpaper AOD blur dropped mIsBlurActive");
        check(
                !ClockBlurMotion.keepBlurActive(false, false, true),
                "Settled non-AOD state kept mIsBlurActive override");
        check(
                ClockBlurMotion.allows(java.util.Set.of("DOZE_ACTIVE"), 0.0f, false, false),
                "Sleep start rejected live blur retention");
        check(
                ClockBlurMotion.allows(java.util.Set.of("DOZE_ACTIVE"), 0.5f, false, false),
                "Mid-doze transition rejected live blur retention");
        check(
                !ClockBlurMotion.allows(java.util.Set.of("DOZE_ACTIVE"), 1.0f, false, false),
                "Settled non-wallpaper AOD retained blur");
        check(
                ClockBlurMotion.allows(java.util.Set.of("DOZE_ACTIVE"), 1.0f, false, true),
                "Settled wallpaper AOD dropped blur");
        check(
                ClockBlurMotion.skipMinuteTransition(true, 1.0f),
                "Settled AOD did not skip 1s minute brighten-dim transition");
        check(
                ClockBlurMotion.skipMinuteTransition(false, 1.0f),
                "Full doze amount did not skip 1s minute brighten-dim transition");
        check(
                !ClockBlurMotion.skipMinuteTransition(false, 0.0f),
                "Awake lockscreen skipped native minute transition");
        check(
                !ClockBlurMotion.skipMinuteTransition(false, Float.NaN),
                "Non-finite doze amount skipped native minute transition");

        check(
                ClockBlurContinuity.revealTextAlpha(0, 0.0f) == 127,
                "Reveal start alpha diverged from Samsung baseline 127");
        check(
                ClockBlurContinuity.revealTextAlpha(0, 0.5f) == 64,
                "Mid-reveal alpha for pure glass (target 0) was wrong");
        check(
                ClockBlurContinuity.revealTextAlpha(0, 1.0f) == 0,
                "Reveal end alpha for pure glass did not reach 0");
        check(
                ClockBlurContinuity.revealTextAlpha(114, 0.5f) == 121,
                "Mid-reveal alpha for default blur target was wrong");
        check(
                ClockBlurContinuity.revealTextAlpha(255, 1.0f) == 255,
                "Reveal end alpha for opaque target was wrong");
        check(
                ClockBlurContinuity.revealTextAlpha(0, Float.NaN) == 0,
                "Non-finite reveal fraction did not clamp to target");
        check(
                ClockBlurContinuity.revealTextAlpha(0, -0.5f) == 127,
                "Negative reveal fraction did not clamp to 0");
        check(
                ClockBlurContinuity.revealTextAlpha(0, 2.0f) == 0,
                "Overflow reveal fraction did not clamp to 1");
        Object outer = new Object(), inner = new Object();
        Object prevOuter = ClockBlurContinuity.enterSubmit(outer);
        Object prevInner = ClockBlurContinuity.enterSubmit(inner);
        check(prevOuter == null && prevInner == outer, "Submit scope nesting lost previous owner");
        ClockBlurContinuity.exitSubmit(prevInner);
        ClockBlurContinuity.exitSubmit(prevOuter);
        check(ClockBlurContinuity.enterSubmit(outer) == null, "Submit scope leaked after exit");
        ClockBlurContinuity.exitSubmit(null);

        System.out.println("Native blur retry generations: " + checks + " checks passed");
    }
}
