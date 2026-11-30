package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;

import java.io.File;

/**
 * Manual probe: what does the depth matte cost per frame?
 *
 * <p>Times the two pieces the lockscreen performs while the clock moves: tracing the saved matte
 * into an outline (once per apply) and subtracting that outline from the clock's blur path (once
 * per rebuild).
 */
public final class DepthContourCostProbe {
    private static final String MATTE = "/data/local/tmp/dressroom-matte.png";

    public static void main(String[] args) {
        File file = new File(MATTE);
        if (!file.isFile()) {
            System.out.println("push a saved matte to " + MATTE + " first");
            return;
        }
        Bitmap mask = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (mask == null) {
            System.out.println("could not decode " + MATTE);
            return;
        }
        System.out.println("matte=" + mask.getWidth() + "x" + mask.getHeight());
        RectF frame = new RectF(0, 0, mask.getWidth(), mask.getHeight());

        for (float tolerance : new float[] {.2f, .8f}) {
            long best = Long.MAX_VALUE;
            Path outline = null;
            for (int i = 0; i < 3; i++) {
                long start = SystemClock.uptimeMillis();
                outline = MaskContour.extract(mask, 127.5f);
                outline = DepthGeometry.simplify(outline, tolerance);
                best = Math.min(best, SystemClock.uptimeMillis() - start);
            }
            float length = new android.graphics.PathMeasure(outline, false).getLength();
            System.out.println(
                    "tolerance="
                            + tolerance
                            + " trace+simplify="
                            + best
                            + "ms approx-length="
                            + Math.round(length)
                            + "px");
            report(frame, outline, tolerance);
        }
        mask.recycle();
    }

    private static void report(RectF frame, Path subject, float tolerance) {
        Path clock = clockPath(frame);
        int runs = 30;
        long total = 0L;
        for (int i = 0; i < runs; i++) {
            long start = SystemClock.uptimeMillis();
            Path visible = DepthGeometry.subtract(clock, subject);
            total += SystemClock.uptimeMillis() - start;
            if (visible == null) throw new AssertionError("subtract failed");
        }
        System.out.println(
                "  subtract from clock path: " + (total / runs) + "ms each (" + runs + " runs)");
    }

    /** Stands in for the clock's own outline: one rounded rect plus a few digit-like shapes. */
    private static Path clockPath(RectF frame) {
        Path path = new Path();
        path.addRoundRect(
                new RectF(
                        frame.width() * .05f,
                        frame.height() * .18f,
                        frame.width() * .95f,
                        frame.height() * .55f),
                frame.width() * .06f,
                frame.width() * .06f,
                Path.Direction.CW);
        for (int i = 0; i < 4; i++) {
            float left = frame.width() * (.15f + i * .2f);
            path.addOval(
                    new RectF(
                            left,
                            frame.height() * .25f,
                            left + frame.width() * .12f,
                            frame.height() * .45f),
                    Path.Direction.CW);
        }
        return path;
    }
}
