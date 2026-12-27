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
        try { verifyTogglePresentation(context, scene); }
        catch (Throwable failure) { complete.accept(failure); return; }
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
                View pin = (View) field(lyrics, "headerPinBtn");
                pin.performClick();
                check(lyrics.getKeepScreenOn(), "Visible pinned lyrics lost the screen request");
                lyrics.setAlpha(0f);
                lyrics.getViewTreeObserver().dispatchOnPreDraw();
                check(!lyrics.getKeepScreenOn(), "Transparent lyrics kept the screen awake");
                lyrics.setAlpha(1f);
                lyrics.getViewTreeObserver().dispatchOnPreDraw();
                check(lyrics.getKeepScreenOn(), "Visible lyrics did not resume the pin");
                pin.performClick();
                check(!lyrics.getKeepScreenOn(), "Unpin left screen awake");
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

    private static void verifyTogglePresentation(Context context, AndroidProbeActivity.Scene scene) {
        android.content.res.Resources base = context.getResources();
        @SuppressWarnings("deprecation")
        var resources = new android.content.res.Resources(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return id == 11001 ? "now_bar_media_output_background"
                        : id == 11002 ? "facewidget_music_page_media_output_btn"
                        : id == 11003 ? "now_bar_media_output" : super.getResourceEntryName(id);
            }
        };
        Context nativeContext = new android.content.ContextWrapper(context) {
            @Override public android.content.res.Resources getResources() { return resources; }
        };
        var host = new android.widget.FrameLayout(nativeContext);
        var branch = new android.widget.FrameLayout(nativeContext);
        var output = new android.widget.FrameLayout(nativeContext); output.setId(11001); output.setAlpha(.4f);
        View outputIcon = new View(nativeContext); outputIcon.setId(11003);
        output.addView(outputIcon, new android.widget.FrameLayout.LayoutParams(100, 40));
        branch.setAlpha(.5f); branch.addView(output, new android.widget.FrameLayout.LayoutParams(100, 40));
        host.addView(branch, new android.widget.FrameLayout.LayoutParams(200, 80));
        var button = new dev.denver.dressroomadvanced.lyrics.LyricsToggleButton(context);
        int size = Math.round(36 * context.getResources().getDisplayMetrics().density);
        host.addView(button, new android.widget.FrameLayout.LayoutParams(size, size));
        button.setMediaOutputHost(host); scene.attach(host, 400, 240);
        View window = host.getRootView();
        Runnable draw = () -> window.getViewTreeObserver().dispatchOnPreDraw();
        try {
            host.setAlpha(.6f); draw.run();
            check(Math.abs(button.getAlpha() - .2f) < .001f,
                    "Lyrics button did not follow output's branch fade, or doubled the common parent fade");
            outputIcon.setVisibility(View.GONE); draw.run();
            check(button.getVisibility() == View.GONE, "Hidden output icon left lyrics visible inside its shown background");
            outputIcon.setVisibility(View.VISIBLE);
            output.setVisibility(View.GONE); draw.run();
            check(button.getVisibility() == View.GONE, "Hidden output left a lyrics button behind");
            output.setVisibility(View.VISIBLE); output.setAlpha(0f); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Fully faded lyrics button retained a touch target");
            output.setAlpha(1f); branch.setAlpha(1f); button.setAvailable(false); draw.run();
            check(button.getVisibility() == View.GONE, "Native output refresh overrode disabled lyrics");
            button.setAvailable(true); draw.run();
            check(button.getVisibility() == View.VISIBLE && button.getAlpha() == 1f,
                    "Lyrics button did not return with native output");
            branch.removeView(output);
            View legacy = new View(nativeContext); legacy.setId(11002); legacy.setAlpha(.7f);
            branch.addView(legacy, new android.widget.FrameLayout.LayoutParams(100, 40));
            window.getViewTreeObserver().dispatchOnGlobalLayout(); draw.run();
            check(Math.abs(button.getAlpha() - .7f) < .001f, "Legacy output replacement did not rebind");
            scene.root.removeView(host); legacy.setAlpha(.3f); draw.run();
            check(Math.abs(button.getAlpha() - .7f) < .001f, "Detached button kept its window observer");
            scene.attach(host, 400, 240); draw.run();
            check(Math.abs(button.getAlpha() - .3f) < .001f, "Reattached button lost native output updates");
            var pixels = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
            try {
                for (boolean active : new boolean[] {false, true}) {
                    button.setActive(active, false); pixels.eraseColor(android.graphics.Color.TRANSPARENT);
                    button.draw(new android.graphics.Canvas(pixels));
                    int discAlpha = android.graphics.Color.alpha(pixels.getPixel(size / 2, size / 6));
                    check(active ? discAlpha > 0 : discAlpha == 0,
                            "Lyrics button backdrop does not match the page-open state");
                    boolean ink = false, white = true, dark = false;
                    for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
                        int color = pixels.getPixel(x, y);
                        if (android.graphics.Color.alpha(color) > 0) {
                            ink = true;
                            white &= android.graphics.Color.red(color) == 255
                                    && android.graphics.Color.green(color) == 255 && android.graphics.Color.blue(color) == 255;
                            dark |= android.graphics.Color.red(color) < 64
                                    && android.graphics.Color.green(color) < 64 && android.graphics.Color.blue(color) < 64;
                        }
                    }
                    check(ink && (active ? dark : white), "Lyrics icon is not readable in its current selection state");
                }
            } finally { pixels.recycle(); }
        } finally { scene.root.removeView(host); }
    }
}
