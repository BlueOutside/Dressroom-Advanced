package dev.denver.dressroomadvanced;

/** Reads the native coordinator's inputs even when an entry has no rendered Samsung row. */
final class DiyNotificationPrivacyBinding {
    final Object coordinator;
    private final Object manager;
    private final Object protection;
    private final Object appLock;
    private final Object dynamicPrivacy;
    private final Object settings;
    private final Object screenshareFilter;
    private final boolean alwaysHideSensitive;
    private final boolean appLockEnabled;
    private final boolean sceneUnlock;

    DiyNotificationPrivacyBinding(Object coordinator, boolean alwaysHideSensitive,
            boolean appLockEnabled, boolean sceneUnlock) throws ReflectiveOperationException {
        this.coordinator = coordinator;
        this.alwaysHideSensitive = alwaysHideSensitive;
        this.appLockEnabled = appLockEnabled;
        this.sceneUnlock = sceneUnlock;
        manager = Reflect.field(coordinator, "lockscreenUserManager");
        protection = Reflect.field(coordinator, "sensitiveNotificationProtectionController");
        appLock = appLockEnabled ? Reflect.field(coordinator, "appLockNotificationController") : null;
        dynamicPrivacy = Reflect.field(coordinator, "dynamicPrivacyController");
        settings = Reflect.field(coordinator, "settingsHelper");
        screenshareFilter = Reflect.field(coordinator, "screenshareSecretFilter");
    }

    boolean hidesForScreenshare(Object entry, long now) throws ReflectiveOperationException {
        return (Boolean) Reflect.call(screenshareFilter, "shouldFilterOut", entry, now);
    }

    boolean sensitive(Object entry, int userId, int currentUser) throws ReflectiveOperationException {
        // Call Samsung's actual services: these include channel/app visibility overrides,
        // device policy, OTP redaction, app lock and screen-sharing exceptions.
        if ((Boolean) Reflect.call(protection, "shouldProtectNotification", entry)) return true;
        if (appLockEnabled
                && (Boolean) Reflect.call(appLock, "shouldHideNotiForAppLock", entry)) return true;
        if (((Number) Reflect.call(manager, "getRedactionType", entry)).intValue() == 0) return false;

        boolean publicMode = (Boolean) Reflect.call(manager, "isLockscreenPublicMode", currentUser)
                || (Boolean) Reflect.call(manager, "isLockscreenPublicMode", userId);
        if (publicMode && alwaysHideSensitive
                && (Boolean) Reflect.call(settings, "isAllowPrivateNotificationsWhenUnsecure", currentUser)) {
            boolean dynamicallyUnlocked = sceneUnlock
                    ? (Boolean) Reflect.field(coordinator, "canSwipeToEnter")
                    : (Boolean) Reflect.call(dynamicPrivacy, "isDynamicallyUnlocked");
            if (dynamicallyUnlocked) {
                publicMode = userId != currentUser && userId != -1
                        && (Boolean) Reflect.call(Reflect.field(manager, "mUsersWithSeparateWorkChallenge"),
                                "get", userId, false);
            }
        }
        return publicMode;
    }
}
