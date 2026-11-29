package dev.denver.dressroomadvanced;

import java.util.Arrays;

/** Pure sampling policy shared by moving, touch-driven and slideshow wallpapers. */
final class LiveDepthFrames {
    private LiveDepthFrames() {}

    static boolean changed(int[] previous, int[] current) {
        if (previous == null || current == null || previous.length != current.length
                || current.length == 0) return true;
        long total = 0;
        int changed = 0;
        for (int i = 0; i < current.length; i++) {
            int a = previous[i], b = current[i];
            int delta = (Math.abs((a >> 16 & 255) - (b >> 16 & 255))
                    + Math.abs((a >> 8 & 255) - (b >> 8 & 255))
                    + Math.abs((a & 255) - (b & 255))) / 3;
            total += delta;
            if (delta >= 18) changed++;
        }
        // Small moving subjects must not disappear into a whole-frame average.
        return total >= current.length * 2L || changed >= 2;
    }

    static boolean cachedFrame(int[] cached, int width, int height,
            int[] current, int currentWidth, int currentHeight) {
        return width == currentWidth && height == currentHeight
                && cached != null && current != null && Arrays.equals(cached, current);
    }

    static long stationaryDelay(int frames) {
        return frames < 4 ? 120L : 250L;
    }

    static long activeDelay(long elapsedMs) {
        // Capture, inference AND contour construction consume the same frame budget.
        long budget = elapsedMs < 90L ? 50L : Math.min(400L, elapsedMs * 2L);
        return Math.max(16L, budget - elapsedMs);
    }

    static boolean sameSource(int screen, int wallpaperId, long generation,
            int otherScreen, int otherWallpaperId, long otherGeneration) {
        return screen == otherScreen && wallpaperId == otherWallpaperId
                && generation == otherGeneration;
    }
}
