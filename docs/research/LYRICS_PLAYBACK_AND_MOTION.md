# Lyrics playback and motion, 2026-12-04

## Source-traced emphasis replacement (current)

The two earlier motion previews were rejected visually. The per-letter pulse
was an approximation, not Apple's actual choreography. It is removed.

This pass fetched the full adapter emphasis and binding methods through JADX
MCP, followed `createWordTextViews` and the emphasis-frame callbacks, and checked
the gates/branches in smali because the Java decompiler duplicated control flow.
It also read the actual `res\\values\\dimens.xml` resource (the backslash path is
required by this JADX resource inventory). The native source establishes:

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
  both edges, mirrored for RTL. Applying scale without this spacing was another
  difference in the earlier previews.

LyricEmphasisMotion ports those gates and formulas, including the return
animator's captured attack value and the centre-out recurrence. The existing
renderer draws shaped selections and applies the computed offsets; it retains
user font/layout ownership rather than importing Apple's private binding classes.
Settled selections sharing the same lift are drawn together. Background-vocal
grouping, timing, highlighting, seeking and reduced-motion behavior are retained.

Our LRC/Lyricsfile model lacks Apple's explicit syllable-group IDs. Contiguous
source spans without whitespace are grouped for cumulative emphasis; separate
words retain independent source events. The native TTML event processor is not
ported. This is a port of the inspected presentation rules, not a claim of full
native-engine or pixel parity across arbitrary fonts/providers.

Four additional MCP aliases were applied successfully: `animateTimedVocalEmphasis`,
`buildTimedWordAndCharacterBindings`, `scriptsWithoutScaleEmphasis`, and
`scriptsWithoutVocalLift`. Runtime has no dependency on these analysis names.

Validation: the affected JVM suites passed with 177 vocal/emphasis, 35 playback
and 680 existing lyrics checks. Android passed 129 group/raster/interpolator and
113 timing/handoff checks. The cubic is compared against actual Android
PathInterpolator at 101 points; raster checks cover independent character scales,
spacing compensation, unscaled ordinary words, unchanged neighboring text,
restoration, settled selection batching and Arabic/Japanese rendering.

Signed `3.0.1-lyrics-native-motion-preview1` (30001040) was installed and only
SystemUI explicitly reloaded. Repository, layout, inventory, shim architecture
and whitespace checks passed. User visual acceptance is pending.

The user subsequently reported that this source-traced motion looked much better.

The sections below retain the investigation and rejected preview history; their
fixed 1.14 whole-word or 1.022 quick-letter pulses are not current behavior.

## Letter-motion correction

The user clarified that the desired effect travels through individual letters;
the initial whole-word scale looked too strong. That implementation has been
replaced by LyricCharacterMotion. Each grapheme receives a staggered audio-time
envelope following its range in the existing word sweep: at most 1.022 scale,
0.8 dp lift, and a 60–180 ms release bounded for rapid lyrics. Whole-word 1.14
scaling is removed. Backing-vocal grouping, source timing and tap targets remain.

These are interpolated character presentation windows within real word/syllable
timestamps, not newly acquired per-letter timing data. Combining accents, emoji
joiners/modifiers and regional flag pairs stay in one grapheme. Connected-script
text retains native positions and shaping, with highlight/glow but no letter
displacement that would tear its joins. Reduced motion disables displacement.
Paths are cached per grapheme/layout; unchanged neighboring letters are excluded
from the animated selection. No additional alpha layer or word-level zoom is used.

The sections below retain the original investigation and earlier preview results.
The word-scaling entry describes the superseded preview, not current behavior.

Correction validation: all three affected JVM suites passed (221 grouping/
character-motion, 35 playback-state and 680 existing lyrics checks). Both
attached Android lyrics suites passed (23 group/character raster and 113
timing/handoff checks). The raster test now requires earlier letters in the
same word to remain unchanged while the highlighted letter moves. Accent,
emoji-family, modifier and flag boundaries are tested, including joined-script
movement suppression. Repository/layout/shim/inventory and diff checks passed.
The broader 45/43 suite run below belongs to the preceding preview; only the
affected lyrics suites were rerun for this correction.

Signed `3.0.1-lyrics-letters-preview1` (30001039) was installed and only SystemUI
explicitly reloaded. Actual playback appearance still needs the user's check.

## Grouped vocal UI and word emphasis follow-up

The initial pass below addressed timing/scrolling, not the complete Apple Music
UI. The follow-up inspected `res/layout/lyrics_line_karaoke.xml`,
`lyrics_word_karaoke.xml` and `lyrics_word_karaoke_bg.xml` through JADX MCP.
Apple's lyric item contains `karaoke_line_flexbox` above `bg_line_flexbox` in
one container. The secondary voice uses smaller emphasized typography, separate
word callbacks, and its own translation/pronunciation variants. Xrefs from
`LyricsLineNative.getBackgroundWords` reach the adapter's item binding.

The inspected word-emphasis frame scales X/Y around the word's baseline,
animates its shadow, and reports horizontal overhang. A sustained-word branch
maps its amplitude up to 1.14. This is separate from row-wide focus scaling.

| Functionality found | Implementation/data boundary |
| --- | --- |
| Lead plus backing in one item | Implemented as one vertical block with compact spacing and smaller emphasized backing text. Chronological timing remains independent of visual order. |
| Inline parenthetical backing phrases | Extracted for display with source word ranges remapped and source timing retained. Source/cache text is immutable. Balanced notation is required; standalone square-bracket section labels are preserved. |
| Backing voice association | Inline extraction retains an explicit parent; separate marked backing rows use the nearest lead in the same phrase. Orphan vocals remain independent across long gaps. A source without parent IDs cannot identify every producer-intended group. |
| Shared group scrolling/blur | Both voices share cascade delay, viewport anchor and distance-blur ordinal, while highlights and taps use each voice's own timestamps. All geometry includes the nested block's offset. |
| Word/syllable zoom, lift and glow | Implemented on shaped word selections with audio-time attack/release. Normal words have faint emphasis; sustained words approach 1.14 scale. The full row's word-timed lift is removed. Reduced motion retains localized glow without zoom/lift. |
| Concurrent/duet singers | Concurrent vocal timing works. Apple's agent-based left/right alignment requires singer/agent identities absent from the current flat LRCLIB/LRC model; alternating rows is not evidence of alternating singers. |
| Translation and pronunciation under each voice | Verified in Apple layouts/binding code. Requires corresponding text and associations from a provider; current feeds do not consistently supply these layers. |
| Nonbreaking mixed-script chunks and per-syllable wrapping | Apple's Flexbox pipeline has explicit helpers. This implementation preserves Android shaping, RTL and native wrapping; very long tokens crossing wrapped lines retain their native geometry. |
| Interlude dots, manual browse, seeking and credits | Existing features retained. Hidden interlude blocks also hide their container so no empty verse spacing remains. |

The word renderer excludes an emphasized word from its ordinary pass and redraws
only that selection around its baseline; it does not draw an unscaled copy
underneath. It uses no `saveLayer` or new offscreen alpha-compositing surface.
Selection paths are cached per word/layout and discarded when shaping/layout
changes. Release uses media time, so pauses and seeks cannot strand an animator.
This approximates the observed presentation without copying Apple's native
TTML engine or importing its private runtime.

`Lyricsfile` serialization now retains the existing backing/interlude flags;
earlier cache entries remain readable. Previously it silently dropped both
flags on disk/bridge round trips.

Eight more analysis aliases were applied successfully through MCP: the karaoke
block binding class, its lead/backing layout fields, the vocal-agent alignment
resolver, the word-emphasis frame class, and its word-view/glow-radius/overhang
fields. These names are analysis-only and introduce no APK lookup strings.

Validation uses LyricsVocalLayoutTest for extraction, immutable source ranges,
parent association, orphan/Unicode/unbalanced cases, cache flags and word-motion
endpoints. LyricsVocalProbe checks actual nested row geometry, compact spacing,
independent backing taps/highlights and group movement. Its pixel checks verify
that the highlighted word grows, the neighboring unsung word is unchanged,
disabling motion restores the exact original pixels, and Arabic/Japanese text
remains rendered. These isolated raster checks do not certify every device's
GPU compositor or exact Apple Music visual parity.

Follow-up validation: all 45 JVM suites and 43 Android suites passed. Vocal
extraction/persistence/emphasis has 210 JVM checks. After the final hidden-dot
container cleanup, both lyrics window probes passed again (22 grouped UI/raster
checks and 113 timing/handoff checks). Layout, shim architecture, inventory,
repository and diff checks passed. The changes share the existing renderer and
add no Samsung hook binding; no APK matrix rerun was needed.

Signed `3.0.1-lyrics-vocals-preview1` (30001038) was installed, with only SystemUI
explicitly reloaded. This supersedes the earlier timing-only preview. Backing
vocal association and word animation still need user checks on actual lyrics
sources; the isolated fixtures include richer voice/timing data than plain LRC.

## Reference inspection

Apple Music was loaded in JADX MCP. Inspected LyricsScrollCoordinator,
LineSyncedLyricsAdapter, KaraokeLyricsAdapter, PlayerLyricsViewFragment,
LyricsEventCoordinator and SongInfoTimeProcessor. Xrefs confirmed that both
adapters feed the shared scroll coordinator, and that karaoke uses a separate
word-lift spring. The fragment schedules lyric events against playback time and
keeps manual browsing separate from active-line selection.

The karaoke line callback derives its advance from the next lead's quiet gap:
200–750 ms maps to 480–750 ms of anticipation. This is a viewport decision;
actual vocal highlighting must still use the unshifted song position. The
word-lift helper uses stiffness 25 and damping ratio 0.93, already represented
in the existing renderer. The reference also checks disabled system animations.

Four semantic method aliases were applied successfully through MCP:

| Class | Original displayed method | Alias |
| --- | --- | --- |
| LyricsScrollCoordinator | m17315a | reconcileAfterSeek |
| LyricsScrollCoordinator | m17316b | updateActiveLineAndScroll |
| KaraokeLyricsAdapter | m17147f0 | createWordLiftSpring |
| PlayerLyricsViewFragment | m17369n2 | cancelPendingLyricsEvents |

These are analysis coordinates, not runtime dependencies. Reference source
exports remain in ignored local analysis files. Apple's TTML event processor is
a native JavaCPP wrapper; the inspected Java does not establish its complete
internal timing semantics. This is a behavior-informed implementation, not a
claim of a complete native-engine port or of exact visual parity.

## Changes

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
  stationary viewport edge fade. No second view-wide fade or new offscreen
  text-compositing layer was introduced.

The renderer is shared across the One UI 8.0/8.5/9.x media hosts. This change
adds no Samsung hook binding, changes no widget placement and requires no new
lyrics service or Apple Music installation.

## Validation

LyricsStateTest covers playback projection, timestamp-free polling, reordered
samples, pause/speed changes, seek acknowledgement/timeout/reset, independent
lead/backing selection and instrumental handoffs. LyricsContractsTest retains
the existing parser, Lyricsfile, word timing, bounds, cascade and blur contracts.

LyricsPresentationProbe runs the real attached LyricsView in an isolated normal
Activity: actual viewport layout, anticipated scroll versus vocal highlight,
duplicate callback/VSYNC time, whole-row opacity during handoff, immediate seeks
and reduced motion. It uses synthetic lyrics without network, saved preferences,
media sessions or Samsung hooks. Its 100 opacity samples guard the prior drawing
ownership regression; they cannot prove an intermittent GPU flicker absent on
every Samsung firmware. Interactive player/lyrics checks remain separate.

Final local validation: all 44 JVM suites and 42 Android suites passed, including
35 media-clock/voice-ownership checks, 680 existing lyrics contracts and 113
attached-view checks. Layout, shim architecture, reflection inventory generation,
repository hygiene and diff whitespace checks passed. No Samsung bindings were
changed, so the APK hook matrix was not rerun for this renderer-only change.

Signed `3.0.1-lyrics-motion-preview1` (30001037) was installed and only SystemUI
was explicitly reloaded. The live-wallpaper process remained unchanged. No
wallpaper/profile was applied. Actual song playback, scroll feel and compositor
flicker still need the user's visual check.

## Native media-output button presentation

The lyrics toggle is a sibling of Samsung's Media output branch, so it did not
inherit that branch's ambient fade or visibility. `LyricsButtonPresentation`
resolves the named modern output icon (or the legacy output button/container),
observes native layout and pre-draw while attached, and applies visibility plus
the alpha of that branch up to the shared controls host. Common parent alpha is
inherited normally rather than multiplied twice. Fully faded toggles are also
non-visible for touch/accessibility, and a disabled lyrics preference cannot be
overridden by native view refreshes. Rebinding and detach release the old owner.

The closed lyrics page leaves a bare white quotation icon. Opening lyrics fades
in the circular disc and dark selection ink; closing reverses that treatment.
No native fade duration or media output visibility is modified.

The attached lyrics presentation probe passes 126 checks, including modern icon
visibility inside a shown container, branch and common-parent alpha, zero-alpha
hit-target removal, preference gating, legacy replacement, detach/reattach, and
bare closed-state/active disc pixels and readable ink in both states. The media
artwork probe passes 115 checks and the editor touch probe passes 18 checks.
Four related JVM suites pass 1,081 checks. The signed
`3.0.0+ambient-artwork-preview2` build includes these changes and the editor touch
fix. No native signatures were changed; interactive low-light AOD and lyrics
button fade verification remains necessary on the real player.

## Shared static and live cover blur

Live covers used a neutral Samsung image-filter blur at 120 physical pixels.
Static fullscreen covers instead reused the much stronger, saturation-boosted
controls tier. Static lyrics now have their own lazy neutral tier at the same
120-pixel radius, scaled into the existing small GPU cache. Both modern and
legacy fullscreen hosts use that tier. Controls/top blur presets remain separate.

`LyricsBackdropBlur` centralizes the live/local-image effect factory and radius.
The regular-player lyrics backdrop also uses that factory when its dimensions
change. Live animation buckets, lyrics opening/closing fades, scrims and cover
ownership remain in their existing owners. The static lyrics cache is reused
between draws and discarded/detached with the other artwork tiers.

Validation: media, live-cover and lyrics JVM suites pass 1,069 checks; attached
lyrics presentation and compact artwork probes pass 126 and 115 checks. Signed
`3.0.0+lyrics-backdrop-preview` also includes the user-confirmed live Now Bar
blur preview. Final appearance is checked on a static cover in the real player.

## Interlude entry handoff

Dots used to insert their layout 120 ms before the timeline selected the dots
as the scroll anchor. Entry animation could advance while that layout was still
pending; another media/VSYNC callback could also start scrolling against retained
row measurements before the layout callback retargeted it again.

Dots now enter at their timeline boundary. Pending layout gates both entry-fade
progress and viewport retargeting/advancement. The measured layout completes the
handoff once, with a pre-draw fallback for reflows whose total height does not
change. Existing sibling compensation, dot fill/breath/exit and lyric timestamps
remain in their existing owners.

The attached interlude probe passes seven checks, including early insertion,
unmeasured fade progress, repeated callbacks with retained row measurements and
the measured anchor handoff. Lyrics presentation and vocal raster probes pass
126 and 132 checks, and lyrics JVM contracts pass 689 checks. Signed
`3.0.0+lyrics-dots-preview` awaits the real-song motion check.

## Source-traced instrumental motion follow-up

The handoff-only preview was still rejected as unnatural. Apple Music 7.0.1 was
then inspected through live JADX MCP. Both line-synced and karaoke adapters use
750 ms AccelerateInterpolator dot entry, 50 ms stagger, and no vertical rise.
Their breathing animator uses a sampled interpolation curve with three scale
keyframes (current, 1.2, 1.0), whole cycles of roughly four seconds fitted into
the available interval. It is not started when no full cycle fits. Exit uses a
750 ms swell to 1.2 followed by 250 ms shrink to .5 and fade, with separate cubic
curves. Native insertion requires a seven-second gap and reserves 800 ms.

InterludeMotion now supplies the traced entry and sampled breath math. The
canvas renderer no longer adds the invented upward entry slide or forces short
gaps into a rapid cosine breath. Long gaps use the traced exit durations/scale;
our existing shorter-gap support uses a fade without the full exit swell. Source
lyric timestamps, existing dot-fill timing and the measured-layout handoff stay
unchanged. This adapts the inspected visual rules to our LRC/Lyricsfile timeline;
it is not a port of Apple's native TTML event processor.

JADX aliases retained: KaraokeLyricsAdapter.animateInstrumentalEntry (G),
animateInstrumentalFillAndBreath (Y), animateInstrumentalExit (N),
LyricsInstrumentalBinding, and InstrumentalBreathInterpolator. Xrefs from the
fill method lead to adapter binding and focus entry. No runtime Apple bindings
or obfuscated identifiers are introduced.

Validation: 52 source-traced motion checks, 689 lyrics contracts, seven attached
handoff checks, 126 presentation checks and 132 vocal/raster checks pass. Signed
`3.0.0+lyrics-native-dots-preview` is installed for visual review.
The user subsequently confirmed the interlude now feels natural.
