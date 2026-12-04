# Compact media artwork and collapse ownership

## Native One UI 9 path

JADX MCP inspection used the reference AOD 8.9.66.1. The native media card has
separate `album_art` and `prev_album_art` ImageViews inside `album_art_container`.
Its compact binder loads `NowBarItem.getCardIcon()` and writes the previous and
current images. The expanded page has a different artwork bitmap/holder.

Xrefs show the compact binder called from the media card's content application.
Collapse moves the compact container into the expanded-root ViewGroupOverlay;
cleanup restores its scale, translation and outline, removes the overlay child,
and reparents the container into the normal card. Replacing the whole container
would interfere with native input, masking and spring ownership.

Four further semantic aliases were applied in the reference JADX project:

| Original analysis coordinate | Alias |
| --- | --- |
| `NowBarMediaCardView.m15915l0` / `l0(NowBarItem,boolean):void` | `bindCompactAlbumArtwork` |
| `NowBarMediaCardView.mo15844a` / `a():void` | `applyMediaCardContent` |
| `NowBarMediaCardView.f41126n1` / `n1` | `compactAlbumArtwork` |
| `NowBarMediaCardView.f41134v1` / `v1` | `previousCompactAlbumArtwork` |

These are analysis coordinates only. Runtime resolves the binder on the named
media-card type by its exact `(NowBarItem, boolean):void` signature, `card icon is
null` anchor, native icon getter and two ImageView drawable writes. Ambiguity or
body drift disables this optional binding. New runtime code has no obfuscated
class, method or field lookup.

## Module handoff

MediaCompactArtwork updates the existing native ImageView after its binder.
It uses the mod's existing artwork cache, matching session metadata and the
expanded bitmap when its recorded track matches. No new network request or
decode is started to improve static thumbnails. The highest usable resolution
survives same-track native rebinding; native shape, alpha, shader and touch
handling remain native-owned.

Near collapse completion, the live controller takes one bounded TextureView
snapshot (384 px maximum side, preserving decoded aspect ratio) and retains an
immutable copy for the compact handoff. It prefers that exact displayed frame
over older sampled frames. If readback is unavailable, the saved closing frame,
CPU sample or ambient/frozen frame supplies the immediate image. This includes
the GPU-blur path, which deliberately does not maintain a CPU lastVideoFrame.

A usable immediate frame is kept without a later decode changing its timestamp.
Only a completely missing frame falls back to a worker decode at the closing
position, using the existing 1440-side limit. Position is sampled on the player
worker before queued teardown, before a UI reset can zero resumePositionMs.
There is no MediaPlayer Binder call or full-resolution TextureView readback on
the display thread. The same handoff runs before ambient-collapse teardown.

Frame tickets are tied to the exact card state, track/media identity and request
generation. The controller also verifies its active asset belongs to the current
track. A new song, replaced owner, detached card or newer ticket rejects a late
result. Borrowed static bitmaps are not recycled; mutable sampler buffers are
copied before retention. Cleanup restores only an image still owned by the module.

## Controls overlap

The existing foreground return layer explicitly excluded the controls rectangle.
That made the moving cover appear behind the controls where they intersected.
It now includes the intersection of the actual native moving artwork bounds and
the controls host, alongside the existing pill/title bridge. Only artwork pixels
are lifted: the fullscreen interpolation and controls blur are not promoted above
the UI. This retains the native spring geometry and limits the extra draw region.

## Compatibility and validation

The compact binder hook is Android 17 / One UI 9+ only. The 8.x implementation is
unchanged. The offline matrix validates its new body contract on 9.0 AOD/Clock
Style and the supplied 9.5 AOD beta. All 20 corpus entries pass with the supplied
9.5 APKs; no optional entries are skipped in this run. Some 8.5 binders also match,
but matching alone does not enable this feature on Android 16.

MediaCompactArtworkProbe checks real attached ImageView ownership, resolution,
same-track rebinding, immutable fallback copies, late results, metadata races and
native-writer cleanup. MediaReturnProbe checks the real Canvas bridge over
controls, including the interval before the artwork reaches the pill and the
uncovered region outside its bounds. MediaContractsTest rejects binder drift.
These tests do not establish native compositor/animation parity; visual follow-up
is still needed with static and live artwork, song changes and doze collapse.

Final local validation: all 46 JVM suites and 45 Android suites passed. The new
compact-image Activity passed 14 checks and MediaReturnProbe passed 80. The APK
matrix passed 20 entries, including the supplied matching-hash 9.5 beta APKs.
Source hygiene, reflection inventory, layout and shim architecture checks passed.
Signed preview 3.0.1-compact-artwork-preview1 (30001042) was installed; only
SystemUI was explicitly reloaded. Visual validation is deferred until the user
can test it.

Preview 2 addresses the user's occasional delayed-frame report: the first preview
decoded a new full-resolution frame after every close, and its immediate fallback
ignored closingFrame. The GPU path could therefore show static art until decoding
finished. The bounded final snapshot and closing-frame fallback remove that
dependency when any displayed frame is available. The frame-selection and image
ownership Activity additionally checks GPU fallback, recycled captures and release
of the one-shot readback after copying.

Preview 2 validation: MediaCompactArtworkProbe passed 20 checks; MediaReturnProbe
80; MediaPerformanceProbe 139; MediaClockHandoffProbe 42. The two affected JVM
suites passed (MediaContractsTest 180, LiveCoverContractsTest 107). Build, inventory
and layout checks passed. The private binder contract is unchanged from the
20-entry matrix run above. Signed preview 3.0.1-compact-artwork-preview2
(30001043) was installed with a SystemUI-only reload. User visual timing remains
to be checked; these tests do not measure TextureView readback latency.
