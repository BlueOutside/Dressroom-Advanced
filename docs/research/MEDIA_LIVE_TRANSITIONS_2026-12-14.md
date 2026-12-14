# Live-cover motion and AOD palette handoff

## Report and source evidence

The requested polish covers live-cover expansion/collapse and sleep/wake. The
clock-flash report was clarified: it happens when turning the screen off from
an unlocked phone, as AOD appears, with Natural clock blur disabled. It is not
limited to leaving the fullscreen player open.

The shared LiveCoverController previously resized its MATCH_PARENT TextureView
to the artwork rectangle every animation frame. That changes the texture's
surface size throughout the morph. It also checked the same local video file
and normalized the track identity repeatedly while only the rectangle changed.

LiveCoverPlayer previously extracted MediaMetadataRetriever stills on the same
HandlerThread that owns MediaPlayer pause/start/prepare. Native still extraction
could therefore delay wake/resume commands behind it, despite being off the UI
thread.

JADX MCP on reference AOD confirms that AbsClockView.setDozing(boolean) assigns
mIsBlurActive = configured && !dozing and then calls onDozingChanged(). That
callback refreshes wallpaper-dependent colors and glyph alpha. Our existing
setDozing post-hook corrected the active flag after that palette work. Method
xrefs show digital/analog overrides calling the base callback through super.
Existing semantic aliases were reused; their raw names are not runtime keys.

## Changes

- The video TextureView now retains its parent's full allocation size during the
  morph. Its view scale and center-crop matrix map the video into the changing
  host rectangle; the native outline still clips the animated corners. Frozen
  ImageView frames retain their normal center-crop behavior. Parent size changes
  still update the allocation for rotation/folding.
- Playback width stays at the final parent width during expansion, so a small
  initial circle cannot request an unnecessarily small video variant. Immutable
  track-query identity and source mode reuse the normalized request key.
- File existence checks remain on new/resumed playback, outside the already-
  playing per-frame fast path. Frozen-frame cleanup stops running after the
  frozen frame has already been cleared.
- Still extraction uses a separate single-thread executor. Each player keeps at
  most one queued still request in addition to an in-flight native extraction.
  Replaced/reset work is removed from the queue, completed once with null, and
  any late decoded bitmap is recycled. Native extraction is not interrupted.
  Pause/closing positions are still sampled in codec-thread order before the
  timestamp is sent to the still decoder.
- A separate optional hook corrects the existing motion/AOD blur state before
  the native base palette callback runs. It is resolved by its diagnostic string,
  full no-argument void signature, and the setDozing call site. Unknown shapes
  keep native behavior. It changes no region, AOD capability or visibility gate.

## Validation and limits

The signed build is `3.0.0+live-player-smooth-preview`.
It is installed on the connected One UI 9 phone. Automatic root reload completed,
SystemUI retained PID 10544 on the follow-up check, and live video frames resumed
at 1080x1920 without a reported player or pre-palette-hook error.

- All 53 JVM suites pass.
- MediaClockHandoffProbe passes 526 checks, including a 120-frame changing
  viewport with stable texture dimensions, centered gap-free crop and preserved
  video proportions. A blocked still executor cannot block a codec-thread task;
  twenty replacement reads leave one queued task, and reset removes it.
- ClockBlurColorProbe passes 22 callback-scope checks.
- The 21 saved APK checks pass. Provider APKs with the diagnostic callback also
  verify the unique native setDozing(boolean) caller, including the 9.5 files.
  This is a DEX contract check, not visual playback validation on every version.

The user confirmed improved live-cover performance and that the clock flash is
gone. Entering AOD now produces one fade, with slow blur settling still reported.
They did not explicitly confirm crop correctness in the reply. The detached-view
probe does not measure rendered FPS or exercise every vendor codec.

## Remaining native fade

JADX source of CombinedBlurStrategy.animateBlurTransition confirms a 1000 ms
AccelerateDecelerateInterpolator animator that drives both blur-background alpha
and digit/weather alpha. Its log incorrectly says duration 300ms. The separate
ClockBlurManager.startBlurAnimation reveal is 300 ms. A roughly one-second
settling appearance therefore matches an existing native animation; this is not
a measured explanation of every millisecond before first visible blur. No native
animator duration or completion behavior was changed in this preview.
