# Editor option availability (2026-12-01)

## Dependency rules

| Option | Dependency / resulting behavior |
| --- | --- |
| Shadow softness, offsets, color | Disabled, including nested inputs, while Custom shadow is off. |
| Clock blur strength and custom ink controls | Disabled while Clock blur is off or its backend is unavailable. The custom ink slider additionally requires its own toggle. |
| Manual stretch segment controls | Existing dependency now disables nested native slider inputs as well as row containers. |
| Widget depth on AOD and orientation policy | Require an available source and effective widget depth. Follow clock is inactive when clock depth is off. The mode selector remains usable. |
| Widget live background blur | Disabled with the existing availability explanation when the blur backend/system settings forbid it. |
| Full-screen AOD unlock | Hidden when the native full-screen floating feature is already positive. |
| Auto AOD unlock | Hidden when the non-empty native AOD-item configuration lacks the exclusion token targeted by this bypass. Unknown checks retain the option. |

The native feature reader bypasses this module's floating-feature overrides. Enabling the unlock
on an unsupported phone must not make its own switch disappear. Saved override flags are not
deleted merely because their UI is redundant on a natively supported phone.

Existing conditional groups already cover custom grid dimensions, free/edge widget placement,
fullscreen/live-art controls, lyric settings, inline seconds, StandBy options and custom blur
radius/tint settings. Independent blur modifiers remain independent; a radius customization
switch does not disable unrelated glass-background features.

## Failed depth requests

Terminal detection failure disables depth in the current screen's drafts, clears its failed
mask/video/graphical metadata, stops pending work and refreshes the open clock/widget controls
with the error. Depth-owned stretch is released; user-owned stretch and unrelated settings stay.
Wallpaper identity is preserved. The detector retains a weak reference to its editor target so
the user can enable/retry again without reopening the editor. Temporary source-settling retries
and an existing valid live mask retain their existing handling.

The native switch listener also restores its last accepted check state if its edit callback
throws; the restoration does not invoke that callback recursively. This is UI rejection handling,
not an atomic transaction guarantee for every downstream Samsung provider side effect.

## Verification

`OptionControlsProbe` is an isolated Activity check, selected with the `options` boolean extra
on GraphicalDepthProbeActivity. It exercises recursive input disabling/re-enabling, single-level
dimming, rejected/accepted switch changes, programmatic state synchronization, and failed-depth
cleanup isolated to one screen while preserving independent adjustments. It applies no wallpaper
or stored preferences. Full panel behavior still needs visual confirmation on the phone.

## Separate report: One UI 9 widget taps with blocking off

The existing WidgetClickBlock gates consult the current setting at event time and do not clear
View click listeners or permanently disable Views. The report involves Custom grid / Free position.
Samsung's content-bounds gate uses its native container's global visible rectangle (or the
IKeyguardComplication contents-area branch). Android also rejects children outside an intermediate
parent's hit rectangle even when clipChildren=false lets those children draw there.

`WidgetTouchBounds` extends a rejected native content hit to the transformed visible widget hosts
only for module-adjusted grid, scale or attachment settings. Preview 6 was reported ineffective:
Samsung's GridItemView can consume DOWN for its gesture detector without delivering it to the
AppWidgetHostView. A native `true` return alone therefore cannot prove delivery.

Preview 9 observes actual host delivery across nested complication/provider dispatch scopes.
The optional entry is SecKeyguardStatusView.dispatchTouchEvent, and hit testing descends through
decoration wrappers to the AppWidgetHostView. For adjusted geometry, it repairs a rejected DOWN,
or a monitored grid-consumed DOWN that never reached any host. It cancels the obsolete native
stream before sending the mapped event through the host's normal dispatchTouchEvent. An accepted
stream keeps MOVE/UP/CANCEL ownership; a newly enabled click block cancels it. Host-delivered input,
unrelated native handlers, media-occluded widgets and Samsung-default layouts keep native behavior.
There is no global window/input hook, performClick, direct PendingIntent send or replacement for
the widget's normal authentication handler.

Bounded LSPosed module diagnostics use `DRWidgetTap`: one ready marker (`revision=9`), at most
eight root ancestry entries and 32 DOWN traces per process. They report adjustment state, native
handling, grid/host receipt, repair, host display type and click-target count without UI text.
Populated host trees are scanned once; native onViewAdded observes later host replacements.

`WidgetTouchBoundsProbe` reproduces an unclickable translated/scaled AppWidgetHostView beyond an
unchanged intermediate parent, then verifies transformed hits, local coordinates, consumed-grid
repair, cancellation before repair, nested delivery without duplication, unrelated handlers,
decoration wrappers, completion/cancellation, hidden targets, custom-grid/scale scope and reset
to defaults. The revised isolated phone probe and 37 JVM suites passed. The reporting user's
exact setup still needs a retest; this is not confirmation that their failure is resolved.

Follow-up (2026-12-02): the user confirmed that preview 9 fixed the reporting user's widget taps.
