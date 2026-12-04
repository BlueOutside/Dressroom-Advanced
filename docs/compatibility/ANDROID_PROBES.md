# Android probe repair, 2026-12-03

The six previously failing probes were reproduced on the connected SDK 37 phone.
The fixes preserve their geometry, ownership, restoration and profile assertions.
These are isolated Android contracts, not certification of every Samsung app revision.

| Probe | Failure and repair | Checks |
| --- | --- | --- |
| ClockContentClipProbe | Detached clock fixture and hidden Outline path access. Use an attached window and public RenderNode GPU pixels. Restore the crop fixture's drawable bounds after attachment. | 13 |
| WidgetPlacementOrderProbe | Placement correctly rejected an unshown fixture. Attach it to a real window before checking placement and depth sampling order. | 5 |
| WidgetMovementOwnershipProbe | Same detached-fixture problem. Check custom/native movement ownership in an attached window. | 5 |
| DepthViewMotionProbe | Bare process setup did not provide a usable display/window. Run motion, redraw and cleanup assertions in the isolated Activity. | 5 |
| OrientationProfileProbe | Its null-based ContextWrapper reached a real ContentResolver call. Use the existing in-memory preferences overload and assert exactly one commit notification, none on reads. | 36 |
| ClockLabelLayoutProbe | Bare process font initialization aborted. Use a normal app's font context, retaining deliberately detached measurement views. Compare restored gravity with its actual original value, including Android's default horizontal bits. | 30 |

## Production bug found

ClockLabelLayout estimated a scaled label by multiplying its original text width.
Android's actual font advances at the candidate size are not necessarily linear.
The probe exposed a 492-pixel row despite a 490-pixel limit, while preserving the
120-pixel native time slot. The original width-limit assertion remains in place.

The fitter now measures each candidate with a private TextPaint at its actual
size, using the same minimum-size clamp as application. It also recomputes font
metrics at that size. The native time slot and live TextView paint are untouched
while fitting. The probe verifies fit, repeated-layout stability, independent
date/weather scaling, restoration and detached measurement behavior.

## Harness ownership

`tests/android/harness/AndroidProbeActivity.java` is compiled only into test output.
It is absent from the production source tree and manifest. Each window probe gets
a fresh process, waits for an attached, shown, focused and measured window, and
writes a token-matched result to the test app's private files. A first layout can
precede wake/focus without another draw, so readiness is checked outside traversal.
The runner reports timeout/failure rather than manufacturing a passing result.

`scripts/android-window-probes.ps1` builds a separately signed debug harness,
wakes the screen before launch, reads only that run's result and removes the app
in the suite's `finally` block. No Samsung process is force-stopped. No wallpaper,
real profile, widget ID or saved module setting is applied. Production hooks are
not installed by the probes. The GPU check demonstrates outline clipping with
public Android rendering APIs; it does not certify Samsung compositor blur.

Run the selected six or the complete suites using the commands in
[tests/README.md](../../tests/README.md). Generated JSON, DEX and result files live
under `.build/tests/`, outside version control.

## Validation

All 39 configured Android suites passed on the SDK 37 phone, including these six
with 94 checks between them. All 41 JVM suites passed. Source layout, PowerShell
syntax, repository hygiene, reflection inventory generation and shim architecture
checks passed. The signed `3.0.1-android-probes-preview1` APK built successfully;
it was not installed on the phone. The temporary test package was removed.
