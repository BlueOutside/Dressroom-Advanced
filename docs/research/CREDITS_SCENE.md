# Credits scene reference

Reference: Samsung My Devices, inspected through JADX MCP. The purple/pink backdrop in the supplied screenshot is the app's blurred surroundings, not a painted galaxy background. Do not recreate it as a gradient wallpaper.

## Rendering ownership

- `OwnerDeviceView` inflates `owner_device_main_view`: dark owner circle, two animated gradient layers, a white center icon, particles and connection lines.
- `ExplorerGalaxyAnimationView` maintains 100 radial particles, with size-dependent lifetimes, one-second fades and touch-controlled rotation.
- `ConnectLineView` reveals and retracts each connection over 333 ms. Lines join circle edges, not their centers.
- The nearby node has a `#cc252528` fill and a faint `#0fccccce` stroke. The blue light is a connected-state treatment, not a permanent diagonal gradient on every node.
- `inner_circle_gradient_150x150` is a ten-second Lottie composition with blue/purple lights, two turns, changing positions and scales, and a masked Gaussian blur. The outer gradient uses a separate reverse matte and animated stroke. These are not reproduced exactly by a static `GradientDrawable`.

## Module implementation

`CreditsActivity` is a standalone read-only module activity reached from the lockscreen editor's bottom Advanced button, Extras > More > Credits. It is exported so Dressroom can open it directly, and accepts no settings mutations through its intent. It does not install hooks or require My Devices to be installed. Credit details open after tapping a node; there is no permanent details card obscuring the scene. The popup has spaced full-width buttons and a scrollable viewport capped at 72% of the available window height, keeping long credit/link lists accessible. Zoom controls ease over 260 ms; reset eases over 420 ms while the graph springs settle. Touch input interrupts those animations, and reduced-motion mode applies changes immediately.

`CreditsGalaxyView` owns stars, edge-to-edge connecting lines, node positions, panning and focal-point pinch zoom. The toolbar also offers zoom buttons and reset for users who cannot pinch. Initials remain inside the bubbles. `CreditsNodeDrawable` uses a lightweight Canvas light approximation with the reference colors and rotation period, rather than bundling Samsung's Lottie runtime or assets. This is an adaptation, not a pixel-identical rendering of the original gradient compositions.

Contributor counts are an offline snapshot of the current Git history in `app/src/main/res/raw/credits_contributors.json`. Refresh it with `python scripts/update-credits.py`. The snapshot merges the maintainer's Denver/BlueOutside identities and excludes bot authors. It counts authored commits, not PR size, co-authorship or the value of testing and translations. Diameter uses a square-root curve with a readable floor and capped spread. Community and translator nodes remain accessible without a commit count. Opening Credits does not query GitHub or block on network access.

Curated names, initials, Git aliases, description resource keys, profile URLs and merged PR links are maintained in `app/src/main/res/raw/credits_people.json`. People with an empty `authors` list are included even without commits. The generator validates identities, description keys and URLs before updating the snapshot. See the contributor guide for the editing workflow. The named contribution descriptions were checked against merged PRs #3, #8, #9, #15 and #17; closed, unmerged PRs are not presented as shipped work. The project detail sheet includes library/service acknowledgments, design/research credits and project links, while community and translation sheets link to participation guides.

`CreditsGraph` supplies coupled springs, node repulsion, bounded release momentum and direct hand tracking for whole-graph movement. Dragging a node stretches its links and influences connected nodes. Connection paths bend with transverse displacement. Stars follow the actual DA node using independent critically damped drift and depth-dependent parallax, rather than translating a shared starfield rectangle. The fixed page controls and wallpaper do not move with the graph. The JVM test covers finger tracking, coupling, convergence, reset, overlap and refresh-rate independence.

The optional backdrop is now the user's lockscreen preview, with Samsung `SemBlurInfo` behind the graph and rounded blur surfaces behind the bubbles. This follows the user's later request to use their real wallpaper; it does not restore the synthetic purple/pink backdrop. Public wallpaper access is attempted first. When Android restricts it, the rooted read path uses only the current user's lockscreen preview assets, off the UI thread, with a timeout and temporary-file cleanup. If the preview cannot be read, the neutral surface remains. No home-screen image is substituted. Root access may need to be granted to the module for this fallback.

Samsung blur is resolved through stable framework method signatures, without My Devices class bindings. The backdrop uses the same dark preset (135) found in `BaseFragment.configureNativeBackdropBlur`. Bubbles have no tint preset or colored fill while blur is active. Each bubble has a separate clipped native captured-blur host, with sharp initials and a faint edge above it. Small reusable wallpaper crops update when a node moves or scales; stationary nodes do not keep resubmitting their blur. Captured mode rejects builder corner radii, so the view's oval outline performs clipping. Android's generic cross-window capability can be false while Samsung's backend is available; both are checked, while explicit system blur disabling and Reduce Transparency remain respected.

Motion preferences are read when the page resumes, not per frame. Animation requests are tied to the visible, focused activity. The view stops scheduling frames when paused or detached.

## JADX aliases

- `p127l4.C1730i` -> `GalaxyStarParticle`; `m3453b` -> `advanceParticle`; `f7355f` -> `ageMillis`; `f7357h` -> `lifetimeMillis`.
- `ExplorerGalaxyAnimationView.f3605d` -> `stars`; `f3612k` -> `rotationSpeed`.
- `ConnectLineView.m1912b` -> `advanceLineReveal`.
- `p127l4.C1752x` -> `NearbyDeviceNodeView`.
- `p127l4.C1733j0` -> `OwnerNodeAnimations`; `m3458e` -> `releaseIconSpring`.
- `p138m4.C1893c` -> `DeviceNodePositionManager`.

These are analysis aliases only. Production code has no bindings to the obfuscated My Devices classes.
