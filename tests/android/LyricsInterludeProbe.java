package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import dev.denver.dressroomadvanced.lyrics.*;
import java.util.List;
import java.util.function.Consumer;

/** Real layout handoff between a sung line, inserted dots and the next sung line. */
public final class LyricsInterludeProbe {
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static int checks;
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        checks = 0;
        LyricsView lyrics = new LyricsView(context);
        scene.attach(lyrics, 700, 1100); lyrics.prepareForOpen(); lyrics.setAlpha(1);
        var lines = List.of(new LyricLine(0, 2000, "Finished phrase", List.of(), false, false),
                LyricLine.interlude(2280, 7780), new LyricLine(8000, 10000, "Next phrase", List.of(), false, false));
        lyrics.setLyrics(new LyricsEntry("dots", "fixture", "", 10000, null, null, "fixture", 1, false, lines));
        lyrics.post(() -> lyrics.post(() -> {
            try {
                long now = SystemClock.uptimeMillis();
                set(lyrics, "motionEnabled", true);
                lyrics.stepFrame(1900, .016f, now, true);
                var rows = (List<?>) field(lyrics, "rowHolders"); Object dots = rows.get(1);
                View view = (View) field(dots, "view");
                lyrics.stepFrame(2180, .016f, now + 280, true);
                check(view.getVisibility() == View.GONE, "Dots inserted before their scroll handoff");
                lyrics.stepFrame(2280, .016f, now + 380, true);
                check(view.getVisibility() == View.VISIBLE && (boolean) field(lyrics, "pendingPostLayoutScroll"),
                        "Dots entry did not wait for measured layout");
                check((float) field(view, "entryElapsedMs") == 0, "Entry fade advanced before its first measured frame");
                // GONE views retain old measurements on a later pass through the same gap.
                view.layout(0, 0, 600, 176);
                int anchor = (int) field(lyrics, "lastScrolledAnchorIndex");
                lyrics.stepFrame(2296, .016f, now + 396, true);
                check((int) field(lyrics, "lastScrolledAnchorIndex") == anchor,
                        "A second callback started scrolling against the old interlude layout");
                lyrics.postOnAnimation(() -> lyrics.post(() -> {
                    try {
                        lyrics.getViewTreeObserver().dispatchOnPreDraw();
                        check(!(boolean) field(lyrics, "pendingPostLayoutScroll"), "Measured dots handoff never completed");
                        check((int) field(lyrics, "lastScrolledAnchorIndex") == 1, "Measured dots did not become the viewport anchor");
                        lyrics.stepFrame(2312, .016f, now + 412, true);
                        check((float) field(view, "entryElapsedMs") > 0, "Measured dots never began their entry fade");
                        System.out.println("Lyrics interlude layout handoff: " + checks + " checks passed");
                        complete.accept(null);
                    } catch (Throwable failure) { complete.accept(failure); }
                    finally { scene.root.removeView(lyrics); }
                }));
            } catch (Throwable failure) { scene.root.removeView(lyrics); complete.accept(failure); }
        }));
    }
}
