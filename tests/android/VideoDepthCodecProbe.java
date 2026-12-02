package dev.denver.dressroomadvanced;

import android.graphics.*;
import android.media.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Real variable-rate codec roundtrip with a deterministic detector; no wallpaper/process hooks. */
public final class VideoDepthCodecProbe {
    private static final long[] TIMES = {0, 33_333, 83_333, 116_666};
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static void main(String[] args) {
        try { run(args[0]); System.exit(0); }
        catch (Throwable error) {
            if (error instanceof MediaCodec.CodecException codec)
                System.out.println("Codec error: " + codec.getDiagnosticInfo() + " code=" + codec.getErrorCode());
            error.printStackTrace(System.out); System.exit(1);
        }
    }
    private static void run(String path) throws Exception {
        android.os.Looper.prepareMainLooper();
        try {
            Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
            memory.getMethod("setInstance", memory).invoke(null, memory.getMethod("create").invoke(null));
        } catch (ClassNotFoundException olderFramework) {}
        Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
        runChecks(path);
    }
    static void run(android.content.Context context) throws Exception {
        String path=new java.io.File(context.getCacheDir(),"video-depth-codec-check.mp4").getPath();
        try { runChecks(path); cacheHit(context,path); }
        finally {new java.io.File(path).delete();new java.io.File(path+".long.mp4").delete();}
    }
    private static void runChecks(String path) throws Exception {
        encode(path);
        var bake = VideoDepthBaker.class.getDeclaredMethod("bake", String.class, int.class, int.class,
                Object.class, java.util.function.BooleanSupplier.class, VideoDepthBaker.Progress.class);
        bake.setAccessible(true);
        var progress = new VideoDepthBaker.Progress() {
            public void onProgress(int done, int total) {}
            public void onComplete(byte[] bytes, int count, int duration) {}
            public void onSkipped(String reason) { throw new AssertionError(reason); }
        };
        long start = android.os.SystemClock.elapsedRealtime();
        Detector detector = new Detector();
        byte[] bytes = (byte[]) bake.invoke(null, path, 64, 64, detector,
                (java.util.function.BooleanSupplier) () -> false, progress);
        VideoDepthTimeline track = VideoDepthTimeline.decode(bytes);
        check(track != null && track.frames.size() == TIMES.length, "Decoder dropped native video frames");
        check(detector.inputs.size()==2,"Detail bitmap was reallocated for each source frame");
        for (int i = 0; i < TIMES.length; i++) {
            check(track.frames.get(i).ptsMs() == TIMES[i] / 1000, "Variable presentation timestamp was guessed");
            byte[] alpha = VideoDepthTimeline.inflate(track.frames.get(i));
            boolean feathered = false;
            for (byte value : alpha) if ((value & 255) == 128) feathered = true;
            check(feathered, "Baking dropped the detector's soft alpha");
        }
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        Detector stopped = new Detector(() -> cancelled.set(true));
        try {
            bake.invoke(null, path, 64, 64, stopped,
                    (java.util.function.BooleanSupplier) cancelled::get, progress);
            throw new AssertionError("Cancellation returned a partial video track");
        } catch (java.lang.reflect.InvocationTargetException expected) {
            check(expected.getCause() instanceof InterruptedException, "Cancellation failed unexpectedly");
        }
        check(stopped.calls == 1, "Detection continued with retries/detail after cancellation");
        byte[] restarted = (byte[]) bake.invoke(null, path, 64, 64, new Detector(),
                (java.util.function.BooleanSupplier) () -> false, progress);
        check(VideoDepthTimeline.decode(restarted).frames.size() == TIMES.length, "Decoder resources were not released after cancellation");
        encode(path + ".long.mp4", new long[]{0, 16_000_000});
        boolean[] waiting = {false};
        VideoDepthBaker.bakeSync(null, path + ".long.mp4", 64, 64, () -> false,
                new VideoDepthBaker.Progress() {
                    public void onProgress(int done, int total) { throw new AssertionError("Long video was decoded"); }
                    public void onComplete(byte[] value, int count, int duration) { throw new AssertionError("Long video was baked"); }
                    public void onSkipped(String reason) { throw new AssertionError("Trim guard reached detector initialization: " + reason); }
                    public void onWaitingForTrim(String reason) { waiting[0] = true; }
                });
        check(waiting[0], "Overlong video did not wait for trimming before detector initialization");
        System.out.println("15s guard before detector initialization and safe cancellation/restart: passed");
        System.out.println("Real MediaCodec VFR timestamps, every source frame and lossless soft alpha: passed ("
                + (android.os.SystemClock.elapsedRealtime() - start) + "ms)");
    }
    private static void cacheHit(android.content.Context context,String path) throws Exception {
        byte[] track=new VideoDepthTimeline(64,64,200,List.of(VideoDepthTimeline.compress(0,0,0,2,2,new byte[]{0,127,(byte)128,(byte)255}))).encode();
        VideoDepthCache cache=new VideoDepthCache(new java.io.File(context.getCacheDir(),"dressroom-advanced-video-depth-v1"));
        String backend=android.os.Build.FINGERPRINT+"\n"+VideoDepthPolicy.fileStamp(context.getApplicationInfo().sourceDir);
        String key=VideoDepthCache.key(path,64,64,backend,()->false);cache.put(key,track,()->false);
        boolean[] restored={false};
        VideoDepthBaker.bakeSync(context,path,64,64,()->false,new VideoDepthBaker.Progress(){
            public void onProgress(int done,int total){throw new AssertionError("Cached track was decoded again");}
            public void onComplete(byte[] bytes,int count,int duration){check(Arrays.equals(track,bytes),"Cached track changed");restored[0]=true;}
            public void onSkipped(String reason){throw new AssertionError("Cache hit reached detector: "+reason);}
        });
        check(restored[0],"Prepared cache did not bypass detector initialization");
        boolean[] bypassed={false};
        VideoDepthBaker.bakeSync(context,path,64,64,true,()->false,new VideoDepthBaker.Progress(){
            public void onProgress(int done,int total){}
            public void onComplete(byte[] bytes,int count,int duration){throw new AssertionError("Fresh detection reused cached track");}
            public void onSkipped(String reason){bypassed[0]=true;}
        });
        check(bypassed[0],"Fresh detection did not bypass cache");
        boolean[] ordinaryPreparation={false};
        VideoDepthBaker.bakeSync(new android.content.ContextWrapper(context) {
            @Override public java.io.File getCacheDir() { throw new SecurityException("Isolated cache denial"); }
        },path,64,64,()->false,new VideoDepthBaker.Progress(){
            public void onStage(String stage){ordinaryPreparation[0]|=stage.equals("Preparing full-quality video depth...");}
            public void onProgress(int done,int total){}
            public void onComplete(byte[] bytes,int count,int duration){throw new AssertionError("Test app unexpectedly initialized a Samsung detector");}
            public void onSkipped(String reason){check(ordinaryPreparation[0],"Optional cache permission failure blocked detection");}
        });
        check(ordinaryPreparation[0],"Cache denial did not use ordinary preparation");
        System.out.println("Prepared cache bypasses decoder/detector; explicit fresh request bypasses cache: passed");
    }
    private static void encode(String path) throws Exception { encode(path, TIMES); }
    private static void encode(String path, long[] times) throws Exception {
        MediaFormat format = MediaFormat.createVideoFormat("video/avc", 64, 64);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 100_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
        format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        MediaCodec codec = MediaCodec.createByCodecName("c2.android.avc.encoder");
        MediaMuxer muxer = new MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        boolean started = false;
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int frame = 0, track = -1, idle = 0; boolean inputDone = false, outputDone = false;
            while (!outputDone) {
                if (++idle > 1000) throw new AssertionError("Fixture encoder stalled");
                if (!inputDone) {
                    int index = codec.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        if (frame == times.length) {
                            codec.queueInputBuffer(index, 0, 0, times[times.length - 1] + 33_334, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true;
                        } else {
                            try (Image image = codec.getInputImage(index)) {
                                check(image != null, "No YUV input image");
                                for (int planeIndex = 0; planeIndex < 3; planeIndex++) {
                                    Image.Plane plane = image.getPlanes()[planeIndex];
                                    ByteBuffer buffer = plane.getBuffer();
                                    int side = planeIndex == 0 ? 64 : 32;
                                    for (int y = 0; y < side; y++) for (int x = 0; x < side; x++)
                                        buffer.put(y * plane.getRowStride() + x * plane.getPixelStride(),
                                                (byte) (planeIndex == 0 ? (x > 10 + frame ? 180 : 40) : 128));
                                }
                            }
                            codec.queueInputBuffer(index, 0, 64 * 64 * 3 / 2, times[frame++], 0);
                        }
                    }
                }
                int index = codec.dequeueOutputBuffer(info, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat()); muxer.start(); started = true;
                } else if (index >= 0) {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0)
                        muxer.writeSampleData(track, codec.getOutputBuffer(index), info);
                    outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(index, false);
                }
            }
        } finally {
            try { codec.stop(); } catch (RuntimeException ignored) {} finally { codec.release(); }
            try { if (started) muxer.stop(); } finally { muxer.release(); }
        }
    }
    public static final class Detector {
        final Set<Bitmap> inputs=Collections.newSetFromMap(new IdentityHashMap<>());
        final Runnable afterCapture;
        int calls;
        Detector() { this(null); }
        Detector(Runnable afterCapture) { this.afterCapture = afterCapture; }
        public Result capture(Bitmap bitmap) {
            inputs.add(bitmap);
            calls++;
            Result result = new Result(bitmap.getWidth(), bitmap.getHeight());
            if (afterCapture != null) afterCapture.run();
            return result;
        }
    }
    public static final class Result {
        private final ObjectMask mask;
        Result(int width, int height) { mask = new ObjectMask(width, height); }
        public boolean isCaptured() { return true; }
        public ObjectMask getOutput() { return mask; }
        public List<ObjectMask> getObjects() { return List.of(); }
    }
    public static final class ObjectMask {
        private final Bitmap bitmap = Bitmap.createBitmap(3, 3, Bitmap.Config.ARGB_8888);
        private final Rect rect;
        ObjectMask(int width, int height) { bitmap.eraseColor(0x80ffffff); rect = new Rect(2, 3, width - 2, height - 3); }
        public Bitmap getObjBitmap() { return bitmap; }
        public Rect getBoundRect() { return rect; }
    }
}
