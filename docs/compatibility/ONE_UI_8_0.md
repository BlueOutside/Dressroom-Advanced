# One UI 8.0 preview

| Component | Version checked |
| --- | --- |
| Dressroom | 2.9.10.46 on SM-G990B2 |
| AOD | 8.9.15.50 on SM-G990B2 |
| Clock Style | 8.9.15.39 from a separate APK |
| SystemUI | Android 16 build from SM-G990B2 |

The preview binds the Advanced clock panel, size and position, manual stretch, and Apply on Dressroom 2.9.10.46. Both clock providers expose Samsung's dynamic `HEGT` clock and accept a native height list. This editor converts drag geometry through its own stretch repository and uses an older component-completion callback to finish Apply.

Depth uses the older Object Capture API in Samsung's wallpaper SDK and the drawable used by the 8.0 crop view. ArcSoft is present on the SM-G990B2. The module initialized it and detected a subject in a generated image on that phone.

On the SM-G990B2, depth survived Apply and reopening Dressroom. It also rendered after restarting SystemUI with the module enabled. The Clock Style APK was checked for compatibility bindings without a device test.

Advanced is available at the bottom of the lockscreen editor, including wallpapers that hide Samsung's toolbar. Clock → Advanced → Layout also has a shortcut. If the preview has no widget controller, the shortcut opens Extras.

The custom Now Bar message can appear with lockscreen notifications turned off. The message still follows Now Bar's visibility and dismissal behavior.

Widget placement and subject depth use the older widget lifecycle. On the SM-G990B2, widget scale resizes contents and backgrounds together, and a widget placed in a second row stays in its cell after Apply. The grid controls require matching editor and provider bindings. The picker refreshes its catalog when a grid change alters eligibility for two-row widgets.

Extras includes widget and Now Bar blur controls where Samsung's window blur is available. Blur styling works with the 8.0 framework's rectangular clip. Arbitrary-path clipping of the blur surface requires a newer Samsung framework.

Inline seconds use the older dashboard launch path and fit inside the visible clock container. On the SM-G990B2, seconds opened on the first tap after SystemUI restarted without applying a new editor draft. Both 8.0 clock providers passed the binding check. Extras also offers fullscreen artwork and a switch to hide the clock in the expanded player. The artwork and wallpaper-fade bindings passed on both providers.

Clock glass and additional Now Bar stack slots are outside this preview.

Lyrics now use the legacy-player binding rather than One UI 9's artwork layout.
Each native controls host owns its own lyrics controller. The overlay is placed
in the window above/beside measured controls, uses its own blurred artwork, and
preserves native control listeners and saved title/artist opacity. The local AOD
and Clock Style holder resources were checked; visual confirmation on both 8.0
providers is pending. See [8.5 media research](../research/MEDIA_8.5.md) for the
shared lifecycle/geometry changes and APK comparison.

## Music page attachment crash

The 2026-11-23 S901E report crashes in `ViewGroup.dispatchAttachedToWindow`
while the AOD pager's RecyclerView adds a page. The supplied 8.9.15.39 sample
matches the reported `ml.c` child-helper and `Xv0.b` layout-manager call chain;
the affected device's exact provider version has not yet been confirmed.

The 8.0 framework snapshots the child count and array, then dispatches each
child's attachment before accessing the next child's visibility. The shared
lyrics controls listener previously moved the lyrics view out of its ancestor
music page synchronously during this traversal. That can leave the next slot
null and matches the reported exception. This does not require lyrics to be open.

Lyrics and toggle attachment now run in a coalesced main-handler task, including
initial construction and retargeting. The task resolves the current controls,
rejects detached or different-window hosts and updates bounds after reparenting.
The correction is shared with later providers because it fixes our view lifecycle
without changing Samsung bindings or catching framework exceptions.

Signed build: `2.0.6-8.0-attach-fix`, version code `20006018`. The build, 29 JVM
suites (including 438 lyrics checks), repository/layout checks and diff checks
passed. Confirmation on the reporting 8.0 device is pending; no live reproduction
or on-device fix confirmation is claimed.

## Widget positioning and depth follow-up (2026-11-25)

Preview `2.0.6-widgets80` (20006037) measures the occupied widget-host group
instead of the full-width legacy wrapper when docking or freely positioning
widgets. Bounds include native translations/scales and exclude hidden hosts
and non-widget decoration. This geometry path is selected by the early-provider
shim, leaving later providers' placement behavior intact.

The early depth lookup now uses KeyguardClockProvider's live ClockFontData flow,
the same source used to construct the clock, rather than its older serialized
ClockItem font. The query carries the font ID and file-font path; path changes
also invalidate the cached profile. Legacy widgets use the runtime-clock read
contract so an unavailable settings provider is distinguished from no profile.
These changes address profile mismatch/readiness; they do not bypass widget
depth Off, orientation selection, missing masks or detector/library requirements.

Validation: signed build, all 30 JVM suites and 38 isolated Android checks
(9 legacy geometry/profile, 5 native movement ownership, 5 placement/depth order,
19 depth outline). The Android checks ran on the connected Android 17 reference
phone, not an 8.0 device. Visual position and widget subject clipping on the
reporting 8.0 lockscreen still require confirmation.

## Additional stock APKs and widget lifecycle (2026-12-24)

Two additional Android 16 APKs are registered separately in the shim corpus;
their version names match older samples, but their hashes differ:

| Package | Version | SHA-256 |
| --- | --- | --- |
| Dressroom | 2.9.10.42 (291042000) | `F779692D6277EB0BD52A61D3A313520FE48BE5C24E613176F32D6767FE260B79` |
| AOD | 8.9.15.39 (891539000) | `BD51984EE45ED3339E0C94033EABF64F71504A5A79BD4D6F5619823D549BC23C` |

The named `ComplicationWidgetPluginController.refreshGridLayout(WidgetAlignType)`
calls the grid's `changeAlignType` directly, without `updateWidgetLayout`.
Likewise, `requestAODState(boolean)` updates widget backgrounds independently
through `updateBlurByAODState`. The early runtime hooks previously missed both
callbacks. They now schedule the existing coalesced widget refresh after native
completion, restoring module placement and reapplying widget depth/background
settings. They do not replace Samsung's AOD request policy or animations.

Early widget refresh also reads the controller's named boolean `dozing` field.
Deferred discovery can miss the initial `setDozing` callback; treating that
already-dozing controller as awake gave widget depth the wrong AOD policy. The
field is validated before hook installation and cached per controller class.

The offline matrix now checks these callbacks and state field, plus the old
wallpaper Object Capture factory, synchronous detector lifecycle, result and
subject accessors, native session lock/state, and wallpaper crop accessors.
The supplied editor uses the old SDK, not the modern ObjectCaptureProvider.
All those contracts resolve on this sample; this does not prove subject quality
or native library availability on another device.

Validation for `3.0.0+oneui80-widgets-preview`: signed build; 21 available APK
checks passed, eight optional samples absent; 328 checks across four JVM suites;
75 isolated Android geometry, depth-outline and screen-isolation checks. Android
tests ran on the Android 17 reference phone. No stock Samsung APK was installed,
and the 8.0 lockscreen's final position, depth cut and AOD/wake restoration still
need a visual check on the reporting device.

### Camera widget and replacement grids

On AOD 8.9.15.39, `ComplicationGridUIController.addModuleInfo` checks
`notSupportBlurBg(SharedWidgetInfo)` before calling the background decorator.
The exclusion list contains the 2x2 Camera widget. Its blur override now reads
the grid's context while picture frame dimming keeps the decorator's context.
With blur off, a bare AppWidgetHostView participates in placement and depth
clipping. The traversal stops at that host or the existing decorated container.

Samsung can replace the grid children while keeping the same root. Preview 2
invalidates cached sizing on layout replacement and refreshes saved custom
grids at default scale in Dressroom. Changes to widget extras can replay the
last populated layout on its original attached root. Empty layouts cancel
replay because passing empty IDs to Samsung can clear stored widgets.

On an 8.0 device, try Camera alongside a regular widget at 100% scale.
Check the group position and subject cut with Camera blur off, toggle it
on and off, then remove the last widget and verify it stays removed.
