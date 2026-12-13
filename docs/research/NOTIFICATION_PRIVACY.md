# Notification Hub privacy ownership

SystemUI makes the per-notification decision. The hub reads
`KeyguardNotificationVisibilityProviderImpl.shouldHideNotification(entry)` for
visibility and mirrors the sensitivity expression in
`SensitiveContentCoordinatorImpl.onBeforeRenderList`, using its actual services:
`getRedactionType(entry)`, public mode, dynamic unlock, separate work challenges,
`shouldProtectNotification(entry)` and the feature-gated app-lock policy.
The coordinator's native screenshare SECRET filter also applies. Current-profile
membership and native post identity are checked before using cached content.

Do not use cached `NotificationEntry.mSensitive` as the hub's policy. It starts
true, and Samsung only updates it for entries passing `rowExists()` in the native
render list. Our hub can contain entries with no native row. Both 8.0 and 8.5 use
the same sensitivity expression as 9.0. The inspected 9.5 body can read
`canSwipeToEnter` instead of the legacy dynamic-privacy controller; selection checks
the method's DEX field read and the scene-container feature flag, not the mere
presence of that field (which also exists on older versions).

Policy reads run on the main thread: Samsung's SettingsHelper asserts this even
when called indirectly through `getRedactionType`. Before notifying card listeners,
the bridge builds immutable sanitized snapshots. Publisher workers only consume
snapshots matching the raw source identity and current privacy generation. A miss
requests a main-loop refresh and withholds details without blocking the main thread.
Final publication still rejects a changed privacy generation.

A raw `Notification.VISIBILITY_PRIVATE` declaration does not mean the lockscreen
must currently hide that entry. App/channel exceptions and dynamic unlock can allow
it. Likewise, `getRedactionType()` must be combined with the coordinator's public
mode and dynamic-unlock conditions. Do not layer raw visibility, an unknown ranking
cache, or a global device-lock guess on top of the computed native decision.

The card's explicit Always hide details while locked option may strengthen the
native policy. The legacy mask-sensitive setting remains in saved configurations,
but cannot blanket-mask native-approved entries or disable mandatory redaction.
The editor explains that notification privacy is controlled by system settings.

Protected models contain no private text, conversation history, contact/avatar
image, attachment thumbnail, custom RemoteViews or app action. Native dismissability
is separate. Notification picture caches are never read for a redacted item. A
normal installed app icon remains public.

Fullscreen views initially treat old intent snapshots conservatively. They then
request a fresh sanitized snapshot through a SystemUI-created PendingIntent bound
to the card. The client verifies its creator UID, and the server reads its own
current card configuration and policy. A ResultReceiver returns the fresh data;
only that verified flow uses the fresh-snapshot parser. Old callbacks are discarded
when the request generation or view lifetime changes. Policy invalidation broadcasts
carry no content, target the module package, and are accepted only from senders with
`android.permission.STATUS_BAR_SERVICE`. Screen-off and work-profile closure purge
old snapshots before requesting updated data.

Tests include simultaneous PRIVATE notifications with opposite native app/channel
decisions and stale sensitivity defaults, mixed rendered rows, attachment removal, stale post identity,
legacy versus fresh IPC, and capability stripping. The reference One UI 9 native
classes have been inspected locally; unfamiliar native contracts still fail closed.
