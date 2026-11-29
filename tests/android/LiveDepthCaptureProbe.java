package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;

/** Isolated wallpaper-only readback; never installs hooks or modifies saved setup. */
public final class LiveDepthCaptureProbe {
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }
    public static void main(String[] args) {
        try { run(args); System.exit(0); }
        catch (Throwable error) { error.printStackTrace(System.out); System.exit(1); }
    }
    private static void run(String[] args) throws Exception {
        Looper.prepareMainLooper();
        Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
        memory.getMethod("setInstance", memory).invoke(null, memory.getMethod("create").invoke(null));
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context context = (Context) thread.getMethod("getSystemContext")
                .invoke(thread.getMethod("systemMain").invoke(null));
        Display display = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        Point size = new Point(); display.getRealSize(size);
        WallpaperFrameCapture capture = new WallpaperFrameCapture();
        long start = SystemClock.uptimeMillis();
        Bitmap frame = capture.capture(display.getDisplayId(), size.x, size.y, 512);
        check(frame != null, "No visible capturable wallpaper; leave lockscreen awake");
        try {
            if (args.length > 1 && args[1].equals("save")) {
                try (var out = new java.io.FileOutputStream("/data/local/tmp/dressroom-live-depth-sample.png")) {
                    frame.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
            }
            check(frame.getConfig() == Bitmap.Config.ARGB_8888, "NPU input is not software ARGB");
            check(Math.max(frame.getWidth(), frame.getHeight()) <= 512, "Capture exceeded NPU budget");
            check(Math.abs((double) frame.getWidth() / frame.getHeight()
                    - (double) size.x / size.y) < .01, "Capture aspect ratio changed");
            System.out.println("Wallpaper-only capture: " + frame.getWidth() + "x" + frame.getHeight()
                    + " in " + (SystemClock.uptimeMillis() - start) + "ms; 4 checks passed");
            if (args.length > 0 && args[0].equals("infer")) {
                NpuSubjectSegmenter detector = new NpuSubjectSegmenter();
                Bitmap mask = null;
                try {
                    start = SystemClock.uptimeMillis();
                    mask = detector.segment(frame, true);
                    System.out.println("NPU sample: mask=" + (mask != null)
                            + ", unavailable=" + detector.unavailableReason()
                            + ", elapsedMs=" + (SystemClock.uptimeMillis() - start));
                    check(!detector.isPermanentlyUnavailable(), "NPU initialization failed");
                    if (mask != null) { mask.recycle(); mask = null; }
                    start = SystemClock.uptimeMillis();
                    mask = detector.segment(frame, true);
                    System.out.println("Warm NPU sample: mask=" + (mask != null)
                            + ", elapsedMs=" + (SystemClock.uptimeMillis() - start));
                } finally {
                    if (mask != null) mask.recycle();
                    detector.release();
                }
                Bitmap fallback = NpuSubjectSegmenter.detectPreviewFrame(context.getClassLoader(), frame);
                try {
                    check(!frame.isRecycled() && (fallback == null
                            || (fallback.getWidth() == frame.getWidth()
                                    && fallback.getHeight() == frame.getHeight())),
                            "Editor fallback lost mask coordinates or input ownership");
                    System.out.println("Editor NPU fallback: subject=" + (fallback != null)
                            + "; original coordinates/input ownership preserved");
                } finally { if (fallback != null) fallback.recycle(); }
            }
        } finally { frame.recycle(); }
        Bitmap source = Bitmap.createBitmap(30, 60, Bitmap.Config.ARGB_8888);
        Bitmap same = WallpaperFrameCapture.software(source, 512);
        check(same == source && !source.isRecycled(), "Same-size ownership lost");
        same.recycle();
        source = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888);
        Bitmap small = WallpaperFrameCapture.software(source, 50);
        check(source.isRecycled() && small.getWidth() == 25 && small.getHeight() == 50,
                "Reduced copy leaked source or changed aspect ratio");
        small.recycle();
        System.out.println("Software frame ownership: 2 checks passed");
        int[] scratch = {0xffffffff, 0xffffffff, 0xffffffff, 0xffffffff};
        Bitmap mask = NpuSubjectSegmenter.maskFromAlphaBytes(
                new byte[] {(byte) 255, 0, 0, (byte) 255}, 2, 2, new int[] {2, 2}, scratch);
        check(mask != null && mask.getPixel(0, 1) == 0 && scratch[1] == 0,
                "Reused mask scratch retained previous subject pixels");
        mask.recycle();
        mask = NpuSubjectSegmenter.maskFromAlphaBytes(
                new byte[] {0, (byte) 255, 0, 0}, 2, 2, new int[] {2, 2}, scratch);
        check(mask != null && mask.getPixel(0, 0) == 0 && mask.getPixel(1, 1) == 0,
                "Second native mask retained first frame's alpha");
        mask.recycle();
        System.out.println("Reusable mask scratch: 2 checks passed");
    }
}
