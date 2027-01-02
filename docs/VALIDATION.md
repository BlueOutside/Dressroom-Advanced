# Device coverage

These are historical device checks. Repeat them on the release candidate with the installed package versions recorded. The [hook checklist](HOOK_PROGRESS.md) tracks outstanding lifecycle and performance checks.

| Device | Software | Coverage |
| --- | --- | --- |
| SM-S948B | One UI 9.0, Dressroom 3.0.10.38, AOD 8.9.66.1 | Clock, widget, depth and Now Bar development device |
| SM-F971B | One UI 9.0 foldable, Dressroom 3.0.01.20, AOD 8.9.57.1 | Cover and inner screen clock save, depth and separate widget selections tested (experimental) |
| SM-P613 | One UI 8.5 custom ROM, Dressroom 2.9.60.50, Clock Style 8.9.35.60 | Clock Style and large-screen layout development device |
| No device yet | One UI 9.0, Clock Style 8.9.65.92 | APK bindings checked; runtime validation pending |
| No device yet | One UI 8.5, AOD 8.9.32.95 | APK bindings checked; runtime untested |

## Regression checks

- **Updates.** On Android 17 the package shell needed `--` before the stdin path. Check both the root install and the process restart after replacement. See [update ownership](ARCHITECTURE.md#updates-and-the-dev-build-warning).
- **Notifications.** Compare public and redacted notifications on the same lockscreen. Check thumbnails as well as text. Follow the [privacy rules](research/NOTIFICATION_PRIVACY.md).
- **Native cards.** On the SM-S948B the provider reported Battery and Contact available. Check that the cards actually render and update. See [native contracts](compatibility/NATIVE_NOW_BAR_CARDS.md).
- **Tablets.** The SM-P613 popup cleared the keyboard and returned to its original position. Check slider thumb padding at both endpoints.
- **Foldables.** Reopen the cover and main editors separately after saving. Verify the [screen-specific profiles](compatibility/FOLD8_SCREEN_PROFILES.md).

## Reports to reproduce


| Report | Evidence and next check |
| --- | --- |
| Notifications crash on 8.0 | Named listener, visibility and privacy contracts match the saved stock 8.0 SystemUI. Waiting for the reporter's crash stack before attributing the cause. |
| Internal tiles visible but cannot be added with 9.0 AOD on 8.0 | Hybrid APK facade enable/host/rebind/change-ID methods and native tile-controller constructor/creator match the installer. Need the failing tap's runtime result or hook-install error; no speculative signature alias applied. |
| Adding an internal tile makes all widgets smaller | Report tentatively covers editor and lockscreen. No global density/scale mutation tied to internal tile creation was verified. Compare saved scale/grid dimensions and native whole-grid scale before and after the same addition. |
