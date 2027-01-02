# Hook stability and performance

## Open checks

- [ ] Check blur reconstruction during interaction and minute changes.
- [ ] Check cleanup across repeated editor and player sessions on device.
- [ ] Trace recurring work with visible idle AOD.
- [ ] Verify screen-off suspension and wake recovery.
- [ ] Audit silent failures and ambiguous signature matches.
- [ ] Check recovery after provider replacement.
- [ ] Run the supported APK matrix and regression suites against the release candidate.
- [ ] Record device coverage, remaining risks and the 3.0.0 release decision.
- [ ] Check editor wallpaper alignment with blur and depth toggled independently. Close and reopen the editor.
- [ ] Check the lockscreen and AOD with clock-only, widget-only and combined depth, including minute changes and movement.
- [ ] Open and close fullscreen media with and without weather. Check title taps, outside taps, swipes and screen-off/wake.
- [ ] Switch the rear stack from eight cards to three and back. Check the last swipe and empty card list.
- [ ] Compare cold startup and animation frame times on a Samsung build.

## Hook ownership

- Editor capture and whole-clock depth share `View.draw`. Group depth and clock blur share `ViewGroup.dispatchDraw`. Restore the canvas before refreshing blur.
- Text depth and media clock painting share `TextView.onDraw`. Node-clipped groups can skip this hook. Plain widget roots may still need it. Recheck ancestry when Samsung reparents a view.
- Media touch hooks resolve against attached artwork roots. Weather drawing and color filters run only while an icon needs them.
- Roll back partially installed hooks. If the draw hook fails, reject deferred clock work so Samsung can submit its native blur.

## Reading Diagnostics

Use two observations from the same process, before and after repeated player transitions. Check the last observation time. Observations refresh on editor or clock activity and can be throttled for ten seconds. An old observation may predate a failure. Compare the shared draw install/removal counts and the increase in parent steps divided by the increase in samples. Misses count walks that reached the root without finding an active owner.

The first successful provider install includes more than DEX work. DEX query time covers cached session searches including source loading and can include earlier work in a shared session. Neither measurement is the full time to the first lockscreen frame. An absent report does not imply a successful installation.

## Measurements

These samples came from the SM-S948B running One UI 9 with AOD 8.9.68.10. Compare runs with the same settings, cache state and process. The APK matrix checks signatures and call sites.

### Shared draw hooks (preview 10, depth enabled)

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
