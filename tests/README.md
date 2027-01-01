# Test suites

`EditorAdvancedFallbackProbe` checks main-editor entry visibility with a real
sibling panel, passive fade/focus updates and detach/reattach lifecycle. See
[fallback Advanced entry](../docs/research/EDITOR_ADVANCED_ENTRY.md).

`MediaCompactArtworkProbe` checks attached native-image ownership, artwork
resolution, live-frame retention and stale metadata/decode rejection.
`MediaReturnProbe` covers the foreground controls intersection during collapse.
See [compact media artwork](../docs/research/NOW_BAR_COMPACT_ARTWORK.md).

`GraphicalDepthTimingTest` covers the transition/settled/hidden scheduling policy,
including an AOD return without SCREEN_ON. `GraphicalDepthVisibilityProbe` checks
real attached ancestor visibility, passive resume observations, shared root
listeners and cleanup. See [idle AOD work](../docs/research/AOD_IDLE_WORK.md).

`LyricsVocalLayoutTest` and `LyricsVocalProbe` check grouped backing vocals, source word-range extraction, persistent voice roles, shared block movement and character-local emphasis pixels. `LyricsStateTest` checks the media clock, seek acknowledgement and independent
lead/backing voice ownership. `LyricsPresentationProbe` uses the real attached
lyrics view for callback/VSYNC timing, handoffs, seek positioning, stable word-row
opacity and reduced motion. See [lyrics playback and motion](../docs/research/LYRICS_PLAYBACK_AND_MOTION.md).

`AodPositionContractTest` checks native dispatcher descriptors, listener ownership,
ordered controller updates and both final-position getter variants.
`AodPositionProbe` checks geometry coalescing, stale session rejection, media
suppression and isolation using two real private windows/displays. It moves a
nested text view between owners and displays, checks recycling and reports
indirect depth lookup cost. Timing is informational. It changes no
wallpaper or saved settings. See [native AOD positions](../docs/research/AOD_POSITION_UPDATES.md).

`AodStateTest` checks independent ambient observations, unknowns, screen isolation,
interrupted transitions and stale session ownership. `AodCoordinatorProbe` uses
the isolated Activity to check real shared platform registration, cached settings,
coalescing and cross-thread subscriber cancellation. Neither changes device settings
or wallpapers. See [the AOD coordinator](../docs/research/AOD_COORDINATOR.md).

`DexQueryCacheTest` checks session-local DEX query reuse with real DEX 041 fixtures:
immutable results, target/anchor separation, bounded caching, file replacement,
malformed-input recovery, nested scope cleanup and concurrent-thread isolation.
It checks avoided scans directly, not animation FPS or device startup latency.

`ShimCoreTest` checks shared ABI selection, ambiguity, ordered call boundaries,
direct/inherited/provider dependencies, null readiness, replaceable values and
getter failures. The offline [shim corpus checker](../scripts/shims/check.ps1)
audits the fingerprinted APK expectations in [corpus.json](../scripts/shims/corpus.json).
It checks DEX declarations and call sites without loading Samsung code. These checks
do not establish full device rendering/feature parity; see [shim architecture](../docs/compatibility/SHIM_ARCHITECTURE.md).

`StatusTransitionTest` checks capability-reporter allowlists, detector labels and
native AOD cut-weight endpoints/monotonicity. The isolated graphical Activity's
`statusDepth` extra runs `StatusDepthTransitionProbe`: private report sanitization,
real Canvas fade alpha, temporary outline release, complementary blur-region geometry
and cleanup on native host takeover. Its blur-info endpoint is a fake; it does not
certify Samsung compositor pixels. No wallpaper or saved module settings are changed.
See [Status and AOD depth](../docs/research/STATUS_AND_AOD_DEPTH.md).

`WidgetMediaBlurReturnProbe` checks native blur-clear cleanup after fullscreen
cover clipping temporarily hides a widget blur surface. Its eight Android checks
cover independent surfaces, ownership cleanup, native INVISIBLE/GONE states and
retaining native alpha. It installs no hooks and changes no saved settings.

`FoldSupportTest` checks model-independent One UI 9 capability gating: book and
clamshell policies, both supported Android API levels, and rejection of
non-fold/unknown hardware and other platform versions. Current fold eligibility
is documented in [One UI 9 foldable support](../docs/compatibility/ONE_UI_9_FOLDABLES.md).

`ScreenProfileProbe` now has 32 checks. Post-Apply identity cases verify that a
new wallpaper ID replaces the frozen pre-save ID without changing the captured
screen, orientation, depth selection or original snapshot. This applies to both
clock and widget commit paths.

`PostApplyWallpaperProbe` adds 16 deterministic checks for native wallpaper IDs
changing after the save acknowledgement. It covers multiple late updates,
immutable profiles, overlapping saves, independent screen requests, bounded
expiry and unavailable IDs. No wallpaper or saved app settings are modified.

Tests are outside the production source tree and are not packaged in the module.

`OneUi80WidgetRuntimeProbe` checks visible-host union bounds through native
translation/scaling, excludes hidden hosts and decoration, and verifies that
depth identity follows a replaced live font (including its file path) instead
of a stale serialized preset. These are isolated Android contracts, not a live
8.0 lockscreen rendering test.

`ClockBlurColorProbe` exercises cached-path versus TextView ink on real Android
views, including current palette changes, transparent ink, nested callbacks,
exceptions, thread isolation and removal from the strategy's glyph list.
`integration/ClockBlurColorBindingProbe` resolves each supplied APK's stale
color writers and cached-field contracts without creating Samsung views or
installing hooks. Its expected-writer count is explicit, including zero for
older inherited setters and the corrected 9.5 native implementation.
ClockBlurSyncProbe also checks that waiting for completion neither ends nor
cancels the native animator.

`MediaClockHandoffProbe` checks replacement-frame ownership with detached
framework views and real RenderNodes. Its 42 checks cover palette-only readiness,
the first actual glyph draw, lost frames, latest native opacity, separate roots,
release and weather-icon cleanup. Return cases also cover dark player ink,
translucent cached-path alpha, interrupted opening, latest native palettes,
intermediate host opacity and late sampling cancellation. It installs no hooks
and changes no settings.

| Directory | Purpose | Command |
| --- | --- | --- |
| `jvm/` | Pure Java state, identity, reflection and scheduling contracts | `./test-local.ps1 -Suite Jvm` |
| `android/` | Android geometry, rendering, lifecycle and performance contracts | `./test-local.ps1 -Suite Android -Adb <adb-path>` |
| `native-glyph/` | Actual Samsung glyph cache and Android outline checks | `./test-native.ps1 -Adb <adb-path>` |
| `integration/` | Older manual provider/APK contracts; requires their documented fixtures | Not part of the default suites |
| `benchmarks/` | Isolated lookup/allocation experiments | Not an animation FPS test |

The configured suites currently contain 43 Android cases and 45 JVM cases; shared cases overlap and must not be added as distinct coverage. `suites.json` is the authoritative list. The adapter suite checks wrong-type name collisions, exact signatures, partial hook rollback and per-request save ownership. OrientationProfileProbe uses detached orientation contexts, in-memory preferences and a counted notification callback to check layout isolation, migration without reusing the wrong baked mask, orientation retained through a late Apply and shared widget-depth policy without overwriting layout-specific scale. It does not rotate the device or write real profiles. EditorScrollProbe uses real nested Android views to verify scrolling through a viewport clipped by its parent, including the final row and repeated sheet resizing.

`integration/VersionBindingProbe.java` resolves the editor/provider bindings against APK paths on Android without installing hooks. It takes `editor.apk provider.apk editorVersionCode`. Resolution is an ABI check, not a test of preview rendering or native Apply durability.

Use `-SkipBuild` after a successful module build. Generated classes, DEX, test APKs and result files live under `.build/tests/`. Most Android cases run as the connected rooted test phone's system UID. The nine `AndroidActivity` cases in `suites.json` instead run in an isolated normal app window, with genuine attachment/display and Android font initialization. The runner wakes the screen, temporarily installs its dedicated test APK and removes it in `finally`; it starts no SystemUI service and changes no saved profiles. The native glyph runner likewise removes its separate instrumentation package in `finally`. Neither runner installs the production module.

Select cases without changing the configured suite:

```powershell
./test-local.ps1 -Suite Android -SkipBuild -Probe ClockContentClipProbe,WidgetPlacementOrderProbe,WidgetMovementOwnershipProbe,DepthViewMotionProbe,OrientationProfileProbe,ClockLabelLayoutProbe
```

The window cases require an available display; a missing/hidden test window fails rather than bypassing visibility assertions. `ClockContentClipProbe` also needs the installed Dressroom resources. It validates public GPU outline pixels instead of reading Android's hidden `Outline.mPath`. See [the six-probe repair notes](../docs/compatibility/ANDROID_PROBES.md) for the harness failures and the genuine label-width bug they exposed.

Manual integration tests may write temporary mask blobs or require specific Samsung APK revisions. Review their source before running them. They are retained as reference contracts, not counted as freshly validated merely because they compile.

`WidgetSizingProbe` is a focused Android integration check for nested native content containers and saved-to-preview host identity mapping. Run it through the same app_process harness as `VersionBindingProbe`; it creates detached framework views and does not allocate widget IDs or change the editor. `VersionBindingProbe` also accepts the reference editor/provider APK paths with version code 301038000 to validate the 9.0 widget bindings without installing those APKs.

The abandoned force-blur experiment, including its captured-info probe, is archived in [the research record](../docs/research/FORCED_BLUR_EXPERIMENT.md). `blur-backend/` remains a separate manual framework comparison Activity, not part of the module or default regression suites.

For 0.18.0, the legacy branch of VersionBindingProbe also validates Object Capture factory/capture/result signatures and the private crop drawable accessor. It does not initialize the detector or prove visual depth. Actual detection results must come from the editor process, which owns the preview image and native SDK context.

DeferredRefreshTest checks that cancellation cannot let an old callback consume a new lifecycle's refresh, including force coalescing, reentrancy and failures. RootLayoutWatchProbe checks listener cleanup on real Android views when a root is rebound, replaced or released.

SongRevealProbe loads the reference provider's installed shader asset and checks hardware-rendered pixels across the reveal. It also covers the posted image-bind handoff, software fallback, native image ownership, zoom geometry and the widget observer's 255f opacity input. It changes no settings and installs no hooks. It requires the reference AOD package/resources; it does not certify another provider's asset or a live music transition.

`integration/ProviderBindingProbe` accepts a provider APK path without a matching editor. It checks clock source/measurement, native blur owner traversal and widget declarations for the inspected providers. It never installs the APK or creates a Samsung service; it does not establish rendering or plugin compatibility.

The 8.5 media return cases in MediaReturnProbe check suspension until native completion, the final frame, close/reopen cancellation and missing/failed animator lookup. They use real Android animators with queued frame callbacks; the binding probes separately resolve each provider's native observer and animator fields.

`integration/Fold8BindingProbe` resolves the Fold8 Dressroom 3.0.01.20 and AOD 8.9.57.1 core bindings without constructing views or saving data. See [the Fold8 adapter notes](../docs/compatibility/FOLD8_3.0.01.20.md) for scope and runtime limits.

`integration/Fold8ScreenProfileProbe` exercises AOD 8.9.57.1's real profile builder, candidate screen policy and Samsung serializer in an isolated process using synthetic widget IDs. Its 34 checks include the production seed/read helpers and fingerprint stability. Build it with the module/API classes on the test classpath. It changes only detached objects and calls no provider, DB or widget-host API. Use the system-UID app_process harness, not plain dalvikvm; its single argument is the installed AOD APK path. See [the screen-profile investigation](../docs/compatibility/FOLD8_SCREEN_PROFILES.md) for scope and limits. These checks do not prove live editor Apply, actual widget binding cleanup or fold/unfold rendering.

`ScreenProfileProbe` adds 21 in-memory checks for separate main/sub keys at matching orientations, retained legacy records, baked-mask isolation, immutable deletion filtering, profile-ID aliases and recovery before/after a native write. It does not touch real saved profiles.

`WidgetDepthClipProbe` verifies the Fold8 widget-depth content path preserves native blur rounding, avoids stationary outline invalidation, updates moving content, and restores original content outlines when disabled.

`WidgetPlacementOrderProbe` checks that free vertical placement precedes depth-blur geometry sampling in the same draw, then verifies stationary convergence and native translation restoration.

`FoldParityProbe` adds 24 checks for explicit main/sub wallpaper IDs, independent Extras options and paired legacy migration, dirty snapshots spanning both screens, and late acknowledgements retaining newer edits. Preferences are in-memory; actual wallpaper ID lookups are read-only. `ScreenProfileProbe` now has 25 checks, including one-time migration from generic wallpaper identity without importing an old mask into a later wallpaper. MediaReturnProbe now has 68 checks, including fold-during-return cancellation and stale completion isolation. See [the foldable follow-up](../docs/compatibility/FOLDABLE_PARITY.md) for scope and live limits.

The 1.0.14 signature-shim port runs the installed-APK `Fold8BindingProbe` through
production NativeContract resolvers, without the retired AOD8957/Editor3001
translation classes. It checks the modern editor ABI, widget creation/metrics/
placement/policies, clock transition/glass/depth, Now Bar, media and native
profile storage. The optional rotation guide is not a required capability.
`ScreenProfileProbe` now has 35 checks, including an imported widget depth
policy followed by an explicit per-orientation commit and reopen. The legacy
policy remains available for rollback without overriding the new selection.

Review regressions in 1.0.15: `ScreenDepthIsolationProbe` exercises per-screen
source/reset and draft ownership, mixed-screen Apply metadata, shared widget
policies and widget invalidation. `FoldStateMonitorTest` verifies retries after
a failed subscription and subsequent fold events. `ScreenProfileProbe` has 40
checks, including a cover-first migration from unsuffixed legacy depth policy.
The APK binding probe also checks the upstream DEX final-save completion roles.

Video depth: `VideoDepthQualityTest` covers lossless cropped alpha, malformed tracks, timestamp selection and preview reload safety. `VideoDepthRenderProbe` checks real Android Canvas/SemBlurInfo behavior; `VideoDepthCodecProbe` checks real variable-rate codec timestamps with a deterministic detector. The latter probes do not change wallpaper or module settings.

`VideoDepthCacheTest` checks completed-track reuse, content/viewport/backend identity,
corruption rejection, atomic replacement, cancellation cleanup and cache budgets. The isolated
Activity's `videoPreparation` extra runs VideoDepthCodecProbe without app_process initialization:
actual VFR frames and soft alpha, detail-bitmap reuse, cancellation/restart, trimming guard,
cache hits without decoding/detector initialization and forced cache bypass.

Graphical depth: `GraphicalDepthPacketTest` runs in the JVM suite and checks dimensions, cropped/empty packet metadata, leases and torn-frame rejection. `GraphicalDepthBoundsTest` checks conservative projection, movement, near-plane fallback and unions. `GraphicalDepthRunsTest` checks lossless scanline coalescing against 100 random masks and solid-block batching. `GraphicalDepthGpuProbe`/`GraphicalDepthProbeActivity` are an isolated test-APK harness requiring the eight local graphical packs (including Gate) and the phone's SpriteWallpaper APK. They compare cropped and full-viewport alpha pixel for pixel, and check actual libGDX mesh coverage, material-alpha changes, camera movement and GL-state restoration without binding/applying a wallpaper. They are intentionally separate from the generic app_process suite; see [the graphical-depth notes](../docs/research/GRAPHICAL_WALLPAPER_DEPTH.md) for scope and measured limits. The test Activity is never part of the production manifest.


The isolated graphical Activity also runs VideoDepthRenderProbe's real Canvas checks and a fully covered/uncovered host lifecycle test through a fake blur-info endpoint. Samsung's hidden copy constructor is not accessible to this ordinary test app; real SemBlurInfo reflection checks remain in the platform-exempt standalone entry point. The fake-endpoint lifecycle result is not a claim about framework compositor pixels.

The lifecycle cases also cover native clears outside the render scope, outgoing/current clock
ownership of one blur host (including takeover without depth), depth-owned INVISIBLE versus
native GONE, hidden-window sampling eligibility and replay of stationary/empty graphical frames.
These tests change no wallpaper or saved module settings.


Preview 10 extends that Activity check with uniform-opacity path frames (no bitmap upload), hole/opacity preservation, blur-glyph movement and graphical viewport anchoring while the clock moves. The eight-pack GPU comparison includes the audited Gate red-frame / Geometry blue-piece role selection. These tests do not certify live frame pacing or wallpaper Apply.


GraphicalDepthDecodeProbe times the actual production reader using synthetic moving RGBA ellipse packets at three viewport sizes and no provider query. Results include class/JIT startup effects and are not an end-to-end FPS benchmark. The isolated Activity also checks the platform frame-rate request lease's expiry/restoration and that a later native request survives cleanup.


The decoder probe also exercises the production independent sampler against real SharedMemory: sixty changing synthetic poses while no display tick drains the ready slot, newest-pose replacement, and subscription-stop cleanup. It applies no wallpaper or saved module settings.

`EditorLiveBlurProbe` runs through the isolated graphical test Activity with the `editorBlur`
boolean Intent extra. It checks real GPU pixels from the production recording/compositing
helpers: reduced preview coordinates, source translation, live display-list changes and depth
holes. It uses a standard blur RenderEffect rather than Samsung's hidden image-filter contract;
the actual vendor filter is checked in the hooked editor. No wallpaper/profile is applied.

`OptionControlsProbe` uses the isolated Activity's `options` boolean extra to check nested input
dependencies, switch rollback without recursive edits, and screen-isolated depth-failure cleanup.
It does not change saved preferences or apply wallpaper. See [option availability](../docs/research/OPTION_AVAILABILITY.md).

The same isolated `options` run includes `WidgetTouchBoundsProbe`: real Android touch dispatch
with a translated/scaled widget outside its old parent bounds, consumed grid input without
host delivery, cancellation before repair, nested provider dispatch, decoration wrappers,
native-delivered/unrelated input, gesture cancellation and reset-to-default checks.
It does not launch a widget's application.
