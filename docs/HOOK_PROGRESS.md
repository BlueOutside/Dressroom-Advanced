# Hook stability checklist

A check means the code change is present. Runtime checks are tracked separately.
The APK matrix checks signatures and call sites. It cannot measure frame times or verify rendering.

## 1. Reduce global Android hooks

- [x] Share View.draw between editor software capture and whole-clock depth. Release it when both are idle.
- [x] Share ViewGroup.dispatchDraw between clock blur and group depth.
- [x] Share TextView.onDraw between depth and media clock painting.
- [x] Resolve dispatchTouchEvent on attached artwork roots. Keep the inherited ViewGroup fallback where needed.
- [x] Install ImageView drawing and color filter hooks only when a media weather icon needs them.
- [ ] Verify which provider glyph classes own drawing on each APK before narrowing the remaining TextView fallback. Preserve inherited text under widget roots.

## 2. Safer installation

- [x] Commit MediaArtworkUncap installation only after primary hooks succeed.
- [x] Roll back incomplete media touch, pill bounds, rear stack and custom glyph hooks.
- [x] Reject deferred ClockBlurSync work if drawing cannot be hooked.
- [x] Cache successful ART preparation only for the shared drawing, opacity, text color, media contrast and stack draw paths.

## 3. Shared ownership

- [x] Share draw installation and rollback. Capture handles software wallpaper roots first. Restore canvas state before clock blur refresh. Paint media glyphs inside the depth mask.
- [x] Retain the existing ViewAlphaHooks and TextColorHooks coordinators for opacity and current text color reads.
- [ ] Review Samsung blur submission ordering, including optional diagnostic observers.
- [ ] Audit text color setters and media transition callbacks for duplicate writes.

## 4. Runtime efficiency

- [x] Use a weak identity index for depth owners, including inherited subject lookups.
- [x] Drop empty rear stack opacity subscriptions and skip unrelated media alpha work.
- [x] Drop obsolete media touch methods on detach and skip stale queued stack rebuilds.
- [ ] Profile parent walks on unrelated text. Validate reparenting, recycling and display switches before caching ancestry.
- [ ] Measure hook churn across short open/close sequences and review remaining ART preparation.
- [ ] Measure signature discovery on cold SystemUI startup before moving more installs off the first render.

## 5. Failure isolation

- [x] Isolate optional weather hooks from clock text hooks.
- [x] Isolate group, whole-clock and text depth hook installation failures.
- [ ] Expose per-feature installation failures in Diagnostics, including provider version and fallback status.

## Device checks

- [ ] Check editor wallpaper alignment with blur and depth toggled independently. Close and reopen the editor.
- [ ] Check the lockscreen and AOD with clock-only, widget-only and combined depth, including minute changes and movement.
- [ ] Open and close fullscreen media with and without weather. Check title taps, outside taps, swipes and screen-off/wake.
- [ ] Switch the rear stack from eight cards to three and back. Check the last swipe and empty card list.
- [ ] Compare cold startup and animation frame times on a Samsung build.
