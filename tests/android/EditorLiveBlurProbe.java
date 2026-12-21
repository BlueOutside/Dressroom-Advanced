package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.*;
import android.hardware.HardwareBuffer;
import android.media.ImageReader;
import android.view.View;
import android.widget.FrameLayout;

/** Real GPU pixels: reduced preview mapping, source movement, changed frames and depth holes. */
public final class EditorLiveBlurProbe {
    public static void run(Context context) {
        FrameLayout root = new FrameLayout(context), preview = new FrameLayout(context);
        FrameLayout wallpaperParent = new FrameLayout(context);
        View target = new View(context);
        root.addView(preview); preview.addView(wallpaperParent); root.addView(target);
        root.layout(0, 0, 600, 600);
        preview.layout(100, 50, 500, 450);
        preview.setPivotX(0); preview.setPivotY(0); preview.setScaleX(.5f); preview.setScaleY(.5f);
        wallpaperParent.layout(0, 0, 400, 400);
        target.layout(150, 130, 230, 190);
        RenderNode wallpaper = new RenderNode("test preview wallpaper");
        wallpaper.setPosition(20, 30, 420, 430); wallpaper.setTranslationX(10); wallpaper.setTranslationY(5);
        EditorLiveBlur blur = new EditorLiveBlur();
        Path clip = new Path(); clip.addRect(0, 0, 80, 60, Path.Direction.CW);
        Path hole = new Path(); hole.addRect(25, 0, 35, 60, Path.Direction.CW);
        clip.op(hole, Path.Op.DIFFERENCE);
        try (ImageReader reader = ImageReader.newInstance(80, 60, PixelFormat.RGBA_8888, 2,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)) {
            HardwareRenderer renderer = new HardwareRenderer();
            try {
                renderer.setSurface(reader.getSurface());
                recordWallpaper(wallpaper, Color.RED, Color.BLUE);
                Bitmap first = pixels(renderer, reader, blur, target, wallpaperParent, preview, wallpaper, clip);
                check(Color.red(first.getPixel(10, 30)) > 240, "Preview crop/scale shifted red source");
                check(Color.blue(first.getPixel(65, 30)) > 240, "Preview crop/scale shifted blue source");
                check(Color.green(first.getPixel(30, 30)) > 240, "Depth hole lost in GPU blur");
                first.recycle();
                Bitmap mapped = pixels(renderer, reader, blur, target, wallpaperParent, preview, wallpaper, clip, true);
                check(Color.red(mapped.getPixel(10, 30)) > 240 && Color.blue(mapped.getPixel(65, 30)) > 240,
                        "Explicit pill mapping did not filter the requested wallpaper band");
                mapped.recycle();
                preview.setTranslationX(25);
                Bitmap moved = pixels(renderer, reader, blur, target, wallpaperParent, preview, wallpaper, clip);
                check(Color.red(moved.getPixel(65, 30)) > 240, "Wallpaper transform reused stale coordinates");
                moved.recycle();
                preview.setTranslationX(0);
                recordWallpaper(wallpaper, Color.BLUE, Color.RED);
                Bitmap changed = pixels(renderer, reader, blur, target, wallpaperParent, preview, wallpaper, clip);
                check(Color.blue(changed.getPixel(10, 30)) > 240, "Live display-list frame was cached as a bitmap");
                check(Color.red(changed.getPixel(65, 30)) > 240, "New frame did not reach blur");
                changed.recycle();
                check(blur.ready(), "Rendered GPU surface not retained");
                blur.release();
                check(!blur.ready(), "Released GPU surface retained");
            } finally { renderer.destroy(); }
        } finally { blur.release(); wallpaper.discardDisplayList(); }
        android.util.Log.i("EditorBlurProbe", "PASS: GPU frame changes, preview crop/scale/movement and depth holes");
    }

    private static void recordWallpaper(RenderNode wallpaper, int left, int right) {
        Canvas canvas = wallpaper.beginRecording(400, 400);
        try {
            canvas.drawColor(left);
            Paint paint = new Paint(); paint.setColor(right);
            canvas.drawRect(160, 0, 400, 400, paint);
        } finally { wallpaper.endRecording(); }
    }

    private static Bitmap pixels(HardwareRenderer renderer, ImageReader reader, EditorLiveBlur blur,
            View target, View parent, View preview, RenderNode source, Path clip) {
        return pixels(renderer, reader, blur, target, parent, preview, source, clip, false);
    }

    private static Bitmap pixels(HardwareRenderer renderer, ImageReader reader, EditorLiveBlur blur,
            View target, View parent, View preview, RenderNode source, Path clip, boolean mapped) {
        RenderNode output = new RenderNode("test blurred widget"); output.setPosition(0, 0, 80, 60);
        if (mapped) {
            Matrix mapping = new Matrix(); mapping.setTranslate(-150, -35);
            check(blur.recordMapped(target, source, mapping, .5f, 4), "Mapped pill recording failed");
        } else check(blur.record(target, parent, source, .5f, 4), "Preview transform not invertible");
        Canvas canvas = output.beginRecording(80, 60);
        try {
            canvas.drawColor(Color.GREEN);
            blur.composite(target, mapped ? null : preview, canvas, .5f, 4, clip,
                    RenderEffect.createBlurEffect(1, 1, Shader.TileMode.CLAMP));
        } finally { output.endRecording(); }
        android.os.HandlerThread delivery = new android.os.HandlerThread("editor-blur-probe-frame");
        delivery.start();
        var available = new java.util.concurrent.CountDownLatch(1);
        reader.setOnImageAvailableListener(ignored -> available.countDown(), new android.os.Handler(delivery.getLooper()));
        try {
            renderer.setContentRoot(output);
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();
            try { check(available.await(2, java.util.concurrent.TimeUnit.SECONDS), "GPU frame was not delivered"); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); throw new AssertionError(stopped); }
            try (var image = reader.acquireLatestImage()) {
                check(image != null, "GPU produced no output");
                try (HardwareBuffer buffer = image.getHardwareBuffer()) {
                    Bitmap gpu = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB));
                    check(gpu != null, "GPU buffer unavailable");
                    Bitmap copy = gpu.copy(Bitmap.Config.ARGB_8888, false); gpu.recycle();
                    return copy;
                }
            }
        } finally {
            reader.setOnImageAvailableListener(null, null); delivery.quitSafely(); output.discardDisplayList();
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
