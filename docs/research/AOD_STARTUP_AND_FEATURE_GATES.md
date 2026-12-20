# Cold lockscreen startup and feature gates, 2026-12-14

## Startup follow-up: early release and background preparation

The provider-discovery hook on `ClassLoader.loadClass(String, boolean)` used to
remain installed until the whole provider installation finished. It now releases
as soon as the provider is known, including when discovery races with returning
the hook handle. Cleanup happens outside the state monitor. Transient missing-
class/DEX-I/O failures can retry the known loader twice without reinstating the
global class-loading hook; unsupported member contracts are not retried blindly.

Provider discovery also starts optional, low-priority DEX preparation. The worker
reads APK code and builds operand indexes, but installs no hooks and touches no
views. A completed snapshot transfers exclusively into the foreground install
session after file size/time validation. The installer never waits: it cancels
unfinished preparation and uses its normal resolver. Source replacement and
insufficient remaining index budget retain the normal safe fallback.

Preparation is limited to two pending sources, a 64 MiB input/DEX eligibility
limit, one attempt per source stamp, and ten seconds of unclaimed retention.
Only lightweight source stamps survive; DEX data is not a permanent global cache.
The existing 16 MiB operand-index budget remains. An additional 1 MiB estimated
metadata budget reuses immutable field/callee descriptions within an installation,
preserving each invocation's offset and static/virtual identity. Indexed candidate
bodies collect anchors and references in one pass; unindexed APK scans still
filter before allocating a body.

Validation: 56 JVM suites and 21 supplied APK declaration/call-site checks passed.
The new tests cover bootstrap install/discovery races, failed cleanup, same-source
reuse, foreground/worker races, source replacement, rejected scheduling, immutable
metadata reuse and invocation identity. The installed reference phone's fresh
SystemUI process reported `elapsedMs=245`, `warmSources=1` for provider installation
and remained alive without module startup exceptions. This measures that phase,
not the complete reboot-to-lockscreen time or a universal speedup percentage.
The user subsequently confirmed that lockscreen startup feels faster.

The package update initially left SystemUI using the preceding module snapshot,
although AOD loaded the new code. One subsequent SystemUI-only reload activated
the current code; no wallpaper or saved profile was changed for this check.

## Scope and evidence

The reported delay follows reboot or SystemUI restart, rather than ordinary wake.
JADX MCP is connected to reference AOD 8.9.66.1, versionCode 896601000,
target SDK 37. This pass inspected startup bodies, callers, field xrefs and the
feature initializer's smali, and compared the module at 9608df4 plus pending local fixes.
Private source snapshots are in `.build/research/aod-startup-2026-12-14/`.

These are confirmed call paths and cost candidates, not measured durations.
The initial read-only pass found no matching provider-install start/end entries
in the phone's existing log buffers. The implementation and validation pass below
follows that investigation; source inspection alone cannot establish wake/startup timing.

## The module contributes synchronous cold-start work

`RuntimeClockHooks` constructs `DeferredDiscovery` with `task -> main.post(task)`.
The posted callback calls the synchronized `installProvider` method, which resolves
bindings and installs depth, blur, widgets, Now Bar, fonts, seconds and media hooks
in one `DexSignatures.cachedReflective` block. Posting delays the work until a later
main-loop turn; it does not move discovery to a background thread. While that
callback is running, the same thread cannot perform its next UI task or draw.

`DressroomModule.onPackageReady` has a separate startup batch. It also posts another
main-thread batch for notification blur and Now Bar extras. DEX reader/query caches
are ThreadLocal and scoped to a single `cachedRun`/`cachedReflective` invocation.
Nested scopes reuse them, but later posted scopes start afresh. An overlapping APK
can therefore be opened and decoded again between batches.

The existing "Runtime clock provider hooks installed" message is also premature
as a timing endpoint: AodCoordinatorHooks and AodPositionHooks install after that
message, inside the same discovery block. A future total-duration measurement
must cover those tail installers too.

The cache does help: identical source/query pairs reuse results, class-targeted
queries restrict scanning to a class, and reader/type/string tables are reused
inside a scope. However, each distinct APK-wide string-anchor query still walks
method instructions. The current cache is not a reverse index from string uses
to candidate methods, nor a cache retained across all startup batches.

The process filter accepts AOD, Clock Style and SystemUI child-process prefixes.
Render-hook installation can therefore be scheduled outside the main UI process
when the clock base class is available. If absent, the temporary ClassLoader hook
can remain waiting in a process which never hosts the clock. This is a candidate
for a role-based process audit, not permission to remove every provider-process
hook: detached measurement and provider contracts must be traced first.

## Samsung's native startup path

The hosted plugin path is distinct from the standalone AOD application process:

```text
PluginKeyguardStatusViewImpl.onCreate(sysUiContext, pluginContext)
  stores contexts and instance
setPluginFaceWidgetCallback(callback)
  initSettingDB
  injectDaggerFaceWidgetComponent
  setSecureLockDeviceRegistrar
  createContainerView
  FaceWidgetViewModel.onPluginConnectedInBackground
  AODDataManager callback/update
attachFaceWidgetContainer
  add SecKeyguardStatusView
  SecKeyguardStatusView.onAttachedToWindow
    bindStatusViewAndCreateContainers
    charging initialization and observation
    startAttachedLockscreenComponents
```

The callback's DB/Dagger/inflation stages are synchronous for their caller. Do not
label all of them main-thread work without the matching SystemUI caller: the
plugin explicitly has a background-connected phase. The attachment path executes
view operations and fans out to clock pages, Now Bar, widget/media containers,
position callbacks, notification observations and native lifecycle participants.

`DBManager.init(context, false)` is synchronized. Depending on user routing, it
creates a SQLite adapter or a ContentResolver adapter. The SQLite path constructs
the helper, registers the device-specific tables and invokes adapter creation.
These are real initialization costs, but repeated calls can hit an existing
adapter and return early; the call alone does not prove a disk reopen every time.

When an AOD application process itself starts, `AODApplication` also performs
application injection, DB setup, clock/palette version verification, settings
migration and analytics registration. Settings-cache initialization runs on a
separate thread named AODSettingsHelper, with Java priority 10. The hosted plugin
starts its own settings-loader thread during background connection. Background
work can compete for CPU, but launching it is not evidence that the UI waits on it.
Do not charge the entire AODApplication.onCreate body to a SystemUI-only restart:
that application is not SystemUI's Application object.

Samsung already supplies trace sections for the plugin DB, injection and container
creation stages. Those can be correlated with module discovery timing in a future
single cold-start capture, without disabling the module for a speed comparison.

## Confirmed gates and their consumers

AI versions below are the integer floating-feature value, not One UI versions.
PDC means `SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_PERSONALIZED_DATA_CORE`.
UT means `SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_AI_BRIEF_FOR_UT`.

| Behavior | Gate in this APK | Consumer/effect |
| --- | --- | --- |
| Now Brief capability | `(AI >= 20251 OR UT) AND PDC` | Brief card/settings and external-file readers. |
| Brief gradient path | `(AI >= 20253 OR UT) AND PDC` | Expanded Brief gradient blur and related doze/lifecycle handling. |
| Google commute capability | `AI >= 20261 OR eng/userdebug` | Further restricted by non-China region, SCPM `nowbar_commute`, and the per-app setting. |
| AI Presence automation | `AI >= 20263` plus item extra `nowbar_key_is_automation` | Ongoing-card animated icon selection. |
| Outer Glow automation | `AI < 20263` plus the same item extra | Earlier automation icon/effect branch. |
| Flex Window settings | Large cover-screen support, original device API >= 34, AI >= 20263 | `subscreen_flex_window` settings/search/backup path. This is not a generic slab-phone unlock. |
| Regional ongoing services | Non-China for Google sports/finance and Naver entries; additional package checks apply | `getRegionFilteredOngoingApps`; excluded services are removed from the settings list. |
| Alternate calendar | Country/CSC, calendar capability, locale and per-calendar settings | Iran selects alternate-calendar type 2; Hijri and lunar branches have separate gates. |
| Surface-transition blur | `SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_3D_SURFACE_TRANSITION_FLAG` | Separate clock-blur eligibility and widget blur-type classification paths. |
| H8 lock UI | `h8_lockui` token in AOD item configuration | DeviceInfo, clock/profile defaults, music-page doze appearance and orientation handling. |
| Screen-on performance mode | `screenOn_performance` configuration token | Suppresses the direct font-fraction update fallback in the clock page. It is not proof of a universal speed-boost switch. |
| Camera prewarming | Camera prewarming level > 0 | Separate hardware/service capability flag; not a lockscreen load-time fix by itself. |

These gates select code paths. Changing a boolean does not supply missing PDC,
AppSearch producers, AI services, hardware capabilities or server-side content.
Our existing AOD floating-feature overrides target fullscreen/automatic-AOD
options; they do not bypass all of these AI/region gates.

### Important decompiler correction

The DeviceFeatureFlags Java initializer has duplicated/inconsistent control flow.
Its Java output inverted three important comparisons. The smali is authoritative:

| Raw field | Verified bytecode rule | Incorrect Java rendering |
| --- | --- | --- |
| `aod.ha6.R0` | AI >= `0x4f25` (20261), or engineering/userdebug | AI < 20261, or engineering/userdebug |
| `aod.ha6.T0` | AI >= `0x4f1d` (20253), or UT, then PDC | AI < 20253, or UT, then PDC |
| `aod.ha6.U0` | Requires `R` (large cover), API >= 34, AI >= `0x4f27` (20263) | One Java branch incorrectly negates the cover condition |

The AI Presence/Outer Glow split and Brief >=20251 gate were also checked against
their smali. Do not copy the failed initializer's Java inequalities into a shim.

## Optimization order supported by this pass

1. Time package-ready work, deferred provider binding and late extras separately;
   record main/background thread and the existing SessionStats counters. Correlate
   them with Samsung's plugin trace sections and first attached clock frame.
2. Reduce repeated DEX decoding between adjacent startup batches with a bounded,
   source-validated discovery lifetime. Retain release/rollback behavior.
3. Batch/index APK-wide discovery, while preserving exact descriptors, method
   bodies, uniqueness checks and source-change invalidation.
4. Separate worker-safe resolution from main-thread-dependent installation. Do
   not move the entire installer wholesale: several installers create handlers,
   attach listeners or must intercept the first native view initialization.
5. Audit render installation by process role and lazily resolve optional features
   whose first-use paths and runtime toggling contracts are understood.

## Startup fixes implemented

- Cached APK-wide string-anchor queries now use a reverse index of const-string
  and const-string/jumbo operands. Each section's code is indexed once, then only
  candidate methods undergo the original full body scan. Method ordering, OR
  anchor matching, descriptors and downstream uniqueness checks are preserved.
  Instruction widths skip payload data so embedded bytes cannot become matches.
- Caller queries now build a lazy index of invoke operands, reusing the anchor
  index's method coordinates. Full owner/name/parameter/return matching still
  resolves target IDs first, then the original body scanner verifies candidates.
  Multiple calls in one method produce one ordered body. Calls in array payloads
  never become candidates. This covers the same invoke opcodes as the old path.
- Index memory is limited to 16 MiB per installation session across all sources.
  String and caller indexes share that limit. Each reader also has method/use
  limits (131,072 string uses and 262,144 calls). Oversized readers fall back to the
  existing scanner; no persistent on-disk or process-wide APK cache was added.
- Immediately queued provider/late-extra installation can carry the active DEX
  session to the next task on the same thread. Source length/mtime is checked
  again before reuse. A different thread starts a fresh session. The callback
  clears its captured snapshot before running, including when installation fails.
- Provider completion logging now includes elapsed time, thread and DEX counters,
  and occurs after the coordinator and position installers, rather than before.

This reduces repeated discovery work on the UI thread without moving installers
that create handlers, attach listeners or intercept first native initialization.
It does not remove native initialization, regional checks or feature gates, and
does not claim that all remaining startup time belongs to the module.

### Regression checks

`DexQueryCacheTest` covers shared-string DEX 041 sections, jumbo operands,
duplicate anchors, array payloads, size-limit fallback, source replacement,
same-thread continuation reuse, cross-thread isolation and failure cleanup.
The caller additions raise this suite to 61 checks, covering virtual/static/range
invokes, exact prototype matching, oversized call-index fallback, source changes,
shared memory accounting and malformed instruction spans.

`scripts/apk-audit/DexIndexCheck.java` compares indexed queries with one independent
linear scan for the union of audit anchors, then compares each individual anchor's
complete ordered Body records (including reads, writes and calls). It also derives
up to eight Samsung-owned call targets from the linear results and compares their
full caller lists against independent uncached scans. The 19 available shim-corpus
APKs plus AOD 8.9.81.55 and Dressroom 3.0.50.60 from One UI 9.5 pass. This covers
stock 8.0, 8.5, 9.0, 9.5, alternate builds and both providers. This establishes
resolver equivalence for these queries, not full UI behavior.

All 53 JVM suites pass. The signed `3.0.0+startup-preview` was installed on the
connected One UI 9 phone. Its single automatic root reload completed; SystemUI
PID 22247 logged successful provider installation in 1274 ms, with 174 query
scans, 30 cached query hits, three anchor indexes and 1,783,860 index bytes.
That is this batch's elapsed duration, not a first-frame measurement or an
old/new comparison. SystemUI retained the same PID on the follow-up check.

The caller-index follow-up `3.0.0+startup-preview2` also passes all 53 JVM suites
and the 21 APK comparisons above. After its single automatic reload, SystemUI
PID 7113 completed provider installation in 1081 ms, with 174 queries, 30 cached
query hits, three anchor indexes, three caller indexes and 5,983,668 index bytes.
The two one-off elapsed readings are not a controlled performance comparison.

Example after a local build (PowerShell, paths relative to repository):

```powershell
$sdkJar = "$env:LOCALAPPDATA/Android/Sdk/platforms/android-36/android.jar"
$moduleJar = '.build/languages-preview/module.jar'
$classes = '.build/languages-preview/dex-index-check'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
javac --release 17 -encoding UTF-8 -cp "$moduleJar;$sdkJar" -d $classes scripts/apk-audit/DexIndexCheck.java
java -Xmx768m -cp "$classes;$moduleJar;$sdkJar" dev.denver.dressroomadvanced.DexIndexCheck scripts/apk-audit/rules.tsv '../analysis-inputs/AOD.apk'
```

## Semantic aliases applied in the connected JADX project

These 22 final aliases are analysis coordinates, not runtime hook keys. Temporary
names suggesting legacy-only AI paths were corrected after inspecting smali.

| Original coordinate | Final alias |
| --- | --- |
| `AODApplication.m15127b` (raw b) | ensureApplicationInjection |
| `AODApplication.m15129d` (raw d) | initializeCommonServices |
| `SecKeyguardStatusView.m15507a` | ensureViewModelInjection |
| `FaceWidgetViewModel.m15466B` | startAttachedLockscreenComponents |
| `FaceWidgetViewModel.m15496z` | bindStatusViewAndCreateContainers |
| `FaceWidgetViewModel.mo15478b` | onPluginConnectedInBackground |
| `NowBarCardViewModel.m15897r` | updateExpandedBriefGradientBlur |
| `NowBarOngoingCardView.m15949n0` | usesAnimatedAutomationIcon |
| `FaceWidgetClockPage.m15771E` | shouldUpdateFontFractionsDirectly |
| `aod.b05.m1840g` | getRegionFilteredOngoingApps |
| `aod.d41.m3191p` | resolveAlternateCalendarType |
| `aod.ha6.Y` / f12851Y | oneUiVersion |
| `aod.ha6.z0` / f12904z0 | isNonChinaDevice |
| `aod.ha6.A0` / f12806A0 | usesH8LockUi |
| `aod.ha6.R0` / f12840R0 | supportsGoogleCommute |
| `aod.ha6.S0` / f12842S0 | supportsOuterGlowAutomation |
| `aod.ha6.T0` / f12844T0 | supportsBriefGradientBlur |
| `aod.ha6.U0` / f12846U0 | supportsAiFlexWindowSettings |
| `aod.ha6.P0` / f12836P0 | supportsSurfaceTransitionBlur |
| `aod.ha6.Q0` / f12838Q0 | supportsSurfaceTransitionClockBlur |
| `aod.ha6.L` / f12827L | screenOnPerformanceMode |
| `aod.ha6.O0` / f12834O0 | supportsCameraPrewarming |
