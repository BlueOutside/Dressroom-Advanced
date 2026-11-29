package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.Rect;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Worker-owned wallpaper-only readback. Never captures the clock or widget window. */
final class WallpaperFrameCapture {
    private Object service;
    private Method scaled, screenshot, bitmap;
    private boolean resolved, scaledDenied, screenshotDenied;

    Bitmap capture(int displayId, int width, int height, int maxSide) {
        resolve();
        if (service == null || width <= 0 || height <= 0) return null;
        int[] size = VideoDepthBaker.scaledViewport(width, height, maxSide);
        if (scaled != null && !scaledDenied) {
            try {
                // TYPE_WALLPAPER=2013; include that window, respect capture policy.
                Object result = scaled.invoke(service, displayId, 2013, true,
                        new Rect(0, 0, width, height), size[0], size[1], false, false);
                if (result != null) {
                    Bitmap frame = (Bitmap) bitmap.invoke(result);
                    if (frame != null) return software(frame, maxSide);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                if (cause(error) instanceof SecurityException) scaledDenied = true;
            }
        }
        // The old no-argument API always targets the default display.
        if (displayId != 0 || screenshot == null || screenshotDenied) return null;
        try {
            Object frame = screenshot.invoke(service);
            return frame instanceof Bitmap b ? software(b, maxSide) : null;
        } catch (ReflectiveOperationException | RuntimeException error) {
            if (cause(error) instanceof SecurityException) screenshotDenied = true;
            return null;
        }
    }

    private void resolve() {
        if (resolved) return;
        try {
            service = Class.forName("android.view.WindowManagerGlobal")
                    .getMethod("getWindowManagerService").invoke(null);
            if (service == null) return; // WMS startup is transient.
            resolved = true;
            try {
                screenshot = service.getClass().getMethod("screenshotWallpaper");
            } catch (NoSuchMethodException ignored) { }
            try {
                scaled = service.getClass().getMethod("takeScreenshotToTargetWindow",
                        int.class, int.class, boolean.class, Rect.class, int.class, int.class,
                        boolean.class, boolean.class);
                bitmap = scaled.getReturnType().getMethod("getCapturedBitmap");
                if (bitmap.getReturnType() != Bitmap.class) scaled = null;
            } catch (NoSuchMethodException ignored) { scaled = null; }
        } catch (ReflectiveOperationException | RuntimeException error) {
            resolved = true;
            DressroomModule.note("Wallpaper frame capture unavailable", error);
        }
    }

    static Bitmap software(Bitmap frame, int maxSide) {
        if (frame == null || frame.isRecycled()) return null;
        Bitmap converted = frame;
        boolean handedOff = false;
        try {
            if (frame.getConfig() != Bitmap.Config.ARGB_8888) {
                converted = frame.copy(Bitmap.Config.ARGB_8888, false);
                if (converted == null) return null;
            }
            int[] size = VideoDepthBaker.scaledViewport(
                    converted.getWidth(), converted.getHeight(), maxSide);
            Bitmap result = converted.getWidth() == size[0] && converted.getHeight() == size[1]
                    ? converted : Bitmap.createScaledBitmap(converted, size[0], size[1], true);
            if (converted != result) converted.recycle();
            converted = null;
            if (frame != result && !frame.isRecycled()) frame.recycle();
            handedOff = true;
            return result;
        } finally {
            if (converted != null && converted != frame && !converted.isRecycled()) converted.recycle();
            // On failure the caller never receives ownership of the source.
            if (!handedOff && !frame.isRecycled()) frame.recycle();
        }
    }

    private static Throwable cause(Exception error) {
        return error instanceof InvocationTargetException wrapper && wrapper.getCause() != null
                ? wrapper.getCause() : error;
    }
}
