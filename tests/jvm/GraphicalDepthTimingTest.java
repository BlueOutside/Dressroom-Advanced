package dev.denver.dressroomadvanced;

public final class GraphicalDepthTimingTest {
    private static int checks;
    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason); checks++;
    }
    public static void main(String[] args) {
        GraphicalDepthTiming timing = new GraphicalDepthTiming();
        timing.update(0, false, false, false);
        check(!timing.followsVsync(), "Hidden AOD requests frames");
        timing.update(0, true, false, false);
        check(timing.followsVsync() && timing.readDelayMs() == 2, "First transition loses smooth cadence at uptime zero");
        timing.update(1499, true, false, false);
        check(timing.followsVsync(), "Transition stops early");
        timing.update(1500, true, false, false);
        check(!timing.followsVsync() && timing.readDelayMs() == 250, "Settled AOD retains UI loop");
        check(timing.readDelayMs() < 1500, "Visible publisher heartbeat can expire");
        timing.update(30000, false, true, false);
        check(!timing.followsVsync(), "Hidden editor holds high cadence");
        timing.update(60000, true, false, false);
        check(timing.followsVsync(), "AOD return without SCREEN_ON skips transition");
        timing.update(61500, true, false, false);
        check(!timing.followsVsync(), "Resumed AOD never settles");
        timing.update(62000, true, false, true);
        check(timing.followsVsync() && timing.readDelayMs() == 2, "Wake fails to restore interactive path");
        timing.update(63000, true, true, false);
        timing.update(90000, true, true, false);
        check(timing.followsVsync() && timing.readDelayMs() == 2, "Visible editor throttled by screen state");
        timing.update(90001, true, false, false);
        check(timing.followsVsync(), "Editor teardown reused old settling deadline");
        System.out.println("Graphical depth idle timing: " + checks + " checks passed");
    }
}
