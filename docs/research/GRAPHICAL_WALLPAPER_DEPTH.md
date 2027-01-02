# Samsung graphical wallpaper depth investigation

Reference packs and renderer versions are listed below. Recheck mesh selection when a pack changes.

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

## Reusable asset inspection

Run the read-only inspector on content ZIPs already obtained from the phone or the normal download flow:

```powershell
python scripts/inspect-graphical-wallpaper.py path/to/pack.zip path/to/other-pack.zip
```

## Coverage capture

- GraphicalDepthPublisher resolves the renderer from the `create scene = ` body anchor, then the model, ModelInstance, own ModelBatch getter and engine renderer by unique typed contracts. It scopes capture to that renderer's actual batch. No R8 class/member name is a runtime key.
- GraphicalDepthScene reads the installed wallpaper.xml and selects the active form-factor semantics. Scene actors, child-node transforms, native camera matrices and material opacity come from the already-populated native renderables. Unclassified actors, skinning, foreground alpha textures, future content versions and non-GLES3 contexts are rejected rather than approximated.
- GraphicalDepthGpu makes one coverage-only FBO pass using libGDX's original meshes and renderable world matrices. It respects depth/cull attributes and shader defaults; excluded depth-writing surfaces may still occlude the subject. It never invokes GraphicalShader.render, advances physics, duplicates sensor input or calls Samsung's save interface.
- Coverage is read at the native viewport resolution into bounded shared memory. The initial prototype uses synchronous glReadPixels on the owning GL thread, capped at approximately 60 captures/second; it is not asynchronous GPU readback. A heartbeat stops repeated captures when there is no consumer and idle render callbacks release the extra FBO/shader resources.
- GraphicalDepthPacket uses a seqlock: incomplete frames cannot replace the last complete mask. GraphicalDepthClient copies alpha, flips GL's Y axis, crops the tile and traces its native blur outline on one background worker. Identical frames reuse the decoded mask. No backlog of per-frame tasks or PNG compression runs on the display thread. The initial profile PNG is prepared on that worker too.
- The provider brokers descriptors only, separately from settings commits. Publishing is restricted to the wallpaper app; reading uses the existing module reader allowlist. Channels are bounded, tied to publisher Binder death, and selected by content package, preview/runtime state, screen and runtime wallpaper ID. Replacing a channel invalidates the old reader; preview frames cannot be substituted for runtime frames.
- Profiles persist `depthGraphicalSource` plus the ordinary initial mask. Reopening subscribes to the current native scene rather than using that saved mask as a permanent cut. Native AOD alpha-zero frames clear coverage. Clock and widget dynamic clipping reuse the existing video-frame/SemBlurInfo reclip path; they do not regenerate glyph blur every frame.
- Turning depth off, replacing the source, losing the preview, disposing the renderer or rejecting a capture tears down/substitutes the appropriate channel. Settled AOD uses a slower consumer poll after the transition. No wallpaper/profile Apply operation is performed by the capture code.

## Tile transport

Gate 26.01.13 uses four meshes (Object_01 through Object_04) with 242, 8, 10 and 40 triangles. Camera and node tilt move them. The pack uses neither skinning nor a custom shader.

- Canonicalize Samsung's `content.<family>.zip` preview-cache directory to the content package in both producer and broker. A specific `/graphical-depth` URI grant establishes provider-package visibility for SpriteWallpaper, whose manifest cannot query the module. Existing publisher/reader UID checks still apply to every call.
- Accept the exact current graphical seed in `editorMask`; previously its photo-only LiveSubject requirement discarded a valid graphical result before clipping was attached.
- Replace a long direct-buffer scan with an atomic reader pin, bulk copy and immediate unpin. Contour extraction uses private bytes after releasing shared memory. The GPU writer skips a pinned buffer rather than waiting.
- Follow display Choreographer callbacks and capture each actual native ModelBatch pass, removing the module's 16 ms cap. Samsung's own renderer can still pace or pause its frames; this change does not invent poses between native renders.
- Project each foreground part's local bounds with the actual world/camera matrices. Pad by two pixels, combine and clip the regions, then use a scissor rectangle for full-resolution coverage and readback. Near-plane intersections fall back to the full viewport. Offscreen/alpha-zero subjects publish empty regions. Tile origins are included in duplicate-frame detection, so an identical-shaped subject moving on screen is not frozen by the cache.
- Packet protocol GDP3 adds tile origin/size to the full viewport dimensions. Consumers add that origin back into bitmap bounds and native Region paths.
- A wallpaper process can outlive an editor update. Read GDP2 as a full-viewport tile and GDP3 as a cropped tile. Both require pin and size validation. Reject unknown formats.

- Native offscreen handling retriggers the existing actor's configured entry/exit animation rather than creating a replacement model. JADX aliases `retriggerOffscreenActors` and `outsideFrustumByNode` record that behavior; production still samples native renderables using signatures.

## Fully covered blur hosts and contour work

- VideoDepthBlur retains the native uncut glyph path from the same render scope, before depth subtraction. A graphical source is considered dynamic even during its initial seed handoff. This prevents a fully cut initial seed or an unrestricted host-shaped fallback from becoming the cached glyph template.
- A completely covered glyph hides its blur host with INVISIBLE while retaining the template. An empty path is not submitted as if it were a valid native blur clip. A later uncovered frame is allowed to refresh that self-hidden host and restores VISIBLE. Parent-hidden surfaces remain deferred.
- The existing signature-bound native blur transition now recognizes the `onTimeChanged : ` call scope when that same clock already has a dynamic depth blur host. It keeps the existing surface instead of restarting the reveal on that tick. Initial rendering and other callers retain native timing. This is scoped to the existing Android 17 continuity installation; it does not claim a general fix for all static-clock blur modes.
- GraphicalDepthRuns coalesces identical adjacent scanlines into rectangles before native Region unions. It preserves the exact >=128 alpha contour, including holes, tile origin and per-pixel coverage. A solid 300-row block now needs one Region union instead of 300. This reduces native contour work without reducing capture resolution; end-to-end refresh-rate performance still needs the user's motion check.

## Actual foreground pieces and moving clocks

Asset inspection established a classification error: Gate/Geometry tilt effects change colors on virtually every piece, including backdrop surfaces. Treating every node named by those effects as foreground labeled the whole scene. The module now uses explicit, version-audited visual roles: Gate's red frame is Object_02/Object_03; Geometry's raised blue pieces are Object_08/Object_09. These are asset IDs, not obfuscated Java bindings. They are module foreground policy based on the downloaded meshes/colors and preview, not Samsung-provided subject labels. Other pieces continue participating as native depth-writing occluders. Other packs retain the physics/oscillation/tilt classification.

Two independent drag fixes:

- Graphical editor coordinates now derive from WallpaperPreviewContainer's actual global transform and dimensions, rather than a clock-position-derived preview origin. Moving the clock must not move the wallpaper-space mask. Graphical editor clocks also register the existing DepthViewMotion pre-draw observer; otherwise a moved RenderNode could retain a display list containing the previous cut while an unchanged source frame skips reinvalidation. Editor teardown removes those observers.
- VideoDepthBlur tracks the clock and host transforms from the original native submission. When either moves, it transforms the retained uncut glyph into the new host coordinates before subtracting the subject. A self-hidden host can become visible when the clock leaves the subject, and remains hidden when it stays covered.

Uniform-opacity graphical frames now carry a path plus their exact 8-bit draw alpha instead of allocating/uploading a new ALPHA_8 bitmap every frame. The >=128 outline remains the native blur-clip path; lower opacity still draws/fades using the nonzero visual outline. Mixed-alpha captures retain the bitmap fallback. Static-photo and baked-video detection formats were not changed; their existing bitmap frames use the same draw transform as before. No downsampling or motion interpolation was added. This removes a per-frame texture upload, but does not establish a guaranteed frame rate.

## Measured decoder bottleneck and display cadence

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

## Ready-before-draw presentation

The remaining architectural difference was in the reader: unlike prepared video masks, it began decoding from a display callback, then posted the completed result back to the main thread. If the GL packet was being written, it reused the previous mask and deferred its next attempt to another display callback. Repeated writer/display phase overlap can miss updates; this was established as a code path, not separately counted as the measured cause of every dropped cut.

Sampling and presentation run independently.

- One scheduled background reader samples the latest complete packet independently of display callbacks (2 ms delay after its previous work while awake; 250 ms on settled AOD). Unchanged/writing packets take the existing fast path. There is only one sampler task chain, not a queued job per source frame.
- A single atomic slot stores the newest completed delivery. Slow presentation replaces that slot instead of accumulating old poses.
- The main Choreographer callback applies the already-ready mask before drawing, then refreshes its immutable subscription snapshot. It never waits for a new decode. Native geometry remains the source; no NPU or subject-inference step was added.
- Initial seed PNG encoding is cached once per scan, rather than repeated by the independent sampler. Main-thread callbacks still validate scan identity/source. Clearing the last subscription releases readers, mappings, cached seeds and the ready slot; the start/stop race rechecks a newly arrived subscription.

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

## SpriteWallpaper symbols

Connected SpriteWallpaper 2.8.78.0, SHA-256 e782e155bfa61896c85b9c8dbf3f3d32c0e6f8440d63a2ab7de80759ca989d91. Successful JADX aliases, based on source and caller/field xrefs:

- p081N1.C0600l -> FilteredDeviceTiltSampler (DEX N1.l).
  - m877b -> sampleFilteredTiltDegrees; m878c -> resetTiltFilters; m879d -> calibrateTiltBaseline.
  - f2100k/f2101l/f2102m -> filteredAccelerationX/filteredAccelerationY/filteredAccelerationZ.
  - f2096g -> tiltDeltaSamples; f2092c/f2093d -> baselinePitchDegrees/baselineRollDegrees.
- com.samsung.android.wallpaper.live.graphical.C2537g -> GraphicalSceneRenderer (DEX graphical.g).
  - f8098s -> sceneModel; f8088A -> tiltSampler; f8099t -> currentScene.
- com.samsung.android.wallpaper.live.graphical.C2535e -> GraphicalSceneModel (DEX graphical.e).
  - f8064f -> modelInstance; f8070l -> cameraActor; f8073o -> sceneActors.
  - f8074p -> physicsController; f8075q -> specialShaders; f8063e -> sceneLock.
  - m4143g -> getModelBatch; m4150n -> updateRealtimeShaderState; m4151o -> updateAttachedShadows.
- com.samsung.android.wallpaper.live.graphical.C2539i -> GraphicalRendererRouter (DEX graphical.i).
  - f8111n -> activeRenderer; f8110m -> renderersByWhich; m4157f -> setActiveRenderer.
- p276q2.C3124t -> GraphicalModelConfigParser (DEX q2.t).
  - f10744g -> backgroundNodeProperty; f10745h -> transparentMaterialsProperty.

Sampler xrefs lead to the queued tilt update in p006B0.RunnableC0090f.run, case 7. Router method xrefs lead to engine surface/visibility/reapply/renderer-update events. The transparent-material property is consumed by p006B0.C0074H.m165k when constructing native model settings. Full multi-branch renderer selection has JADX reconstruction errors; do not treat its decompiled branches as verified control flow.

## SpriteWallpaper offscreen actor follow-up (2026-12-01)

Connected SpriteWallpaper 2.8.78.0, same reference SHA-256 as the graphical pass above. Source inspection of the render caller and offscreen/frustum body established successful additional aliases:

- GraphicalSceneModel.m4139a -> retriggerOffscreenActors (DEX graphical.e.a).
- GraphicalSceneModel.f8076r -> outsideFrustumByNode.

The body caches outside/inside state per node and retriggers that node's configured scene animation on an inside-to-outside transition. It does not create a replacement model/material; coverage should keep following the existing native renderables. These aliases are research aids, not hook keys.
