package dev.denver.dressroomadvanced.lyrics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Display-only vocal grouping. Cached source text/timestamps remain untouched. */
public final class LyricsVocalLayout {
    public record Group(int owner, List<Integer> rows) {}
    private final List<LyricLine> lines;
    private final List<Group> groups;
    private final int[] owners, ordinals;

    public LyricsVocalLayout(List<LyricLine> source) {
        List<LyricLine> parts = new ArrayList<>();
        int expansionBudget = 1000;
        Map<LyricLine, LyricLine> parents = new IdentityHashMap<>();
        for (LyricLine line : source) {
            if (line.isInterlude() || line.isBackgroundVocal()) { parts.add(line); continue; }
            var spans = LrcParser.backgroundSpans(line.text()).stream()
                    .filter(span -> balanced(line.text(), span)).toList();
            // A standalone [Chorus]/[Verse] annotation is not a backing vocal.
            if (spans.size() == 1 && spans.get(0)[0] == 0
                    && spans.get(0)[1] == line.text().length() && line.text().charAt(0) == '[') {
                parts.add(line); continue;
            }
            if (spans.isEmpty() || spans.size() > expansionBudget) { parts.add(line); continue; }
            expansionBudget -= spans.size();
            boolean[] main = new boolean[line.text().length()]; Arrays.fill(main, true);
            for (int[] span : spans) Arrays.fill(main, span[0], span[1], false);
            LyricLine lead = select(line, main, false);
            if (lead != null) parts.add(lead);
            for (int[] span : spans) {
                boolean[] backing = new boolean[main.length];
                Arrays.fill(backing, span[0] + 1, span[1] - 1, true);
                LyricLine child = select(line, backing, true);
                if (child != null) { parts.add(child); if (lead != null) parents.put(child, lead); }
            }
        }
        parts.sort(LyricLine::compareTo);
        lines = List.copyOf(LrcParser.withInterludes(parts));
        owners = new int[lines.size()]; ordinals = new int[lines.size()];
        Map<LyricLine, Integer> indices = new IdentityHashMap<>();
        for (int i = 0; i < lines.size(); i++) { indices.put(lines.get(i), i); owners[i] = i; }
        for (int i = 0; i < lines.size(); i++) {
            LyricLine child = lines.get(i);
            if (!child.isBackgroundVocal()) continue;
            Integer explicit = indices.get(parents.get(child));
            if (explicit != null) { owners[i] = explicit; continue; }
            // Separate LRC backing rows have no parent ID. Attach to the nearest
            // preceding lead only within its phrase, never across an instrumental gap.
            int previous = -1, upcoming = -1;
            for (int j = 0; j < lines.size(); j++) {
                LyricLine candidate = lines.get(j);
                if (candidate.isInterlude() || candidate.isBackgroundVocal()) continue;
                if (candidate.timestampMs() <= child.timestampMs()) previous = j;
                else { upcoming = j; break; }
            }
            if (previous >= 0 && child.timestampMs() - lines.get(previous).endTimestampMs() <= 1500L)
                owners[i] = previous;
            else if (upcoming >= 0 && lines.get(upcoming).timestampMs() - child.timestampMs() <= 1500L
                    && child.endTimestampMs() > lines.get(upcoming).timestampMs()) owners[i] = upcoming;
        }
        List<Group> blocks = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) if (owners[i] == i) {
            List<Integer> children = new ArrayList<>(); children.add(i);
            for (int j = 0; j < lines.size(); j++) if (j != i && owners[j] == i) children.add(j);
            for (int row : children) ordinals[row] = blocks.size();
            blocks.add(new Group(i, List.copyOf(children)));
        }
        groups = List.copyOf(blocks);
    }

    private static LyricLine select(LyricLine source, boolean[] selected, boolean backing) {
        String text = source.text(); StringBuilder out = new StringBuilder();
        int[] mapped = new int[text.length()]; Arrays.fill(mapped, -1);
        boolean gap = false;
        for (int i = 0; i < text.length(); i++) {
            if (!selected[i]) { gap = out.length() > 0; continue; }
            char c = text.charAt(i);
            if (gap && Character.isWhitespace(c) && Character.isWhitespace(out.charAt(out.length() - 1))) continue;
            if (gap && !Character.isWhitespace(c) && !Character.isWhitespace(out.charAt(out.length() - 1))) out.append(' ');
            gap = false; mapped[i] = out.length(); out.append(c);
        }
        int begin = 0, end = out.length();
        while (begin < end && Character.isWhitespace(out.charAt(begin))) begin++;
        while (end > begin && Character.isWhitespace(out.charAt(end - 1))) end--;
        if (begin == end) return null;
        String display = out.substring(begin, end);
        List<LyricLine.Word> words = new ArrayList<>();
        for (var word : source.words()) {
            int first = -1, limit = -1;
            for (int i = word.startChar(); i < Math.min(mapped.length, word.endChar()); i++)
                if (mapped[i] >= begin && mapped[i] < end) {
                    if (first < 0) first = mapped[i] - begin;
                    limit = mapped[i] - begin + 1;
                }
            if (first >= 0) words.add(new LyricLine.Word(word.startMs(), word.endMs(), first, limit, display.substring(first, limit)));
        }
        long start = words.isEmpty() ? source.timestampMs() : words.get(0).startMs();
        long finish = words.isEmpty() ? source.endTimestampMs() : words.get(words.size() - 1).endMs();
        return new LyricLine(start, finish, display, words, false, backing);
    }

    private static boolean balanced(String text, int[] span) {
        if (span[1] <= span[0] + 2) return false;
        char[] stack = new char[span[1] - span[0]]; int count = 0;
        for (int i = span[0]; i < span[1]; i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[') stack[count++] = c;
            else if (c == ')' || c == ']') {
                if (count == 0 || stack[--count] != (c == ')' ? '(' : '[')) return false;
            }
        }
        return count == 0;
    }

    public List<LyricLine> lines() { return lines; }
    public List<Group> groups() { return groups; }
    public int owner(int row) { return owners[row]; }
    public int ordinal(int row) { return row < 0 || row >= ordinals.length ? -1 : ordinals[row]; }
}
