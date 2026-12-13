package dev.denver.dressroomadvanced;

import java.util.HashMap;
import java.util.Map;

public final class DiyNotificationPrivacyPolicyTest {
    private static int checks;

    private static void check(boolean value, String reason) {
        checks++;
        if (!value) throw new AssertionError(reason);
    }

    private static final class Entry {
        final boolean mSensitive = true;
        final Object row = null;
        int redactionType;
        boolean protectedContent;
        boolean secret;
    }

    private static final class WorkChallenges {
        final Map<Integer, Boolean> values = new HashMap<>();
        private boolean get(int user, boolean fallback) { return values.getOrDefault(user, fallback); }
    }

    private static final class Manager {
        final Map<Integer, Boolean> publicModes = new HashMap<>();
        private final WorkChallenges mUsersWithSeparateWorkChallenge = new WorkChallenges();
        boolean unavailable;
        private int getRedactionType(Entry entry) {
            if (unavailable) throw new IllegalStateException("Fixture service unavailable");
            return entry.redactionType;
        }
        private boolean isLockscreenPublicMode(int user) { return publicModes.getOrDefault(user, false); }
    }

    private static final class Protection {
        private boolean shouldProtectNotification(Entry entry) { return entry.protectedContent; }
    }

    private static final class AppLock {
        boolean hidden;
        int calls;
        private boolean shouldHideNotiForAppLock(Entry entry) { calls++; return hidden; }
    }

    private static final class DynamicPrivacy {
        boolean unlocked;
        int calls;
        private boolean isDynamicallyUnlocked() { calls++; return unlocked; }
    }

    private static final class Settings {
        boolean allow;
        int requestedUser = -10000;
        private boolean isAllowPrivateNotificationsWhenUnsecure(int user) { requestedUser = user; return allow; }
    }

    private static final class ScreenshareFilter {
        boolean active;
        Object lastEntry;
        long lastTime;
        private boolean shouldFilterOut(Entry entry, long time) {
            lastEntry = entry; lastTime = time;
            return active && entry.secret;
        }
    }

    private static final class Coordinator {
        private final Manager lockscreenUserManager = new Manager();
        private final Protection sensitiveNotificationProtectionController = new Protection();
        private final AppLock appLockNotificationController = new AppLock();
        private final DynamicPrivacy dynamicPrivacyController = new DynamicPrivacy();
        private final Settings settingsHelper = new Settings();
        private final ScreenshareFilter screenshareSecretFilter = new ScreenshareFilter();
        private boolean canSwipeToEnter;
    }

    private static void verifyNativeBinding() throws Exception {
        Coordinator c = new Coordinator();
        Manager manager = c.lockscreenUserManager;
        Entry entry = new Entry();
        manager.publicModes.put(0, true);
        var legacy = new DiyNotificationPrivacyBinding(c, false, false, false);
        check(entry.mSensitive && entry.row == null && !legacy.sensitive(entry, 0, 0),
                "An unrendered entry's initial sensitive=true cannot hide native redaction type zero");
        entry.redactionType = 1;
        check(legacy.sensitive(entry, 0, 0), "Nonzero native redaction hides content in public mode");
        entry.redactionType = 2;
        check(legacy.sensitive(entry, 0, 0), "Native OTP redaction type also hides content in public mode");
        manager.publicModes.put(0, false);
        check(!legacy.sensitive(entry, 0, 0), "Redaction capability alone does not hide authenticated content");
        manager.publicModes.put(10, true);
        check(legacy.sensitive(entry, 10, 0), "A profile's public mode applies when the parent is unlocked");
        manager.publicModes.put(0, true);
        c.settingsHelper.allow = true; c.dynamicPrivacyController.unlocked = true;
        check(legacy.sensitive(entry, 0, 0), "Samsung's always-hide feature flag gates the dynamic-unlock exception");
        var samsung = new DiyNotificationPrivacyBinding(c, true, false, false);
        c.settingsHelper.allow = false;
        check(samsung.sensitive(entry, 0, 0), "Disabling private content when unsecure blocks dynamic reveal");
        c.settingsHelper.allow = true; c.dynamicPrivacyController.unlocked = false;
        check(samsung.sensitive(entry, 0, 0), "Enabled settings do not reveal content without native dynamic unlock");
        c.dynamicPrivacyController.unlocked = true;
        check(!samsung.sensitive(entry, 0, 0), "Dynamic unlock reveals the current user's eligible content");
        check(c.settingsHelper.requestedUser == 0, "The unlock setting is read for the selected parent user");
        check(!samsung.sensitive(entry, -1, 0), "USER_ALL content follows authenticated parent unlock");
        check(!samsung.sensitive(entry, 10, 0), "A unified work profile follows dynamic parent unlock");
        manager.mUsersWithSeparateWorkChallenge.values.put(10, true);
        check(samsung.sensitive(entry, 10, 0), "A separate work challenge survives dynamic parent unlock");
        manager.publicModes.put(0, false); manager.publicModes.put(10, false);
        check(!samsung.sensitive(entry, 10, 0), "A separate challenge flag cannot hide a profile already out of public mode");
        entry.redactionType = 0; entry.protectedContent = true;
        check(samsung.sensitive(entry, 0, 0), "Native screen-sharing protection applies without lockscreen redaction");
        entry.protectedContent = false; c.appLockNotificationController.hidden = true;
        check(!samsung.sensitive(entry, 0, 0) && c.appLockNotificationController.calls == 0,
                "App-lock service is not consulted when its native feature flag is disabled");
        var withAppLock = new DiyNotificationPrivacyBinding(c, true, true, false);
        check(withAppLock.sensitive(entry, 0, 0), "Native app lock protects content even while authenticated");
        c.appLockNotificationController.hidden = false;
        check(!withAppLock.sensitive(entry, 0, 0), "Native app-lock allow does not redact other content");
        entry.redactionType = 1; manager.publicModes.put(0, true);
        c.canSwipeToEnter = true; c.dynamicPrivacyController.unlocked = false; c.dynamicPrivacyController.calls = 0;
        var scene = new DiyNotificationPrivacyBinding(c, true, false, true);
        check(!scene.sensitive(entry, 0, 0) && c.dynamicPrivacyController.calls == 0,
                "Scene mode uses canSwipeToEnter=true despite an opposite legacy dynamic-unlock value");
        c.canSwipeToEnter = false; c.dynamicPrivacyController.unlocked = true;
        check(scene.sensitive(entry, 0, 0) && c.dynamicPrivacyController.calls == 0,
                "Scene mode keeps content hidden when canSwipeToEnter=false despite legacy dynamic unlock");
        check(!samsung.sensitive(entry, 0, 0) && c.dynamicPrivacyController.calls == 1,
                "Legacy mode invokes dynamic privacy even when a canSwipeToEnter field exists");
        c.canSwipeToEnter = true; c.dynamicPrivacyController.unlocked = false;
        check(samsung.sensitive(entry, 0, 0), "Legacy mode ignores canSwipeToEnter=true when dynamic privacy is locked");
        entry.secret = true;
        check(!legacy.hidesForScreenshare(entry, 123L), "Secret notifications remain eligible outside screen sharing");
        c.screenshareSecretFilter.active = true; entry.secret = false;
        check(!legacy.hidesForScreenshare(entry, 456L), "Screen sharing does not indiscriminately omit non-secret entries");
        entry.secret = true;
        check(legacy.hidesForScreenshare(entry, 789L), "Native screenshare filter completely omits secret entries");
        check(c.screenshareSecretFilter.lastEntry == entry && c.screenshareSecretFilter.lastTime == 789L,
                "Screenshare filtering forwards the actual entry and long timestamp");
        manager.unavailable = true;
        try {
            legacy.sensitive(entry, 0, 0);
            throw new AssertionError("Unavailable native policy cannot silently authorize content");
        } catch (ReflectiveOperationException expected) { checks++; }
        try {
            new DiyNotificationPrivacyBinding(new Object(), false, false, false);
            throw new AssertionError("Missing native coordinator inputs cannot create an authorizing binding");
        } catch (NoSuchFieldException expected) { checks++; }
    }

    private static void expect(int expected, Boolean current, Boolean hidden, Boolean sensitive,
            Boolean workLocked, String reason) {
        checks++;
        int actual = DiyNotificationPrivacyPolicy.evaluate(current, hidden, sensitive, workLocked);
        if (actual != expected) throw new AssertionError(reason + ": " + actual);
    }

    public static void main(String[] args) throws Exception {
        int show = DiyNotificationPrivacyPolicy.SHOW;
        int redact = DiyNotificationPrivacyPolicy.REDACT;
        int hide = DiyNotificationPrivacyPolicy.HIDE;
        expect(show, true, false, false, false,
                "Computed native policy allows content, including PRIVATE notifications");
        expect(redact, true, false, true, false,
                "Final native sensitivity strips content regardless of device authentication");
        expect(show, true, false, false, false,
                "Computed dynamic-unlock policy restores eligible content");
        expect(hide, true, true, false, false,
                "Native visibility hides secret or policy-blocked entries");
        expect(hide, false, false, false, false,
                "Other users never appear after user switching");
        expect(hide, null, false, false, false,
                "Unknown profile membership cannot expose another user's notifications");
        expect(redact, true, false, false, true,
                "Native allow cannot bypass a locked separate work challenge");
        expect(redact, true, false, false, null,
                "Unknown profile lock state fails closed");
        expect(redact, true, false, null, false,
                "Missing computed native sensitivity fails closed");
        expect(redact, true, null, false, false,
                "Missing visibility policy fails closed");
        expect(hide, true, true, null, null,
                "Known hide remains effective when sensitivity and profile state are unknown");
        expect(hide, false, null, null, null,
                "Unavailable user remains absent when other policy inputs are unknown");
        verifyNativeBinding();
        System.out.println("DiyNotificationPrivacyPolicyTest: " + checks + " checks passed");
    }
}
