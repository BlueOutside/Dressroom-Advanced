# Developer documentation

Start with [architecture](ARCHITECTURE.md) for the source layout and ownership of the editor, clock provider and SystemUI hooks.

- [Build and contribute](../CONTRIBUTING.md)
- [Run the tests](../tests/README.md) and [Android probes](compatibility/ANDROID_PROBES.md)
- [Translate the app](LOCALIZATION.md)
- [Device validation](VALIDATION.md), [3.0.0 regressions](research/RELEASE_3_0_0_REGRESSIONS.md) and [hook performance](HOOK_PROGRESS.md)

## Compatibility

Use the [shim architecture](compatibility/SHIM_ARCHITECTURE.md) to choose a binding, then check the [shim map](compatibility/SHIMS.md) and [APK feature matrix](compatibility/APK_FEATURE_AUDIT.md). A signature match alone cannot verify rendering.

- [Compatibility overview](compatibility/README.md) and [implementation status](compatibility/IMPLEMENTATION.md)
- [One UI 8.0](compatibility/ONE_UI_8_0.md), [9.5 beta](compatibility/ONE_UI_9_5_BETA.md), [foldables](compatibility/ONE_UI_9_FOLDABLES.md) and [foldable tests](compatibility/FOLDABLE_PARITY.md)
- [Individual APK inspections](compatibility/)

## Finding the code behind a symptom

| Area | References |
| --- | --- |
| Editor | [Dressroom](research/ONE_UI_DRESSROOM_DEEP_DIVE.md), [Advanced button](research/EDITOR_ADVANCED_ENTRY.md), [option availability](research/OPTION_AVAILABILITY.md), [live blur](research/EDITOR_LIVE_BLUR.md) |
| Clock | [Rendering](research/CLOCK_RENDERING.md), [property ownership](research/CLOCK_OWNERSHIP_MAP.md), [layer handoffs](research/CLOCK_LAYER_HANDOFFS.md), [animation](research/CLOCK_ANIMATION_ENGINES.md), [fonts](compatibility/FONT_BINDINGS.md) |
| Lock and unlock | [SystemUI](research/ONE_UI_SYSTEMUI_DEEP_DIVE.md), [unlock blur](research/UNLOCK_BLUR.md), [startup and feature gates](research/AOD_STARTUP_AND_FEATURE_GATES.md) |
| Always On Display | [LTPO](research/LTPO_AOD.md), [coordinator](research/AOD_COORDINATOR.md), [position changes](research/AOD_POSITION_UPDATES.md), [idle work](research/AOD_IDLE_WORK.md) |
| Depth | [Masks and profiles](research/ONE_UI_DEPTH_DEEP_DIVE.md), [AOD transitions](research/STATUS_AND_AOD_DEPTH.md), [video](research/LIVE_VIDEO_DEPTH.md), [Graphic wallpapers](research/GRAPHICAL_WALLPAPER_DEPTH.md) |
| Widgets | [Provider](research/ONE_UI_WIDGET_DEEP_DIVE.md), [layout and touch](research/WIDGET_CUSTOMIZATION_AUDIT.md), [native features](research/WIDGET_NATIVE_FEATURES.md) |
| Now Bar | [Stack](research/NOW_BAR_STACK.md), [native cards](compatibility/NATIVE_NOW_BAR_CARDS.md), [effects](research/NOW_BAR_EFFECTS.md), [blur preview](research/NOW_BAR_BLUR_PREVIEW.md), [notification privacy](research/NOTIFICATION_PRIVACY.md) |
| Player | [One UI 8.5](research/MEDIA_8.5.md), [compact artwork](research/NOW_BAR_COMPACT_ARTWORK.md), [live covers](research/MEDIA_LIVE_TRANSITIONS_2026-12-14.md), [lyrics](research/LYRICS_PLAYBACK_AND_MOTION.md) |
| Credits | [Scene and contributor data](research/CREDITS_SCENE.md) |

## APK reference

JADX aliases apply to specific APKs. Use [AOD](research/AOD_9_ALIASES.md), [Dressroom](research/DRESSROOM_9_ALIASES.md), [SystemUI](research/SYSTEMUI_9_ALIASES.md) and [LTPO](research/LTPO_AOD_ALIASES.md) to locate a symbol. The [mapping tables](research/JADX_RENAME_LOG.md) include the evidence behind the names.
