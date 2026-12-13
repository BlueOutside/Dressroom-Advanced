# Native Now Bar cards

## Battery binding correction (2026-12-13)

The Labs availability check required `NowBarItem.setObject(Object)`. The inspected
Samsung SDK instead exposes `getObject(): NowBarItemObject` and
`setObject(NowBarItemObject)`. This incorrectly hid Battery even when the remaining
native dependencies were available. Contact does not use this payload API.

The previous manager lookup also matched a class name ending in `AODBatteryManager`.
That name is obfuscated in the inspected 9.5 beta. `NativeBatteryCardBinding` now
uses the native Battery card's public `getBatteryManager()` return type to find
the unique manager dependency, then the unique `BatteryData` field. The item getter's
return type determines its exact payload setter. No R8 class or field name is pinned.

Binding discovery only inspects metadata and does not initialize native view classes,
invoke the getter, or create a battery manager. Runtime data is copied through the
native typed clone method. An absent manager/data value delays card creation; a
missing or ambiguous contract keeps the toggle unavailable. Shared mutable data is
never substituted when cloning fails.

## Checked providers

The offline declaration audit passes for 13 APKs:

| Family | Providers |
| --- | --- |
| 8.0 | AOD and Clock Style from SM-G990B2 |
| 8.5 | AOD 8.9.32.95, both collected 8.9.36.23 variants; Clock Style 8.9.35.60 |
| 9.0 | AOD 8.9.57.1, 8.9.65.81, 8.9.66.1, 8.9.67.3; Clock Style 8.9.65.92 |
| Intermediate Android 16 | AOD 8.9.28.18 |
| 9.5 beta | AOD 8.9.81.55 |

`scripts/apk-audit/NativeBatteryAudit.java` uses the existing scanner's DEX reader
to check the getter, unique dependencies, typed clone, payload assignability and
setter without executing APK code. Compile it alongside `Scan.java` using the
JADX fat JAR and `.build/module.jar`, then run
`dev.denver.dressroomadvanced.NativeBatteryAudit <provider.apk> ...`.

The JVM binding fixture passes 19 checks, including typed and legacy payload APIs,
independent copies, ambiguity rejection and class-initialization safety. An isolated
process on the One UI 9.0 SM-S948B passes five checks against its installed provider:
metadata binding, native DTO copying, typed item assignment and the corrected
availability gate. It does not instantiate the live card, change Labs settings,
replace the installed module or restart SystemUI. Live appearance remains to be
checked with the new preview.

The signed `3.0.0+native-cards-compat-preview` is installed on the development phone.
After one SystemUI restart, its live capability observation reports Battery and
Contact available. Dynamic Island's normal stability timer returned its guard to
zero. The user confirmed the subsequent broader runtime restart was separate testing.
