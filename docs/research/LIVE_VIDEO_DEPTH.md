# Full-quality local video depth

Status: preview implementation, 2026-11-30. Local videos first; Samsung graphical/libGDX and other interactive renderers are not implemented by this path.

## Quality contract

- Static detection stays on the existing Object Capture implementation, including full-image retry, visible-detail retry/refinement, and installed-mask fallback. The original static scan body and detail function were compared directly against commit `a7dc1fa` and are unchanged.
- Video preparation uses that same SDK through `ObjectCaptureBackend`, retaining one detector session for the preparation pass. It does not load replacement JNI stubs, guess a native ABI, change model thresholds, or disable the SDK refiner.
- Each decoded video frame receives full-image detection/retry and a visible-detail refinement pass. The input has the same 4096-side / 4.5-million-pixel safety budget as static capture, rather than the old 512-pixel fast path.
- Cropped mattes retain every 8-bit alpha value and holes with lossless compression. Simplified polygon tracks are deliberately rejected by the new DRA3 format. The native clock-blur host still needs a binary clip path, derived on a worker; glyph erasing uses the soft alpha tile itself.

## Source and playback

`VideoDepthBaker` accepts readable local video paths exposed by the editor's named video/source APIs. The sequential MediaExtractor/MediaCodec pass stores actual presentation timestamps, including variable-rate videos. There is no keyframe-only retriever fallback, guessed constant-rate frame list, or partial-track success.

Codec selection tries compatible decoders until one configures and starts. Frames with unsupported image formats, unavailable planes, invalid timestamps, or HDR transfers fail visibly instead of silently degrading the matte. SDR YUV conversion respects the output standard, range, crop, rotation and plane strides/positions.

The existing serialized scan executor owns the detector, decoding and preparation. Video work temporarily lowers its scheduling priority and restores it afterward. Cancellation is checked before initialization, between detection/retry/detail passes, before encoding and before delivering queued results; it does not interrupt JNI or leave the scan queue waiting forever. Progress is shown in place of the still-image watchdog. Apply stays blocked until preparation completes.

The timeline is stored through the existing content-provider blob storage. Limits are 1800 frames, 15 seconds and 15 MiB compressed; exceeding a limit reports failure and asks for a shorter video. The limit never silently truncates a track or reduces mask quality/frame count.

`BuiltInVideoDepthSync` binds Samsung's named VideoEngine -> uniquely typed VideoController -> uniquely typed PlayerSession -> SemMediaPlayer ownership chain. It does not select whichever media player happened to start last. Releasing an unrelated fullscreen cover/player cannot clear the wallpaper session. Editor playback is observed separately in Dressroom.

Both clients select the appropriate timeline frame on VSync using the player's position, with a small phase estimator for coarse position updates and explicit seek/pause/resume handling. This is frame-rate mask playback, not per-display-frame inference. Exact visual synchronization and sustained cache throughput still need user-device validation.

Matte inflation and native blur-path construction run on a bounded decoder worker. Requests favor the latest timestamp, prefetch two subsequent frames and retain at most 24 MiB of decoded bitmap data. Eviction never manually recycles a published bitmap that a RenderNode may still reference. Video blobs have a separate bounded storage cache, avoiding repeated reads caused by the smaller still-mask cache.

`VideoDepthBlur` retains Samsung's original glyph-blur submission and reclips it as the video subject changes. It does not regenerate the entire clock glyph bitmap on each video frame. Unsupported framework clip APIs fall back to the existing blur refresh behavior. Widgets resubmit their existing blur clips when subject identity changes.

## Phone library inspection

Reference phone: SM-S948B, Android 17 / One UI 9.

- `/system/lib64/libdvs.camera.samsung.so`
- `/system/lib64/libfoundational_segmentation.camera.samsung.so`
- `/vendor/etc/saiv/image_understanding/db/dvs/dvs_segmenter_cnn.dlc`
- `/vendor/etc/saiv/image_understanding/db/dvs/dvs_od_cnn.dlc`
- `/vendor/etc/saiv/image_understanding/db/dvs/dis_refiner_cnn.dlc`

Its floating feature is `NPU,unifiedclipper,foundational_segmentation`. `dvs.info` reports detector v2.0.2, segmenter/refiner v2.0.1, SNPE 2.35. The native exports confirm image detection/segmentation/refinement entry points; this inspection did not establish a supported temporal tracking API. Keeping Samsung's matching SDK as the native owner avoids assuming that identical short JNI export names imply identical parameter ABIs across phones.

## Validation and remaining checks

- 34 JVM suites pass, including 48 new lossless-alpha, corruption/bounds, VFR/loop, pause and preview-reload checks.
- An isolated phone graphics probe passes real Canvas soft-alpha erasing, cropped/padded ALPHA_8 placement, subject holes, and SemBlurInfo clip-copy isolation.
- An isolated phone codec probe passes every frame and exact variable-rate timestamps through real encode/decode, baking and timeline storage. Its deterministic detector validates the plumbing; it does not establish Samsung detection quality on arbitrary videos.
- DEX inspection confirms the named engine/controller/session contracts in the available One UI 8.0, 8.5 and reference 9.0 SystemUI APKs. Live behavior on those older devices remains unverified.
- Full-quality Samsung detection on a user-selected video, editor movement, save/reopen, lockscreen/AOD sync, widget clipping and player return are the pending device checks.

During this investigation, preview version suffixes skipped automatic hooked-process reloads. The editor preview was installed and only Dressroom was closed; SystemUI and the wallpaper service were left running. As of 2026-12-14, all replacement installs use the same root reload path, including previews. Do not combine automatic post-install reloads with a second manual restart cycle.

## Trim guard and cancellation follow-up

Files of exactly 15 seconds or less prepare normally. A strictly longer video waits for trimming. The guard reads the actual file's video-stream duration before detector initialization or decoder creation, and validates it again when preparing frames. Unknown or still-being-written metadata also pauses preparation.

JADX 3.0.10.38 confirms that EditorData's Video_Editing field is restored from saved instance state, while a live trim updates the preview controller's current path in its reinitialization method. The resolver therefore reads that controller field using the exact reinitialization log anchor, a single String parameter, void return and unique String field write. No obfuscated identifier is used at runtime. The signature was independently verified in the local 8.0, 8.5 and 9.0 Dressroom APKs.

A small editor-only file-identity watcher notices a new output path or an in-place replacement. Identical files do not enqueue repeated preparation. A stored source stamp prevents a mask track for an old trim from being restored after the file changes.

When both clock and widget depth are off, queued work is invalidated, the watcher stops, preview tracks/decoded caches and draft track metadata are cleared, and stale progress/results cannot reactivate depth. A native call already in progress may finish; no subsequent retry, detail pass or frame starts. This avoids interrupting JNI. Previously saved assets used by other profiles are not deleted.

The isolated Android codec probe also verifies that an over-15-second file waits before detector initialization, that cancellation after the first capture skips all remaining passes, and that decoding can restart afterward with resources released. The normal short-video VFR case continues to pass.

## Completed preparation reuse and allocation reduction (2026-12-02)

The saved-profile restoration path already reuses a saved video track. A separate bounded
cache now also reuses successful preparations after an unsaved draft is closed or depth is
turned off. It lives in Dressroom's cache directory, targets a 45 MiB/four-entry limit, and
stores only complete, validated DRA3 tracks with a SHA-256 payload checksum. Writes use a
same-directory temporary file and atomic replacement; cancellation/failure removes that
temporary file. Cache I/O/permission failures fall back to ordinary detection.

The key hashes the entire input file plus the detail viewport, an explicit preparation revision,
the firmware fingerprint and installed Dressroom APK identity. Identical Samsung copies can
reuse a track; a changed trim, viewport or backend cannot. File size/mtime alone is not the
cache identity. The existing actual-file 15-second guard runs before cache lookup or detector
initialization. Explicit Detect wallpaper subject again bypasses the cache and refreshes it
only after a successful complete bake. Completed cache entries are independent of saved masks
and remain reusable when current draft depth is cancelled; incomplete work never becomes one.

First preparations still decode sequentially and run the same full-image/retry/detail detection
for every source frame. No frame skipping, lower-resolution inference or interpolation was
introduced. The bake now reuses its detail bitmap/Canvas/Paint/matrices and packing row/alpha
buffers instead of allocating them per frame. Crops, mapping, soft alpha and compression stay
the same. An explicit alpha length keeps unused capacity from leaking into compressed mattes.

Preparation reports cache-check/restore, detection and save stages. Frame progress updates at
four-frame intervals. Clock Advanced shows a Cancel action while a request is queued/running;
it disables the current screen's clock/widget depth drafts using the existing cleanup path,
preserving wallpaper identity and user-owned stretch. Generation checks discard queued/stale
results. A JNI call already in progress may finish normally; it is never interrupted.

Validation: 38 JVM suites passed, including content-based keys despite unchanged file
size/timestamp, viewport/backend separation, round-trip reuse, corrupt-entry rejection,
atomic replacement, cancellation/temp cleanup, cache budgets and packing-capacity tails.
VideoDepthCodecProbe now runs in the isolated Activity with the videoPreparation extra.
On the connected S26 Ultra it passed actual codec VFR/every-frame/soft-alpha checks, verified
one shared detail bitmap across frames, cancellation/restart, the over-15-second guard before
detector initialization, cached restoration without decoding/detection, and explicit fresh
cache bypass. Its deterministic detector tests plumbing, not Samsung model quality or a
measured speedup for arbitrary user videos. Test files/cache belong to the isolated app and
are removed with it; no wallpaper or saved module settings are changed.

Deployment: 3.0.1-video-preparation-preview1 (30001029) installed on the connected S26 Ultra;
Dressroom/SystemUI reloaded once. The publisher was not restarted and no wallpaper was applied.
The probe app was removed. Actual Samsung inference speed and the Cancel action's visual
presentation on a user-selected video remain user checks, separate from the isolated results.
