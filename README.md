![Dressroom Advanced](docs/assets/banner.png)

# Dressroom Advanced

An LSPosed (API 102) module that hands Samsung's lockscreen editor the controls it never shipped: clock, widgets, Now Bar, fullscreen media, lockscreen lyrics and wallpaper depth, all with live previews inside Dressroom.
Your lockscreen, your way!

[What it does](#what-it-does) · [Compatibility](#compatibility) · [Install](#install) · [Updates](#updates) · [Translations](#translations) · [Known issues](#known-issues)

## What it does

**Clock.** Size, position, adaptive or custom color, corner rounding, softness/offset/color shadows, and per-clock blur. Date and weather sizes, date above or below the time, weather hidden independently of the date, custom text visibility, and inline seconds instead of the full-screen view (keep them open if you like).

**Typography.** Import TTF, OTF and TTC fonts and drive every axis the font exposes: weight, width, optical size, italic and custom tags. Samsung's per-digit dynamic stretch follows a chosen height axis, with its speed and bounce tunable in Extras. Native fonts keep Samsung's own stretching.

**Depth.** Samsung Object Capture subject detection for photos and local video wallpapers, clock behind the subject, widget depth that can follow the clock or run separately per orientation, and crop/zoom tracking while the wallpaper moves. Supported Samsung Graphic wallpapers track their native objects during touch and gyro movement. Local videos prepare a frame-synced mask sequence before Apply; videos longer than 15 seconds wait for Samsung's trim step.*

**Widgets.** Scale, custom grid with rows and columns, drag placement attached to any clock edge or fully free, gap and along-edge offsets, live background blur, click actions kept or disabled, and a one-tap wipe that resets layout and orphaned hosts.

**Now Bar.** Pin the charging card, show the Now Bar on AOD, and choose up to eight visible cards. DIY Studio builds your own cards with custom pill text and GPU shaders; Labs revives Samsung's scrapped native battery and owner contact cards (the battery one can stay pinned off the charger), and unlocks Google Finance, Google Commute, Sports, Naver Sports, Gemini commute recap and Galaxy Buds in the player. Long-press Settings on a DIY card jumps straight to its editor.

**Media.** Fullscreen album artwork in the expanded player with adaptive clock contrast, live blur, widgets fading out of the way, and the clock optionally hidden. Animated artwork comes from per-track Spotify Canvas and Apple Music motion covers: Canvas needs a `sp_dc` cookie pasted once in Extras, and downloads can be limited to Wi-Fi. On One UI 9 and newer, the compact Now Bar thumbnail uses higher-resolution artwork or the last shown video frame when the player closes.

**Lyrics.** Synced or plain lyrics in the expanded player, timed word and character emphasis, backing vocals grouped beneath the main line, stronger distance blur for lines further away, auto-scroll, custom font, weight and size, and an offline cache you can clear. A pin button keeps the screen awake while the lyrics page is open.

**Blur.** Radius, saturation and tint per surface (clock, widgets, Now Bar, AOD widgets), retention while swiping to unlock, glass backgrounds for colored pills, blur behind the camera widget, neutral colors, and compatibility with LockStar and wallpaper AOD.

**Screens and folds.** Separate portrait and landscape layouts on large screens, and independent clock, widget and Extras settings for the cover and inner screens of supported One UI 9 foldables.

**Always On Display.** Keep the stretched clock on AOD, keep widget blur colors there, advertise fullscreen AOD support, unlock the hidden Auto option, and keep the subject cutout that Settings > AOD > Erase background normally rejects. The hidden low-light dream is restyled into a StandBy nightstand clock, with themes, fonts, brightness, burn-in drift and a preview action.

## Compatibility

| One UI | Apps | Status |
| --- | --- | --- |
| 9.5 beta | AOD + Dressroom | Experimental; see the [beta bindings and validation status](docs/compatibility/ONE_UI_9_5_BETA.md) |
| 9.0 | AOD + Dressroom | Tested on SM-S948B |
| 9.0, foldable | AOD + Dressroom | Experimental; tested on SM-F971B, cover and inner screens |
| 9.0 | Clock Style + Dressroom | Clock, fonts, depth, widgets and the Now Bar stack (ClockPack 8.9.65.92); clock blur and foldable profiles need AOD |
| 8.5 | Clock Style + Dressroom | Tested on SM-P613 with a custom ROM |
| 8.5 | AOD + Dressroom | Supported |
| 8.0 | AOD or Clock Style + Dressroom | Experimental, see the [tested APKs](docs/compatibility/ONE_UI_8_0.md) |
| 7.0 | Any combination | Unsupported (support is planned) |

Requires Android 16 or 17 with an LSPosed-compatible framework offering API 102.

The foldable port is tested on SM-F971B: saving the clock, depth and separate widget selections work on both screens. Other foldable models and some media and animation cases still need testing, and Z Flip cover screens are not supported. See [foldable support](docs/compatibility/ONE_UI_9_FOLDABLES.md).

\*Photo and local video detection require compatible Samsung subject and segmentation libraries. Availability varies by device and ROM; these proprietary libraries are not bundled. Supported Samsung Graphic wallpapers use their native scene and do not require the photo detector's ArcSoft/SRIB libraries. Other live or interactive wallpaper renderers may be unsupported.

## Install

1. Install the module and enable it in LSPosed or Vector.
2. Enable scopes for Dressroom, SystemUI and your device's **AOD** or **Clock Style** app.
3. Reboot, then open the lockscreen editor.
4. Tap the clock for **Advanced**, or use the bottom bar **Advanced** button for **Widgets** and **Extras**. A fallback button appears in the main lockscreen editor when Samsung hides its toolbar. Now Bar, media, lyrics, AOD, blur and updates all live inside Extras.
5. Tap Apply/Done to save. Closing without applying discards the editor draft.

Enable the Samsung live wallpaper scope (`com.samsung.android.wallpaper.live`) as well if you want depth to keep tracking during full-screen AOD wallpaper animations. Without it, or with an unsupported renderer, depth keeps its saved mapping.

For a font file, open **Clock > Advanced > Layout > Typography > Choose font file**. The module keeps a private copy, so the lockscreen never needs access to your Downloads folder.

## Updates

Opening the editor checks GitHub for a newer release. Turn on **Pre-release updates** under **Advanced > Extras > Updates**, or install a `dev` build from the `dev` branch, to also be offered pre-release builds and to pick between stable and pre-release when both are newer.

With root granted to Dressroom Advanced, updates install silently and reload hooked processes once per installation, including preview and same-version APK updates. Opening Studio or the module settings retries a missed reload. Reboot after updating if the new hooks have not loaded, including when root is unavailable.

## Translations

Help translate Dressroom Advanced on [Crowdin](https://crowdin.com/project/dressroom). You can contribute translations without building the module; Crowdin submits translation updates for review through GitHub.

See the [localization guide](docs/LOCALIZATION.md) for placeholder rules, Android string formatting and validation. Keep placeholders, template tokens and technical axis names intact.

## Known issues

- Subject detection can miss fine details or fail to initialize on some devices, including reported MediaTek setups. Preparing local video depth can take time; unsupported live wallpaper renderers cannot provide a moving cutout.
Check the [release notes](https://github.com/BlueOutside/Dressroom-Advanced/releases) for issues affecting a particular version.

## About liquid glass

![BLUR ISNT LIQUID GLASS BRUV](docs/assets/omds.png)

## Building, docs and contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for building and testing, and [docs/](docs/README.md) for the source layout, compatibility audits and research notes. Test suites are listed in [tests/README.md](tests/README.md).

## Credits
- All of the contributors for making PRs to improve the project
- All of the testers on [Telegram](https://t.me/dressr0om) that help shape the mod.

## License

You can use, study, modify and share the project for free. Keep credit to **BlueOutside / Dressroom Advanced**, share the source of distributed modifications, and do not sell or paywall the code, module or derivatives. Do not pass someone else's work off as your own.

See [LICENSE](LICENSE) for the full terms.
