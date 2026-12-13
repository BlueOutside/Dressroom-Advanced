package dev.denver.dressroomadvanced.lyrics;

import java.util.List;

/** Lead-voice scroll targets are independent of simultaneous backing-voice highlights. */
public final class LyricsTimeline {
    private final List<LyricLine> lines;
    private final int[] leads, nextVocals;
    private final long[] lastEnd;

    public LyricsTimeline(List<LyricLine> lines) {
        this.lines = List.copyOf(lines);
        leads = new int[(int) lines.stream().filter(LyricsTimeline::lead).count()];
        nextVocals = new int[lines.size()];
        lastEnd = new long[lines.size()];
        int next = -1, count = 0;
        for (int i = lines.size() - 1; i >= 0; i--) {
            nextVocals[i] = next;
            if (!lines.get(i).isInterlude()) next = i;
        }
        for (int i = 0; i < lines.size(); i++) {
            if (lead(lines.get(i))) leads[count++] = i;
            lastEnd[i] = Math.max(i > 0 ? lastEnd[i - 1] : 0L, lines.get(i).endTimestampMs());
        }
    }

    private static boolean lead(LyricLine line) {
        return !line.isInterlude() && !line.isBackgroundVocal();
    }

    public long nextVocalMs(int row) {
        int next = nextVocals[row];
        return next < 0 ? -1L : lines.get(next).timestampMs();
    }

    /** Prefer the currently singing lead over a later-started harmony for distance blur. */
    public int highlightAnchor(long positionMs) {
        int last = LrcParser.findActiveLineIndex(lines, positionMs);
        int first = -1;
        for (int i = last; i >= 0 && lastEnd[i] > positionMs; i--)
            if (lead(lines.get(i)) && lines.get(i).isActiveAt(positionMs)) first = i;
        return first >= 0 ? first : last;
    }

    public int scrollAnchor(long positionMs) {
        if (lines.isEmpty()) return -1;
        if (leads.length == 0) return Math.max(0, highlightAnchor(positionMs));
        int low = 0, high = leads.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (lines.get(leads[mid]).timestampMs() <= positionMs) low = mid + 1;
            else high = mid;
        }
        // Keep overlapping main voices together until the earliest active phrase finishes.
        int highlighted = highlightAnchor(positionMs);
        if (highlighted >= 0 && lead(lines.get(highlighted)) && lines.get(highlighted).isActiveAt(positionMs)) {
            for (int i = low - 1; i >= 0 && leads[i] > highlighted; i--)
                if (lines.get(leads[i]).isActiveAt(positionMs)) return highlighted;
        }
        int previous = low - 1, incoming = low;
        long advance = LrcParser.DEFAULT_LINE_ADVANCE_LEAD_MS;
        if (previous >= 0 && incoming < leads.length) {
            long gap = lines.get(leads[incoming]).timestampMs() - lines.get(leads[previous]).endTimestampMs();
            long clamped = Math.max(200L, Math.min(750L, gap));
            advance = Math.round(480f + 270f * (clamped - 200f) / 550f);
        }
        if (incoming < leads.length && lines.get(leads[incoming]).timestampMs() - positionMs <= advance)
            return leads[incoming];
        int last = LrcParser.findActiveLineIndex(lines, positionMs);
        // Interlude dots own the viewport until the incoming lead's handoff window.
        for (int i = last; i >= 0 && lastEnd[i] > positionMs; i--)
            if (lines.get(i).isInterlude() && lines.get(i).isActiveAt(positionMs)) return i;
        if (highlighted >= 0 && lines.get(highlighted).isActiveAt(positionMs)) return highlighted;
        return previous >= 0 ? leads[previous] : 0;
    }
}
