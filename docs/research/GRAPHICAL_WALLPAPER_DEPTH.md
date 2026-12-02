# Samsung graphical wallpaper depth investigation

Initial asset/renderer investigation: 2026-11-30. That pass was read-only. The implementation and validation follow-up below records the subsequent graphical-depth preview separately.

## Verified inputs

Download route: Dressroom 3.0.10.38 / Android 17. Renderer pass: connected JADX on SpriteWallpaper 2.8.78.0 (`com.samsung.android.wallpaper.live`, target SDK 36). The phone's SpriteWallpaper APK matches the local renderer reference byte-for-byte, SHA-256 `e782e155bfa61896c85b9c8dbf3f3d32c0e6f8440d63a2ab7de80759ca989d91`. Its target SDK does not identify the phone's running One UI version.

The engine is `com.samsung.android.wallpaper.live.graphical.GraphicalWallpaperService`, using libGDX ModelInstance/ModelBatch, with Bullet physics available for physical actors. The mesh data is already present; subject detection should not be necessary for the inspected foreground geometry. This is a proposed native depth path, not a measured runtime implementation.

Installed source ZIPs were copied read-only from Dressroom's private downloads directory into the ignored `.build/graphical-depth-review` workspace:

| Pack | Content version | ZIP SHA-256 | Foreground geometry |
|---|---|---|---|
| com.samsung.android.wallpaper.content.basketball85 | 26.01.13 | ab735ba007f4d90de0af4092f984d8b234d5027b0f97f29aa8cc977a26b889b2 | One physical actor, 7,000 triangles |
| com.samsung.android.wallpaper.content.cloud85 | 26.01.13 | 9f2446502e0227d8598c3ef761ab8dc17d7f3238937ffabaf900a88572f333d4 | Three oscillatory actors, 48,454 triangles total |
| com.samsung.android.wallpaper.content.building85 | 26.01.13 | 2ae3fa1e0fb1d8b6df10a5d70d4a9542a9da3b5872c536f1c3df7d1e02eab49b | Two tilt-driven actors, 48 triangles total |
| com.samsung.android.wallpaper.content.stairs85 | 26.01.13 | 3bf17bd13cf37a3e15dab8220727db026cdfa0ab0584e4adeea2fa32521a29cb | Two tilt-driven actors, 228 triangles total |
| com.samsung.android.wallpaper.content.geometry85 | 26.01.13 | f56c84fcc2fa45ccd407a0d5e006687c905ad550bb1c404b5b7c92ea80749cec | Nine child actors, 288 triangles total; camera tilt too |
| com.samsung.android.wallpaper.content.tennis85 | 26.01.13 | b7f3a308e0558fb231f116795b857cd610ea05a4a640d993a40942418969b76a | One physical actor, 5,120 triangles |
| com.samsung.android.wallpaper.content.pool85 | 26.01.13 | d84f0239480532bba84e598974a63ece1246ed0c791e66e5287957ff8ae899d4 | Physical ball, 3,968 triangles; separate water shader and collider |
| com.samsung.android.wallpaper.content.gate85 | 26.01.13 | 810aea127d028a7f7a34649a406e6d4d5a509ec60bdb8093371a5c88adbd6883 | Four tilt targets, 300 triangles total; camera tilt too |

All seven ZIPs contain wallpaper.xml, a models/*.g3dj model and supporting image assets. Pool additionally contains vertex/fragment shaders. They are content packs, not APKs. Their configurations include phone and flipCover variants; the latter does not imply module support for a Flip cover screen. The package-name suffix is not evidence of the running One UI version.

## Download route in Dressroom

Traced with JADX sources and caller xrefs:

1. WallpaperData.DownloadInfo supplies content package ID, content version, name and preload status.
2. The library layer turns that into a library download request.
3. GalaxyStoreWallpaperDownloadManager obtains the normal app access token where applicable and uses GalaxyStoreWallpaperApi.
4. Retrofit base URL: `https://vas.samsungapps.com/`.
5. `stub/stubUpdateCheck.as` checks content compatibility/version. `stub/stubDownload.as` returns download metadata; the API has both authenticated-header and ordinary variants.
6. WallpaperContentDownloadResponse.downloadUrl is passed to the streaming GET. The ZIP is subsequently handled through the downloaded-content storage/manifest pipeline.

Requests include app/caller/version/model/SDK/One UI/region parameters. The download URL is obtained from the response, rather than a fixed content URL embedded in the graphical XML. No account credentials or tokens were collected, and no external download was necessary because all seven packs were already downloaded on the phone.

## What the actual assets establish

Basketball:

- The XML explicitly associates a mass-0.1 sphere body with the ball.
- The court is a separate mass-zero ground node: 200 triangles.
- The ball declares a separate shadow node, whose mesh has 6,952 triangles and opacity 0.25. It must not be mistaken for foreground coverage.
- The ball uses two untextured diffuse materials. The court's large RGB texture is not a subject mask.
- Phone camera is perspective, FOV 10.27; the flipCover configuration differs. Use the actual runtime camera, not reconstructed screen-size guesses.
- On entry to AOD, the ball and its shadow animate alpha to zero over 0.6 seconds. A geometry-only cut that ignores opacity would leave an invisible ball-shaped hole.

Cloud:

- Three configured nodes are marked oscillatory, with no rigid bodies. A positive-physics-mass selector would miss every foreground cloud.
- The three opaque RGB foreground textures belong to actual triangle meshes, not a single rectangular overlay.
- The model includes an additional 200-triangle background, which is not listed among those oscillatory foreground nodes.
- The camera is orthographic. Phone orthographicScale is 2.05; flipCover uses a different value and position.
- The background texture is RGBA with measured alpha range 16..255. Simply treating all textured model parts as foreground would be incorrect.
- AOD/lock/home effects and touch effects change transforms. Idle oscillation is another source of motion beyond user touch.

Building and Stairs:

- Both explicitly identify a separate 200-triangle Background node.
- Building rotates Cube_Back and Cube_Front around the origin on Y by up to 20 degrees, using tilt input [-70, 70]. Stairs rotates Cube_Yellow and Cube_Stair up to 15 degrees for the same input range.
- They have no positive-mass actors. The configured tilt targets supply the foreground candidates.

Geometry:

- Main_Cube is a parent with no mesh parts. Its nine child nodes carry all 288 triangles. A top-level-only mesh walk would find no geometry.
- Tilt input [-40, 40] changes both the camera and individual nodes. The camera rotation uses pivot (0, 0, 43.140913), with endpoint rotations (20, +/-20, 0).
- A mask using the initial camera would drift even if every object's position were tracked correctly. Parent/world transforms must also be included.

Tennis:

- Same physics family as Basketball, but its own 5,120-triangle ball mesh and camera near/far planes (1500/2500).
- Ground and the separate 6,952-triangle shadow remain exclusions. Ball/shadow AOD alpha fades still need to be honored.

Pool:

- Ball is a mass-0.8 sphere; Cube is a separate static box/collider. The 504-triangle top_water plane has the custom Mat_Top_Water shader, also declared in transparentMaterials.
- The inspected vertex shader applies ordinary world/projection transforms, with no vertex deformation. Fragment effects include grid, touch ripples, animated pulses and a ball shadow.
- Its final output is `vec4(final, 1.0)`: ripple alpha affects RGB blending, not final fragment alpha. Copying that alpha would mark the whole water plane as subject.
- Classify materials/parts separately. The water shader does not automatically make the ball's mesh unusable, but native depth testing against water/pool surfaces must be retained so the cut cannot pass through an occluding surface. The correct foreground selection for those surfaces still needs visual validation.

No skeletal animations or BLENDWEIGHT attributes were found in any of these seven packs. That does not establish support for arbitrary future packs.

## Tilt input and final pose

Confirmed by the native sampler, its caller xrefs and the renderer's queued tilt update:

- The inspected tilt path reads libGDX accelerometer X/Y/Z, compensates for landscape orientation and display rotation, then derives pitch/roll. It is not a raw gyroscope stream.
- An initial low-pass filter uses clamped frame delta. The caller subtracts a calibrated baseline, applies a configurable deadzone (default 4 degrees), a 10-sample window and another exponential filter (default time constant 0.3 seconds).
- The resulting value drives configured camera/node targets. Baseline/filter resets also occur during lifecycle updates.
- Tilt work is posted through Gdx.app.postRunnable. A separate raw sensor listener would not reproduce the same filtered pose or timing. Capture the completed native frame's camera and transforms instead of predicting them.

## Renderer and editor ownership

The matching renderer's frame sequence is:

1. Apply native frame pacing; render() can return before drawing anything.
2. Update tween state, camera and physics.
3. Recalculate ModelInstance transforms.
4. Update special-shader state, separate shadows and off-camera behavior.
5. ModelBatch.begin(actualCamera), render(modelInstance, environment), end().

Sampling at a completed native ModelBatch pass is preferable to treating every render() invocation as a new rendered frame. The current model/node transforms and material state are authoritative. Cached rest-pose vertices and Bullet collision bounds alone are insufficient.

GraphicalRendererRouter forwards rendering to its current activeRenderer and maintains renderersByWhich. Caller xrefs for setActiveRenderer include engine surface creation, visibility, reapply and dispatchRendererUpdated. A capture must be tied to the actual active source/engine and surface, not a process-wide first model. The large dispatchRendererUpdated method has visibly inconsistent JADX branches; its precise folded/keyguard selection must be checked against bytecode before reimplementing that policy. Following the existing router avoids duplicating it.

The model parser explicitly exposes backgroundNode and transparentMaterials. Its loader copies both to native model settings. These are configuration contracts to inspect, not a promise that every named transparent material emits translucent fragments (Pool demonstrates the distinction).

The common node wrapper preserves per-mesh diffuse color and alpha from ColorAttribute.Diffuse. Coverage must honor current material alpha, node-part enablement, texture alpha and clipping/culling. The actual runtime material state is required even if the asset's initial material is opaque.

GraphicalShader.render is not a side-effect-free drawing helper: it consumes externalDeltaOnce, advances time, increments the frame counter, updates jitter/shadows and applies uniforms before drawing. Calling it again to obtain a mask would advance some effects twice. A custom shader requires a separate compatible mask strategy or an unsupported result, not a silent rest-pose approximation.

Dressroom uses IGraphicalCallback.onEditorInterfaceReady to receive the engine interface. The callback bundle exposes callbackBinder through the existing SDK. onModelRenderFinished marks the initial frame ready and then returns early on subsequent calls; it is not a continuous frame stream. Binding depth to that readiness callback would yield a frozen cut.

The native onSave request belongs to Samsung's ordinary Apply flow. It must not be reused to discover/capture depth frames. Editor preview transport must also remain distinct from runtime wallpaper-engine transport.

## Implementation direction

The next isolated prototype should produce foreground coverage from the native rendered pose, before connecting it to editor or lockscreen settings:

- Resolve native owners using log/body/type signatures and named libGDX contracts, not hardcoded obfuscated names.
- Select actors using the active form-factor configuration: physical, oscillatory and explicit tilt targets, while excluding declared backgrounds, shadows and ground. Traverse children and classify shader surfaces/static colliders separately; candidates are not an automatic supported-mask result.
- Preserve the current camera, viewport, parent/model/node matrices, opacity, depth testing and culling at the rendered-frame boundary. Copy static geometry once, not every frame. Preserve excluded occluders where needed for correct visibility.
- Evaluate an offscreen alpha-only GPU pass for supported opaque geometry. Measure synchronization/readback cost before selecting a transfer format. Full-screen synchronous glReadPixels every frame would risk stalling the renderer.
- Publish timestamped coverage through a bounded, latest-frame transport with no accumulating queue. Validate editor readiness, source identity, display changes, AOD fades and teardown independently.
- Reject unsupported deformation, skinning, alpha-texture or shader contracts rather than claiming exact coverage.

These were the research constraints before implementation. See the preview follow-up below for what has now been implemented and checked.

## Reusable asset inspection

Run the read-only inspector on content ZIPs already obtained from the phone or the normal download flow:

```powershell
python scripts/inspect-graphical-wallpaper.py path/to/pack.zip path/to/other-pack.zip
```

It reads archives without installing or extracting them, tolerates libGDX's trailing JSON commas, and walks model children. Reports include camera/form-factor contracts, effect targets and states, model parts/materials, per-form-factor physics/oscillation/tilt candidates, background/ground/shadow exclusions, alpha-channel metadata and shader/skinning indicators. PNG header metadata alone does not establish actual transparency. It does not generate or apply a depth mask.

Validation for the asset pass: all seven downloaded packs parsed successfully; node counts and effect families were checked against their XML/model files, and Pool's shaders were inspected separately.

## Native graphical-depth preview (2026-12-01)

`3.0.1-graphical-depth-preview1` adds a separate mesh path for these seven version-26.01.13 packs. Static-photo detection and the full-quality local-video bake remain separate. Graphical depth does not initialize Object Capture or an NPU detector.

- GraphicalDepthPublisher resolves the renderer from the `create scene = ` body anchor, then the model, ModelInstance, own ModelBatch getter and engine renderer by unique typed contracts. It scopes capture to that renderer's actual batch. No R8 class/member name is a runtime key.
- GraphicalDepthScene reads the installed wallpaper.xml and selects the active form-factor semantics. Scene actors, child-node transforms, native camera matrices and material opacity come from the already-populated native renderables. Unclassified actors, skinning, foreground alpha textures, future content versions and non-GLES3 contexts are rejected rather than approximated.
- GraphicalDepthGpu makes one coverage-only FBO pass using libGDX's original meshes and renderable world matrices. It respects depth/cull attributes and shader defaults; excluded depth-writing surfaces may still occlude the subject. It never invokes GraphicalShader.render, advances physics, duplicates sensor input or calls Samsung's save interface.
- Coverage is read at the native viewport resolution into bounded shared memory. The initial prototype uses synchronous glReadPixels on the owning GL thread, capped at approximately 60 captures/second; it is not asynchronous GPU readback. A heartbeat stops repeated captures when there is no consumer and idle render callbacks release the extra FBO/shader resources.
- GraphicalDepthPacket uses a seqlock: incomplete frames cannot replace the last complete mask. GraphicalDepthClient copies alpha, flips GL's Y axis, crops the tile and traces its native blur outline on one background worker. Identical frames reuse the decoded mask. No backlog of per-frame tasks or PNG compression runs on the display thread. The initial profile PNG is prepared on that worker too.
- The provider brokers descriptors only, separately from settings commits. Publishing is restricted to the wallpaper app; reading uses the existing module reader allowlist. Channels are bounded, tied to publisher Binder death, and selected by content package, preview/runtime state, screen and runtime wallpaper ID. Replacing a channel invalidates the old reader; preview frames cannot be substituted for runtime frames.
- Profiles persist `depthGraphicalSource` plus the ordinary initial mask. Reopening subscribes to the current native scene rather than using that saved mask as a permanent cut. Native AOD alpha-zero frames clear coverage. Clock and widget dynamic clipping reuse the existing video-frame/SemBlurInfo reclip path; they do not regenerate glyph blur every frame.
- Turning depth off, replacing the source, losing the preview, disposing the renderer or rejecting a capture tears down/substitutes the appropriate channel. Settled AOD uses a slower consumer poll after the transition. No wallpaper/profile Apply operation is performed by the capture code.

Validation:

- 35 JVM suites passed, including frame-size bounds, heartbeat expiry/wraparound and concurrent torn-frame rejection in GraphicalDepthPacketTest.
- An isolated test APK on the S26 Ultra loaded the phone's real SpriteWallpaper/libGDX and all seven downloaded mesh packs in its own EGL3 context. All seven passed nonempty coverage, opacity-zero clearing and GL-state restoration. Geometry also passed a camera-change check. Basketball/Tennis tests move the initially off-camera ball into a visible test pose; they do not simulate the native physics timeline.
- At 1440x3120, four warmed coverage passes per pack averaged 2.7–4.8 ms, with a highest observed sample of 6.2 ms. This includes the coverage pass and readback only, for the isolated poses; it is not end-to-end latency, animation smoothness, battery or a comparison against unmodified Samsung rendering.
- The temporary test APK never binds an actual wallpaper engine, writes profiles or applies wallpapers. End-to-end editor/Apply/lockscreen movement and lifecycle verification are recorded separately after loading the preview; GPU-probe success alone does not establish those behaviors.


## Live transport and the eighth pack (2026-12-01)

The screenshot's left pack is Gate; the right pack is Geometry, already in the original seven. Gate 26.01.13 was copied read-only from the phone's downloaded ZIP. Its four Object_01..04 meshes contain 242/8/10/40 triangles, with camera and node tilt, no skinning and no custom shader. Gate is now included in the audited source/name contracts. This does not claim support for future pack revisions.

Follow-up fixes and observations:

- Preview 2 canonicalized Samsung's `content.<family>.zip` preview-cache directory to the content package in both producer and broker. A specific `/graphical-depth` URI grant establishes provider-package visibility for SpriteWallpaper, whose manifest cannot query the module. Existing publisher/reader UID checks still apply to every call.
- Preview 3 accepted the exact current graphical seed in `editorMask`; previously its photo-only LiveSubject requirement discarded a valid graphical result before clipping was attached.
- Preview 4 replaced a long direct-buffer scan with an atomic reader pin, bulk copy and immediate unpin. Contour extraction uses private bytes after releasing shared memory. The GPU writer skips a pinned buffer rather than waiting. The user confirmed live movement improved, but requested smoother tracking.
- Preview 5 follows display Choreographer callbacks and captures each actual native ModelBatch pass, removing the module's 16 ms cap. Samsung's own renderer can still pace or pause its frames; this change does not invent poses between native renders.
- Preview 5 also conservatively projects each foreground part's local bounds with the actual world/camera matrices, pads two pixels, unions/clamps the regions and uses scissored full-resolution coverage/readback. Near-plane intersections fall back to the full viewport. Offscreen/alpha-zero subjects publish empty regions. Tile origins are included in duplicate-frame detection, so an identical-shaped subject moving on screen is not frozen by the cache.
- Packet protocol GDP3 adds tile origin/size to the full viewport dimensions. Consumers add that origin back into bitmap bounds and native Region paths. The producer writes GDP3. The current reader also accepts GDP2 full-frame publishers so an older still-hooked process cannot strand detection during an update.
- The user reported native readiness failing on preview 5. Preview 6/7 exposed the cause: the existing wallpaper process was still publishing GDP2 while the newly loaded editor expected GDP3. A controlled publisher reload restored GDP3; the editor then reported Native graphical subject ready and its depth switch was checked/enabled. Preview 8 accepts GDP2 as a full-viewport tile as well as GDP3 cropped tiles, retaining pin/size validation and rejecting other formats. Temporary query/header logging was removed; rate-limited read failures remain. Visual smoothness and actual Apply durability still require user checks.

Validation after the region optimization:

- 36 JVM suites pass, including projection/rotation/near-plane/offscreen bounds and cropped/empty packet metadata.
- An isolated EGL3 test APK loaded all eight real packs. Region alpha matched a full-viewport pass pixel for pixel in each test pose. All eight passed alpha-zero clearing and GL-state restoration; Geometry also passed camera movement.
- Four warmed region captures per pack at a 1440x3120 coordinate resolution averaged approximately 0.58–1.28 ms, with a highest observed sample of 1.52 ms. These isolated poses have different occupied areas, sometimes much smaller than the on-screen animation. These numbers measure coverage/readback only, not full depth latency or guaranteed phone refresh-rate performance.
- The temporary probe APK was removed after testing. No Apply, wallpaper save or profile mutation was performed. The active saved wallpaper remained unchanged during the controlled process reloads.
- Native offscreen handling retriggers the existing actor's configured entry/exit animation rather than creating a replacement model. JADX aliases `retriggerOffscreenActors` and `outsideFrustumByNode` record that behavior; production still samples native renderables using signatures.


## Preview 9: fully covered blur hosts and contour work (2026-12-01)

User feedback after the GDP3 publisher reload: movement was still not sufficiently smooth; Gate and Geometry produced a large blurred wallpaper area when depth was enabled. The current screenshot was captured read-only. Clock minute/hour glyph changes were also reported to drop/reveal blur; seconds did not show that behavior.

The preview 9 corrections are deliberately separate:

- VideoDepthBlur retains the native uncut glyph path from the same render scope, before depth subtraction. A graphical source is considered dynamic even during its initial seed handoff. This prevents a fully cut initial seed or an unrestricted host-shaped fallback from becoming the cached glyph template.
- A completely covered glyph hides its blur host with INVISIBLE while retaining the template. An empty path is not submitted as if it were a valid native blur clip. A later uncovered frame is allowed to refresh that self-hidden host and restores VISIBLE. Parent-hidden surfaces remain deferred.
- The existing signature-bound native blur transition now recognizes the `onTimeChanged : ` call scope when that same clock already has a dynamic depth blur host. It keeps the existing surface instead of restarting the reveal on that tick. Initial rendering and other callers retain native timing. This is scoped to the existing Android 17 continuity installation; it does not claim a general fix for all static-clock blur modes.
- GraphicalDepthRuns coalesces identical adjacent scanlines into rectangles before native Region unions. It preserves the exact >=128 alpha contour, including holes, tile origin and per-pixel coverage. A solid 300-row block now needs one Region union instead of 300. This reduces native contour work without reducing capture resolution; end-to-end refresh-rate performance still needs the user's motion check.

Validation: 37 JVM suites passed. GraphicalDepthRunsTest reconstructs 100 deterministic random masks and checks exact coverage, holes/crops and a single solid-block rectangle. An isolated Activity passed real Canvas cropped/feathered alpha checks plus a covered/uncovered host lifecycle check using a fake blur-info endpoint and the actual production cache/refresh logic. That Activity cannot access Samsung's hidden SemBlurInfo copy constructor, so the real SemBlurInfo reflection test remains in the platform-exempt standalone entry point and was not claimed as newly passing here. The complete eight-pack EGL result remains the earlier pixel-exact pass; a subsequent rerun started in this combined harness, but its final completion log was not collected before the usage interruption. No mesh-shader/readback code changed after the complete eight-pack pass. The temporary test app was removed when work resumed.

Preview 9 was installed after the limit reset, then Dressroom/SystemUI reloaded once. SystemUI logged Continuous native clock blur installed without a minute-hook binding error. Visual Gate/Geometry behavior, minute continuity and smoothness remain awaiting user confirmation. No wallpaper Apply operation was performed.


## Preview 10: actual foreground pieces and moving clocks (2026-12-01)

User confirmed the full-wall blur was gone, but Gate hid the clock, Geometry behaved similarly after a transient bottom bar disappeared, dragging the clock lost the cut, and movement still looked insufficiently smooth.

Asset inspection established a classification error: Gate/Geometry tilt effects change colors on virtually every piece, including backdrop surfaces. Treating every node named by those effects as foreground labeled the whole scene. The module now uses explicit, version-audited visual roles: Gate's red frame is Object_02/Object_03; Geometry's raised blue pieces are Object_08/Object_09. These are asset IDs, not obfuscated Java bindings. They are module foreground policy based on the downloaded meshes/colors and preview, not Samsung-provided subject labels. Other pieces continue participating as native depth-writing occluders. Other packs retain the physics/oscillation/tilt classification.

Two independent drag fixes:

- Graphical editor coordinates now derive from WallpaperPreviewContainer's actual global transform and dimensions, rather than a clock-position-derived preview origin. Moving the clock must not move the wallpaper-space mask. Graphical editor clocks also register the existing DepthViewMotion pre-draw observer; otherwise a moved RenderNode could retain a display list containing the previous cut while an unchanged source frame skips reinvalidation. Editor teardown removes those observers.
- VideoDepthBlur tracks the clock and host transforms from the original native submission. When either moves, it transforms the retained uncut glyph into the new host coordinates before subtracting the subject. A self-hidden host can become visible when the clock leaves the subject, and remains hidden when it stays covered.

Uniform-opacity graphical frames now carry a path plus their exact 8-bit draw alpha instead of allocating/uploading a new ALPHA_8 bitmap every frame. The >=128 outline remains the native blur-clip path; lower opacity still draws/fades using the nonzero visual outline. Mixed-alpha captures retain the bitmap fallback. Static-photo and baked-video detection formats were not changed; their existing bitmap frames use the same draw transform as before. No downsampling or motion interpolation was added. This removes a per-frame texture upload, but does not establish a guaranteed frame rate.

Validation: signed build, 37 JVM suites, inventory/layout/diff checks. The isolated Activity passed real Canvas path-opacity/hole checks, the production covered/uncovered blur-host lifecycle with fake blur info, a moving-glyph restoration check, and viewport anchoring/scale while moving the clock. All eight real SpriteWallpaper/libGDX packs again passed cropped-versus-full GPU alpha, opacity-zero clearing and GL-state restoration, including the new Gate/Geometry roles. Final PASS was observed in the test log. The temporary test app was removed afterward. Visual appearance, actual editor motion cadence and Apply durability remain separate user checks.


Deployment check: after installation/reload the wallpaper process logged `Native graphical depth hooks ready; foreground revision 2`, confirming the new classifier was actually loaded instead of relying on the APK version alone.


## Preview 11: measured decoder bottleneck and display cadence (2026-12-01)

User confirmed the cut/foreground behavior was now correct; remaining motion was slow. A separate report that clock/widget blur disappears after idling in the graphical editor is recorded as **open/deferred**, per the user's instruction to focus on cut speed first. This preview does not claim to fix that idle-blur issue.

Read-only SurfaceFlinger latency samples from the active Basketball editor showed a wallpaper presentation interval of approximately 8.33 ms and an editor-window interval of approximately 16.67 ms. These are layer presentation observations, not a count of fresh physics poses or proof of end-to-end depth latency. Editor gfxinfo also showed janky frames. The production decoder was then measured in the isolated test app against deterministic moving ellipse mattes, using its real read/contour code and a synthetic local packet that bypasses Binder queries:

| Tile / viewport case | Previous median decode | One-pass median decode |
|---|---:|---:|
| 720x1280 | 7.42 ms | 2.11–2.23 ms |
| 1152x2496 | 21.59 ms | 5.53–5.60 ms |

Each large case followed warmup and smaller cases in the same process, with twelve timed moving frames. Small first cases showed class/JIT startup outliers; these numbers are isolated warmed decoder costs, not wall-clock interaction latency, sustained thermal performance or a guaranteed frame rate.

Changes:

- The old code copied a complete alpha plane, performed multiple bounds/min/max operations for every occupied pixel, and scanned alpha again for its contour. GraphicalDepthRuns now extracts bottom-up RGBA runs, bounds and uniform-alpha classification in one pass. Bounds update per span/row; uniformity uses AND/OR of nonzero alpha. Uniform frames need no alpha-plane copy or second pixel scan. Mixed-alpha captures retain the full-quality bitmap/128-threshold fallback.
- Identical-frame detection compares the two private RGBA snapshots with the bulk array comparison before tracing, while also checking the ROI origin/size. Reader/writer pinning remains limited to the bulk snapshot copy.
- GraphicalDepthCadence requests the platform HIGH frame-rate category on the active root while a drawable mask changes. A 300 ms lease restores the previous request on idle, source disable, detach or low-power state. Cleanup does not overwrite a newer native request. This uses the public Android API and does not change display modes, global settings or power/thermal policy. Actual post-install editor presentation cadence still needs verification.
- EditorAdvancedFallback generalizes the previous 8.0 hidden-toolbar button using named editor_root / lock_preview / panel_scrim / menu_container resources. The module now installs it on modern editors too. Its button is hidden when a native toolbar is visible, a panel scrim is active, or IME is open. The generic Extras dialog uses the host's class loader when there is no legacy toolbar binding. Existing 8.0 entry delegates to the same implementation.

Validation: signed build; 37 JVM suites; 100 additional deterministic RGBA masks tested for row inversion, exact nonzero coverage, bounds and uniform/mixed alpha classification; isolated Canvas/host/cadence lease checks (expiry, restoration and preservation of a later native request); the real eight-pack GPU suite still passed. Inventory/layout/diff checks passed before installation. The decoder timing harness is GraphicalDepthDecodeProbe and does not bind or apply a wallpaper. No Apply/profile save was performed.


## Preview 12: ready-before-draw presentation (2026-12-01)

User confirmed the Advanced button is back, but reported no visible smoothness gain from preview 11 and specifically compared the smoother local-video depth path. The post-install editor-window sample still showed approximately 16.67 ms presentation intervals; this does not establish that the platform HIGH request was active during those sampled poses, and the request is not claimed to have raised the editor to 120 Hz.

The remaining architectural difference was in the reader: unlike prepared video masks, it began decoding from a display callback, then posted the completed result back to the main thread. If the GL packet was being written, it reused the previous mask and deferred its next attempt to another display callback. Repeated writer/display phase overlap can miss updates; this was established as a code path, not separately counted as the measured cause of every dropped cut.

Preview 12 separates sampling from presentation:

- One scheduled background reader samples the latest complete packet independently of display callbacks (2 ms delay after its previous work while awake; 250 ms on settled AOD). Unchanged/writing packets take the existing fast path. There is only one sampler task chain, not a queued job per source frame.
- A single atomic slot stores the newest completed delivery. Slow presentation replaces that slot instead of accumulating old poses.
- The main Choreographer callback applies the already-ready mask before drawing, then refreshes its immutable subscription snapshot. It never waits for a new decode. Native geometry remains the source; no NPU or subject-inference step was added.
- Initial seed PNG encoding is cached once per scan, rather than repeated by the independent sampler. Main-thread callbacks still validate scan identity/source. Clearing the last subscription releases readers, mappings, cached seeds and the ready slot; the start/stop race rechecks a newly arrived subscription.

Validation: signed build, 37 JVM suites and isolated Android graphics tests. GraphicalDepthDecodeProbe now drives a real shared-memory producer through sixty changing poses without running GraphicalDepthClient's main tick. The production scheduled reader advanced independently; the ready slot held the latest pose, and clearing work stopped polling and released the channel. The combined Canvas/host/cadence tests and all eight real GPU pack tests also passed. This checks handoff correctness and ownership, not a guaranteed on-device FPS or zero-latency result. Actual perceived motion still requires the user's check. The idle clock/widget blur disappearance remains open/deferred.


**User validation:** on preview 12, after moving/throwing Basketball, the user confirmed "NOW ITS SMOOTH". The independent ready-before-draw handoff is the confirmed visible improvement; the earlier faster decoder/high-category request alone had not resolved the complaint. This is a subjective end-to-end check on the connected S26 Ultra, not certification of every pack/provider/device or an exact 120 FPS measurement. The editor reader logged no graphical frame/cadence exceptions during the final check. No further pacing change was made after that confirmation.

The platform frame-rate request follows the public [Android adaptive refresh-rate API](https://developer.android.com/develop/ui/views/animations/adaptive-refresh-rate). It remains a best-effort lease, not a claim that every OEM honors it or that a ViewGroup request propagates to child views. The successful user check above validates the handoff change, not a specific display-rate override.

## Depth lifecycle and shared blur ownership (2026-12-02)

Reference JADX MCP: AOD 8.9.66.1, Android 17. Rechecked CombinedBlurStrategy,
ClockBlurStateMachine, the global-layout listener and the property delegate. Xrefs to
CombinedBlurStrategy.clearBlur identify the property delegate and AbsClockView detach path.
Those clears occur outside the applyBlur render scope; a render-scoped observer alone cannot
invalidate their cached dynamic clip. The state machine also distinguishes motion from actual
visibility, profile, bouncer and page blockers. This pass retains those native decisions.

Confirmed integration gaps and changes:

- Graphic sampling now requires an attached/shown target, a visible window, an active display,
  and (at runtime) an unsuppressed wallpaper/depth target. View.isShown alone misses background
  Activity windows. A hidden/suppressed target retains its subscription for resumption but has
  no pixel-read requests; its main-thread eligibility check backs off to 250 ms. The worker
  stops and releases mappings/buffers when no requests remain. This is not a claim of zero
  maintenance callbacks or a measured battery saving.
- Removing a subscription/cancelling a scan schedules a prompt eligibility update, including
  from settled AOD. Screen/settings/doze/media changes also wake that check. The existing
  2 ms independent sampling and ready-before-draw presentation remain for active scenes;
  settled visible AOD keeps its 250 ms sampling. Publisher heartbeats stop with requests;
  the existing producer lease still controls when extra GPU coverage stops.
- A stationary or empty last frame is replayed when a clock/widget binds. Previously it
  could keep its initial seed until the next changed native frame. Empty frames now replace
  cached drawable frames as well. A newly detected editor profile keeps its fold-screen key.
- VideoDepthBlur tracks the latest actual submission owning each shared native surface.
  Outgoing clock instances cannot reclip or unhide a surface taken over by another clock,
  including a new clock without depth. Native null submissions invalidate the owner even
  outside the render scope. Cleanup/source replacement undoes only depth-owned INVISIBLE;
  native GONE and hidden parents remain authoritative. This addresses concrete ownership
  failures; it does not certify every previously reported idle/minute/animation symptom fixed.

Static-photo detection quality, video-bake quality, native glyph geometry, foreground selection,
mask resolution and the mesh/readback implementation are unchanged. GraphicalDepthClient's
malformed CRCRLF line endings were normalized while editing it.

Offline checks used the existing clock-ownership rules on seven provider APKs: 8.0 AOD
8.9.15.50 / Clock Style 8.9.15.39, 8.5 AOD 8.9.36.23 / Clock Style 8.9.35.60,
9.0 AOD 8.9.66.1 / Clock Style 8.9.65.92, and 9.5 AOD 8.9.81.55. All have the
base/doze contract. Missing native glass/media contracts on 8.0 are expected. The old retry
log anchor is absent on 9.5; its existing shim explicitly accepts the synchronous success/empty
submission anchors instead. This pass adds no new obfuscated runtime lookup or native hook.
Editor-blur checks also covered Dressroom 2.9.10.46, 2.9.60.50, 3.0.10.38 and 3.0.50.60.
The structural setting-gate and callback matches are unique on 8.5/9.0/9.5; a bare
isClockBlurAvailable name has multiple matches and must not be used alone. 8.0 lacks these
native clock-glass entries. Scan outputs: ignored .build/depth-lifecycle-audit and
.build/depth-lifecycle-editor-audit. These are bytecode-contract checks, not device certification.

Validation: 37 JVM suites passed. The isolated Activity on the S26 Ultra passed real Canvas
alpha/hole checks, fake-endpoint covered-host restoration, native clear outside render scope,
shared-host takeover, preservation of native GONE, hidden-window eligibility and unchanged/empty
frame replay. Shared-memory sampling still advanced independently of display ticks and released
its channel on idle. All eight real graphical packs passed cropped/full alpha equivalence,
opacity clearing and GL-state restoration. The fake blur endpoint does not test compositor
pixels or the framework's hidden copy constructor. No wallpaper/profile was applied.
Visual idle/minute continuity, player return, AOD wallpaper-off and save/reopen still require
confirmation in the hooked apps after loading this preview.

Deployment: 3.0.1-depth-lifecycle-preview1 (30001028) installed on the connected S26 Ultra;
Dressroom/SystemUI reloaded once. Focused startup output confirmed Continuous native clock blur
installed and editor/runtime video-depth synchronization hooks. The wallpaper publisher was not
restarted, no Apply was performed, and the isolated probe app was removed. Visual confirmation
remains separate from these startup/test results.
