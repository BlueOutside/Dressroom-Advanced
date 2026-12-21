# Fallback Advanced entry visibility

## Native evidence

The One UI 9 reference Dressroom 3.0.10.38 was inspected through JADX MCP and its
compiled `edit_main_activity` layout. There are two separate hiding paths.
`panel_scrim` is outside `editor_root`; searching only editor_root misses sliding
panels. Fullscreen filter/style preview is a different state, exposing
`style_effect_bottom` while panel_scrim remains GONE. The first fix addressed only
sliding panels and did not fix the user's actual Filters screen.

A focused device screenshot/hierarchy confirmed style_effect_bottom visible,
panel_scrim GONE and a module Button over the navigation gesture area. It was the
fallback, not the injected native toolbar item. The native StylePreviewController
initialization explicitly shows and retains that footer (analysis field
`p151h7.AbstractC3792x.f12891n0`, now renamed `styleFooter` through MCP).

Home editing can retain a lock-preview placeholder. Its presence does not make
the editor a lockscreen editor. The existing checked wallpaper-source field path
now exposes its current EditorData without source processing; named public
`EditorData.getWhich():int` supplies Samsung's HOME/LOCK target mask. The fallback
requires the LOCK bit (2); home-only, unknown and unavailable targets are rejected.

The native panel host marks itself and its panelRootView visible when showing.
Its hide-completion callback makes the root GONE. Floating panels also have a
separate window/animation path; a zero-alpha scrim is not proof of main-editor
ownership. The bottom toolbar rebuild hides its scroll view when there are no
items and shows it when populated. Native panel/toolbar animations remain native.

JADX source and xrefs led to these additional analysis aliases:

| Original analysis coordinate | Alias |
| --- | --- |
| `p433v8.C7145j0` | `EditorPanelHost` |
| `p433v8.C7163y` | `BottomToolbarController` |
| `C7145j0.m9351w` (`w`) | `showEditorPanel` |
| `C7145j0.m9348s` (`s`) | `hideFloatingEditorPanel` |
| `C7145j0.m9330b` (`b`) | `completeEditorPanelHide` |
| `C7163y.mo9325l` (`l`) | `rebuildBottomToolbar` |

These are investigation names, not runtime lookups. Runtime adds no private hook.

## Visibility policy

EditorAdvancedFallback resolves its named anchors in the complete Activity
window. The fallback is available only for a native target including LOCK, with a
focused, attached window and a visible, nontransparent, onscreen lock preview.
It is suppressed while a native panel, style footer or progress overlay is
logically visible, while home-preview content is shown, while IME is open, or
while the native toolbar owns the entry point.
An empty home-preview placeholder is not treated as home mode.

Logical panel/toolbar visibility intentionally ignores alpha during transitions;
the fallback must not flash through a native fade. Preview visibility includes
ancestor alpha and clipping so a hidden/offscreen lock preview is not sufficient.
The click handler repeats eligibility checks instead of trusting an old button
visibility value. Bottom spacing reserves the larger of navigation-bar insets
(ignoring transient bar visibility) and mandatory gesture insets.

The regular injected toolbar item is a separate entry point. User confirmation
after preview 2 showed the fallback absent in Filters, but the normal toolbar
still included Advanced on a home-only editor. Preview 3 applies the same native
LOCK-target gate before menu injection in the shared 8.x, 9.0 and 9.5 adapters.
When a toolbar is reused, only entries with the module marker are removed;
native entries, null slots, ordering and array component type are preserved.
An unchanged menu keeps its array identity. The regular entry's click callback
also checks the current native target.

A controller observes native global-layout, pre-draw and window-focus events.
Named resource/view discovery runs on attach/layout, not on each frame. Pre-draw
uses cached anchors and one reusable Rect; there is no polling or forced preview
redraw. Detach removes observers and hides the button; reattach reinstalls them
without duplicate listeners.

## Compatibility and validation

Compiled-resource inspection found all seven anchors (`editor_root`, `lock_preview`,
`home_preview`, `panel_scrim`, `progress_layout`, `menu_container`, `style_effect_bottom`) in eight local
Dressroom APKs: 8.0, three 8.5 builds, both 9.0 variants, 2.9.50.90 and the supplied
9.5 beta. No obfuscated name or wallpaper-type allowlist is used.

EditorAdvancedFallbackProbe uses an attached isolated Activity, a real sibling
panel outside editor_root and a real Dialog. Its updated 31 checks cover sliding
panels and separate fullscreen styles (including alpha zero), empty/native menus,
preview visibility, home content and native target masks, unknown/unavailable
targets, loading, IME policy, focus loss/return and reattachment.
It also verifies that stable pre-draws do not repeat anchor discovery.
EditorScrollProbe and RootLayoutWatchProbe passed their 8 and 5 checks.

WidgetLayoutTest (67), AdapterContractsTest (57), DepthSourcePolicyTest (46),
LifecycleContractTest (18) and OneUi95ContractsTest (44) passed. The full 20-entry
APK matrix passed after adding the native getWhich descriptor check to each editor.
Build, resource audit, inventory, shim architecture and layout checks passed.
Signed 3.0.1-editor-entry-preview2 (30001045) was installed and Dressroom was
stopped so its next editor session loads the update. The user confirmed its
Filters fallback fix. The regular home-only toolbar entry remained and is handled
in preview 3. The first preview's device fixtures were insufficient to establish
either real report. EditorMenuEntriesTest additionally covers exact native menu
preservation, stale/duplicate module entry removal, binding failure and execution
of the 9.5 adapter's exclusion path without initializing module UI.

Final validation: all 47 JVM suites passed. The three relevant Android suites
passed, including 31 entry-visibility checks. Signed editor-entry-preview3
(30001046) was installed and only Dressroom was stopped for reload; SystemUI
(706) and the wallpaper process (24560) were unchanged. The user confirmed the
regular Advanced item is absent from home editing and remains available in the
main lockscreen editor. The Filters fallback fix was confirmed separately.

Regression checks: open Filters or clock/widget editing with Samsung's toolbar
hidden; fallback must remain hidden. Closing the panel on a wallpaper which
omits the toolbar should restore Advanced. A normal populated toolbar must keep
only its native Advanced item. No wallpaper/profile is applied by the probes.

## Advanced clock panel touch targets

A One UI 9.5 Beta 1 report described having to tap above Advanced controls;
disabling the module removed the issue. The precise affected panel is still
unconfirmed. Source inspection found a reproducible defect in `EditorScrollView`:
its ACTION_DOWN handler recalculated the clipped viewport's bottom padding and
called `scrollTo` before dispatching that same event to its children.

In the regression fixture, moving a clipped sheet upward exposes another 80px
of its content. A subsequent tap clamped scrollY from 640 to 560 before hit
testing, moving the controls beneath the finger. This establishes a module bug,
but does not by itself prove it accounts for every instance of the beta report.

Viewport changes now reconcile before drawing. A padding change cancels that
draw so the requested layout can settle first; active gestures defer this
adjustment until completion or cancellation. Touch dispatch never recalculates
the viewport. The listener observes sheet translations as well as layouts and
is removed on detach. No fixed status-bar offset or native touch hook is used.

`EditorScrollProbe` now runs in the isolated Activity harness. It retains the
clipped-range checks and exercises an attached translated sheet, taps before
and after viewport reconciliation, and a pre-draw during an active gesture.
Reporter verification on the affected 9.5 phone remains required.

Validation: the original implementation failed the isolated fixture with
`Tap moved content before hit testing: 640 -> 560`. The revised attached-window
probe passes 18 checks, including DOWN and UP recipients before and after the
viewport update. Existing Advanced entry visibility checks pass (31 checks).
The signed `3.0.0+editor-touch-preview` build and repository/layout/shim/inventory
checks pass. No production module was installed or saved profile changed during
these isolated tests.
