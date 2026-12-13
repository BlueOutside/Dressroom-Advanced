package dev.denver.dressroomadvanced;

import dev.denver.dressroomadvanced.lyrics.LyricLine;
import dev.denver.dressroomadvanced.lyrics.LyricsPlaybackClock;
import dev.denver.dressroomadvanced.lyrics.LyricsTimeline;
import java.util.List;

public final class LyricsStateTest {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private static LyricLine line(long begin, long end, boolean backing) {
        return new LyricLine(begin, end, "line", List.of(), false, backing);
    }
    public static void main(String[] args) {
        LyricsPlaybackClock clock = new LyricsPlaybackClock();
        check(clock.positionAt(1000) == 0, "Empty clock must not run from boot");
        clock.update(5000, 1000, 1, true, 1100);
        check(clock.positionAt(1200) == 5200, "Playing sample must follow elapsed media time");
        check(!clock.update(2000, 900, 1, true, 1200), "Reordered callback must be rejected");
        check(clock.positionAt(1200) == 5200, "Reordered callback rewound lyrics");
        clock.update(5300, 1300, 1, false, 1300);
        check(clock.positionAt(1700) == 5300, "Paused clock kept moving");
        clock.update(5300, 1800, 0, true, 1800);
        check(clock.positionAt(2000) == 5300, "Explicit zero speed became normal playback");
        clock.update(5300, 2100, 2, true, 2100);
        check(clock.positionAt(2300) == 5700, "Double speed is not audio-synced");
        clock.seek(40000, 2300);
        check(clock.positionAt(2400) == 40200, "Seek did not update immediately");
        clock.update(5700, 2200, 2, true, 2400);
        check(clock.positionAt(2500) == 40400, "Pre-seek sample cancelled optimistic seek");
        clock.update(40500, 2550, 2, true, 2550);
        check(clock.positionAt(2650) == 40700, "Fresh matching sample did not acknowledge seek");
        clock.seek(60000, 2700);
        clock.update(40800, 2700, 2, false, 2750);
        check(clock.positionAt(2800) == 60100, "Pause during pending seek did not freeze its current position");
        clock.seek(10000, 3000);
        clock.update(41000, 3050, 1, false, 3050);
        check(clock.positionAt(4499) == 10000, "Seek discarded before timeout");
        check(clock.positionAt(4500) == 41000, "Failed seek never returned to authoritative state");
        clock.reset();
        check(clock.positionAt(10000) == 0, "Another session inherited pending media time");
        clock.update(8000, 0, 1, true, 10000);
        check(clock.positionAt(10100) == 8100, "Timestamp-free sample must anchor at receipt");
        clock.update(8000, 0, 1, true, 10100);
        check(clock.positionAt(10200) == 8200, "Polling an identical untimestamped sample rewound media time");
        check(LyricsPlaybackClock.project(4000, 2000, 1, true, 1000) == 4000, "Future timestamp rewound playback");
        check(LyricsPlaybackClock.project(4000, 1000, Float.NaN, true, 1100) == 4100, "Invalid speed poisoned time");
        check(LyricsPlaybackClock.project(4000, 1000, -1, true, 1100) == 3900, "Reverse playback advanced forward");
        check(LyricsPlaybackClock.project(-1, 1000, -1, true, 1100) == 0, "Media time became negative");
        check(LyricsPlaybackClock.project(Long.MAX_VALUE - 1, 1, Float.MAX_VALUE, true, Long.MAX_VALUE) == Long.MAX_VALUE,
                "Malformed speed overflowed media time");

        LyricsTimeline timeline = new LyricsTimeline(List.of(
                line(1000, 4500, false), line(2500, 3400, true), line(5000, 7000, false)));
        check(timeline.highlightAnchor(2700) == 0, "Backing voice displaced singing lead focus");
        check(timeline.scrollAnchor(2700) == 0, "Backing voice displaced singing lead scroll");
        check(timeline.scrollAnchor(4300) == 0, "Incoming lead was anticipated too early");
        check(timeline.scrollAnchor(4500) == 2, "Next lead was not anticipated independently of harmony");
        check(timeline.highlightAnchor(4500) == 1, "Scrolling prematurely highlighted an incoming vocal");
        check(timeline.nextVocalMs(0) == 2500, "Concurrent voices were lost from interlude boundaries");
        check(timeline.nextVocalMs(2) == -1, "Final row invented another verse");
        check(timeline.highlightAnchor(500) == -1, "Intro highlighted unstarted text");
        check(timeline.scrollAnchor(10000) == 2, "Outro viewport left the final lead");

        timeline = new LyricsTimeline(List.of(line(1000, 1800, false), LyricLine.interlude(2000, 6000),
                line(6000, 8000, false)));
        check(timeline.scrollAnchor(4000) == 1, "Instrumental dots lost viewport ownership");
        check(timeline.scrollAnchor(5400) == 2, "Interlude did not hand off before singing");
        timeline = new LyricsTimeline(List.of(line(1000, 2000, false), line(3000, 4000, true), line(6000, 7000, false)));
        check(timeline.scrollAnchor(3200) == 1, "Solo backing voice in a quiet lead gap was ignored");
        timeline = new LyricsTimeline(List.of(line(1000, 2000, true)));
        check(timeline.scrollAnchor(1400) == 0, "Backing-only lyrics have no viewport target");
        timeline = new LyricsTimeline(List.of(line(1000, 5000, false), line(2000, 6000, false),
                line(2500, 3200, true), line(7000, 8000, false)));
        check(timeline.highlightAnchor(2700) == 0, "Concurrent lead displaced earlier active lead");
        check(timeline.scrollAnchor(4700) == 0, "Overlapping leads were split by scroll anticipation");
        check(timeline.highlightAnchor(5100) == 1, "Completed lead kept the next active lead out of focus");
        check(timeline.scrollAnchor(5100) == 1, "Remaining lead did not take viewport ownership");
        timeline = new LyricsTimeline(List.of());
        check(timeline.scrollAnchor(0) == -1 && timeline.highlightAnchor(0) == -1, "Empty lyrics invented a row");
        System.out.println("Lyrics media clock, seek acknowledgement and voice ownership: " + checks + " checks passed");
    }
}
