package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.LruCache;

/** Shared monochrome preference for collapsed and expanded notification app icons. */
final class NotificationCardIcons {
    private record Entry(long at, Bitmap bitmap) {}
    private static final LruCache<String, Entry> CACHE = new LruCache<>(64);
    private static final long CACHE_MS = 60_000L;

    private NotificationCardIcons() {}

    /** Returns null when unavailable; callers retain their existing safe fallback. */
    static Bitmap preferred(Context context, DiyNowBarNotifications.NotiItem item,
            int mode, int size, boolean masked) {
        if (context == null || item == null || mode == DiyNowBarCard.NOTI_ICON_CURRENT) return null;
        if (mode != DiyNowBarCard.NOTI_ICON_NOTIFICATION
                && mode != DiyNowBarCard.NOTI_ICON_APP_MONOCHROME) return null;
        // A redacted snapshot deliberately excludes all notification-provided visuals.
        if (mode == DiyNowBarCard.NOTI_ICON_NOTIFICATION && (item.redacted || masked)) return null;
        int pixels = Math.max(20, size);
        String key = mode + ":" + item.userId + ":" + item.packageName + ":" + pixels
                + (mode == DiyNowBarCard.NOTI_ICON_NOTIFICATION ? ":" + item.key + ":" + item.smallIcon : "");
        long now = SystemClock.uptimeMillis();
        Entry entry = CACHE.get(key);
        if (entry != null && now - entry.at < CACHE_MS
                && (entry.bitmap == null || !entry.bitmap.isRecycled())) return entry.bitmap;
        Bitmap bitmap = null;
        try {
            if (mode == DiyNowBarCard.NOTI_ICON_APP_MONOCHROME) {
                Bitmap glyph = ShortcutMonochrome.appMonochromeBitmap(context, item.packageName, item.userId);
                if (glyph != null && !glyph.isRecycled()) {
                    bitmap = Bitmap.createScaledBitmap(glyph, pixels, pixels, true);
                }
            } else if (item.smallIcon != null) {
                Drawable drawable = item.smallIcon.loadDrawable(context);
                if (drawable != null) {
                    Drawable.ConstantState state = drawable.getConstantState();
                    Drawable glyph = (state == null ? drawable : state.newDrawable(context.getResources())).mutate();
                    glyph.setTint(Color.WHITE);
                    bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888);
                    int inset = Math.round(pixels * .14f);
                    glyph.setBounds(inset, inset, pixels - inset, pixels - inset);
                    glyph.draw(new Canvas(bitmap));
                }
            }
        } catch (RuntimeException unavailable) {
            bitmap = null;
        }
        if (bitmap != null) bitmap.setDensity(context.getResources().getDisplayMetrics().densityDpi);
        // Cache misses too: missing monochrome layers must not cause repeated APK reads.
        CACHE.put(key, new Entry(now, bitmap));
        return bitmap;
    }
}
