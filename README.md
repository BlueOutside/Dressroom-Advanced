![Dressroom Advanced](docs/assets/banner.png)

# Dressroom Advanced

An LSPosed (API 102) module that hands Samsung's lockscreen editor the controls it never shipped: clock, widgets, Now Bar, fullscreen media, lockscreen lyrics and wallpaper depth, all with live previews inside Dressroom.
Give your lockscreen the renaissance it deserves!

[What it does](#what-it-does) · [Compatibility](#compatibility) · [Install](#install) · [Updates](#updates) · [Known issues](#known-issues)

## What it does

**Clock.** Size, position, adaptive or custom color, corner rounding, softness/offset/color shadows, and per-clock blur. Date and weather sizes, date above or below the time, weather hidden independently of the date, custom text visibility, and inline seconds instead of the full-screen view (keep them open if you like).

**Typography.** Import TTF, OTF and TTC fonts and drive every axis the font exposes: weight, width, optical size, italic and custom tags. Samsung's per-digit dynamic stretch follows a chosen height axis, with its speed and bounce tunable in Extras. Native fonts keep Samsung's own stretching.

**Depth.** Samsung Object Capture subject detection with a manual rescan, clock behind the subject, widget depth that can follow the clock or run separately per orientation, and crop/zoom tracking while the wallpaper moves.* Interactive, animated and video wallpapers get live depth from on-device NPU segmentation, and baked video tracks replay without running inference.

**Widgets.** Scale, custom grid with rows and columns, drag placement attached to any clock edge or fully free, gap and along-edge offsets, live background blur, click actions kept or disabled, and a one-tap wipe that resets layout and orphaned hosts.

**Now Bar.** Pin the charging card, show the Now Bar on AOD, and choose up to eight visible cards. DIY Studio builds your own cards with custom pill text and GPU shaders; Labs revives Samsung's scrapped native battery and owner contact cards (the battery one can stay pinned off the charger), and unlocks Google Finance, Google Commute, Sports, Naver Sports, Gemini commute recap and Galaxy Buds in the player. Long-press Settings on a DIY card jumps straight to its editor.

**Media.** Fullscreen album artwork in the expanded player with adaptive clock contrast, higher-resolution artwork than Samsung's copy, live blur, widgets fading out of the way, and the clock optionally hidden. Animated artwork comes from per-track Spotify Canvas and Apple Music motion covers: Canvas needs a `sp_dc` cookie pasted once in Extras, with a source priority and a Wi-Fi only switch.

**Lyrics.** Synced or plain lyrics in the expanded player, karaoke highlighting, smaller inline asides for the second voice, stronger distance blur for lines further away, auto-scroll, custom font, weight and size, and an offline cache you can clear.

**Blur.** Radius, saturation and tint per surface (clock, widgets, Now Bar, AOD widgets), retention while swiping to unlock, glass backgrounds for colored pills, blur behind the camera widget, neutral colors, and compatibility with LockStar and wallpaper AOD.

**Screens and folds.** Separate portrait and landscape layouts on large screens, and independent clock, widget and Extras settings for the cover and inner screens of supported One UI 9 foldables.

**Always On Display.** Keep the stretched clock on AOD, keep widget blur colors there, report fullscreen AOD support, unlock the hidden Auto option, and keep the subject cutout that Settings > AOD > Erase background normally rejects. The hidden low-light dream is restyled into a StandBy nightstand clock, with themes, fonts, brightness, burn-in drift and a preview action.

## Compatibility

| One UI | Apps | Status |
| --- | --- | --- |
| 9.0 | AOD + Dressroom | Tested on SM-S948B |
| 9.0, foldable | AOD + Dressroom | Experimental; tested on SM-F971B, cover and inner screens |
| 9.0 | Clock Style + Dressroom | Clock, fonts, depth, widgets and the Now Bar stack (ClockPack 8.9.65.92); clock blur and foldable profiles need AOD |
| 8.5 | Clock Style + Dressroom | Tested on SM-P613 with a custom ROM |
| 8.5 | AOD + Dressroom | Supported |
| 8.0 | AOD or Clock Style + Dressroom | Experimental, see the [tested APKs](docs/compatibility/ONE_UI_8_0.md) |
| 7.0 | Any combination | Unsupported (support is planned) |

Requires Android 16 or 17 with an LSPosed-compatible framework offering API 102. What works also depends on the installed Dressroom and clock provider versions.

The foldable port was tested with Dressroom 3.0.01.20 and AOD 8.9.57.1 on SM-F971B: saving the clock, depth and separate widget selections work on both screens. Other foldable models and some media and animation cases still need testing, and Z Flip cover screens are not supported. See [foldable support](docs/compatibility/ONE_UI_9_FOLDABLES.md) and [foldable parity](docs/compatibility/FOLDABLE_PARITY.md).

\*Depth needs Samsung's subject and segmentation libraries. It is not supported on A0X, A1X, A2X and pre-Awesome-Intelligence A3X series (and equivalent M and F models), which lack them. I will not bundle those libraries. A custom ROM from a higher-end phone may work, and porting the libraries can too.

## Install

1. Install the module and enable it in LSPosed or Vector.
2. Enable scopes for Dressroom, SystemUI and your device's **AOD** or **Clock Style** app.
3. Reboot, then open the lockscreen editor.
4. Tap the clock for **Advanced**, or use the bottom bar **Advanced** button for **Widgets** and **Extras**. Now Bar, media, lyrics, AOD, blur and updates all live inside Extras.
5. Tap Apply/Done to save. Closing without applying discards the editor draft.

Enable the Samsung live wallpaper scope (`com.samsung.android.wallpaper.live`) as well if you want depth to keep tracking during full-screen AOD wallpaper animations. Without it, or with an unsupported renderer, depth keeps its saved mapping.

For a font file, open **Clock > Advanced > Layout > Typography > Choose font file**. The module keeps a private copy, so the lockscreen never needs access to your Downloads folder.

## Updates

Opening the editor checks GitHub for a newer release, at most once every 15 minutes for automatic checks. Turn on **Pre-release updates** under **Advanced > Extras > Updates**, or install a `dev` build from the `dev` branch, to also be offered pre-release builds and to pick between stable and pre-release when both are newer. Dev builds open a one-time reminder that they are automated, unfinished and unsupported, with an option to stop showing it.

With root granted to Dressroom Advanced, installing a module update reloads the scoped processes by itself, including APKs installed by hand or over ADB, and in-app updates install silently. If the replacement broadcast is missed, opening DIY Studio checks for a pending reload. Without root, reboot after updating so every scoped process loads the new module.

## Known issues

- Subject detection can miss fine details or fail to initialize on some devices, including reported MediaTek setups. Animated and video wallpapers need the on-device NPU segmentation libraries, and any wallpaper that cannot be captured keeps the saved mask.
- Dressroom's main preview can differ from the actual editor and from the lockscreen.
- Foldable cover screen layouts are only validated on the models listed above.

Check the [release notes](https://github.com/BlueOutside/Dressroom-Advanced/releases) for issues affecting a particular version.

## About liquid glass

![BLUR ISNT LIQUID GLASS BRUV](docs/assets/omds.png)

## Building, docs and contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for building and testing, and [docs/](docs/README.md) for the source layout, compatibility audits and research notes. Test suites are listed in [tests/README.md](tests/README.md).

## Credits

- One UI 9 foldable support was contributed by [thatjoshguy67](https://github.com/thatjoshguy67) in [PR #3](https://github.com/BlueOutside/Dressroom-Advanced/pull/3).
- All of the testers on [Telegram](https://t.me/dressr0om) that helped shape 2.0.0 (and future releases).

## License

You can use, study, modify and share the project for free. Keep credit to **BlueOutside / Dressroom Advanced**, share the source of distributed modifications, and do not sell or paywall the code, module or derivatives. Do not pass someone else's work off as your own.

See [LICENSE](LICENSE) for the full terms.
