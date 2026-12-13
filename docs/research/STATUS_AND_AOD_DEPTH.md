# Compatibility status and AOD depth blending (2026-12-02)

## Module Status page

The editor's Advanced -> More -> Status page shows installed versions, the OS version gate,
system blur restrictions and dated editor/runtime/wallpaper capability observations.
Copy diagnostic report copies plain text locally; it performs no upload. Refresh rereads
versions, current system settings and the latest observations. It does not initialize a
detector, change a setting, restart a process or request inference.

Hooked processes send bounded observations asynchronously, at most once per ten seconds per
role; an actual successful detector initialization can refresh the editor observation sooner.
Reports distinguish library presence, modern SDK-class presence, overall detector availability,
last initialized backend, observed clock binding and native clock-glass API presence. A
library or class being found does not prove that native initialization succeeded. Stock 8.0
has no native clock-glass API even when widget/Now Bar blur backends work. Legacy Object Capture
reports Samsung Object Capture if its native backend is not identifiable.

The provider accepts each role only from its package UID allowlist. Only the module UID can
read the aggregate. Stored fields are whitelisted booleans, sanitized module version, a fixed
backend label and a provider-generated timestamp. Arbitrary caller fields and raw implementation
names are discarded. Reports contain no wallpaper/file paths, images, serials, music/lyrics,
credentials or raw logs. Observations are historical and may be absent or from an older loaded
module; the UI labels that instead of treating installed packages as proof of active hooks.
The wallpaper role is recorded only after a graphical channel registers successfully. An old
still-hooked publisher need not have this reporting code yet; it is not force-stopped to populate
a status row.

## AOD depth transition

The effect follows the existing Disable depth on AOD policy. A clock/widget with depth enabled
on both lockscreen and AOD keeps its existing cut. When AOD depth is disabled, native
AbsClockView.setDozeAmount(float) supplies the transition progress. The inverted smoothstep
weight fades the covered content without scaling, recoloring or cloning a clock. There is no
new frame timer. Native progress endpoints and the original policy remain authoritative when
fractional progress has not been observed. Wallpaper-hidden/black AOD and media suppression
remain hard safety gates, so a black subject-shaped hole is not deliberately retained for a fade.

Canvas depth erasing multiplies its alpha by the cut weight. During a partial transition,
binary widget outlines temporarily yield to this alpha mask, while media-cover clipping stays
active. At the endpoints the usual outline path resumes. Mask resolution, source geometry,
stored masks, native glyph extraction and subject detection are unchanged.

Native SemBlurInfo path clips have binary coverage. A temporary Surface view fills only the
intersection of the original glyph/widget shape and the subject with the complementary alpha.
The primary blur covers the non-overlapping outside region. This is a blur region, not a second
clock/font/model. It reuses the native styled blur info, backdrop alpha, host transforms and
elevation, and is inserted immediately behind the original blur host in supported FrameLayout
parents. Unsupported parent/layout/blur contracts skip the extra blur fill rather than moving
native content. Native clears, endpoints, detach, depth/source cleanup and takeover by a clock
without depth remove the transient view and its blur request. A retained same-host native
submission updates the fill instead of repeatedly removing/recreating it mid-transition.

## Reverse-engineering evidence and compatibility

JADX MCP remains on reference AOD 8.9.66.1. setDozeAmount writes the native doze fraction,
refreshes the configured palette at 0/1 and blends solid/gradient palettes between endpoints.
The palette refresh method raw AbsClockView.j0 (JADX mo16935j0) was renamed
refreshPaletteFromStyle. Xrefs include AODClockContainer, clock wrappers and sublauncher paths.
ComplicationWidgetHostViewContainer.onViewAdded reacts only to AppWidgetHostView descendants
for cover visibility binding; a plain transient blur Surface does not become a widget.

The earlier seven-provider bytecode scan already found a unique public setDozeAmount(float)
entry in the 8.0 AOD/Clock Style, 8.5 AOD/Clock Style, 9.0 AOD/Clock Style and 9.5 AOD inputs.
The new hook uses that exact named SDK method, with no obfuscated class/member literal. Missing
native glass remains expected on 8.0; the content fade and widget backends are separate contracts.

## Validation and limits

StatusTransitionTest covers reporter-role allowlists, backend labels and blend endpoints,
clamping, invalid input and monotonicity. The isolated StatusDepthTransitionProbe checks private
observation sanitization, real Canvas alpha through the doze fractions, endpoint suppression/
restoration, outline release for fractional masks, non-overlapping blur regions, matching native
host geometry and removal on native takeover. Its blur-info endpoint is a fake; it cannot
certify framework compositor pixels or a visual fade on every device. The initial animation-matrix
approach failed the real coordinate check and was replaced by the sibling/property mapping.
No wallpaper or saved module settings are applied by the probe. Visual AOD timing and the Studio
page are separate checks in the loaded module.

Final preview validation: all 39 JVM suites passed. The isolated phone Activity passed
the status/transition checks and the existing real-Canvas/shared-host lifecycle and
eight-pack graphical GPU coverage checks. Reflection inventory regeneration reports
615 literal lookups across 300 production files; layout/PowerShell/Markdown and diff
whitespace checks passed. Preview 3.0.1-status-depth-transitions-preview1 (30001030)
was installed, Dressroom/SystemUI reloaded once, and the isolated test app removed.
The Status page renders the installed OS/app versions on SM-S948B, and the newly
reloaded SystemUI reports the correct loaded build, clock binding, native clock-glass
API and available blur backends. No wallpaper service restart or wallpaper Apply was
performed. Visual AOD fade quality still needs the user's check.
