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
