package dev.denver.dressroomadvanced.lyrics;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Verified Apple Music emphasis gates, cubic timing, spring and spacing formulas. */
public final class LyricEmphasisMotion {
    public record Unit(int startChar, int endChar, long onsetMs, long durationMs,
            int index, int count, int token, boolean emphasis, boolean lift) {}
    private LyricEmphasisMotion() {}

    public static List<Unit> units(String text, List<LyricLine.Word> words, boolean backing) {
        List<Unit> result = new ArrayList<>(); int token = 0;
        for (int i = 0; i < words.size();) {
            int last = i; var first = words.get(i); long duration = first.endMs() - first.startMs();
            while (last + 1 < words.size()) {
                var previous = words.get(last); var next = words.get(last + 1);
                if (previous.endChar() > next.startChar() || next.endChar() > text.length()
                        || previous.endChar() > text.length()
                        || text.substring(previous.endChar(), next.startChar()).codePoints().anyMatch(Character::isWhitespace)) break;
                last++; duration += next.endMs() - next.startMs();
            }
            int start = first.startChar(), end = words.get(last).endChar();
            if (start >= end || end > text.length()) { i = last + 1; continue; }
            String grouped = text.substring(start, end);
            boolean emphasis = !backing && duration >= 1000L && grouped.trim().length() <= 7 && !blocksEmphasis(grouped);
            if (emphasis) {
                append(result, text, start, end, first.startMs(), duration, token++, true, true, true);
            } else {
                // Ordinary words/syllables retain their own events. They lift slowly;
                // they do not get an invented per-letter scale pulse.
                for (int j = i; j <= last; j++) {
                    var word = words.get(j);
                    if (word.startChar() >= word.endChar() || word.endChar() > text.length()) continue;
                    String value = text.substring(word.startChar(), word.endChar());
                    append(result, text, word.startChar(), word.endChar(), word.startMs(), word.endMs() - word.startMs(),
                            token++, false, !blocksLift(value), blocksEmphasis(value) && !blocksLift(value));
                }
            }
            i = last + 1;
        }
        return List.copyOf(result);
    }

    private static void append(List<Unit> result, String text, int start, int end, long onset,
            long duration, int token, boolean emphasis, boolean lift, boolean split) {
        List<int[]> ranges = split ? characters(text, start, end) : List.of(new int[]{start, end});
        for (int i = 0; i < ranges.size(); i++) {
            int[] range = ranges.get(i);
            result.add(new Unit(range[0], range[1], onset, Math.max(1L, duration), i, ranges.size(), token, emphasis, lift));
        }
    }

    private static List<int[]> characters(String text, int start, int end) {
        BreakIterator iterator = BreakIterator.getCharacterInstance(Locale.ROOT); iterator.setText(text);
        List<int[]> ranges = new ArrayList<>(); int pending = start;
        for (int first = start; first < end;) {
            int limit = iterator.following(first);
            if (limit == BreakIterator.DONE || limit > end) limit = end;
            while (limit < end && joins(text, first, limit)) {
                int next = iterator.following(limit); limit = next == BreakIterator.DONE ? end : Math.min(end, next);
            }
            boolean letter = text.substring(first, limit).codePoints().anyMatch(Character::isLetterOrDigit);
            if (letter) {
                ranges.add(new int[]{ranges.isEmpty() ? pending : first, limit});
            } else if (!ranges.isEmpty()) ranges.get(ranges.size() - 1)[1] = limit;
            first = limit;
        }
        if (ranges.isEmpty()) ranges.add(new int[]{start, end});
        return ranges;
    }

    private static boolean joins(String text, int start, int end) {
        int next = text.codePointAt(end), previous = text.codePointBefore(end), type = Character.getType(next);
        if (previous == 0x200D || next == 0x200D || type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK
                || next >= 0x1F3FB && next <= 0x1F3FF || next >= 0xE0020 && next <= 0xE007F
                || next >= 0xFE00 && next <= 0xFE0F || next >= 0xE0100 && next <= 0xE01EF) return true;
        return next >= 0x1F1E6 && next <= 0x1F1FF && previous >= 0x1F1E6 && previous <= 0x1F1FF
                && text.codePointCount(start, end) % 2 == 1;
    }

    private static boolean blocksLift(String text) {
        return text.codePoints().anyMatch(cp -> {
            var block = Character.UnicodeBlock.of(cp);
            return block == Character.UnicodeBlock.ARABIC || block == Character.UnicodeBlock.ARABIC_SUPPLEMENT
                    || block == Character.UnicodeBlock.ARABIC_EXTENDED_A || block == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A
                    || block == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B || block == Character.UnicodeBlock.DEVANAGARI;
        });
    }
    private static boolean blocksEmphasis(String text) {
        return blocksLift(text) || text.codePoints().anyMatch(cp -> {
            var block = Character.UnicodeBlock.of(cp);
            return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || block == Character.UnicodeBlock.HIRAGANA
                    || block == Character.UnicodeBlock.KATAKANA || block == Character.UnicodeBlock.THAI
                    || block == Character.UnicodeBlock.HANGUL_SYLLABLES || block == Character.UnicodeBlock.HANGUL_JAMO
                    || block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO;
        });
    }

    public static double delay(Unit unit) {
        return unit.index() * (unit.emphasis() ? Math.min(.4 * unit.durationMs() / unit.count(), 400d)
                : unit.count() > 1 ? (double) unit.durationMs() / unit.count() : 0d);
    }

    /** Attack is interrupted by the return animator, which captures its current value. */
    public static float emphasis(Unit unit, long position) {
        if (!unit.emphasis()) return 0f;
        double elapsed = position - unit.onsetMs() - delay(unit);
        if (elapsed <= 0d) return 0f;
        double duration = Math.min(unit.durationMs(), 3000d), releaseAt = 2d * unit.durationMs() / unit.count();
        if (elapsed >= releaseAt + duration) return 0f;
        if (elapsed < releaseAt) return ease(elapsed / duration);
        return ease(releaseAt / duration) * (1f - ease((elapsed - releaseAt) / duration));
    }
    public static float scale(Unit unit, long position) {
        float peak = .14f * Math.max(0f, Math.min(1f, unit.durationMs() / 1000f - 1f));
        if (peak == 0f) return 1f;
        return 1f + peak * emphasis(unit, position);
    }

    public static boolean spacingActive(Unit unit, long position) {
        double lastDelay = (unit.count() - 1) * Math.min(.4 * unit.durationMs() / unit.count(), 400d);
        return unit.emphasis() && position > unit.onsetMs()
                && position - unit.onsetMs() < lastDelay + 2d * unit.durationMs() / unit.count() + Math.min(unit.durationMs(), 3000d);
    }

    /** Native SpringForce: stiffness=25, dampingRatio=.93, initial velocity=0, target=-2dp. */
    public static float lift(Unit unit, long position) {
        if (!unit.lift()) return 0f;
        double elapsed = position - unit.onsetMs() - delay(unit);
        if (elapsed <= 0d) return 0f;
        if (elapsed >= 5000d) return -2f;
        double t = elapsed / 1000d, decay = .93d * 5d, damped = 5d * Math.sqrt(1d - .93d * .93d);
        return (float) (-2d * (1d - Math.exp(-decay * t) * (Math.cos(damped * t) + decay / damped * Math.sin(damped * t))));
    }

    /** PathInterpolator(.25,.1,.25,1), solved in x rather than treating t as elapsed time. */
    public static float ease(double fraction) {
        if (fraction <= 0d) return 0f; if (fraction >= 1d) return 1f;
        double low = 0d, high = 1d, t = .5d;
        for (int i = 0; i < 24; i++) {
            t = (low + high) * .5d; double inv = 1d - t;
            double x = 3d * inv * inv * t * .25d + 3d * inv * t * t * .25d + t * t * t;
            if (x < fraction) low = t; else high = t;
        }
        double inv = 1d - t;
        return (float) (3d * inv * inv * t * .1d + 3d * inv * t * t + t * t * t);
    }

    /** Native outward propagation starts next to the centre, then walks to each edge. */
    public static void spread(float[] overhangs, int start, int count, boolean rtl, float[] offsets) {
        Arrays.fill(offsets, start, start + count, 0f);
        float middle = (count - 1) / 2f;
        int left = (int) Math.ceil(middle) - 1, right = (int) Math.floor(middle) + 1;
        for (int i = left; i >= 0; i--) {
            float value = overhangs[start + i];
            if (i + 1 <= middle) value += overhangs[start + i + 1];
            if (i + 1 < middle) value += Math.abs(offsets[start + i + 1]);
            offsets[start + i] = (rtl ? 1f : -1f) * value * .5f;
        }
        for (int i = right; i < count; i++) {
            float value = overhangs[start + i];
            if (i - 1 >= middle) value += overhangs[start + i - 1];
            if (i - 1 > middle) value += Math.abs(offsets[start + i - 1]);
            offsets[start + i] = (rtl ? -1f : 1f) * value * .5f;
        }
    }
}
