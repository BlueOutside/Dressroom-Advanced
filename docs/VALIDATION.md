# Device validation

## Root updater check (2026-12-08)

On the One UI 9.0 / Android 17 KernelSU development phone, the module UID could
obtain root, but the original streamed install command failed with
`IllegalArgumentException: Unknown option -`. Adding `--` before the stdin path
produced exit code 0 and `Success` when installing a code-free disposable test
APK through `RootUpdater`. The test package and temporary device files were
removed. This check did not replace the module or restart any hooked processes.
It verifies the root command and granted UID, not the updater Activity's full
download/recreation flow or the post-update restart on every supported version.

## Lyrics timing and status-bar polish (2026-12-08)

All 49 JVM suites pass, including overlapping main voices, successive backing responses,
explicit vocal stops, shorter real instrumental gaps and the distance-blur curve.
On the SM-S948B, the isolated lyrics view/raster probes pass 132 and 113 checks. They
verify two main voices and a backing voice highlight and finish independently without
reintroducing whole-row opacity flashes. A separate attached-window status-bar probe
passes 100 checks for shared frame colors/intensity, the replacement lyrics clock,
endpoints and cancellation. The temporary probe app is removed afterward.

SystemUI's reference `KeyguardStatusBarView` and `TintedIconManager` were inspected
locally to preserve native foreground/cutout contrast. These fixture tests do not
establish the final appearance of every firmware's real status-bar icons; the installed
lyrics-polish preview still needs a visual check with real songs.

## Notification Hub privacy, dismissal and language support (2026-12-11)

The named notification privacy bridge was checked against the original One UI 9
SystemUI APK. It follows native visibility and the final per-entry sensitivity
decision, including profile checks. Private details are removed from the model before
rendering/IPC; app actions require authentication. Dismissability still follows
the native notification flag in the SystemUI hub. Unknown APIs fail closed.
Worker-built card updates are rejected if privacy changes before publication.
Fullscreen snapshots are purged on screen-off or work-profile unavailability.

On the SM-S948B, three isolated real-window probes pass: 47 notification payload
and IPC checks, 11 viewport/header/resize checks, and 10 configuration/RTL checks.
The viewport test removes two notifications before layout and keeps the same
remaining row at the same offset. Resize tests cover identical rebinds, target
replacement and cancellation. The temporary harness supports RTL like the module
and Samsung hosts, and is removed after testing. No user notification or language
settings are changed by these fixtures.

Crowdin validation includes generated locale metadata for both build paths.
There are no translated overlays yet; only System default and English are offered.
Real notification/app policies, live dismissal and the language picker still need
a visual check in the installed preview. The fixture checks do not establish
runtime coverage for every One UI/SystemUI build.

### Per-entry privacy correction (2026-12-13)

The first previews masked native-approved PRIVATE notifications while locked.
Using cached `mSensitive` also proved incorrect: it starts true, and Samsung only
updates entries with rendered native rows. The new binding mirrors the coordinator's
expression using its actual redaction, public-mode, dynamic-unlock, screen-sharing
and app-lock services. Named source contracts agree on 8.0, 8.5 and 9.0; the 9.5
scene-state input is selected from the actual render method's DEX reads.
The 47-check native fixture includes two PRIVATE notifications with opposite native
app/channel decisions and initially true cached sensitivity, protected-thumbnail cache rejection, mixed rendered rows,
and the real fullscreen snapshot request handler. The fullscreen view accepts fresh
policy-filtered snapshots only through a SystemUI-created PendingIntent; old
snapshots remain conservative. See [privacy ownership](research/NOTIFICATION_PRIVACY.md).
The focused JVM run passes 40 privacy, 306 DIY logic and 12 string checks. Preview 3
read NotiRune values before Samsung initialized its dependencies, causing SystemUI
startup failures; preview 2 was restored. Flag values now read only after the native
privacy pass completes. Real per-app lockscreen policy still requires user confirmation.

Preview 4 includes the deferred flag reads and native Labs availability checks and is
superseded by preview 5 on the One UI 9.0 SM-S948B. All 52 JVM suites and repository/layout/shim,
reflection-inventory and translation guards pass. The native-card fixture has 15
checks for required hook combinations and stale module/provider observations.
Missing native Labs paths hide their controls; zero current app data does not mark
an available hook unsupported. Real notification appearance and Labs content still
need user confirmation.

Preview 4's live trace exposed a main-thread assertion in Samsung SettingsHelper
when the publisher worker called `getRedactionType`. Preview 5 reads native policy
on the main loop, then supplies immutable sanitized snapshots to workers. The
Android privacy probe passes 70 checks, including a main-thread-enforcing fixture,
nonblocking worker reads/serialization, invalidation and recovery. The focused JVM
privacy, DIY and native-card suites pass again after this threading correction.
The user confirmed the notification hub is working correctly after preview 5.

## Feature coverage

Native Battery card compatibility now passes declaration checks against 13 provider
APKs covering 8.0, 8.5, 9.0 and the collected 9.5 beta. The 19-check JVM fixture
covers typed payloads, independent data copies and metadata-only discovery. On the
SM-S948B, five isolated checks pass against real installed provider classes, including
the previously failing typed-payload availability gate. All 53 JVM suites pass.
The signed native-cards preview is installed, and its live capability report now
marks Battery and Contact available after one SystemUI restart. Dynamic Island's
guard returned to zero normally. Live card appearance is not yet validated. See
[native card contracts](compatibility/NATIVE_NOW_BAR_CARDS.md).

| Device | Software | Coverage |
| --- | --- | --- |
| SM-S948B | One UI 9.0, Dressroom 3.0.10.38, AOD 8.9.66.1 | Clock, widget, depth and Now Bar development device |
| SM-F971B | One UI 9.0 foldable, Dressroom 3.0.01.20, AOD 8.9.57.1 | Cover and inner screen clock save, depth and separate widget selections tested (experimental) |
| SM-P613 | One UI 8.5 custom ROM, Dressroom 2.9.60.50, Clock Style 8.9.35.60 | Clock Style and large-screen layout development device |
| No device yet | One UI 9.0, Clock Style 8.9.65.92 | APK bindings checked; runtime validation pending |
| No device yet | One UI 8.5, AOD 8.9.32.95 | APK bindings checked; runtime untested |

Font-file import, live Weight adjustment, depth without Samsung stretching, Apply/reopen and lockscreen persistence are user-confirmed on both development devices. Other axes depend on the chosen font; the parser exposes adjustable fvar axes, including hidden ones.

One UI 8.0 reporters confirmed the fullscreen player's shortcut cut is gone; their build draws that player through `OneUi85FullscreenArt`, so the hold lives there too.

Portrait/landscape profiles and the widget depth orientation controls are user-confirmed on the tablet. Fullscreen artwork (with adaptive clock contrast and blurred aura), retained charging cards and the Now Bar stack have also been exercised during development; this does not establish compatibility with every Samsung build.

The user confirmed the tablet popup stays above the keyboard without bouncing and returns to its original position when the keyboard is dismissed. Slider/group spacing has been revised; the final endpoint thumb padding still needs a visual check. Build and repository checks do not validate native appearance or animations.

See [font bindings](compatibility/FONT_BINDINGS.md), [foldable support](compatibility/ONE_UI_9_FOLDABLES.md) and [the stack investigation](research/NOW_BAR_STACK.md) for renderer details.
