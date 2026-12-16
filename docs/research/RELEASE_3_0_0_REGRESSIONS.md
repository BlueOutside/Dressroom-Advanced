# 3.0.0 regression follow-up

## Verified changes

- **DIY hex colors:** valid typed input now updates the card draft without requiring
  the color row's separate Apply button. It keeps the active input mounted. The
  Notifications accent and both effect colors have an attached-view JSON round-trip
  probe, including incomplete/invalid input and black.
- **Notification parsing:** live posts and initial seeding isolate unreadable
  notification payloads. Runtime or missing-API failures cannot escape the module's
  parser into SystemUI. A malformed update drops its stale cached row; later valid
  posts still work. Fixed diagnostic messages contain no app-supplied payload text.
  This is a general crash boundary, not a confirmed fix for the reported 8.0 crash.

The signed `3.0.0+release-fixes-preview` builds successfully. On the One UI 9.0
development phone, the isolated color-input probe passes eight checks and the
notification/privacy probe passes 77. Focused JVM suites pass 306 DIY, 40 privacy
and 12 resource checks. Repository, layout, shim, reflection inventory and
translation guards pass. The module preview itself has not been installed and
SystemUI has not been restarted for this batch.

## Open reports

| Report | Evidence and next check |
| --- | --- |
| Notifications crash on 8.0 | Named listener, visibility and privacy contracts match the saved stock 8.0 SystemUI. Waiting for the reporter's crash stack before attributing the cause. |
| Internal tiles visible but cannot be added with 9.0 AOD on 8.0 | Hybrid APK facade enable/host/rebind/change-ID methods and native tile-controller constructor/creator match the installer. Need the failing tap's runtime result or hook-install error; no speculative signature alias applied. |
| Adding an internal tile makes all widgets smaller | Report tentatively covers editor and lockscreen. No global density/scale mutation tied to internal tile creation was verified. Compare saved scale/grid dimensions and native whole-grid scale before and after the same addition. |

The inspected hybrid packages are the previously supplied modified AOD/Dressroom
pair. Results do not establish parity for every other modified ROM or port. Keep
these reports open until reproduced or confirmed by their reporters.
