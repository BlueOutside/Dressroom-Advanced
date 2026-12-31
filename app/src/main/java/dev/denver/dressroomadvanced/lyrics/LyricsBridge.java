package dev.denver.dressroomadvanced.lyrics;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Asynchronous IPC client bridge used inside SystemUI to request lyrics
 * from the module app's {@code SettingsProvider} without blocking the main UI thread.
 */
public final class LyricsBridge {
    private static final Uri SETTINGS_URI = Uri.parse("content://dev.denver.dressroomadvanced.settings");
    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DressroomLyricsBridge");
        t.setDaemon(true);
        return t;
    });

    private record Cached(String key, LyricsEntry entry) {}
    private static volatile Cached cached;

    private static LyricsEntry lookup(String key, long durationMs) {
        Cached snapshot = cached;
        if (snapshot == null || !snapshot.key.equals(key)) return null;
        LyricsEntry entry = snapshot.entry;
        if (entry.notFound() && entry.isExpired(System.currentTimeMillis(), LyricsCache.NEGATIVE_TTL_MS))
            return null;
        return entry.matchesDuration(durationMs) ? entry : null;
    }

    private LyricsBridge() {}

    public static LyricsEntry inMemoryCurrent() {
        Cached snapshot = cached;
        return snapshot == null ? null : snapshot.entry;
    }

    public static void requestLyrics(
            Context context,
            String artist,
            String title,
            String album,
            long durationMs,
            Consumer<LyricsEntry> callback) {
        requestLyrics(context, artist, title, album, durationMs, () -> true, callback);
    }

    static void requestLyrics(
            Context context, String artist, String title, String album, long durationMs,
            BooleanSupplier currentTrack, Consumer<LyricsEntry> callback) {

        if (context == null) {
            if (callback != null) callback.accept(null);
            return;
        }

        String requestKey = LyricsCache.cacheKey(artist, title) + "|" + album + "|" + durationMs;
        LyricsEntry current = lookup(requestKey, durationMs);
        if (current != null) {
            if (callback != null) callback.accept(current);
            return;
        }

        WORKER.execute(() -> {
            // A fast skip may have superseded a queued IPC or filled the cache.
            if (!currentTrack.getAsBoolean()) return;
            LyricsEntry hit = lookup(requestKey, durationMs);
            if (hit != null) {
                if (callback != null) Main.HANDLER.post(() -> callback.accept(hit));
                return;
            }
            LyricsEntry result = null;
            try {
                Bundle query = new Bundle();
                query.putString("artist", artist);
                query.putString("title", title);
                query.putString("album", album);
                query.putLong("durationMs", durationMs);

                Bundle response = context.getContentResolver().call(SETTINGS_URI, "getLyrics", null, query);
                if (response != null && !response.isEmpty()) {
                    result = LyricsEntry.fromBundle(response);
                }
            } catch (Exception e) {
                android.util.Log.w("LyricsBridge", "Failed to fetch lyrics via IPC", e);
            }

            final LyricsEntry finalResult = result != null
                    ? result
                    : LyricsEntry.notFound(artist, title, album, durationMs);

            if (!currentTrack.getAsBoolean()) return;
            // A provider restart is not a negative result for this song.
            if (result != null) cached = new Cached(requestKey, result);

            if (callback != null) {
                Main.HANDLER.post(() -> callback.accept(finalResult));
            }
        });
    }

    public static void clearInMemory() {
        cached = null;
    }
}
