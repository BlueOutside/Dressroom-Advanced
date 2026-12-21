# Now Bar blur editor preview

The Blur page includes a compact wallpaper strip and a generic pill beside the
Now Bar controls. Native pill geometry and the unmodified SemBlurInfo appearance
are observed from existing submissions on the awake lockscreen. Settling,
visibility, scale, size and normalized-bounds checks exclude expanded cards,
rear stack layers and most transition states. Observations are deduplicated and
sent to the module provider on a worker; no IPC runs in the blur hook. Only
SystemUI/AOD/Clock Style UIDs can report a native observation.

Geometry is split by fold screen and orientation. The editor rejects a different
display aspect ratio and shows a waiting state until a native pill was observed.
This respects Samsung's sensor clearance, resource overlays and display sizes
without an optical-fingerprint model list or an obfuscated runtime binding.

The wallpaper strip replays only the preview wallpaper's RenderNode, with its
parent transform mapped into the native pill's normalized vertical band. It does
not capture the editor window or stretch a full-screen screenshot. Samsung's
canvas image filter samples the same mapped wallpaper behind the pill; radius scales with the strip and the
same runtime appearance function applies saturation, brightness, contrast and
tint. Slider changes update the preview draft immediately. The native preset is
used when customization is off.

The preview adds no lockscreen view, gestures or actions. Hidden pages clear
their blur and detached pages remove observers and discard pending UI responses.
The first preview used window blur and did not update correctly in Dressroom.
The revised preview uses the existing editor GPU canvas-blur hook, with its own
mapped source and a separate native tint overlay. It is shown only when the
runtime window-blur controls and editor canvas filter are supported. Surface-only wallpapers
which cannot be replayed as a wallpaper display list show an unavailable state
instead of a misleading window capture. Static source changes invalidate the
strip; TextureView frames also invalidate while the preview is visible.

Validation: 16 attached geometry, screen/orientation storage and crop checks;
six platform SemBlurInfo baseline/custom appearance checks; the existing blur
appearance probe passes 95 checks. Platform reflection checks run through the
existing exempt app_process harness, separately from the attached Activity.
The attached GPU probe also verifies existing editor transforms, the explicit
pill mapping, source movement, changed wallpaper frames and depth holes using
rendered pixels. Its ImageReader waits for frame delivery on a separate handler.
On the reference One UI 9 phone, the user confirmed the wallpaper alignment in
preview 1 and live slider updates in `3.0.0+nowbar-blur-preview2`.
