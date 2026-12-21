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

## Native artwork frame after dark/pocket AOD return

Report: with fullscreen media left expanded, ambient display turns physically
off in low light or a pocket. When it returns to AOD, a black shape matching
Samsung's framed cover persists through song changes and disappears on wake.

Source inspection found incomplete ambient suppression. Normal fullscreen
collection holds `now_bar_media_album_art_circle_reveal` and
`now_bar_media_album_art_circle_ripple_parent` as complete views. Ambient
collection only hid image pixels. An off-state cleanup can release the normal
holds, and the ambient path failed to acquire them again. Reference 9.0
`MediaMaskingFrameLayout` inherits a dispatchDraw implementation which draws its
own shader before its children, so transparent child ImageViews do not suppress
that native output. The native AOD appearance method also re-enables/tints
`now_bar_media_expand_album_art_aod_mask` during ambient presentation.

Both paths now share the same named artwork-effect classification. Ambient
collection holds the shader containers, still traverses their children, and
suppresses artwork image backgrounds as well as pixels. Existing restoration
releases the holds and returns the native background when fullscreen ownership
ends. Resource names are stable identifiers; no obfuscated class or field name,
new native hook, sleep-policy override, or artificial collapse is introduced.

The original code failed an attached isolated fixture because ambient restart
left the native effect containers visible. `MediaCompactArtworkProbe` now passes
115 checks, including three suppression/cleanup cycles, native rebinds while
ambient, transparent rendered artwork pixels, unaffected controls, and restored
native alpha/backgrounds. This reproduces the ownership defect; confirmation of
the physical low-light sensor sequence still requires the user's device.

## Fullscreen Buds and Audio output presentation

Both native actions pass a SystemUI-owned view through
`PluginKeyguardStatusViewImpl.createFullNowBar` to
`FaceWidgetNotificationController.createFullScreenView(View)`. The shared AOD
overlay animates FaceWidgetMusicPage alpha to zero, which previously faded our
artwork too. Audio output's native Feature also anchors its geometry to the
regular cover tag, producing the framed width/top offset seen in the captured
page. Buds has no equivalent cover anchor but shares the music-page fade.

`MediaAuxiliaryPage` acquires presentation ownership only from an already
expanded, attached fullscreen artwork layer on the matching display. It ignores
only the native music-page alpha while the detail page owns that window;
unrelated ancestor fades still apply. The native Feature receives an unresolved
module tag and a null source rectangle before attachment. Samsung's anchor
callback cannot bind the regular cover again, so its native centered card sizing
and position apply. The first preview used the fullscreen artwork rectangle;
that incorrectly made the output card edge-to-edge because LayoutSpec uses its
source rectangle as the card width. No view is retagged or reparented. Its lockscreen origin,
audio routing, Buds controls, callbacks and native dismissal remain unchanged.
Modern and legacy artwork paths share this handling.

The lease ends on native detach or a declined/failed attachment. Its previous
tag/rectangle are restored only while it still owns the native anchor setting.
Feature/view/window references are weak, and an existing detail page cannot be
replaced by another pending request. Unsupported Feature fields fall back to
retaining artwork with native geometry. The hook is optional and checks the
named entry's exact void(View) signature.

Validation: the new attached window probe passes 17 ownership, alpha, anchor and
cleanup checks; existing media artwork and lyrics presentation probes pass 115
and 126 checks. The saved APK matrix passes all 21 supplied entries (six optional
inputs absent), including the new named entry check. Signed
`3.0.0+media-pages-preview` retained the cover correctly and the user confirmed
Buds looks correct. Audio output was too wide. Signed
`3.0.0+media-pages-preview2` uses the native unanchored layout; all three attached
probes still pass (258 checks). Its final native Audio output appearance remains
subject to the real-device visual check.
