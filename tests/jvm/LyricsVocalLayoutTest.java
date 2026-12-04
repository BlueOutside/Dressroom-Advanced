package dev.denver.dressroomadvanced;

import dev.denver.dressroomadvanced.lyrics.*;
import java.util.ArrayList;
import java.util.List;

public final class LyricsVocalLayoutTest {
    private static int checks;
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
    private static LyricLine line(long start, long end, String text, boolean backing) {
        return new LyricLine(start, end, text, List.of(), false, backing);
    }
    public static void main(String[] args) {
        LyricLine original = new LyricLine(0, 3000, "Go (hey) now", List.of(
                new LyricLine.Word(0, 800, 0, 2, "Go"),
                new LyricLine.Word(1000, 1500, 3, 8, "(hey)"),
                new LyricLine.Word(2000, 2800, 9, 12, "now")), false, false);
        LyricsVocalLayout layout = new LyricsVocalLayout(List.of(original));
        check(layout.lines().size() == 2, "Inline backing stayed in the lead row");
        check(layout.lines().get(0).text().equals("Go now"), "Lead text spacing/ranges were corrupted");
        check(layout.lines().get(1).text().equals("hey"), "Backing bracket wrappers were not removed");
        check(layout.groups().size() == 1 && layout.groups().get(0).rows().equals(List.of(0, 1)), "Inline voices are not one block");
        check(layout.owner(1) == 0 && layout.ordinal(1) == layout.ordinal(0), "Backing scroll/blur ownership is separate");
        check(layout.lines().get(1).timestampMs() == 1000 && layout.lines().get(1).endTimestampMs() == 1500,
                "Backing vocal lost its real timing");
        var leadWords = layout.lines().get(0).words();
        check(leadWords.get(1).startChar() == 3 && leadWords.get(1).endChar() == 6, "Lead words were not remapped after extraction");
        check(leadWords.get(1).startMs() == 2000, "Extraction invented new lead word timing");
        check(original.text().equals("Go (hey) now") && original.words().get(2).startChar() == 9,
                "Display grouping mutated cache/source data");

        layout = new LyricsVocalLayout(List.of(line(0, 4000, "lead", false),
                line(2000, 2600, "echo", true), line(3000, 5000, "next lead", false), line(3500, 3900, "next echo", true)));
        check(layout.groups().size() == 2, "Separate backing rows became standalone blocks");
        check(layout.groups().get(0).rows().equals(List.of(0, 1)), "First echo is not directly below its lead");
        check(layout.groups().get(1).rows().equals(List.of(2, 3)), "Second echo attached to the wrong lead");
        layout = new LyricsVocalLayout(List.of(line(1000, 2500, "echo first", true), line(1500, 3000, "lead", false)));
        check(layout.groups().get(0).rows().equals(List.of(1, 0)), "Early backing voice must render below its lead");
        layout = new LyricsVocalLayout(List.of(line(0, 1000, "lead", false), line(15000, 16000, "orphan echo", true)));
        int orphan = layout.lines().size() - 1;
        check(layout.owner(orphan) == orphan, "Orphan backing crossed an instrumental break");
        layout = new LyricsVocalLayout(List.of(line(0, 3000, "Only (one) and [two]", false)));
        check(layout.groups().get(0).rows().size() == 3, "Multiple backing phrases were lost");
        for (String text : List.of("plain text", "keep (unfinished", "keep (nested (word)", "keep (mismatch]", "[Chorus]")) {
            layout = new LyricsVocalLayout(List.of(line(0, 2000, text, false)));
            check(layout.lines().size() == 1 && layout.lines().get(0).text().equals(text), "Unbalanced/ordinary text was destructively split");
        }
        layout = new LyricsVocalLayout(List.of(line(0, 2000, "(solo)", false)));
        check(layout.lines().size() == 1 && layout.lines().get(0).isBackgroundVocal(), "Parenthetical-only voice disappeared");
        layout = new LyricsVocalLayout(List.of(line(0, 2000, "こんにちは (はい) 世界", false)));
        check(layout.lines().get(0).text().equals("こんにちは 世界") && layout.lines().get(1).text().equals("はい"), "Unicode backing text was corrupted");
        layout = new LyricsVocalLayout(List.of());
        check(layout.lines().isEmpty() && layout.groups().isEmpty(), "Empty lyrics produced a block");

        List<LyricLine> saved = List.of(line(0, 2000, "lead", false), line(500, 1400, "echo", true), LyricLine.interlude(3000, 6000));
        List<LyricLine> roundtrip = Lyricsfile.decode(Lyricsfile.encode(saved));
        check(roundtrip.get(1).isBackgroundVocal() && roundtrip.get(2).isInterlude(), "Disk/bridge serialization dropped vocal roles");

        var word = new LyricLine.Word(1000, 3000, 0, 4, "word");
        var units = LyricEmphasisMotion.units("word", List.of(word), false);
        check(units.size() == 4 && units.stream().allMatch(LyricEmphasisMotion.Unit::emphasis), "Eligible sustained lead was not split");
        var firstUnit = units.get(0);
        check(LyricEmphasisMotion.delay(units.get(1)) == 200d, "Native 0.4*duration/count stagger was changed");
        check(LyricEmphasisMotion.scale(firstUnit, 1000) == 1f, "Emphasis began before its event");
        check(Math.abs(LyricEmphasisMotion.scale(firstUnit, 2000) - 1.112336f) < .0001f, "Attack did not use the native cubic at return handoff");
        check(LyricEmphasisMotion.scale(firstUnit, 3000) > 1f && LyricEmphasisMotion.scale(firstUnit, 4000) == 1f,
                "Return must use its full native duration rather than a quick letter pulse");
        check(LyricEmphasisMotion.scale(firstUnit, 1500) != LyricEmphasisMotion.scale(units.get(3), 1500),
                "Sustained characters scale as one block");
        check(LyricEmphasisMotion.lift(firstUnit, 2000) < -1.9f
                && LyricEmphasisMotion.lift(firstUnit, 7000) == -2f, "Lift returned to zero instead of settling at the native target");
        check(LyricEmphasisMotion.lift(firstUnit, 0) == 0f, "Seeking before onset retained a stale spring");

        var shortWord = LyricEmphasisMotion.units("word", List.of(new LyricLine.Word(0, 999, 0, 4, "word")), false);
        check(shortWord.size() == 1 && !shortWord.get(0).emphasis(), "Ordinary word incorrectly received letter scaling");
        for (long at = 0; at < 3000; at += 23)
            check(LyricEmphasisMotion.scale(shortWord.get(0), at) == 1f, "Short word must never pop/scale");
        var threshold = LyricEmphasisMotion.units("word", List.of(new LyricLine.Word(0, 1000, 0, 4, "word")), false);
        check(threshold.size() == 4 && LyricEmphasisMotion.scale(threshold.get(0), 400) == 1f,
                "1000ms threshold must preserve the native zero scale amplitude");
        var longText = LyricEmphasisMotion.units("longword", List.of(new LyricLine.Word(0, 2500, 0, 8, "longword")), false);
        check(longText.size() == 1 && !longText.get(0).emphasis(), "Length>7 gate was ignored");
        var backing = LyricEmphasisMotion.units("word", List.of(word), true);
        check(backing.size() == 1 && !backing.get(0).emphasis() && backing.get(0).lift(), "Backing voice scale gate/lift policy is wrong");
        var syllables = LyricEmphasisMotion.units("word", List.of(new LyricLine.Word(0, 800, 0, 2, "wo"),
                new LyricLine.Word(800, 1800, 2, 4, "rd")), false);
        check(syllables.size() == 4 && syllables.get(0).durationMs() == 1800, "Cumulative syllable word did not share emphasis timing");
        var separated = LyricEmphasisMotion.units("wo rd", List.of(new LyricLine.Word(0, 800, 0, 2, "wo"),
                new LyricLine.Word(800, 1800, 3, 5, "rd")), false);
        check(separated.get(0).count() == 1 && separated.get(1).token() != separated.get(0).token(), "Whitespace merged unrelated words");
        var punct = LyricEmphasisMotion.units("hey!", List.of(new LyricLine.Word(0, 2000, 0, 4, "hey!")), false);
        check(punct.size() == 3 && punct.get(2).endChar() == 4, "Punctuation must stay attached to its preceding letter");
        var accent = LyricEmphasisMotion.units("e\u0301x", List.of(new LyricLine.Word(0, 2000, 0, 3, "e\u0301x")), false);
        check(accent.size() == 2 && accent.get(0).endChar() == 2, "Combining mark was separated from its letter");
        var emoji = LyricEmphasisMotion.units("👍🏽", List.of(new LyricLine.Word(0, 2000, 0, 4, "👍🏽")), false);
        check(emoji.size() == 1 && emoji.get(0).endChar() == 4, "Emoji modifier was fragmented");
        var arabic = LyricEmphasisMotion.units("مرحبا", List.of(new LyricLine.Word(0, 2000, 0, 5, "مرحبا")), false);
        check(arabic.size() == 1 && !arabic.get(0).emphasis() && !arabic.get(0).lift(), "Native Arabic shaping exclusion was ignored");
        var cjk = LyricEmphasisMotion.units("日本語", List.of(new LyricLine.Word(0, 2000, 0, 3, "日本語")), false);
        check(cjk.size() == 3 && cjk.stream().noneMatch(LyricEmphasisMotion.Unit::emphasis)
                && LyricEmphasisMotion.delay(cjk.get(1)) > 600, "CJK staggered lift was replaced with scaling");

        float[] overhang = {1, 2, 3, 4, 5}, spread = new float[5];
        LyricEmphasisMotion.spread(overhang, 0, 5, false, spread);
        check(java.util.Arrays.equals(spread, new float[]{-2.75f, -2.5f, 0f, 3.5f, 6.25f}), "Native centre-out spacing recurrence changed");
        LyricEmphasisMotion.spread(overhang, 0, 5, true, spread);
        check(java.util.Arrays.equals(spread, new float[]{2.75f, 2.5f, 0f, -3.5f, -6.25f}), "RTL spacing did not mirror direction");
        check(Math.abs(LyricEmphasisMotion.ease(.25) - .40851f) < .0001f
                && Math.abs(LyricEmphasisMotion.ease(.5) - .802403f) < .0001f, "Cubic timing used parameter t instead of solving elapsed x");
        System.out.println("Lyrics vocal layout and source-traced emphasis gates/curves/spacing: " + checks + " checks passed");
    }
}
