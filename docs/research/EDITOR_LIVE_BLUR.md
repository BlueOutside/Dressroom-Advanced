# Editor live blur and clock continuity (2026-12-01)

Reference: Dressroom 3.0.10.38 / One UI 9, inspected through the connected JADX MCP.

## Native contracts and bugs

- `BlurItemController.applyBlurItem` scales the item's visible rectangle into preview coordinates,
  then selects Window or Canvas using the current BlurConfiguration. `BlurInfoFactory` supplies
  Samsung's radius and tone curve. Its callers must preserve preview transforms.
- Framework `View.drawBlurEffect` mode 2 records the root window into a Picture on every draw.
  Our prior wallpaper-only override additionally rendered/downsampled bitmap snapshots. Window
  mode alone is insufficient for image previews inside that same window: it samples the wallpaper
  behind the window instead of the scaled editor image.
- `ClockBlurCallback.isClockBlurAvailable` requires PreviewState idle, ClockData blur enabled,
  and ClockData idleBlur. Manipulation and internal animation flip the idle gates. The patch only
  ignores these two gates inside this availability query; it preserves the user's enabled flag,
  repository values, other consumers, and the platform blur restrictions. Its resolver runs in
  Dressroom's loader; the provider child loader does not contain this callback.
- The editor can switch to Canvas on idle. A graphical wallpaper is a separate SurfaceView and
  cannot appear in that recording. Such submissions stay on live Window mode instead.
- `AbsClockView.onTimeChanged` starts a blur transition before rebuilding glyphs and calling
  setClockTextBlur. Suppress the extra reveal only for the already-rendered clock during that
  tick; still draw the new digits and rebuild their matte. First attach, disable and unrelated
  transitions keep native behavior.
- The module installed glyph-ready retry synchronization only through RuntimeClockHooks.
  Dressroom now installs it too. Canvas-backed GPU surfaces count as ready, allowing the existing
  matte to survive until the updated glyphs have actually drawn.

## Implementation

`EditorLiveBlur` replays the wallpaper View's live RenderNode through the existing Samsung
RenderEffectImageFilter. No bitmap capture/readback is used on this path. Parent-to-target
matrix mapping accounts for the RenderNode's own position/transform once; the preview frame
and final glyph/widget path constrain the result. Dynamic image/TextureView previews refresh
at draw cadence. Static previews invalidate on source/preview/target geometry or content changes.

`EditorBlurCapture` keeps the earlier capture path only as a fallback for unsupported hardware
or framework contracts. A new non-null SemBlurInfo updates the existing GPU layer rather than
discarding it; null requests, detach, or switching to the SurfaceView backend release it.

## Validation and limits

- Isolated GPU pixel probe passed for a half-size preview: correct source location, translated
  preview, changed source frame, depth holes, and resource release. It uses standard RenderEffect
  for deterministic pixels; it does not certify Samsung's vendor tone-curve shader.
- All 37 JVM suites passed. Layout/reflection inventory and whitespace checks passed.
- Nine local AOD/Clock Style/Dressroom APKs were scanned using `scripts/apk-audit/editor-blur.tsv`.
  The editor callback and native enabled-setting call exist in reference 9.0 and 8.5; stock 8.0
  lacks that clock-glass contract and keeps its existing behavior. The broad transition prototype
  has several matches per APK: it is evidence only, not a resolver. Production scopes it to the
  already-resolved clock strategy. These scans are not visual certification on all versions.
- Phone verification: native glyph synchronization loaded in Dressroom and SystemUI. Final
  interaction, minute-change and prolonged graphical-idle behavior still need user confirmation.

No new obfuscated class, method, or field name is used as a runtime binding key.
