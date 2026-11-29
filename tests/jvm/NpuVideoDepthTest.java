package dev.denver.dressroomadvanced;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

public final class NpuVideoDepthTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void testVideoDepthTrackCodecAndLookup() throws Exception {
        int w = 24;
        int h = 32;
        byte[] frame0Alpha = new byte[w * h];
        for (int y = 4; y < 12; y++) {
            for (int x = 6; x < 16; x++) {
                frame0Alpha[y * w + x] = (byte) ((x + y) * 7);
            }
        }
        byte[] frame1Alpha = new byte[w * h]; // empty frame
        byte[] frame2Alpha = new byte[w * h];
        for (int y = 18; y < 30; y++) {
            for (int x = 2; x < 20; x++) {
                frame2Alpha[y * w + x] = (byte) 255;
            }
        }

        VideoDepthTrack.RawFrame f0 = VideoDepthTrack.cropAlpha(0, w, h, frame0Alpha);
        VideoDepthTrack.RawFrame f1 = VideoDepthTrack.cropAlpha(200, w, h, frame1Alpha);
        VideoDepthTrack.RawFrame f2 = VideoDepthTrack.cropAlpha(400, w, h, frame2Alpha);

        check(
                f0.left() == 6 && f0.top() == 4 && f0.right() == 16 && f0.bottom() == 12,
                "Unexpected crop box for frame 0");
        check(f1.isEmpty(), "All-zero frame must crop to empty");
        check(
                f2.left() == 2 && f2.top() == 18 && f2.right() == 20 && f2.bottom() == 30,
                "Unexpected crop box for frame 2");

        // Encode out of PTS order to verify sorting.
        byte[] encoded = VideoDepthTrack.encode(w, h, 600, List.of(f2, f0, f1));
        check(encoded.length > 24 && encoded.length < w * h * 3, "Encoded track should compress");

        VideoDepthTrack decoded = VideoDepthTrack.decode(encoded);
        check(decoded != null, "Valid track failed to decode");
        check(
                decoded.width == w && decoded.height == h && decoded.durationMs == 600,
                "Track header mismatch");
        check(decoded.frameCount() == 3, "Expected 3 decoded frames");
        check(
                Arrays.equals(frame0Alpha, decoded.inflateFrameAlpha(0)),
                "Frame 0 alpha round-trip mismatch");
        check(
                Arrays.equals(frame1Alpha, decoded.inflateFrameAlpha(1)),
                "Empty frame 1 alpha round-trip mismatch");
        check(
                Arrays.equals(frame2Alpha, decoded.inflateFrameAlpha(2)),
                "Frame 2 alpha round-trip mismatch");

        check(decoded.frameIndexForPts(0) == 0, "PTS 0 should resolve frame 0");
        check(decoded.frameIndexForPts(90) == 0, "PTS 90 closer to frame 0");
        check(decoded.frameIndexForPts(150) == 1, "PTS 150 closer to frame 1");
        check(decoded.frameIndexForPts(380) == 2, "PTS 380 closer to frame 2");
        check(decoded.frameIndexForPts(610) == 0, "PTS 610 must wrap modulo durationMs=600");
        check(decoded.frameIndexForPts(800) == 1, "PTS 800 must wrap to 200 -> frame 1");

        // Corrupt inputs must return null cleanly.
        check(VideoDepthTrack.decode(null) == null, "Null input must decode to null");
        check(VideoDepthTrack.decode(new byte[8]) == null, "Short input must decode to null");
        byte[] badMagic = encoded.clone();
        badMagic[0] ^= 0x55;
        check(VideoDepthTrack.decode(badMagic) == null, "Corrupt magic must decode to null");
        byte[] truncated = Arrays.copyOf(encoded, encoded.length - 5);
        check(VideoDepthTrack.decode(truncated) == null, "Truncated payload must decode to null");

        List<Integer> ts6s = VideoDepthTrack.sampleTimestampsMs(6000, 10, 150);
        check(ts6s.size() == 60 && ts6s.get(0) == 0, "6s @ 10fps should sample 60 frames");
        List<Integer> ts30s = VideoDepthTrack.sampleTimestampsMs(30000, 10, 150);
        check(
                ts30s.size() == 150 && ts30s.get(ts30s.size() - 1) < 15000,
                "Long video must clamp to 15s / 150 frames");
        check(
                VideoDepthTrack.sampleTimestampsMs(0, 10, 150).isEmpty(),
                "Zero duration must produce empty timestamp list");

        // High-FPS adaptive planning & header flag
        check(decoded.isHighFps(), "Newly encoded track must carry FLAG_HIGH_FPS");
        List<Integer> plan5s60 = VideoDepthTrack.adaptiveSamplePlan(5400, 60f, 360);
        check(
                plan5s60.size() == 324 && plan5s60.get(0) == 0 && plan5s60.get(323) < 5400,
                "5.4s @ 60fps must plan 1:1 324 frames, got " + plan5s60.size());
        List<Integer> plan15s60 = VideoDepthTrack.adaptiveSamplePlan(15000, 60f, 360);
        check(
                plan15s60.size() == 360 && plan15s60.get(359) < 15000,
                "15s @ 60fps must clamp cleanly to 360 frames");
        List<Integer> plan10s30 = VideoDepthTrack.adaptiveSamplePlan(10000, 30f, 360);
        check(plan10s30.size() == 300, "10s @ 30fps must plan 1:1 300 frames");
    }

    private static void testPlaybackClockAndBakerMath() {
        VideoPlaybackClock clock = new VideoPlaybackClock();
        // Simulate coarse 40ms MediaPlayer position updates while VSync runs every 16ms.
        int t0 = clock.sample(0, true, 1000L, 5400);
        int t1 = clock.sample(0, true, 1016L, 5400);
        int t2 = clock.sample(0, true, 1032L, 5400);
        int t3 = clock.sample(48, true, 1048L, 5400);
        check(
                t0 == 0 && t1 == 16 && t2 == 32 && t3 == 48,
                "PLL clock must interpolate smoothly between quantized IPC reads");

        // Loop wrap from 5350ms -> 10ms must snap immediately.
        clock.reset(5350, 2000L);
        int wrapped = clock.sample(10, true, 2040L, 5400);
        check(wrapped >= 0 && wrapped <= 25, "Loop wrap must snap cleanly, got " + wrapped);

        // Large seek jump must snap immediately.
        int sought = clock.sample(3000, true, 2056L, 5400);
        check(sought == 3000, "Seek must snap immediately, got " + sought);

        // Paused state holds position without advancing.
        int paused1 = clock.sample(1200, false, 3000L, 5400);
        int paused2 = clock.sample(1200, false, 3500L, 5400);
        check(paused1 == 1200 && paused2 == 1200, "Paused clock must hold steady");

        // Adaptive NPU stride: fast 46ms NPU keeps stride=1 for 323 frames; slow 180ms NPU thins.
        check(
                VideoDepthBaker.adaptiveFrameStride(46L, 323) == 1,
                "Fast 46ms NPU must keep full 1:1 frame rate for 323 frames");
        check(
                VideoDepthBaker.adaptiveFrameStride(180L, 323) >= 2,
                "Slow 180ms NPU must adapt stride to stay within bake budget");

        // Rotation-aware center-crop maps viewport center to source center for all 4 rotations.
        int[] out = new int[2];
        for (int rot : new int[] {0, 90, 180, 270}) {
            VideoDepthBaker.mapRotatedCenterCrop(111, 240, 222, 480, 1206, 874, rot, out);
            check(
                    Math.abs(out[0] - 603) <= 4 && Math.abs(out[1] - 437) <= 4,
                    "Center pixel must map to source center for rot="
                            + rot
                            + " got "
                            + out[0]
                            + ","
                            + out[1]);
        }
    }

    private static void testNpuSegmenterPureLogic() {
        String base = "/vendor/etc/saiv/image_understanding/db/dvs";
        Set<String> qualcomm =
                Set.of(
                        base + "/dvs_segmenter_cnn.dlc",
                        base + "/dvs_od_cnn.dlc",
                        base + "/dis_refiner_cnn.dlc");
        NpuSubjectSegmenter.ModelSet dlc = NpuSubjectSegmenter.selectModels(base, qualcomm::contains);
        check(
                dlc != null && "dlc".equals(dlc.format()) && dlc.hasRefiner(),
                "Qualcomm DLC models with refiner must be discovered");

        Set<String> exynosNoRefiner =
                Set.of(base + "/dvs_segmenter_cnn.nnc", base + "/dvs_od_cnn.nnc");
        NpuSubjectSegmenter.ModelSet nnc =
                NpuSubjectSegmenter.selectModels(base, exynosNoRefiner::contains);
        check(
                nnc != null && "nnc".equals(nnc.format()) && !nnc.hasRefiner(),
                "Exynos NNC 2-model set without refiner must still be accepted");

        Set<String> incomplete = Set.of(base + "/dvs_segmenter_cnn.dlc");
        check(
                NpuSubjectSegmenter.selectModels(base, incomplete::contains) == null,
                "Missing OD model must fail model discovery");

        byte[] binary = {0, 1, 0, 1};
        check(NpuSubjectSegmenter.normalizeAlphaBytes(binary), "Binary mask should report non-empty");
        check(
                (binary[0] & 0xff) == 0 && (binary[1] & 0xff) == 255,
                "Binary 0/1 mask must normalize to 0/255");

        byte[] multiLabel = {0, 1, 4, 9, 0};
        check(
                NpuSubjectSegmenter.normalizeAlphaBytes(multiLabel),
                "Multi-object label mask should report non-empty");
        check(
                (multiLabel[0] & 0xff) == 0
                        && (multiLabel[1] & 0xff) == 255
                        && (multiLabel[2] & 0xff) == 255
                        && (multiLabel[3] & 0xff) == 255,
                "Multi-object DVS label IDs (1..9) must normalize to full 255 alpha");

        byte[] soft = {0, 64, (byte) 200, 0};
        check(NpuSubjectSegmenter.normalizeAlphaBytes(soft), "Soft alpha mask should report non-empty");
        check((soft[1] & 0xff) == 64 && (soft[2] & 0xff) == 200, "Soft alpha must stay untouched");

        check(!NpuSubjectSegmenter.normalizeAlphaBytes(new byte[8]), "Zero mask must return false");

        int[] normRoi = NpuSubjectSegmenter.resolveRoi(0.1f, 0.25f, 0.9f, 0.75f, 200, 400);
        check(
                normRoi != null
                        && normRoi[0] == 20
                        && normRoi[1] == 100
                        && normRoi[2] == 180
                        && normRoi[3] == 300,
                "Normalized ROI resolution mismatch");

        int[] pixRoi = NpuSubjectSegmenter.resolveRoi(-10f, 5f, 250f, 300f, 200, 400);
        check(
                pixRoi != null
                        && pixRoi[0] == 0
                        && pixRoi[1] == 5
                        && pixRoi[2] == 200
                        && pixRoi[3] == 300,
                "Pixel ROI clamping mismatch");
        check(
                NpuSubjectSegmenter.resolveRoi(Float.NaN, 0f, 10f, 10f, 100, 100) == null,
                "NaN ROI must return null");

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

    private static void testGatingAndContracts() {
        check(
                LiveNpuDepth.shouldRun(true, true, false, true, true, false, false, false),
                "Awake visible dynamic wallpaper without pre-baked track must run live NPU");
        check(
                !LiveNpuDepth.shouldRun(false, true, false, true, true, false, false, false),
                "Disabled Extras toggle must stop live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, false, false, true, true, false, false, false),
                "Static wallpaper must not run live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, true, true, true, true, false, false, false),
                "Pre-baked video track must suppress live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, true, false, false, true, false, false, false),
                "Non-interactive / screen-off state must stop live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, true, false, true, false, false, false, false),
                "Hidden lockscreen view must stop live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, true, false, true, true, true, false, false),
                "Dozing/AOD state must stop live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, true, false, true, true, false, true, false),
                "Expanded media state must stop live NPU");
        check(
                !LiveNpuDepth.shouldRun(true, true, false, true, true, false, false, true),
                "Permanently unavailable NPU must stop live NPU");

        int[] scaled = VideoDepthBaker.scaledViewport(1440, 3120, 480);
        check(scaled[1] == 480 && scaled[0] > 200 && scaled[0] < 240, "Aspect viewport scale mismatch");

        check(
                Arrays.asList(DepthMetadata.BLOBS).contains(DepthMetadata.VIDEO_TRACK),
                "DepthMetadata.BLOBS must include VIDEO_TRACK for streamed file storage");
        check(
                Arrays.asList(ExtrasPreferences.DEFAULT_TRUE_FLAGS).contains(LiveNpuDepth.KEY),
                "Live NPU depth tracking must default to enabled in ExtrasPreferences");
    }

    public static void main(String[] args) throws Exception {
        testVideoDepthTrackCodecAndLookup();
        testPlaybackClockAndBakerMath();
        testNpuSegmenterPureLogic();
        testGatingAndContracts();
        System.out.println("NpuVideoDepthTest OK (" + checks + " checks)");
    }
}
