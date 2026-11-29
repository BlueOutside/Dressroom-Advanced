package dev.denver.dressroomadvanced;

import java.util.Arrays;

public final class LiveDepthFramesTest {
    private static int checks;
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
        checks++;
    }
    public static void main(String[] args) {
        int[] still = new int[1024];
        Arrays.fill(still, 0xff808080);
        check(LiveDepthFrames.changed(null, still), "First frame must run");
        check(!LiveDepthFrames.changed(still, still.clone()), "Stationary frame runs inference");
        int[] noise = still.clone();
        noise[100] = 0xff818181;
        check(!LiveDepthFrames.changed(still, noise), "Rounding noise triggers inference");
        int[] touch = still.clone();
        touch[100] = touch[101] = 0xffc0c0c0;
        check(NpuSubjectSegmenter.frameDelta(still, touch) == 0,
                "Fixture must reproduce old global-average miss");
        check(LiveDepthFrames.changed(still, touch), "Localized interactive movement was missed");
        int[] drift = still.clone(); Arrays.fill(drift, 0xff828282);
        check(LiveDepthFrames.changed(still, drift), "Slow cumulative motion was missed");
        check(LiveDepthFrames.cachedFrame(still, 236, 512, still.clone(), 236, 512),
                "Identical slideshow frame cannot reuse mask");
        check(!LiveDepthFrames.cachedFrame(still, 236, 512, touch, 236, 512),
                "Different frame reused mask");
        check(!LiveDepthFrames.cachedFrame(still, 236, 512, still, 512, 236),
                "Rotation reused portrait mask");
        int[] collisionA = {0, 31}, collisionB = {1, 0};
        check(Arrays.hashCode(collisionA) == Arrays.hashCode(collisionB), "Invalid collision fixture");
        check(!LiveDepthFrames.cachedFrame(collisionA, 2, 1, collisionB, 2, 1),
                "Hash collision reused a different mask");
        check(LiveDepthFrames.stationaryDelay(8) > LiveDepthFrames.stationaryDelay(0),
                "Stationary capture does not back off");
        check(LiveDepthFrames.activeDelay(5) >= 40, "Fast inference spins");
        check(LiveDepthFrames.activeDelay(42) <= 20, "Normal NPU latency is needlessly doubled");
        check(LiveDepthFrames.activeDelay(100) >= 100, "Slow inference has no recovery budget");
        check(LiveDepthFrames.activeDelay(900) >= 16, "Very slow capture spins");
        check(LiveDepthFrames.sameSource(1, 90, 4, 1, 90, 4), "Current source rejected");
        check(!LiveDepthFrames.sameSource(1, 90, 4, 2, 90, 4), "Fold screen leaked");
        check(!LiveDepthFrames.sameSource(1, 90, 4, 1, 91, 4), "Old wallpaper accepted");
        check(!LiveDepthFrames.sameSource(1, 90, 4, 1, 90, 5), "Old lifecycle accepted");
        System.out.println("Live depth frames: " + checks + " checks passed");
    }
}
