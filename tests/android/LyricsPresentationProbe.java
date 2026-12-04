package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.widget.ScrollView;
import dev.denver.dressroomadvanced.lyrics.LyricLine;
import dev.denver.dressroomadvanced.lyrics.LyricsEntry;
import dev.denver.dressroomadvanced.lyrics.LyricsView;
import dev.denver.dressroomadvanced.lyrics.LyricScrollMotion;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Real attached lyrics view, without media sessions, network, Samsung hooks or saved settings. */
public final class LyricsPresentationProbe {
    private static int checks;
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message); checks++;
    }
    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        LyricsView lyrics = new LyricsView(context);
        scene.attach(lyrics, Math.min(700, scene.root.getWidth()), Math.min(1200, scene.root.getHeight()));
        lyrics.prepareForOpen(); lyrics.setAlpha(1f);
        var lines = new ArrayList<LyricLine>();
        for (int i = 0; i < 12; i++) {
            long start = i * 2000L;
            lines.add(new LyricLine(start, start + 2000, "One two", List.of(
                    new LyricLine.Word(start, start + 900, 0, 3, "One"),
                    new LyricLine.Word(start + 1000, start + 1950, 4, 7, "two")), false, false));
        }
        lyrics.setLyrics(new LyricsEntry("fixture", "fixture", "", 24000L, null, null,
                "fixture", 1L, false, lines));
        // Wait for real descendant layout before testing viewport motion.
        lyrics.post(() -> lyrics.post(() -> {
            try {
                set(lyrics, "motionEnabled", true);
                long now = SystemClock.uptimeMillis();
                lyrics.stepFrame(1900, .016f, now, true);
                check((int) field(lyrics, "primaryAnchorIndex") == 1, "Incoming verse was not anticipated");
                var rows = (List<?>) field(lyrics, "rowHolders");
                Object first = rows.get(0), second = rows.get(1);
                check((boolean) field(first, "wasActive") && !(boolean) field(second, "wasActive"),
                        "Scroll anticipation changed actual vocal highlight");
                lyrics.stepFrame(2100, .016f, now, true);
                check((float) field(second, "focusElapsedMs") == 0f, "Callback charged a synthetic animation frame");
                lyrics.stepFrame(2100, .016f, now, true);
                check((float) field(second, "focusElapsedMs") == 0f, "Duplicate VSYNC advanced presentation");
                lyrics.stepFrame(2116, .016f, now + 16, true);
                check((float) field(second, "focusElapsedMs") == 16f, "Presentation ignored actual elapsed time");
                for (int i = 0; i < 100; i++) {
                    lyrics.stepFrame(2116 + i * 16, .016f, now + 16 + i * 16, true);
                    check(((View) field(second, "view")).getAlpha() == 1f,
                            "Word-timed row acquired a second whole-view alpha fade");
                }
                lyrics.seekToPlaybackPosition(18000, true);
                check(!((LyricScrollMotion) field(lyrics, "scrollMotion")).active(),
                        "Lyric seek animated through skipped verses");
                check((int) field(lyrics, "primaryAnchorIndex") == 9, "Seek did not select target verse");
                check((boolean) field(rows.get(9), "wasActive"), "Seek kept stale outgoing highlight");
                ScrollView scroll = (ScrollView) field(lyrics, "scrollView");
                check(scroll.getScrollY() > 0, "Seek did not move the measured viewport");
                set(lyrics, "motionEnabled", false);
                lyrics.stepFrame(20100, .016f, now + 2500, true);
                check(!((LyricScrollMotion) field(lyrics, "scrollMotion")).active(), "Reduced motion still cascaded");
                check((float) field(rows.get(10), "liftY") == 0f, "Reduced motion still lifted glyphs");
                check(((View) field(rows.get(10), "view")).getAlpha() == 1f, "Reduced motion hid a word-timed line");
                check((float) field(rows.get(10), "currentFocus") == 1f, "Reduced motion left half-finished focus");
                System.out.println("Lyrics attached-view timing, handoffs, seek and reduced motion: " + checks + " checks passed");
                complete.accept(null);
            } catch (Throwable failure) { complete.accept(failure); }
            finally { lyrics.releaseScreenPin(); scene.root.removeView(lyrics); }
        }));
    }
}
