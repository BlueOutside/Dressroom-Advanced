package dev.denver.dressroomadvanced;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

public final class VideoDepthQualityTest {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++; if (!value) throw new AssertionError(message);
    }
    private static void rejects(Runnable work) {
        try { work.run(); throw new AssertionError("Accepted invalid video matte"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    private static VideoDepthTimeline.Frame empty(int time) {
        return VideoDepthTimeline.compress(time, 0, 0, 0, 0, new byte[0]);
    }
    public static void main(String[] args) throws Exception {
        byte[] alpha = {0, 1, 2, 127, (byte)128, (byte)254, (byte)255, 0, (byte)255};
        var tile = VideoDepthTimeline.compress(0, 7, 11, 3, 3, alpha);
        check(Arrays.equals(alpha, VideoDepthTimeline.inflate(tile)), "Soft edges or hole alpha changed");
        var timeline = new VideoDepthTimeline(100, 200, 110, List.of(tile, empty(17), empty(51), empty(68)));
        var roundTrip = VideoDepthTimeline.decode(timeline.encode());
        check(roundTrip != null && roundTrip.frames.size() == 4, "Lost native frames");
        check(roundTrip.frames.get(0).left() == 7 && roundTrip.frames.get(0).top() == 11, "Cropped matte moved");
        check(Arrays.equals(alpha, VideoDepthTimeline.inflate(roundTrip.frames.get(0))), "Stored alpha is lossy");
        check(roundTrip.frames.get(1).empty(), "No-subject frame reuses an old subject");
        int[] positions = {0, 16, 17, 50, 51, 67, 68, 109, 110, 127};
        int[] expected = {0, 0, 1, 1, 2, 2, 3, 3, 0, 1};
        for (int i = 0; i < positions.length; i++)
            check(roundTrip.frameIndex(positions[i]) == expected[i], "Incorrect VFR/loop selection at " + positions[i]);
        byte[] noise = new byte[997 * 61];
        new Random(17).nextBytes(noise);
        check(Arrays.equals(noise, VideoDepthTimeline.inflate(VideoDepthTimeline.compress(0, 0, 0, 997, 61, noise))), "Nontrivial alpha changed");
        byte[] encoded = timeline.encode();
        for (int length : new int[]{0, 4, 23, 24, encoded.length - 1})
            check(VideoDepthTimeline.decode(Arrays.copyOf(encoded, length)) == null, "Accepted truncated track " + length);
        check(VideoDepthTimeline.decode(Arrays.copyOf(encoded, encoded.length + 1)) == null, "Accepted trailing data");
        byte[] oldFormat = encoded.clone(); oldFormat[3] ^= 1;
        check(VideoDepthTimeline.decode(oldFormat) == null, "Accepted old lossy format");
        byte[] backwards = encoded.clone(); ByteBuffer.wrap(backwards).putInt(16, Integer.MAX_VALUE);
        check(VideoDepthTimeline.decode(backwards) == null, "Unbounded frame-count allocation");
        byte[] corrupt = tile.compressed().clone(); corrupt[0] ^= 15;
        try {
            VideoDepthTimeline.inflate(new VideoDepthTimeline.Frame(0, 0, 0, 3, 3, corrupt));
            throw new AssertionError("Accepted corrupt alpha");
        } catch (IOException expectedError) { checks++; }
        try {
            VideoDepthTimeline.inflate(new VideoDepthTimeline.Frame(0, 0, 0, 2, 2, tile.compressed()));
            throw new AssertionError("Accepted expanding alpha tile");
        } catch (IOException expectedError) { checks++; }
        rejects(() -> new VideoDepthTimeline(4096, 4096, 100, List.of(empty(0))));
        rejects(() -> new VideoDepthTimeline(100, 100, 0, List.of(empty(0))));
        rejects(() -> new VideoDepthTimeline(100, 100, 100, List.of(empty(10), empty(10))));
        rejects(() -> new VideoDepthTimeline(100, 100, 100, List.of(empty(30), empty(20))));
        rejects(() -> new VideoDepthTimeline(100, 100, 100, List.of(empty(100))));
        rejects(() -> new VideoDepthTimeline(8, 8, 100, List.of(tile)));
        rejects(() -> new VideoDepthTimeline(100, 100, 100, Collections.nCopies(VideoDepthTimeline.MAX_FRAMES + 1, empty(0))));
        for (long duration : new long[]{1, 14_999_999, 15_000_000}) {
            VideoDepthPolicy.requireDuration(duration);
            check(true, "Valid video was blocked");
        }
        for (long duration : new long[]{15_000_001, 16_000_000, Long.MAX_VALUE}) {
            try { VideoDepthPolicy.requireDuration(duration); throw new AssertionError("Overlong video accepted"); }
            catch (VideoDepthPolicy.TrimRequired expectedTrim) { checks++; }
        }
        try { VideoDepthPolicy.requireDuration(0); throw new AssertionError("Unknown duration accepted"); }
        catch (VideoDepthPolicy.InputNotReady expectedPending) { checks++; }
        rejects(() -> new VideoDepthTimeline(100, 100, 15_001, List.of(empty(0))));
        new VideoDepthTimeline(100, 100, 15_000, List.of(empty(0)));
        check(true, "Exactly 15 seconds must stay supported");
        var edited = java.nio.file.Files.createTempFile("depth-trim", ".mp4");
        try {
            String first = VideoDepthPolicy.requestKey("wall", edited.toString());
            java.nio.file.Files.write(edited, new byte[]{1, 2, 3});
            check(!first.equals(VideoDepthPolicy.requestKey("wall", edited.toString())), "In-place trim never restarts detection");
        } finally { java.nio.file.Files.deleteIfExists(edited); }
        VideoPlaybackClock clock = new VideoPlaybackClock();
        clock.reset(25, 1000);
        check(clock.sample(25, true, 1010, 110) == 35, "Playback does not follow VSync uptime");
        check(clock.sample(40, false, 2000, 110) == 40, "Paused video advances its mask");
        clock.reset(100, 3000);
        check(clock.sample(100, true, 3020, 110) == 10, "Playback wraps at video duration");
        check(!UpdateProcessRelaunch.autoReloadAllowed("3.0.1-live-depth-preview1"), "Preview reloads all hooked processes");
        check(UpdateProcessRelaunch.autoReloadAllowed("3.0.1"), "Stable update reload policy changed");
        check(VideoDepthBaker.frameRate(null) == 30, "Null MediaFormat frameRate fallback changed");
        System.out.println("Full-quality video alpha, timestamps, corruption and preview safety: " + checks + " checks passed");
    }
}
