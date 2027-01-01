# Hook stability checklist

A check means the code change is present. Runtime checks are tracked separately.
The APK matrix checks signatures and call sites. It cannot measure frame times or verify rendering.

## 1. Reduce global Android hooks

- [x] Share View.draw between editor software capture and whole-clock depth. Release it when both are idle.
- [x] Share ViewGroup.dispatchDraw between clock blur and group depth.
- [x] Share TextView.onDraw between depth and media clock painting.
- [x] Resolve dispatchTouchEvent on attached artwork roots. Keep the inherited ViewGroup fallback where needed.
- [x] Install ImageView drawing and color filter hooks only when a media weather icon needs them.
- [x] Record draw owners in the APK matrix. All 18 providers declare onDraw on ClockNonePaddingTextView and NonePaddingTextView. The 12 editors rely on external provider classes.
- [x] Skip the text hook for depth when all owners are node-clipped groups. Keep inherited plain TextView support for unmasked widget roots.

## 2. Safer installation

- [x] Commit MediaArtworkUncap installation only after primary hooks succeed.
- [x] Roll back incomplete media touch, pill bounds, rear stack and custom glyph hooks.
- [x] Reject deferred ClockBlurSync work if drawing cannot be hooked.
- [x] Cache successful ART preparation only for the shared drawing, opacity, text color, media contrast and stack draw paths.

## 3. Shared ownership

- [x] Share draw installation and rollback. Capture handles software wallpaper roots first. Restore canvas state before clock blur refresh. Paint media glyphs inside the depth mask.
- [x] Retain the existing ViewAlphaHooks and TextColorHooks coordinators for opacity and current text color reads.
- [x] Review Samsung blur submission ordering. Optional wake trace callbacks now run after the native call and isolate observer errors.
- [x] Audit text color setters and media transition callbacks. Preserve native state lists, reuse identical weather filters and coalesce clock restoration per frame.

## 4. Runtime efficiency

- [x] Use a weak identity index for depth owners, including inherited subject lookups.
- [x] Drop empty rear stack opacity subscriptions and skip unrelated media alpha work.
- [x] Drop obsolete media touch methods on detach and skip stale queued stack rebuilds.
- [x] Sample one in 128 indirect text lookups and count parent steps and misses. Keep live parent traversal when Samsung reparents a view.
- [x] Count shared draw hook installations and removals. Record first successful provider installation time, DEX session query time, scans, cache hits and warm sources.
- [x] Profile unrelated text and verify ownership across subtree moves, recycling and display changes.
- [x] Measure shared draw hook churn across five player cycles and review ART preparation in those paths.
- [x] Measure DEX session discovery during a cold SystemUI process start.

### Runtime measurements

Preview 10, SM-S948B, One UI 9.0, AOD 8.9.68.10. The update restarted SystemUI. The baseline and final snapshots came from the same new SystemUI process. No installation failure bits were set in either snapshot.

| Counter | Collapsed baseline | After five fullscreen open/close cycles |
| --- | ---: | ---: |
| Shared draw installs | 3 | 3 |
| Shared draw removals | 0 | 0 |
| Sampled indirect text lookups | 4 | 25 |
| Parent steps | 51 | 273 |
| Misses | 2 | 9 |

The observation interval includes idle frames. The 21 sampled walks averaged 10.6 parent steps, with seven misses. Shared draw ownership remained stable with depth enabled. These counters exclude separate touch, weather and color hooks. Shared draw installation requests ART preparation only for the partner that needs it. Successful preparation is reused across reacquisitions. Retain the existing release timing. A grace period would keep hooks active longer without saving any shared draw installations in this test.

The isolated AodPositionProbe performed 16,384 unrelated lookups at 15 parent steps each. One run averaged 4.6 microseconds per lookup including method-handle overhead. All 24 checks passed. Moving an ancestor changed ownership while the leaf's direct parent stayed the same. Keep the weak owner index and live traversal. A direct-parent cache would miss that change.

The first successful SystemUI provider install took 327 ms on the main thread. Its DEX session reported 69 ms of queries, 178 scans, 31 cache hits and one warm source. The separate AOD service installed in 358 ms with zero warm sources. These processes do different work, so their difference does not establish a prewarming speedup. Keep current installation ordering until individual binding and bridge costs can be separated. This was a process restart, not a cold device boot or a frame-time comparison.

### Preview 11 startup and ambient work

The provider installation log now includes phasesMs. Each group includes discovery and bridge work. Durations are truncated to whole milliseconds. On the same SM-S948B after the update restart, SystemUI took 297 ms, the AOD provider process took 284 ms and the main AOD service took 342 ms.

| SystemUI group | ms |
| --- | ---: |
| Binding and fold profiles | 15 |
| Depth and Now Bar cards | 84 |
| Stretch and DIY extras | 25 |
| Shadows, alignment, blur and glyphs | 69 |
| Widgets | 31 |
| Stack | 21 |
| Clock | 4 |
| Runtime data and seconds | 19 |
| Media and remaining provider hooks | 20 |
| Ambient coordination and position | 4 |

The SystemUI session still recorded 178 scans and 31 hits with one warm source. Treat the 327 to 297 ms difference as two samples. Direct SemMediaPlayer hooks run outside that interval. The engine is observed from startup, while player hooks start on the first valid video track and release after the last display unbinds. Unlock opacity hooks reuse successful ART preparation.

The video frame loop stops when the owning display is off or its wallpaper is hidden. Visibility restoration requests a fresh player timestamp. Visible LTPO playback and wake probes still schedule frames. Test video pause, resume, screen-off and cover display handoff separately on hardware.

Both 25-second collapsed-player samples started and ended in Dozing with a static wallpaper. SystemUI process / main thread / AOD service CPU ticks were 21 / 18 / 0 on preview 10 and 25 / 21 / 1 on preview 11. Main thread ticks are included in process ticks. These samples include unrelated work and do not establish idle savings or exercise video playback.

### Preview 12 and 13 provider startup

Runtime DEX preparation collects caller and string references in one pass. Large operand sets use stable buckets for 16-bit IDs. Jumbo operands retain comparison sorting. The foreground fallback still builds caller indexes on demand. Clock, card and widget installers now share successful ART preparation. Preview 13 also waits for a custom clock radius before hooking the global Samsung builder.

Single update restarts on the same phone, in milliseconds. Use the same group boundaries when comparing log formats.

| Interval | Preview 11 | Preview 12 | Preview 13 |
| --- | ---: | ---: | ---: |
| SystemUI provider install | 297 | 250 | 246 |
| Depth and cards (depth + glass + cards) | 84 | 18 | 17 |
| Combined blur (alignment + clockBlur + glyphSync + blur) | 69 | 93 | 66 |
| AOD provider process install | 284 | 274 | 264 |
| AOD service install | 342 | 195 | 189 |

SystemUI used one prepared source in each run, with 178 scans and 31 hits. Preview 13 spent 33 of the 46 clockBlur milliseconds in WidgetDepthBlur, already included in the combined figure. The runtime data and seconds phase varied from 19 to 47 ms. These observations measure installation only. Repeat across boots before attributing changes in lockscreen latency to any one hook.

### Widget startup and rebuilds (previews 14 and 15)

A disabled All lockscreen widgets option defers runtime setup only when the current screen has a valid settings snapshot and an active observer. The editor and unknown settings retain eager installation. On first enable, the settings listener installs the deferred providers before the queued rebuild. Subsequent toggles keep their hook order. Multiple settings listeners now share one rebuild per runtime owner per main queue turn.

Internal tile ID handling and both host factories remain eager. Only Dressroom needs picker preview hooks. Runtime tint callbacks install when a real internal tile is created, before its host receives it. Widget engine and placement hooks reuse successful ART preparation.

| SystemUI interval (ms) | Preview 13 | Preview 14 | Preview 15 |
| --- | ---: | ---: | ---: |
| Widget setup within blur | 33 | 31 | 26 |
| Separate widget layout and runtime phase | 29 | 32 | 27 |
| Total provider installation | 246 | 307 | 271 |

On the SM-S948B the optional app-widget path deferred in all three processes. Preview 15 used 176 DEX scans in SystemUI, down from 178. The separate glyphSync phase took 59 ms on preview 15 versus 16 ms on preview 13. Single restart samples show less time in widget setup but do not demonstrate faster overall startup. First use of optional hooks incurs setup work.

### Editor grid discovery (preview 16)

Dressroom can invoke the grid provider hook after the renderer installation session ends. In a preview 15 editor session the internal catalog and app-widget setup intervals were 603 and 363 ms. WidgetEngine now opens a scoped DEX cache on first provider setup and reuses an enclosing session when present. The separate One UI 8.0 editor blur installer also gets a scoped cache.

Preview 16 on the phone recorded 18 ms within blur and 30 ms for layout and runtime, with a 244 ms total provider installation. The app-widget option remained off. Live first enable and editor timing were not tested.

Desktop check against AOD 8.9.68.10, using the shared facade, internal controller, hidden-provider guard, tile content and repeated facade queries in sequence. Both shared runs loaded one file, scanned four queries and reused one result. All five result lists matched the separate reads, including the absent hidden-provider anchor. Separate reads took 629 and 638 ms, shared reads took 261 and 170 ms. This checks the scanner on a workstation. Editor startup on Android includes additional work and needs separate measurement.

## 5. Failure isolation

- [x] Isolate optional weather hooks from clock text hooks.
- [x] Isolate group, whole-clock and text depth hook installation failures.
- [x] Report 14 failure categories in Diagnostics with fallback guidance and the currently installed package version. Failures are process history and may include successful retries.

## Reading Diagnostics

Use two observations from the same process, before and after repeated player transitions. Check the last observation time. Observations refresh on editor or clock activity and can be throttled for ten seconds. An old observation may predate a failure. Compare the shared draw install/removal counts and the increase in parent steps divided by the increase in samples. Misses count walks that reached the root without finding an active owner.

The first successful provider install includes more than DEX work. DEX query time covers cached session searches including source loading and can include earlier work in a shared session. Neither measurement is the full time to the first lockscreen frame. An absent report does not imply a successful installation.

## Next performance and stability pass

Check a task after recording evidence. Keep device checks open when only source or synthetic tests are available.

### 1. Dressroom editor performance

- [x] Profile opening Advanced, changing tabs and dragging sliders.
- [x] Coalesce redundant preview work and layout passes without losing the last edit.
- [x] Review widget and font discovery caches, including invalidation.

### 2. Clock rendering

- [x] Separate glyph setup costs and investigate the 59 ms startup sample.
- [ ] Check blur reconstruction during interaction and minute changes.
- [x] Review animation and render callback ownership.

### 3. Memory and lifecycle

- [x] Inspect editor activity and detached view retention.
- [x] Audit artwork bitmap and wallpaper mask lifetimes.
- [ ] Check cleanup across repeated editor and player sessions on device.

### 4. Idle battery use

- [ ] Trace recurring work with visible idle AOD.
- [ ] Verify screen-off suspension and wake recovery.

### 5. Compatibility hardening

- [ ] Audit silent failures and ambiguous signature matches.
- [ ] Check recovery after provider replacement.

### 6. Release readiness

- [ ] Run the supported APK matrix and regression suites against the release candidate.
- [ ] Record device coverage, remaining risks and the 3.0.0 release decision.

## Device checks

- [ ] Check editor wallpaper alignment with blur and depth toggled independently. Close and reopen the editor.
- [ ] Check the lockscreen and AOD with clock-only, widget-only and combined depth, including minute changes and movement.
- [ ] Open and close fullscreen media with and without weather. Check title taps, outside taps, swipes and screen-off/wake.
- [ ] Switch the rear stack from eight cards to three and back. Check the last swipe and empty card list.
- [ ] Compare cold startup and animation frame times on a Samsung build.

### Preview 17 observations

On the SM-S948B with One UI 9, Dressroom reported 22 ms internal and 7 ms all-widget catalog setup with shared discovery, compared with 603 and 363 ms in the earlier sample. These are individual runs with different cache states.

Dressroom trace sections measured 22.67 ms for Advanced, 22.25 ms for Extras, 68.85 ms for Media, 30.10 and 36.47 ms for Blur and 7.93 ms for More. Across 27 change callbacks the median was 0.22 ms and the peak was 0.52 ms. These timings exclude subsequent frame rendering.

Extras builds the selected page only. Pending editor refreshes merge layout requests and cancel on detach. The shortcut editor retains application context, and direct font file cache keys include file size and modification time. All 57 JVM suites, 30 APK checks and four Android probes passed, including repeated edits and detach/reattach in DateRefreshProbe.

### Preview 18 review

- Media now queries lyrics cache totals asynchronously. The provider scans cached files. Only the attached row receives the result. Repeat the Media timing before estimating savings.
- Editor reset drops the last PNG, decoded mask, outline and bounds. Saving recycles only a private decode. The artwork cache already has a 48 MiB budget and evicts by dropping references. Compact artwork uses weak card keys and checks frame generations. Repeated sessions still need device memory sampling.
- ClockBlurRetries cancels pending draw work, alignment and motion on cancellation paths. Active transition retention can skip cancellation, so check handoffs during the upcoming glyph and interaction trace. The Android synchronization probe passed 72 checks.
- Validation passed for 57 JVM suites, four Android suites and 30 APK signature checks. This covers the preview build only.

### Preview 19 observations

- On the same SM-S948B, preview 17 logged 272 ms total SystemUI provider setup, including 27 ms glyph setup. Preview 19 took 346 ms total, including 30 ms glyph setup. Of that phase, continuity took 25 ms, hook registration 3 ms and outline lookup 1 ms. Binding, force capability and ART preparation each took less than 1 ms. The two other provider processes logged 15 and 19 ms for continuity. This identifies the largest component in this run. It does not explain the earlier 59 ms outlier. Extras varied from 29 to 76 ms between these SystemUI samples.
- Only inspect candidate fade bodies called by the blur submitter. SystemUI DEX scans dropped from 176 to 175. The required entry, owner, render and retry signatures reject ambiguous matches. Optional animator and enabled-reader discovery keep the native fallback. Glyph installation and continuity failures now set the clock blur diagnostic bit.
- On detach, clear pending draws even when Android still reports an attached clock. Cancellation no longer re-enters motion state updates. The Android synchronization probe covered pending and trailing callbacks on that path.
- Discovery tracks provider identities weakly. JVM tests verify separate equal-valued identities, concurrent offers and retry. The AOD coordinator test covers stale dream session callbacks. A real package replacement while SystemUI stays running is still unverified.
- The first idle sample on preview 17 crossed a minute boundary in DOZE. Over 61 seconds SystemUI used 90 CPU ticks, including 65 on its main thread. The AOD service used zero. These counters include all code in each process.
- Preview 19 passed 57 JVM suites, 30 APK signature checks and ten Android suites. The media handoff probe now limits its blocking test double to the player worker because Samsung calls getCurrentPosition during superclass construction.
