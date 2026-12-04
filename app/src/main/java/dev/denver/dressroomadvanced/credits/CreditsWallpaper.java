package dev.denver.dressroomadvanced;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.File;
import java.util.concurrent.TimeUnit;

/** Read-only, bounded lockscreen preview loading, always called off the UI thread. */
final class CreditsWallpaper {
    private CreditsWallpaper() { }
    static Bitmap load(Context context) {
        WallpaperManager manager = WallpaperManager.getInstance(context);
        try (var file = manager.getWallpaperFile(WallpaperManager.FLAG_LOCK)) {
            if (file != null) {
                BitmapFactory.Options size = new BitmapFactory.Options();
                size.inJustDecodeBounds = true;
                BitmapFactory.decodeFileDescriptor(file.getFileDescriptor(), null, size);
                size.inSampleSize = sample(size.outWidth, size.outHeight);
                size.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeFileDescriptor(file.getFileDescriptor(), null, size);
                if (bitmap != null) return bitmap;
            }
        } catch (RuntimeException | java.io.IOException ignored) { }
        // Modern Android restricts wallpaper reads. If root is already authorized, read
        // Samsung's current lockscreen thumbnail; never substitute the home wallpaper.
        File temporary = null;
        Process process = null;
        try {
            int user = android.os.Process.myUid() / 100000;
            int which = ScreenIdentity.wallpaperWhich(ScreenIdentity.current(), true);
            if (which == 2) which = 6;
            String directory = "/data/system/users/" + user;
            String assets = directory + "/wallpaper_assets/" + which;
            String lock = directory + "/wallpaper_lock_images/"
                    + (which == 18 ? "wallpaper_sub_display_lock" : "wallpaper_lock");
            temporary = File.createTempFile("credits-wallpaper-", ".img", context.getCacheDir());
            String command = "for image in " + assets + "/single_image.jpg " + assets
                    + "/thumbnail.jpg " + lock + " " + directory
                    + "/wallpaper_lock; do if [ -r \"$image\" ]; then cat \"$image\"; exit; fi; done; exit 1";
            process = new ProcessBuilder("su", "-c", command)
                    .redirectOutput(temporary).redirectError(new File("/dev/null")).start();
            if (!process.waitFor(2500, TimeUnit.MILLISECONDS) || process.exitValue() != 0) {
                android.util.Log.w("DressroomCredits", "Lockscreen preview root read unavailable");
                return null;
            }
            if (Thread.currentThread().isInterrupted() || temporary.length() > 32L * 1024 * 1024) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(temporary.getPath(), options);
            options.inSampleSize = sample(options.outWidth, options.outHeight);
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(temporary.getPath(), options);
        } catch (java.io.IOException | RuntimeException ignored) {
            android.util.Log.w("DressroomCredits", "Lockscreen preview read failed", ignored);
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (temporary != null) temporary.delete();
        }
    }
    private static int sample(int w, int h) {
        int sample = 1;
        while (Math.max(w, h) / sample > 768) sample *= 2;
        return sample;
    }
}
