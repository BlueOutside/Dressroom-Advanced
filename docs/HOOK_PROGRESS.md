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

## 5. Failure isolation

- [x] Isolate optional weather hooks from clock text hooks.
- [x] Isolate group, whole-clock and text depth hook installation failures.
- [x] Report 14 failure categories in Diagnostics with fallback guidance and the currently installed package version. Failures are process history and may include successful retries.

## Reading Diagnostics

Use two observations from the same process, before and after repeated player transitions. Check the last observation time. Observations refresh on editor or clock activity and can be throttled for ten seconds. An old observation may predate a failure. Compare the shared draw install/removal counts and the increase in parent steps divided by the increase in samples. Misses count walks that reached the root without finding an active owner.

The first successful provider install includes more than DEX work. DEX query time covers cached session searches including source loading and can include earlier work in a shared session. Neither measurement is the full time to the first lockscreen frame. An absent report does not imply a successful installation.

## Device checks

- [ ] Check editor wallpaper alignment with blur and depth toggled independently. Close and reopen the editor.
- [ ] Check the lockscreen and AOD with clock-only, widget-only and combined depth, including minute changes and movement.
- [ ] Open and close fullscreen media with and without weather. Check title taps, outside taps, swipes and screen-off/wake.
- [ ] Switch the rear stack from eight cards to three and back. Check the last swipe and empty card list.
- [ ] Compare cold startup and animation frame times on a Samsung build.
