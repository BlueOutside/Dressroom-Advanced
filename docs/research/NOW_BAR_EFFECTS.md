# Now Bar effects

## Outer Glow

Samsung's shape animator updates layout parameters every frame. Its draw path also
rebuilds the shader and blur chain on dirty frames. Studio and the lockscreen use
`DiyOuterGlowShader` to avoid that work during expansion and swipes.

The renderer reads `raw/agsl_now_bar_roundrect` from the installed provider. It draws
the first pass with a Paint and applies a 7.5 px Gaussian blur, matching the runtime
override in `OuterGlowView`. The exported shader configuration specifies a different
radius. Geometry and colors update only when changed. Animation frames update
`iTime` and stop when the window or an ancestor is hidden.

## Border Travel and Guiding Light

Keep effect IDs 5 and 6 stable for saved cards. Studio needs the provider's resources
and native pill configuration. An empty display list can be culled before the shader
runs, so the preview surface records an explicit transparent draw.

When testing, compare the preview with a real pill during expansion, collapse and
swipes. Check that the animation stops when the preview leaves the screen.
