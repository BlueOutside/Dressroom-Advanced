package dev.denver.dressroomadvanced;

public final class AodStateTest {
    private static int checks;
    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason); checks++;
    }
    public static void main(String[] args) {
        AodState state = new AodState();
        var unknown = state.snapshot(-1, false);
        check(unknown.interactive() == null && unknown.dreamActive() == null
                && unknown.pluginDozing() == null && unknown.linearDoze() == null, "Unknown is not false");
        check(unknown.displayState() == 0 && !unknown.physicalDoze() && !unknown.displayOff(), "Unknown display was guessed");
        check(unknown.interactiveOr(true) && !unknown.interactiveOr(false), "Interactive fallback ignored");
        check(unknown.wallpaperOr(true) && !unknown.wallpaperOr(false), "Wallpaper fallback ignored");
        check(unknown.aodEnabledOr(true) && !unknown.aodEnabledOr(false), "AOD mode fallback ignored");
        check(state.snapshot(-1, false) == unknown, "Unchanged snapshot allocates again");
        state.power(true, false); state.wakefulness(2); state.display(0, 2);
        state.policy(1, 0, 1);
        var awake = state.snapshot(0, false);
        check(awake.interactive() && !awake.sleepRequested(), "Awake inputs mishandled");
        check(awake.wallpaperOr(false) && !state.snapshot(0, true).wallpaperOr(true), "Cover policy leaked from main");
        state.policy(0, null, null);
        check(!state.snapshot(0, true).wallpaperOr(true), "Absent cover policy does not inherit main");
        state.policy(null, 1, 1);
        check(state.snapshot(0, true).wallpaperOr(false) && state.snapshot(0, false).wallpaper() == null, "Explicit cover imported into main");
        check(awake.wallpaper() == 1 && awake.displayState() == 2, "Published snapshot mutated");
        check(!state.power(true, false) && !state.wakefulness(2) && !state.display(0, 2), "Identical inputs invalidate snapshots");
        var before = state.snapshot(0, false);
        check(!state.wakefulness(77) && !state.display(-1, 3) && !state.display(0, -5), "Invalid observation accepted");
        check(state.snapshot(0, false) == before, "Invalid input evicted cache");

        // A sleep request can arrive while the panel remains ON; display changes are independent.
        state.wakefulness(3);
        check(state.snapshot(0, false).sleepRequested() && state.snapshot(0, false).displayState() == 2, "Sleep inferred physical DOZE");
        state.display(0, 3); state.power(false, true); state.panel(0, true);
        var doze = state.snapshot(0, false);
        check(doze.physicalDoze() && !doze.displayOff() && doze.panelAsleep(), "Visible AOD classified as OFF");
        state.display(0, 4);
        check(state.snapshot(0, false).physicalDoze(), "DOZE_SUSPEND lost AOD");
        state.display(0, 1);
        check(state.snapshot(0, false).displayOff() && !state.snapshot(0, false).physicalDoze(), "Hidden AOD classified as visible");
        state.display(0, 3);
        check(state.snapshot(0, false).physicalDoze() && !state.snapshot(0, false).displayOff(), "Pocket return failed without SCREEN_ON");
        check(state.snapshot(0, false).dreamActive() == null, "Display state invented a dream session");

        state.display(9, 2);
        check(state.snapshot(9, true).wakefulness() == -1 && state.snapshot(9, true).panelDozing() == null, "Main lifecycle leaked to another display");
        state.panel(9, false);
        check(state.snapshot(0, false).panelAsleep() && !state.snapshot(9, true).panelAsleep(), "Panel observations shared across displays");
        check(state.startSession(0, 1) && state.startSession(9, 2), "Per-display sessions rejected");
        state.plugin(0, 1, true, .3f, .8f);
        check(state.snapshot(0, false).linearDoze() == .3f && state.snapshot(0, false).easedDoze() == .8f, "Fractions collapsed into one");
        check(state.snapshot(9, false).linearDoze() == null, "Fractions leaked across displays");
        var fractionBefore = state.snapshot(0, false);
        state.plugin(0, 1, null, .4f, .9f);
        check(state.snapshot(0, false).sameMediaState(fractionBefore), "Fraction-only changes restart media");
        check(!state.plugin(0, 1, null, Float.NaN, Float.POSITIVE_INFINITY), "Invalid fractions invalidate state");
        state.plugin(0, 1, null, -2f, 4f);
        check(state.snapshot(0, false).linearDoze() == 0f && state.snapshot(0, false).easedDoze() == 1f, "Fractions not clamped");
        state.plugin(0, 1, false, null, null);
        check(!state.snapshot(0, false).pluginDozing() && state.snapshot(0, false).physicalDoze(), "Plugin mode replaced physical display");
        state.startSession(0, 3);
        check(state.snapshot(0, false).pluginDozing() == null && state.snapshot(0, false).linearDoze() == null, "Replacement inherited stale observations");
        check(!state.stopSession(0, 1) && !state.plugin(0, 1, true, 1f, 1f)
                && !state.startSession(0, 1), "Stale session overwrote replacement");
        check(state.stopSession(0, 3) && !state.stopSession(0, 3), "Session teardown not idempotent");
        check(!state.plugin(0, 3, true, 1f, 1f) && !state.startSession(0, 3), "Stopped session resurrected");
        check(state.snapshot(9, true).dreamActive(), "Main teardown stopped another display");
        check(state.removeDisplay(9) && !state.removeDisplay(9), "Display teardown not idempotent");
        check(state.snapshot(9, true).dreamActive() == null && state.snapshot(9, true).displayState() == 0, "Removed display retained plugin state");
        check(!state.plugin(9, 2, true, 1f, 1f), "Removed display accepts late plugin event");
        state.display(9, 2);
        check(state.snapshot(9, true).pluginDozing() == null, "Reused display inherited previous plugin");
        state.wakefulness(1); state.power(true, false); state.panel(0, false); state.display(0, 2);
        check(!state.snapshot(0, false).sleepRequested(), "Waking did not recover from interrupted AOD");

        for (int i = 4; i < 80; i++) {
            state.startSession(0, i);
            state.plugin(0, i, true, .5f, .7f);
            check(!state.plugin(0, i - 1, false, 0f, 0f) && !state.stopSession(0, i - 1), "Old callback won a repeated replacement");
            check(state.snapshot(0, false).dreamActive() && state.snapshot(0, false).pluginDozing(), "Current repeated replacement was cleared");
        }
        System.out.println("Ambient state identity, ordering, unknowns and restoration: " + checks + " checks passed");
    }
}
