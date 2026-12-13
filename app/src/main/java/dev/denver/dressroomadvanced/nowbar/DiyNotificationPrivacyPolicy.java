package dev.denver.dressroomadvanced;

/** Fail-closed combination of native visibility, computed sensitivity and profile availability. */
final class DiyNotificationPrivacyPolicy {
    static final int SHOW = 0;
    static final int REDACT = 1;
    static final int HIDE = 2;

    private DiyNotificationPrivacyPolicy() {}

    static int evaluate(
            Boolean currentProfile,
            Boolean hidden,
            Boolean sensitive,
            Boolean profileLocked) {
        // A notification from an unavailable or different user must not appear at all.
        if (!Boolean.TRUE.equals(currentProfile) || Boolean.TRUE.equals(hidden)) return HIDE;
        if (!Boolean.FALSE.equals(hidden)
                || !Boolean.FALSE.equals(sensitive)
                || !Boolean.FALSE.equals(profileLocked)) return REDACT;
        // Sensitivity is computed from the coordinator's current inputs, rather than
        // mSensitive (which remains at its default for entries with no native row).
        return SHOW;
    }
}
