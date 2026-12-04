# Graphical depth during idle AOD

## Native boundary

The reference One UI 9 AOD (8.9.66.1) was inspected through JADX MCP again.
`AODUiController.onAodStateChanged` owns attach/detach, tick timer startup,
position-listener cleanup, touch monitoring and temporary charging UI. Xrefs to
`detachAodView` include that participant, the plugin's `setIsDozing`, and a native
callback. A hidden AOD window is therefore not interchangeable with screen-off,
nor is every screen-off state a reason to suspend a visible DOZE display.

Two additional semantic method aliases were applied in the reference project:

| Original analysis coordinate | Alias | Verified behavior |
| --- | --- | --- |
| `aod.AODUiController.m5579n` (`aod.h9.n():void`) | `removeBottomUi` | Hides, detaches and clears the bottom container. |
| `aod.AODUiController.m5583r` (`aod.h9.r():void`) | `stopTouchMonitoringAndUiTick` | Unregisters touch monitoring and removes the UI timer's message 1. |

These are analysis aliases, not runtime lookup names. This change adds no private
Samsung hook, LFD override or clock tick replacement. It uses the existing
[coordinator](AOD_COORDINATOR.md), media events and public View observations.

## Scheduling change

Previously GraphicalDepthClient posted a main-thread tick every 250 ms even
when no target could be drawn. Visible settled AOD also swept the main thread
every 250 ms independently of whether a new frame existed.

The new scheduling keeps these cases separate:

| State | Main thread | Decode worker |
| --- | --- | --- |
| Visible editor / awake lockscreen | Existing VSYNC presentation path. | Existing 2 ms latest-frame polling; unchanged sequences skip decoding. |
| First 1500 ms of visible AOD | Retains the transition's VSYNC path. | Retains fast polling during the transition. |
| Settled visible AOD | No periodic sweep; a changed decoded frame posts one coalesced wake. | Retains 250 ms polling and heartbeat. |
| No drawable target | No periodic tick or frame request. | Next queued poll closes mapped readers and ends the chain. |

The publisher's shared-memory heartbeat expires after 1500 ms. Removing its
visible-AOD polling without a publisher notification mechanism would stop future
scene updates, so this pass deliberately retains it. Poll interval is not a
measurement of physical panel refresh or battery savings.

GraphicalDepthVisibility installs one passive observer per actual root window,
covering native pre-draw/global-layout, window visibility and detach. Changes to
drawable eligibility wake the client; unchanged traversals do not schedule work.
It neither invalidates views nor forces traversals. Rebinding/removing owners
updates listener ownership only when necessary. Explicit physical OFF comes from
the per-display coordinator; visible DOZE remains eligible.

Hidden targets release module-owned high-cadence leases. Visible AOD keeps the
existing low-power behavior; editor/awake movement keeps the existing lease
expiry checks. A scan hidden for longer than its timeout gets a fresh visible
timeout on resume, without needing a background timer. Hidden late scan results
cannot finish detection or bind an invisible owner.

## Validation and limits

GraphicalDepthTimingTest covers settling, uptime zero, hidden editor ownership,
wake and a hidden-AOD return without SCREEN_ON. GraphicalDepthVisibilityProbe
uses real attached Activity views to exercise ancestor visibility, return,
deduplication and detach/cleanup. It also drives the actual client through hidden,
visible, media-suspended, media-return and last-owner removal states. Its fake
source has no channel: only descriptor reads occur, without registering a channel
or changing saved settings. It does not certify Samsung compositor pixels.

All 46 JVM and 44 Android suites passed. The graphical lifecycle Activity passed
18 checks, including reader-chain shutdown/resume and ambient-subscription cleanup.
The user installed signed 3.0.1-aod-idle-preview1 (30001041); package metadata and
SystemUI's mapped module APK path matched the installed preview. No further reload
was needed. The wallpaper process stayed at PID 24560 throughout these checks.

There is no new private binding in this batch, so the APK matrix was not rerun.
The public View APIs used here are available at the module's minimum SDK, shared
across the supported provider shims. Repository, layout and shim architecture
checks passed. The Android harness removed its test APK after completion.

Visual follow-up should cover graphical depth in the editor, Apply/lockscreen,
media open/close, awake-to-AOD, hidden AOD return and minute rollover. Preserve the
wallpaper process and saved setup while loading the preview. No battery/FPS claim
is made from scheduling tests alone.
