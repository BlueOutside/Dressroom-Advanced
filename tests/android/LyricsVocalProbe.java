package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import dev.denver.dressroomadvanced.lyrics.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Real grouped view geometry and isolated word raster checks; no player/network/settings. */
public final class LyricsVocalProbe {
    private static int checks;
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
    private static Bitmap draw(View view) {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap); int saves = canvas.getSaveCount();
        view.draw(canvas); check(canvas.getSaveCount() == saves, "Word emphasis leaked Canvas state"); return bitmap;
    }
    private static int ink(Bitmap bitmap, int left, int right) {
        int count = 0;
        for (int y = 0; y < bitmap.getHeight(); y++) for (int x = left; x < right; x++)
            if ((bitmap.getPixel(x, y) >>> 24) > 10) count++;
        return count;
    }
    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        LyricsView lyrics = new LyricsView(context);
        scene.attach(lyrics, Math.min(700, scene.root.getWidth()), Math.min(1200, scene.root.getHeight()));
        lyrics.prepareForOpen(); lyrics.setAlpha(1f);
        var source = new ArrayList<LyricLine>();
        source.add(new LyricLine(0, 3000, "Go (hey) now", List.of(
                new LyricLine.Word(0, 800, 0, 2, "Go"),
                new LyricLine.Word(1000, 1500, 3, 8, "(hey)"),
                new LyricLine.Word(2000, 2800, 9, 12, "now")), false, false));
        source.add(new LyricLine(500, 2200, "Concurrent lead", List.of(), false, false));
        source.add(LyricLine.interlude(3000, 3500));
        for (int i = 1; i < 10; i++) source.add(new LyricLine(i * 4000L, "Next phrase " + i));
        lyrics.setLyrics(new LyricsEntry("fixture", "fixture", "", 44000L, null, null, "fixture", 1, false, source));
        long[] tapped = {-1L}; lyrics.setOnLyricSeekListener(position -> tapped[0] = position);
        lyrics.post(() -> lyrics.post(() -> {
            try {
                var rows = (List<?>) field(lyrics, "rowHolders");
                Object lead = rows.get(0), secondLead = rows.get(1), backing = rows.get(2);
                View leadView = (View) field(lead, "view"), backingView = (View) field(backing, "view");
                check(leadView.getParent() == backingView.getParent(), "Backing is still a standalone scrolling row");
                check(leadView.getParent() instanceof LinearLayout, "Voice block is missing");
                check(backingView.getTop() >= leadView.getBottom(), "Backing overlaps lead instead of sitting below it");
                check(backingView.getTop() - leadView.getBottom() < 5, "Backing has an unrelated verse gap");
                var leadText = (LyricsView.LyricLineView) field(lead, "textView");
                var backingText = (LyricsView.LyricLineView) field(backing, "textView");
                check(backingText.getText().toString().equals("hey") && leadText.getText().toString().equals("Go now"),
                        "Inline phrases were not split into their proper voice areas");
                check(backingText.getTextSize() < leadText.getTextSize(), "Backing typography has no hierarchy");
                check(backingText.getPaddingStart() == leadText.getPaddingStart(), "Backing is unnecessarily indented");
                backingView.performClick(); check(tapped[0] == 1000L, "Backing taps seek to the lead rather than its own timestamp");
                long now = SystemClock.uptimeMillis(); lyrics.stepFrame(1100, .016f, now, true);
                check((boolean) field(backing, "wasActive"), "Backing has no independent vocal highlight");
                check((boolean) field(lead, "wasActive") && (boolean) field(secondLead, "wasActive"),
                        "Backing activation turned off a concurrent main vocal");
                lyrics.stepFrame(1600, .016f, now + 500, true);
                check(!(boolean) field(backing, "wasActive") && (boolean) field(lead, "wasActive")
                                && (boolean) field(secondLead, "wasActive"),
                        "Backing completion changed its associated main vocal status");
                lyrics.stepFrame(2300, .016f, now + 1200, true);
                check((boolean) field(lead, "wasActive") && !(boolean) field(secondLead, "wasActive"),
                        "Concurrent main vocals did not finish independently");
                lyrics.stepFrame(3900, .016f, now + 2800, true);
                check((long) field(backing, "scrollDelayMs") == (long) field(lead, "scrollDelayMs"),
                        "Voices in one block receive different cascade delays");
                lyrics.stepFrame(3200, .016f, now + 3000, true);
                View dotsBlock = (View) field(rows.get(3), "block");
                check(dotsBlock.getVisibility() == View.VISIBLE, "Instrumental group did not become visible");
                lyrics.setAutoScrollEnabled(false);
                check(dotsBlock.getVisibility() == View.GONE, "Hiding dots left their empty group visible");
                rasterWordChecks(context, scene);
                System.out.println("Lyrics grouped UI and source-traced emphasis raster: " + checks + " checks passed");
                complete.accept(null);
            } catch (Throwable failure) { complete.accept(failure); }
            finally { lyrics.releaseScreenPin(); scene.root.removeView(lyrics); }
        }));
    }
    private static void rasterWordChecks(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        var nativeEase = new android.view.animation.PathInterpolator(.25f, .1f, .25f, 1f);
        for (int i = 0; i <= 100; i++) {
            float fraction = i / 100f;
            check(Math.abs(nativeEase.getInterpolation(fraction) - LyricEmphasisMotion.ease(fraction)) < .003f,
                    "Emphasis curve differs from the native PathInterpolator");
        }
        LyricsView.LyricLineView word = new LyricsView.LyricLineView(context);
        word.setText("Hello world"); word.setTextColor(android.graphics.Color.WHITE);
        word.setTextSize(TypedValue.COMPLEX_UNIT_PX, 40); word.setPadding(16, 16, 16, 16);
        var timings = List.of(new LyricLine.Word(0, 2000, 0, 5, "Hello"), new LyricLine.Word(2200, 3200, 6, 11, "world"));
        word.setWordTimings(true); word.setTimedWords(timings);
        scene.attach(word, 440, 120); word.updateKaraoke(1f, 5f / 11f, 0f, .38f);
        word.updateWordMotion(1000, false); Bitmap normal = draw(word);
        word.updateWordMotion(1000, true); Bitmap emphasized = draw(word);
        Object[] shapes = (Object[]) field(word, "glyphShapes");
        check((float) field(shapes[0], "scale") != (float) field(shapes[4], "scale"), "Sustained letters have one shared block scale");
        check((float) field(shapes[0], "x") < 0f && (float) field(shapes[4], "x") > 0f,
                "Expanded letters lack native horizontal spacing compensation");
        int edge = Math.round(word.getLayout().getPrimaryHorizontal(6)) + word.getCompoundPaddingLeft() + 2;
        boolean letterChanged = false;
        for (int y = 0; y < normal.getHeight(); y++) for (int x = 0; x < edge; x++)
            if (normal.getPixel(x, y) != emphasized.getPixel(x, y)) letterChanged = true;
        check(letterChanged, "Active letter does not move");
        boolean identical = true;
        for (int y = 0; y < normal.getHeight(); y++) for (int x = edge; x < normal.getWidth(); x++)
            if (normal.getPixel(x, y) != emphasized.getPixel(x, y)) identical = false;
        check(identical, "Word emphasis also scaled or changed its unsung neighbour");
        word.updateWordMotion(1000, false); Bitmap restored = draw(word);
        check(normal.sameAs(restored), "Disabling word motion left altered glyphs/paint");
        normal.recycle(); emphasized.recycle(); restored.recycle();
        word.setTimedWords(List.of(new LyricLine.Word(0, 500, 0, 5, "Hello"), new LyricLine.Word(600, 1100, 6, 11, "world")));
        word.updateWordMotion(300, true); Bitmap ordinary = draw(word);
        shapes = (Object[]) field(word, "glyphShapes");
        check((float) field(shapes[0], "scale") == 1f && (float) field(shapes[0], "lift") > 0f,
                "Ordinary lyrics must lift without letter scaling"); ordinary.recycle();
        word.updateWordMotion(4000, true); Bitmap settled = draw(word);
        check(!((android.graphics.Path) field(word, "settledGlyphs")).isEmpty(), "Settled words are still redrawn individually"); settled.recycle();
        for (String text : List.of("مرحبا عالم", "日本語 歌詞")) {
            word.setText(text); word.setTextDirection(View.TEXT_DIRECTION_ANY_RTL);
            word.setTimedWords(List.of(new LyricLine.Word(0, 2000, 0, text.indexOf(' '), text.substring(0, text.indexOf(' ')))));
            word.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY));
            word.layout(0, 0, 440, 120); word.updateWordMotion(1000, true);
            Bitmap shaped = draw(word); check(ink(shaped, 0, shaped.getWidth()) > 0, "Shaped/RTL glyphs disappeared under word emphasis"); shaped.recycle();
        }
        scene.root.removeView(word);
    }
}
