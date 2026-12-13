# Shim architecture

## Ownership

| Directory | Owns | Rules |
| --- | --- | --- |
| `compat/core` | Reflection/cache, DEX reader, exact contract checks, dependency access, ABI descriptions, hook transactions | No phone-OS dispatch or version-adapter utility dependencies |
| `compat/shared` | Clock/font/source/save/widget/media contracts shared by multiple releases | Resolve the complete required role before installing its hooks |
| `compat/oneui80` | Early editor, native-height clocks, widget catalog, early media/seconds differences | Reuse shared contracts for everything that matches |
| `compat/oneui85` | Older widget editor/layout and media/stack implementations | Keep physical layout separate from grid capacity |
| `compat/oneui9` | Modern editor/provider/media implementations | Also usable on mixed ROMs when their actual APK contracts match |
| `compat/oneui95` | Revised editor geometry, deferred media/blur ownership and remaining beta-specific differences | Do not put generic helpers here |

Folders express responsibility. Java classes keep the module's existing package;
this change does not rename Samsung classes, saved preferences or hook IDs.
Shared bindings are grouped into `clock`, `editor`, `widget`, `media`, `nowbar`,
`wallpaper`, `depth` and `profile`, so a feature's native contracts are easy to find.

## Select the loaded ABI

Editor and renderer contracts are independent. `EditorAbi` describes early, legacy,
modern and revised panels, including their native binding tags. `ClockAbi` describes
native height transport, list normalization and font-aware normalization. Both
3-argument and contrast-aware 4-argument normalizers use font-height transport.
Neither enum accepts the device's OS version as evidence.

`EditorBinding` first resolves its native controller and tabs, then selects the
adapter from the actual controller/helper signatures. VersionCode only orders
existing checked lookup hints. An unknown older versionCode can still try a revised
controller contract; an ambiguous class match cannot. Missing/ambiguous required
members leave the binding unavailable rather than picking reflection order.

Widget layout completion similarly checks the exact public suspend signatures in
the loaded provider before trying its body/call-site resolver. This replaces the
host `One UI >= 9.5` gate, allowing a matching provider on another supported firmware.
The older update hooks are skipped only after completion hooks install successfully.

Legacy/early boolean fields remain compatibility aliases derived from the resolved
ABI. Their existing feature callers retain their behavior. The remaining known-name
fast paths are still signature-checked; this pass does not pretend every old alias
has already been replaced by a body resolver. New targets should use named APIs or
semantic call/field ownership evidence, never additional guessed obfuscated names.

## Shared services

- `ContractChecks.unique` rejects zero/multiple matches. `firstCall` is deliberately
  ordered: it marks a bytecode boundary, not a uniqueness query.
- `EditorPanelSignatures` owns the native panel-opener body shared by 8.0 and 9.5.
- `NativeDependency` owns direct fields, explicitly named provider alternatives,
  inherited Provider interfaces and typed supplier resolution. It caches metadata,
  never a provider's replaceable result. Null remains a readiness state, and a
  throwing direct getter does not silently select an alternative field.
- `WidgetLayoutCompletion` owns the suspend completion contract; `MediaExpansionBinding`
  owns observer/page expansion fields. These contracts are shared, not 9.5 utilities
  called from 8.0.
- `HookTransaction` retains existing reverse-order rollback and child-to-parent
  transfer. It is not replaced by a second installation framework.

Advanced -> More -> Status reports the actually observed editor/renderer ABI along with the
loaded build. The labels are fixed and sanitized. Presence of an ABI or library is
not proof that every feature, detector initialization or animation works.

## Repeatable checks

### Startup hardening follow-up

`DexSignatures` now caches identical queries as well as decoded readers during one
installation scope. The key includes the normalized source path, its size/mtime,
the complete target (including caller versus body queries) and an immutable anchor
set. A source change drops its old readers and results; failures are not memoized.
Nested scopes reuse the same thread-local session and the outermost finally
releases it on success or failure. Each source caches at most 256 queries and
4,096 returned bodies, with results above 512 bodies left uncached. This bounds
the additional query metadata, not the pre-existing decoded-reader memory.
Session work counters are opt-in reads for contracts; no per-query log is emitted.

Named direct/provider alternatives resolve their field path once per owner class
and name pair. Subsequent reads avoid another missing-direct-field exception.
The provider getter still runs for every read, so null readiness, replacement
values and getter failures remain visible. ClassValue owns the metadata cache;
no process-wide map retains plugin classes or provider values.

Modern widget installation is optional on every editor generation, matching the
legacy policy. Its hook handles transfer to the editor transaction: a later
required save/clock failure rolls the widget hooks back too. A widget failure
rolls back its own hooks and leaves the clock panel/save path free to install.
Wallpaper tracking is installed independently after the core editor commits,
including when the optional toolbar is unsupported. Failed core installation
restores the previous editor/widget binding references.
An optional failure after core commit keeps the committed binding references and
logs that the core remains installed; it does not claim a rollback that never ran.

Follow-up validation: all 41 JVM suites passed, including 23 DEX-cache checks.
All 20 offline APK checks passed with the session reader path enabled. The signed
3.0.1-shim-startup-preview2 (30001033) is installed on the connected One UI 9 phone;
SystemUI reported that build and the expected AOD/font-height ABI, and LSPosed
confirmed the editor adapter installed. Focused startup checks reported no errors.
The wallpaper service and saved configuration were not restarted or applied.
These are correctness/work-reuse checks, not a measured device-startup speed claim.

```powershell
python scripts/check-shims.py
./test-local.ps1 -Suite Jvm -SkipBuild -BuildDir .build
./scripts/shims/check.ps1 -JadxJar '<jadx-all.jar>' -BuildDir .build
```

The CI layout guard requires one implementation of each core service, rejects
generic helper calls back into version adapters and validates the corpus metadata.
JVM contracts check ambiguity, ABI selection, inherited/provider dependencies,
getter exceptions, null readiness, value replacement and wrong-shape collisions.

`scripts/shims/corpus.json` records explicit expected ABIs and SHA-256 fingerprints
for the local 8.0/8.5/9.0 editor, AOD and Clock Style inputs, plus optional 9.5 fixtures.
The offline checker parses DEX declarations and the production DEX body format. It
checks controller/helper roles, save boundaries/validation, called height normalizers,
font fields/renderers, shadow refresh and doze methods. It also reports optional
clock-glass and suspend-widget declarations separately. It never loads Samsung APK
code into the JVM, initializes a detector or changes device settings.

Required missing fixtures or changed hashes fail. Optional external APKs can be
supplied with `-ExtraApk`; unknown hashes require review and an explicit expectation.
Reports go under the selected build's `shim-matrix/results.json`. The corpus check
requires local private APKs and is not run in public CI. Its results are declaration
and call-site evidence, not full resolver/device rendering certification.

Remaining work must preserve per-feature isolation, screen/profile ownership and
native fallback. Test editor Apply/cancel, AOD/wake, media, widget touch/layout and
provider reloads on affected devices before claiming feature parity.

## Validation on 2026-12-02

All 40 JVM suites passed, including 29 shared-core checks and the existing 44
9.5 contracts. The offline corpus passed all 20 APK declaration/call-site checks,
including 8.0 AOD/Clock Style/Dressroom; three 8.5 editors, three 8.5 AOD variants
and Clock Style; three 9.0 AOD variants, two 9.0 editor APKs and Clock Style;
the earlier 2.9.50.90/8.9.28.18 pair; and the optional 9.5 editor/AOD pair.
The audit initially mistook the shared panelView factory for an 8.0-only marker;
it now also accounts for the native tab contract. It also checks 8.5's separate
save-validation helper instead of assuming 9.0's inline validation.

The existing dependency tests caught an alternate provider field that must be
unwrapped even when its declared interface is not javax.inject.Provider. That
behavior is retained alongside the new inherited-Provider support. No native
detector initialization, wallpaper changes or saved-profile migrations are part
of these checks. Layout, source hygiene and shim architecture guards pass.

The signed 3.0.1-shim-foundation-preview1 (30001031) was installed on the connected
One UI 9 phone and Dressroom/SystemUI reloaded once. SystemUI reported the new
loaded build and `AOD / 9.x font heights`, with clock binding and all three blur
backends observed. The focused startup error check found no runtime errors.
The wallpaper process and saved configuration were left alone. This is a startup
check, not an interactive test of every feature or an 8.x device test.

A broader Android-source compilation exposed pre-existing test drift:
MediaReturnProbe still calls the removed one-argument manualHeights helper and
expects the former depth/manual-height policy; WidgetMediaBlurReturnProbe expects
the removed clearNativeRequest/fastHidden path. These probes are not certified by
this pass. The remaining Android/integration sources are compiled separately to
check renamed shared-contract callers; they have not all been executed on-device.
