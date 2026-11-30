package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.os.SystemClock;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Manual probe: how long does one DVS segmentation take at different input sizes, and what does the
 * returned mask look like? Run it through the Android probe harness while a wallpaper with a clear
 * subject is set; it reads the current wallpaper file and changes nothing.
 */
public final class NpuDepthBakeProbe {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static File currentWallpaper() {
        File pushed = new File("/data/local/tmp/dressroom-probe.jpg");
        if (pushed.isFile()) return pushed;
        File assets = new File("/data/system/users/0/wallpaper_assets");
        File[] entries = assets.listFiles();
        if (entries == null) return null;
        List<File> files = new ArrayList<>();
        for (File entry : entries) {
            File image = new File(entry, "single_image.jpg");
            if (image.isFile()) files.add(image);
        }
        files.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return files.isEmpty() ? null : files.get(0);
    }

    private static Bitmap scaled(Bitmap source, int targetLongSide, Paint paint) {
        float scale =
                targetLongSide / (float) Math.max(source.getWidth(), source.getHeight());
        int width = Math.max(16, Math.round(source.getWidth() * scale));
        int height = Math.max(16, Math.round(source.getHeight() * scale));
        Bitmap target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(target).drawBitmap(source, null, new android.graphics.Rect(0, 0, width, height), paint);
        return target;
    }

    private static void report(
            NpuSubjectSegmenter segmenter, Bitmap source, int targetLongSide, Paint paint) {
        Bitmap input = targetLongSide <= 0 ? source : scaled(source, targetLongSide, paint);
        Bitmap mask = null;
        long first = 0L;
        long total = 0L;
        int runs = 4;
        long coverage = -1L;
        for (int i = 0; i < runs; i++) {
            long start = SystemClock.uptimeMillis();
            mask = segmenter.segment(input, true);
            long elapsed = SystemClock.uptimeMillis() - start;
            if (i == 0) {
                first = elapsed;
            } else {
                total += elapsed;
            }
            if (mask != null && i == runs - 1) {
                int visible = 0;
                int[] row = new int[mask.getWidth()];
                for (int y = 0; y < mask.getHeight(); y++) {
                    mask.getPixels(row, 0, row.length, 0, y, row.length, 1);
                    for (int x = 0; x < row.length; x++) if ((row[x] >>> 24) >= 128) visible++;
                }
                coverage = (visible * 100L) / Math.max(1, mask.getWidth() * mask.getHeight());
            }
            if (mask != null && !mask.isRecycled()) {
                if (i == runs - 1) {
                    System.out.println(
                            "input="
                                    + input.getWidth()
                                    + "x"
                                    + input.getHeight()
                                    + " first="
                                    + first
                                    + "ms steady="
                                    + (total / Math.max(1, runs - 1))
                                    + "ms mask="
                                    + mask.getWidth()
                                    + "x"
                                    + mask.getHeight()
                                    + " coverage="
                                    + coverage
                                    + "%");
                }
                mask.recycle();
            } else if (i == runs - 1) {
                System.out.println(
                        "input="
                                + input.getWidth()
                                + "x"
                                + input.getHeight()
                                + " first="
                                + first
                                + "ms steady="
                                + (total / Math.max(1, runs - 1))
                                + "ms mask=none");
            }
        }
        if (input != source) input.recycle();
    }

    private static void reportPanel(
            NpuSubjectSegmenter segmenter, Bitmap source, int width, int height, Paint paint) {
        Bitmap input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(input).drawBitmap(source, null, new android.graphics.Rect(0, 0, width, height), paint);
        long total = 0L;
        Bitmap mask = null;
        for (int i = 0; i < 4; i++) {
            long start = SystemClock.uptimeMillis();
            mask = segmenter.segment(input, true);
            long elapsed = SystemClock.uptimeMillis() - start;
            if (i > 0) total += elapsed;
            if (mask != null && !mask.isRecycled()) mask.recycle();
        }
        System.out.println(
                "panel="
                        + width
                        + "x"
                        + height
                        + " steady="
                        + (total / 3)
                        + "ms mask="
                        + (mask == null ? "none" : "ok"));
        input.recycle();
    }

    public static void main(String[] args) {
        check(NpuSubjectSegmenter.isHardwarePresent(), "DVS hardware is present");
        File wallpaper = currentWallpaper();
        check(wallpaper != null, "A wallpaper image is readable: " + wallpaper);
        Bitmap source = BitmapFactory.decodeFile(wallpaper.getAbsolutePath());
        check(source != null, "The wallpaper decodes");
        System.out.println(
                "wallpaper=" + wallpaper + " " + source.getWidth() + "x" + source.getHeight());
        NpuSubjectSegmenter segmenter = new NpuSubjectSegmenter();
        check(segmenter.ensureInitialized(true), "NPU segmenter initializes");
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        try {
            for (int longSide : new int[] {480, 1080, 1440, 0}) {
                report(segmenter, source, longSide, paint);
            }
            for (int[] panel : new int[][] {{1080, 2340}, {1440, 3120}}) reportPanel(segmenter, source, panel[0], panel[1], paint);
        } finally {
            segmenter.release();
            source.recycle();
        }
        System.out.println("NpuDepthBakeProbe OK (" + checks + " checks)");
    }
}
