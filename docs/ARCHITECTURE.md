# Runtime and editor boundaries

Source directories under `app/src/main/java/dev/denver/dressroomadvanced/`:

| Directory | Contents |
| --- | --- |
| Root | Module startup, settings IPC and remaining lifecycle helpers |
| `clock/` | Clock rendering, manual heights, date, shadows and glyphs |
| `fonts/` | Font imports, file picker, variable axes and typeface updates |
| `depth/` | Subject detection, tracking and clipping |
| `widget/` | Widget layout, placement and compositor handling |
| `editor/` | Editor panels and Apply/cancel handling |
| `media/` | Artwork, contrast and media transitions |
| `lyrics/` | Lyrics sources, timing, vocal layout and presentation |
| `nowbar/` | Native stack customization, DIY cards and Studio |
| `shortcuts/` | Lockscreen shortcut long press and steadier resizing |
| `credits/` | Contributor data, graph layout and credits presentation |
| `ambient/` | Shared AOD observations, per-display snapshots and optional named session hooks |
| `blur/` | Blur controls and draw synchronization |
| `diagnostics/` | Capability reporting and explicitly enabled development traces |
| `labs/` | Optional platform feature controls |
| `updates/` | Release checks, APK download verification, install prompt and dev build warning |
| `compat/core/` | Reflection/DEX/cache services, dependency access, ABI descriptions and hook rollback |
| `compat/shared/` | Native role contracts grouped by clock/editor/widget/media/Now Bar/wallpaper/depth/profile |
| `compat/oneui80/` | Early editor, native-height clock, widget catalog and media/seconds differences |
| `compat/oneui85/` | Clock Style and AOD 8.5 mappings |
| `compat/oneui9/` | AOD and Clock Style 9.0 method mappings |
| `compat/oneui95/` | Revised editor geometry, beta blur/media ownership and other changed contracts |

These are source folders. Most classes still share the Java package
`dev.denver.dressroomadvanced` so package-private access and existing hook names
stay intact; lyrics uses its own subpackage. These folders are responsibility
boundaries, not enforced package isolation. Version-specific mappings belong in `compat/`; effect logic stays
in its feature folder. See [the current shim architecture](compatibility/SHIM_ARCHITECTURE.md)
and [the historical shim map](compatibility/SHIMS.md).

## Finding a change's owner

`editor/EditorSaveCoordinator` owns native save entry/completion hooks, the active
save flag and the depth hold. `DressroomModule` prepares the clock/widget/extras
snapshots and persists them after the native completion acknowledgement. Hook
handles still register with the module's installation transaction, and snapshot
commit order remains extras, clock, then widgets. A new editor resets save state
before clearing its drafts; cancellation keeps the existing snapshot cleanup.

Clock-panel row inflation and slider presentation live in `editor/ClockPanelRows`.
`clock/NativeClockPanel` keeps draft changes, selection/session guards, font-axis
commit order and Apply/cancel handling. Row callbacks report start/change/stop;
they do not acquire a second draft or save lifecycle.

`widget/WidgetPanel` renders settings and routes draft updates. Its native sheet
attachment, early show path and nested-scroll setup live in
`editor/NativeWidgetPanelHost`, keeping presentation-host discovery out of the
settings controls. Panel rendering still completes before native attachment.

`nowbar/StudioActionPicker` owns Studio's app search/list cache and URL dialog.
`nowbar/NowBarStudioActivity` keeps the shared worker's lifetime, card edits and
preview/save handling. Async app discovery still returns on the activity's UI
thread and checks destruction before presenting a picker.

`shortcuts/ShortcutMotion` holds the sizes, timing and opacity for holding a lockscreen
shortcut. `ShortcutInteractions` resolves SystemUI's members and installs the hooks;
`ShortcutIconController` runs one frame callback per held icon and only changes its animation
matrix, so Samsung's own animations keep working. The compositor places blur circles on whole
pixels, so the matrix is rounded the same way to keep each circle centred on its glyph.
Samsung's Now Bar resize keeps its timing and path. Its size, left and top are cut to whole
pixels separately, which shakes the glyph inside its circle, so a pre-draw listener derives all
three from the size while it runs.

Start at `DressroomModule.onPackageReady` for process dispatch and editor installation.
`clock/RuntimeClockHooks` owns provider-side hook setup. Follow the feature helper from
there, then its binding under `compat/shared` or a version adapter. A provider can be
different from the phone's One UI version, so inspect the resolved ABI before changing
a version-specific path.

For fullscreen media, `media/MediaFullscreenExtras` owns the host, artwork selection
and animation lifecycle. `media/MediaViewSuppression` saves and restores native view
pixels/backgrounds while artwork replaces them. `diagnostics/MediaWakeDiagnostics`
owns diagnostic build gating, trace budgets, delayed checkpoints and read-only view
inspection. The renderer supplies its snapshot through a narrow callback; the
diagnostic helper does not receive access to private artwork or host internals.

For inline seconds, `clock/ClockInlineSeconds` owns hook installation, session
lifetime, ticking and animation/handoff timing. `clock/ClockSecondsTarget` selects
the active native glyphs and their layout owners in the existing preference order.
`clock/ClockSecondsAppearance` copies fonts, colors and shadows and owns their
comparison caches. It receives the session's current target on each sync, so it
cannot retain an outdated target after Samsung replaces its clock views.
`clock/ClockSecondsLayout` remains responsible for the geometry calculations.

Extract helpers around one owned responsibility. Keep native callback ordering,
saved preference keys and hook IDs stable during cleanup. Moving a method is not a
reason to add another cache, retry loop or animation owner.

## Updates and the dev build warning

`UpdateActivity` uses the same root-first installation path after downloading and
after restoring a ready APK across activity recreation. A saved request already
waiting for Android's installer remains there. Installed-version checks run again
when queued install work starts, so a preceding activity's completed update does
not start another installation. Root check/install failures log bounded command
output before falling back to Android's installer.
The root shell's streamed APK command places `--` before the `-` stdin path:
Samsung's package shell otherwise interprets that path as an unknown option.

Post-update process reloads accept official `X.Y.Z` and `X.Y.Z-dev.N` versions
(positive, non-padded dev counters). Local diagnostic suffixes remain excluded.
Reloads still deduplicate against the package's last update time and retry failed
restarts when Studio opens; root installation and host reloads are separate steps.

When checking root reloads, match the package or its colon-suffixed subprocess
against `ps -A -o PID,ARGS`. Android can truncate `NAME` to 15 characters. Reload
SystemUI last so it sees the new providers. An idle process may stay absent
until the next launch. Run `UpdateProbe` to check process matching and failures.

`UpdatePrompt` shows the in-app update dialog in the editor once the host activity has window
focus, and an outside tap cannot dismiss it. `DevBuildNotice` reuses that same host with the
same guards for the dev build warning: one dialog per activity, focus wait, and no dismissal by
an outside tap or the back gesture. It runs the deferred update check only after the warning is
answered, so the two dialogs never stack. The acknowledgement (the installed `-dev.N` version)
and the "Do not show again" mute are stored in the module's own preferences through
`SettingsProvider`, so they survive clearing Dressroom data and reaching every scoped process.

## Important rendering contracts

Media and graphical depth share the [AOD coordinator](research/AOD_COORDINATOR.md).
Display state, session lifetime, doze fractions and wallpaper policy remain separate.
Snapshot reads do not perform per-frame Settings queries. Subscriptions are closeable,
and fractional notifications are opt-in so background state tracking does not restart media.

Samsung's clock view and clock blur are separate owners. The blur is submitted to the sibling `lock_clock_blur` host. Clipping only a clock canvas cannot cover that host. Widget content, rounded backgrounds and native blur also have separate paths.

During full-screen artwork, keep the clock's native BackgroundBlurDrawable attached. `MediaBlurHost` suppresses host alpha and retains the latest native alpha request. Replacing/restoring that drawable previously resurrected compact clock contents before Samsung submitted the stretched outline. The captured regression is kept locally at `docs/validation/0.13.11/compact-clock-trace.txt` and is excluded from public source.

Native cached glyph readiness does not reset for every font/size update. `BlurEffects` synchronizes manager submissions and retry calls after glyph drawing, rather than guarding only the public refresh method. Gradient outline reuse is limited to one draw and requires equivalent text-measurement paint state. Exact font-request reuse never rounds stretch axes, and standalone native typeface/configuration updates invalidate it.

The native height spring owns animation timing. The module restores committed manual heights after its completion and suspends wallpaper depth while artwork covers a different image. The color fade and media widget cover have independent lifecycles. Avoid changing these boundaries as a cosmetic cleanup.

Lyrics preserve each voice's own source window. Plain LRC lead boundaries ignore backing
rows; explicit word/line ends still win. The earliest concurrently singing lead owns
scrolling, while every active row highlights independently. Instrumental dots are inserted
only into actual gaps in the combined vocal windows. Distance blur is cached and remains
zero on active rows, with a reduced strength during manual browsing.

Artwork status-bar contrast uses one 180ms tone transition for native wallpaper helpers,
AOD battery, notification icons and the lyrics page's replacement status clock. Native
foreground/cutout contrast follows that same timeline. Refresh hooks reapply the current
frame rather than jumping to the endpoint; clearing artwork cancels the animator before
restoring Samsung's colors. Unsupported optional icon-manager methods leave the native
path intact.

Notification Hub content is owned by SystemUI's final visibility and sensitivity policy,
not the raw Android PRIVATE flag or the card's legacy masking switch. The hub reads
the native coordinator's live inputs; cached `mSensitive` may never update on entries
without native rows. Sanitized models have no private text,
conversation history, custom views, images or app actions. IPC snapshots carry a
versioned privacy marker. Fullscreen views obtain fresh sanitized models through
a verified SystemUI PendingIntent/ResultReceiver channel. Settings may strengthen
redaction but cannot disable native policy. A privacy generation prevents worker
results from repainting stale content after lock, profile or sensitivity changes.

Expanded notification lists anchor the viewport to stable notification keys across
rebuilds, including several updates before layout. Host resize animations keep their
owner through same-size rebinds; cancellation never submits an obsolete final height.

Native Labs controls are shown only for observed provider bindings or installed unlock
hooks. Capability snapshots match the module, AOD/Clock Style and SystemUI versions;
unsupported or stale observations cannot advertise a working toggle. Empty AppSearch
data and charging state are separate from API support, and saved preferences survive
an unavailable provider.

## Diagnostics and tests

Production retains installation/capability messages and error reporting. Repeated
profile/shadow success logs and the delayed date-state dump are removed. Media wake
tracing is enabled only for APK versions ending in `-media-wake-trace`; regular
builds install no diagnostic blur hooks or delayed trace checkpoints. Its bounded
capture state and inspections live in `diagnostics/MediaWakeDiagnostics`, separate
from artwork presentation. Raw traces, APK-derived snapshots and recordings stay
outside public source; regression evidence remains in ignored `docs/validation/`.

Tests compile separately and are never included by the module build. Native APK-dependent integration probes are opt-in, documented fixtures rather than assumed passing checks. Test runner lists are centralized in `tests/suites.json`.
