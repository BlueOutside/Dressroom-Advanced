# Lyrics playback and motion

## Playback, seeking and scrolling

- LyricsPlaybackClock isolates media time from presentation and viewport motion.
  It rejects reordered same-state timestamped samples, supports actual playback
  speed including zero, anchors untimestamped samples at receipt, and retains
  that anchor when polling an identical sample. Pause freezes the timeline.
- Tapping a lyric presents its target immediately. Older/distant state samples
  cannot acknowledge that seek. Fresh matching samples resume authoritative
  playback; a failed seek expires after a bounded 1.5 seconds. Session/track
  replacement and tracking teardown reset the clock.
- LyricsTimeline selects the lead-voice scroll target independently of backing
  voice highlights. Concurrent voices can remain active together; a harmony
  cannot change the lead's advance window. Instrumental rows retain viewport
  ownership until the incoming lead's handoff, and solo backing vocals still
  work. Next-vocal boundaries are precomputed once when lyrics are assigned.
- Playback callbacks and VSYNC use actual elapsed presentation time. Two calls
  in the same display frame no longer advance focus/scale by two synthetic
  16 ms steps. An explicit lyric seek or large external discontinuity settles
  directly on the target rather than cascading through skipped verses.
- Manual fling scroll events extend the browsing hold. Automatic scrolling
  does not extend that hold. Reduced motion disables lyric cascades/lift and
  settles emphasis/blur transitions while preserving their final appearance.
- Word-timed rows retain their existing single-opacity drawing ownership and
  stationary viewport edge fade. Applying a second opacity change to the whole
  view produces a brightness pulse when the active line changes.

## Voice grouping

Keep backing vocals under their lead row. Each voice uses its own start and end
times, so a backing vocal can outlast the lead without keeping it highlighted.
Concurrent lead lines can both be active. A scroll target does not determine
which lines are singing.

## Word emphasis

`LyricEmphasisMotion` uses timing and spacing rules derived from Apple Music 7.0.1.
LRC and Lyricsfile lack explicit syllable-group IDs. Group contiguous source spans
without whitespace and preserve separate timestamps for distinct words.

- Scale emphasis is restricted to lead words with cumulative duration >=1000 ms
  and trimmed UTF-16 length <=7, excluding the adapter's named script-block sets.
  Ordinary words and backing voices do not receive per-letter scaling.
- Eligible words are split into character bindings, with punctuation attached
  to the preceding character. Adjacent syllables can share a cumulative word.
- Peak scale is `1 + .14 * clamp(duration/1000 - 1, 0, 1)`. It is not a fixed
  14% scale for every word. Exactly 1000 ms has zero scale amplitude.
- Character attack delay is `i * min(.4 * duration / count, 400)` ms.
  Attack duration is `min(duration,3000)` ms with PathInterpolator(.25,.1,.25,1).
  Return starts at `attackDelay + 2*duration/count`, cancels attack, captures its
  current scale/shadow, and returns over the same duration/easing. This creates
  overlapping slow swells, not a series of short independent bounces.
- Native lift is SpringForce(stiffness=25,dampingRatio=.93), initial velocity=0,
  target=-2 dp. It settles up at the target rather than bouncing back down at
  every character boundary. CJK/Thai/Hangul use character lift staggering;
  Arabic/Arabic variants and Devanagari skip this lift and scale branch.
- Character shadow uses the same emphasis fraction, 5 dp radius and roughly
  128 peak alpha. Half-width ink overhang is propagated from the centre toward
  both edges, mirrored for RTL.

## Instrumental gaps

`InterludeMotion` staggers the three dots by 50 ms during their 750 ms entry.
Fit whole breathing cycles into the remaining gap. When no cycle fits, skip the
breathing animation. Long gaps end with a 750 ms swell and a 250 ms shrink and
fade. Short gaps use a fade. Keep the row in layout until the exit finishes
so the incoming line does not jump.

## Player controls and artwork

The lyrics toggle is a sibling of Samsung's Media output branch, so it did not
inherit that branch's ambient fade or visibility. `LyricsButtonPresentation`
resolves the named modern output icon (or the legacy output button/container),
observes native layout and pre-draw while attached, and applies visibility plus
the alpha of that branch up to the shared controls host. Common parent alpha is
inherited normally rather than multiplied twice. Fully faded toggles are also
non-visible for touch/accessibility, and a disabled lyrics preference cannot be
overridden by native view refreshes. Rebinding and detach release the old owner.

Show the quotation icon without a background when lyrics are closed. The selected
state has a background. `LyricsBackdropBlur` supplies the neutral 120 px radius
for both static and live artwork. Scale the radius into the cached bitmap's
coordinates. Keep the controls and top blur presets independent.

## Regression tests

Run `LyricsVocalLayoutTest` for grouping and source ranges. Check the rendered
handoff with `LyricsInterludeProbe`, `LyricsPresentationProbe` and `LyricsVocalProbe`.
Include a paused gap, a seek during manual scrolling and overlapping voices.
