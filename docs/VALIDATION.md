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

## Feature coverage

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
