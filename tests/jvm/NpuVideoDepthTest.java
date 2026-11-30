package dev.denver.dressroomadvanced;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Pure-Java contracts for the baked video depth track, its clock and the baker's sizing. */
public final class NpuVideoDepthTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static short[] square(int left, int top, int size) {
        return new short[] {
            (short) left,
            (short) top,
            (short) (left + size),
            (short) top,
            (short) (left + size),
            (short) (top + size),
            (short) left,
            (short) (top + size)
        };
    }

    private static void testTrackCodecAndLookup() throws Exception {
        int coordW = 1080;
        int coordH = 2340;
        List<VideoDepthTrack.RawFrame> frames =
                List.of(
                        new VideoDepthTrack.RawFrame(0, new short[][] {square(100, 200, 400)}),
                        new VideoDepthTrack.RawFrame(16, null),
                        new VideoDepthTrack.RawFrame(33, new short[][] {square(120, 220, 410)}),
                        new VideoDepthTrack.RawFrame(
                                50, new short[][] {square(130, 210, 420), square(600, 1200, 90)}));

        byte[] encoded = VideoDepthTrack.encode(coordW, coordH, 66, frames);
        check(encoded.length > 32, "Encoded track must carry data");
        VideoDepthTrack decoded = VideoDepthTrack.decode(encoded);
        check(decoded != null, "Encoded track must decode");
        check(decoded.coordWidth == coordW && decoded.coordHeight == coordH, "Coord space mismatch");
        check(decoded.durationMs == 66, "Duration must round-trip");
        check(decoded.frameCount() == 4, "Frame count must round-trip");
        check(decoded.isHighFps(), "Frames 16 ms apart are native high frame rate");
        check(!decoded.isFrameEmpty(0), "First frame carries an outline");

        short[][] first = VideoDepthTrack.decodeContours(decoded.frame(0));
        check(first != null && first.length == 1, "First frame keeps one outline");
        check(Arrays.equals(first[0], square(100, 200, 400)), "Outline points must round-trip");

        check(decoded.isFrameEmpty(1), "A frame without subject stays empty");
        check(VideoDepthTrack.decodeContours(decoded.frame(1)) == null, "Empty frames decode to null");

        short[][] last = VideoDepthTrack.decodeContours(decoded.frame(3));
        check(last != null && last.length == 2, "Two outlines survive the codec");
        check(Arrays.equals(last[1], square(600, 1200, 90)), "Second outline must round-trip");

        check(decoded.frameIndexForPts(0) == 0, "Exact PTS maps to its frame");
        check(decoded.frameIndexForPts(17) == 1, "Nearest PTS wins across a gap");
        check(decoded.frameIndexForPts(40) == 2, "Nearest previous PTS wins before the midpoint");
        check(decoded.frameIndexForPts(45) == 3, "Nearest next PTS wins after the midpoint");
        check(decoded.frameIndexForPts(60) == 3, "A PTS past the last frame holds it");
        check(decoded.frameIndexForPts(-5) == 0, "Negative PTS clamps to the first frame");
        check(decoded.frameIndexForPts(1000) == 1, "PTS wraps within the loop duration");
        check(decoded.frameIndexForPts(0) == decoded.frameIndexForPts(66), "Loop wrap is seamless");

        VideoDepthTrack slow = VideoDepthTrack.decode(
                VideoDepthTrack.encode(
                        coordW,
                        coordH,
                        200,
                        List.of(
                                new VideoDepthTrack.RawFrame(0, new short[][] {square(10, 10, 40)}),
                                new VideoDepthTrack.RawFrame(100, new short[][] {square(10, 12, 40)}))));
        check(slow != null && !slow.isHighFps(), "40 ms spacing is not a high frame rate track");

        check(VideoDepthTrack.decode(null) == null, "Null bytes cannot decode");
        check(VideoDepthTrack.decode(new byte[] {1, 2, 3}) == null, "Short bytes cannot decode");
        byte[] damaged = encoded.clone();
        damaged[0] = 0;
        check(VideoDepthTrack.decode(damaged) == null, "A wrong magic is rejected");
        byte[] truncated = Arrays.copyOf(encoded, encoded.length - 6);
        check(VideoDepthTrack.decode(truncated) == null, "Truncated tracks are rejected");

        boolean rejectedEmpty = false;
        try {
            VideoDepthTrack.encode(coordW, coordH, 10, List.of());
        } catch (IllegalArgumentException expected) {
            rejectedEmpty = true;
        }
        check(rejectedEmpty, "A track without frames is refused");

        boolean rejectedSize = false;
        try {
            VideoDepthTrack.encode(VideoDepthTrack.MAX_WIDTH + 1, coordH, 10, frames);
        } catch (IllegalArgumentException expected) {
            rejectedSize = true;
        }
        check(rejectedSize, "Oversized coordinate space is refused");
    }

    private static void testContourPayloadGrowth() throws Exception {
        List<VideoDepthTrack.RawFrame> frames = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            int shift = i % 6;
            frames.add(
                    new VideoDepthTrack.RawFrame(
                            i * 16, new short[][] {square(200 + shift, 400 + shift, 500)}));
        }
        byte[] encoded = VideoDepthTrack.encode(1080, 2340, 1920, frames);
        VideoDepthTrack decoded = VideoDepthTrack.decode(encoded);
        check(decoded != null && decoded.frameCount() == 120, "Native-rate frames all survive");
        check(encoded.length < 120 * 60, "Outline payload stays far below a stored mask");
        for (int i = 0; i < 120; i += 17) {
            short[][] contour = VideoDepthTrack.decodeContours(decoded.frame(i));
            check(contour != null && contour[0][0] == 200 + (i % 6), "Each frame keeps its own shift");
        }

        List<VideoDepthTrack.RawFrame> oversized = new ArrayList<>();
        for (int i = 0; i < VideoDepthTrack.MAX_FRAMES + 1; i++) {
            oversized.add(new VideoDepthTrack.RawFrame(i * 16, new short[][] {square(1, 1, 20)}));
        }
        boolean rejected = false;
        try {
            VideoDepthTrack.encode(64, 64, 1000, oversized);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "Track frame budget is enforced");
    }

    private static void testSamplePlanAndClock() {
        List<Integer> at60 = VideoDepthTrack.sampleTimestampsMs(4000, 60f, 7200);
        check(at60.size() >= 235 && at60.size() <= 241, "4 s at 60 fps plans ~240 frames");
        check(at60.get(1) - at60.get(0) <= 17, "Fallback sampling keeps the native frame rate");

        List<Integer> bounded = VideoDepthTrack.sampleTimestampsMs(60000, 60f, 100);
        check(bounded.size() == 100, "Frame budget bounds a long video");
        check(bounded.get(bounded.size() - 1) < 60000, "Sampled PTS stay inside the duration");
        check(VideoDepthTrack.sampleTimestampsMs(0, 60f, 10).isEmpty(), "No duration means no plan");

        VideoPlaybackClock clock = new VideoPlaybackClock();
        check(clock.sample(-1, false, 0, 1000) == 0, "A clock without anchor reports zero");
        clock.reset(100, 1000);
        check(clock.sample(100, true, 1000, 1000) == 100, "Anchor holds at its own timestamp");
        check(clock.sample(-1, true, 1016, 1000) == 116, "Playback advances between coarse updates");
        check(clock.sample(900, true, 1200, 1000) == 900, "A seek snaps the anchor");
        check(clock.sample(10, true, 1250, 1000) == 10, "A loop wrap snaps the anchor");
        check(clock.sample(500, false, 1300, 1000) == 500, "A paused player holds its position");
        clock.invalidate();
        check(clock.sample(-1, false, 1400, 1000) == 0, "An invalidated clock reports zero");
    }

    private static void testNpuSegmenterPureLogic() {
        byte[] labels = {0, 0, 3, 3, 1};
        check(NpuSubjectSegmenter.normalizeAlphaBytes(labels), "A label mask is normalised");
        check(labels[2] == (byte) 255 && labels[4] == (byte) 255, "Labels promote to full alpha");
        check(labels[0] == 0, "Background stays transparent");
        check(!NpuSubjectSegmenter.normalizeAlphaBytes(new byte[8]), "An empty mask is rejected");
        check(!NpuSubjectSegmenter.normalizeAlphaBytes(null), "A missing mask is rejected");

        int[] roi = NpuSubjectSegmenter.resolveRoi(0.25f, 0.5f, 0.75f, 1f, 400, 800);
        check(roi != null && roi[0] == 100 && roi[1] == 400, "Normalised ROI maps to pixels");
        check(
                NpuSubjectSegmenter.resolveRoi(0.5f, 0.5f, 0.4f, 0.6f, 400, 800) == null,
                "Inverted ROI is refused");
        check(
                NpuSubjectSegmenter.resolveRoi(Float.NaN, 0, 1, 1, 400, 800) == null,
                "Non-finite ROI is refused");

        int[] a = new int[256];
        int[] b = new int[256];
        Arrays.fill(a, 0xff204060);
        Arrays.fill(b, 0xff204060);
        check(NpuSubjectSegmenter.frameDelta(a, b) == 0, "Identical thumbnails must have 0 delta");
        long ha = NpuSubjectSegmenter.frameHash(a);
        check(ha == NpuSubjectSegmenter.frameHash(b), "Identical thumbnails must have equal hash");
        for (int i = 0; i < 128; i++) b[i] = 0xffe0f0ff;
        check(NpuSubjectSegmenter.frameDelta(a, b) > 50, "Changed scene must exceed motion delta");
        check(ha != NpuSubjectSegmenter.frameHash(b), "Changed scene must produce distinct hash");
    }

    private static void testVideoPathDetection() throws Exception {
        java.nio.file.Path video = java.nio.file.Files.createTempFile("dressroom-clip", ".mp4");
        java.nio.file.Path photo = java.nio.file.Files.createTempFile("dressroom-photo", ".jpg");
        try {
            check(
                    VideoDepthBaker.isVideoFile(video.toString()),
                    "A working copy with a video extension is recognised");
            check(
                    !VideoDepthBaker.isVideoFile(photo.toString()),
                    "A still image is never baked");
            check(!VideoDepthBaker.isVideoFile(video + ".missing"), "A missing file is refused");
            check(!VideoDepthBaker.isVideoFile(""), "An empty path is refused");
            check(VideoDepthBaker.resolveVideoPath(null).isEmpty(), "No editor data means no path");
        } finally {
            java.nio.file.Files.deleteIfExists(video);
            java.nio.file.Files.deleteIfExists(photo);
        }
    }

    private static void testGatingAndContracts() {
        int[] panel = VideoDepthBaker.npuInputSize(1440, 3120);
        check(panel[0] == 1440 && panel[1] == 3120, "Baking keeps the native viewport");

        int[] capped = VideoDepthBaker.scaledViewport(2160, 4800, 4096);
        check(capped[1] == 4096 && capped[0] == 1843, "Only the safety bound scales a huge panel");

        int[] small = VideoDepthBaker.scaledViewport(720, 1560, 4096);
        check(small[0] == 720 && small[1] == 1560, "Small viewports are never upscaled");

        check(
                Arrays.asList(DepthMetadata.BLOBS).contains(DepthMetadata.VIDEO_TRACK),
                "DepthMetadata.BLOBS must include VIDEO_TRACK for streamed file storage");
    }

    public static void main(String[] args) throws Exception {
        testTrackCodecAndLookup();
        testContourPayloadGrowth();
        testSamplePlanAndClock();
        testNpuSegmenterPureLogic();
        testVideoPathDetection();
        testGatingAndContracts();
        System.out.println("NpuVideoDepthTest OK (" + checks + " checks)");
    }
}
