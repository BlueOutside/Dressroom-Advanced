# Font file and axis bindings

The document picker, private font storage, fvar controls, axis profiles and Apply/cancel flow are shared. Native renderer operations live in `FontBinding`; each provider adapter supplies its checked method names.

| Provider | Fixed typeface | Variable typeface | Font render |
| --- | --- | --- | --- |
| One UI 9 AOD | C | B | g0 |
| One UI 9 Clock Style | A | z | d0 |
| One UI 8.5 Clock Style | x | w | X |
| One UI 8.5 AOD | A | z | b0 |

All four inspected providers use the same five-argument `ClockFontData.copy` contract. Bindings validate the return and parameter types before hooking. The concrete clock subclass supplies the actual render override.

An imported font uses a non-stretching drawing request. Its saved Samsung font identity remains unchanged. Depth stays available, but imported profiles neither restore manual heights nor acquire a manual-stretch hold from depth. Returning to the Samsung font restores its stretch capability.

Keep the live preview's imported-file ID and axis values together. Re-discovering the ID through a previous renderer callback lost it and made the Weight control do nothing. Capture native font target views directly; do not apply the font recursively to every text view in the clock.

One UI 9 file import, live weight and depth/stretch behavior are user-confirmed. On 2026-11-07, the user also confirmed the complete 0.25.0 flow on the P613 One UI 8.5 custom ROM with Clock Style: file import, live Weight, depth without stretching, Apply/reopen and lockscreen persistence. The 8.5 AOD declarations have been checked against the inspected APK, but that shim still needs a real AOD device.

## Manual Clock Style stretching (2026-12-07)

The inspected One UI 8.0, 8.5 and 9.0 Clock Style APKs retain `FontExtension`,
`ClockFontData.fontHeights` and native minimum/maximum glyph measurements.
Clock Style 9.0 also converts per-glyph height ratios into the font's `HEGT`
variation axis. These rendering contracts are separate from automatic wallpaper
analysis, a position suggester, or a supplied `IClockPositionCalculator`.

The manual controls accept a Clock Style renderer with a native stretchable
font and `FontExtension`, even when the editor's general stretchable flag is
false. The existing measurement checks still require matching, nonempty glyph
rectangles. Analog styles and fonts without native stretch support are not
enabled by this fallback.

For Clock Style, `ManualClockStretch` calculates each ratio directly as
`(targetHeight - padding * scale) / (minimumHeight - padding * scale)`, matching
Samsung's calculator without requiring its implementation. Nonfinite, zero,
negative or mismatched inputs are rejected. AOD retains its existing calculator.
The module does not force the editor's unsupported automatic pipeline on.

Manual Clock Style profiles persist `manualClockStyle` alongside the existing
manual heights and progress. This allows editor restoration before a renderer
exists, while requiring an enabled manual profile, valid heights and a native
stretchable font. Live preview and lockscreen rendering reuse the existing
manual-font hooks; no global capability override or new drawing hook is added.

The 27-APK matrix checks the measurement getters and font-height data. All four
local Clock Style inputs contain those contracts (the three required versions
and the optional 8.0 8.9.15.56 build). Static checks do not establish device
rendering or native Apply behavior. The isolated restoration probe can run on
an AOD device without changing wallpaper, settings or provider packages.
Validation for this preview: 49 JVM suites and all 27 corpus entries pass;
the isolated Android probe passes 11 checks on the connected AOD phone.
Clock Style Apply/reopen and visual rendering still need a Clock Style device.
