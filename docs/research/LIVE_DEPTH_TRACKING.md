# Live depth tracking

## 2026-11-29 optimization and interactive-wallpaper pass

The runtime fallback tracks the rendered wallpaper, including Samsung touch and
parallax movement. It does not assume that an interactive wallpaper is a video,
and does not need a seekable file or a baked playback timeline. Baked video
tracks retain priority and do not start runtime NPU inference.

### Capture and inference

`WallpaperFrameCapture` resolves Samsung's named
`IWindowManager.takeScreenshotToTargetWindow(int, int, boolean, Rect, int, int,
boolean, boolean)` contract. It includes only the wallpaper window (type 2013),
respects capture policy and requests a 512-pixel maximum long edge. The connected
1440 by 3120 phone returns 236 by 512 directly, about 37 times fewer pixels than
the old full-resolution readback. The old no-argument `screenshotWallpaper`
fallback is restricted to display 0; it cannot capture another display by
accident. A bound built-in video session remains the final fallback.

The worker no longer rescales or copies an already suitable software frame.
DVS reuses the alpha-conversion scratch array, clearing transparent pixels so
old subjects cannot remain in subsequent masks. Published bitmaps are never
recycled while rendering or the bounded cache might still reference them.

### Scheduling and lifecycle

- UI visibility, settings, screen and display checks run on the main thread.
  Capture, inference, contour generation and detector teardown run on the worker.
  None holds the controller monitor across Binder or native calls.
  Clock draw hooks no longer wake the tracker on every rendered frame.
- Source requests include screen, wallpaper identity, viewport and lifecycle
  revision. Pending results are coalesced, checked against the current request
  and rejected after a screen/source change or suspension.
- The active physical screen is selected directly. An inactive fold screen is
  never substituted just because it has a dynamic profile.
- A 32 by 32 sample detects local changes that the old whole-frame average missed.
  Cache hits require matching samples and dimensions, not just a perceptual hash.
  The cache holds at most 15 masks.
- Stationary capture backs off to 250ms. The optional named keyguard touch hook
  briefly increases sampling during a touch and its trailing animation. Ordinary
  sensor/parallax animation is still sampled when that optional hook is absent.
- Failed subject detection retries even if the frame subsequently stays still.
  Three consecutive empty detections remove the stale cut; later retries can
  restore it. Individual capture/inference failures do not kill the worker.
- Screen-off, doze and media suspension stop inference; inactive sessions release
  their native detector after 15 seconds. Old GIF/video visibility callbacks are
  advisory and cannot suppress a newly active external interactive wallpaper.

### Native layer findings and scope

The phone's Samsung wallpaper APK was inspected locally with the same string
contracts used by `WallpaperMotionBinding`. Semantic aliases for this input:

| Original symbol | Meaning established by the draw contract |
| --- | --- |
| `f3.a.b(SurfaceHolder)` | LayeredEngine.drawRenderNodes |
| `f3.a.a(Canvas)` | LayeredEngine.drawCanvas |
| `i3.c.a(Canvas)` | BitmapRenderNode.draw |
| `i3.c.c()` | BitmapRenderNode.configureBounds |

Its bitmap node draws the current drawable with native bounds, alpha and scale.
A drawable node is not a universal transparent foreground-subject layer. This
pass therefore keeps the existing native transform observation and uses rendered
wallpaper capture for interactive depth. It does not insert a duplicate wallpaper
layer above SystemUI or claim exact alpha for every particle/effect. A renderer
that exposes an independent foreground and transform could bypass segmentation
in a future provider-specific path.

No native DVS ABI, model selection or detector thresholds were changed. Devices
still need compatible readable native libraries/models, and protected/noncapturable
wallpapers retain the saved initial matte rather than capturing SystemUI content.

The editor's initial scan previously used only Object Capture, even when runtime
DVS could detect the same interactive wallpaper. After that SDK returns an empty
result and releases its owned sessions, the editor now tries one scaled DVS scan.
Its mask is mapped back to the original capture dimensions, and the input remains
owned by the caller. This also helps still-image SDK misses without replacing a
successful SDK mask or overlapping two native detector sessions.

### Validation

The same capture signature exists in the supplied Android 16 / One UI 8.0 and
Android 17 / One UI 9 frameworks. The named optional touch contract exists in the
supplied 8.0 phone, 8.5 tablet and reference 9.0 SystemUI APKs. This establishes
binding compatibility, not visual certification of every wallpaper/firmware.

`LiveDepthFramesTest` covers localized motion, noise, cache hash collisions,
rotation, source/display identity and timing budgets. `LiveDepthCaptureProbe`
is a manual isolated-phone check for actual wallpaper capture, software-frame
ownership and reusable alpha buffers. Its optional `infer` argument performs
two DVS detections and releases the session without installing hooks or changing
saved settings. It requires a visible capturable wallpaper and is deliberately
not added to the unattended Android suite.

On the connected One UI 9 S26 Ultra, the isolated probe passed all eight capture,
ownership and alpha-scratch checks. It captured 236 by 512 in 6ms; DVS found a
subject on both cold and warm calls (517ms including initialization, then 42ms).
The widget media-return and depth-clipping probes also passed eight and 19 checks.
These timings are individual samples, not a comparative animation benchmark.

The signed 2.0.6-live-depth-preview build passed 34 JVM suites, including 20 new
sampling/lifecycle checks. The current tree passes all 35 JVM suites, layout,
translation and repository checks. The preview is installed on the connected
phone and SystemUI was reloaded; visual interactive-depth confirmation is
pending.
