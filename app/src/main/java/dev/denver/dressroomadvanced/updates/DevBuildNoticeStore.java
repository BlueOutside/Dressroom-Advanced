package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

/**
 * Which installed dev build was already acknowledged, and whether the warning was muted.
 *
 * <p>Kept in the module's own preferences instead of a host app, so the answer survives clearing
 * Dressroom data and reaches every scoped process through {@code SettingsProvider}.
 */
final class DevBuildNoticeStore {
    static final String PREFS = "dev_build_notice";
    static final String PREF_ACKNOWLEDGED = "acknowledged_version";
    static final String PREF_MUTED = "muted";

    /** Easter egg odds: one dev build in this many asks for the joke wording instead. */
    static final int JOKE_CHANCE = 1000;

    private DevBuildNoticeStore() {}

    /**
     * True for the automated {@code X.Y.Z-dev.N} builds the dev branch publishes.
     *
     * <p>The channel token has to match exactly, so a surname-style suffix such as
     * {@code 3.0.0-development.4} is not treated as a dev build.
     */
    static boolean isDevBuild(String versionName) {
        if (versionName == null) return false;
        String text = versionName.trim();
        int metadata = text.indexOf('+');
        if (metadata >= 0) text = text.substring(0, metadata);
        int dash = text.indexOf('-');
        if (dash < 0 || dash == text.length() - 1) return false;
        String suffix = text.substring(dash + 1);
        int next = suffix.indexOf('.');
        String channel = next < 0 ? suffix : suffix.substring(0, next);
        return channel.equalsIgnoreCase("dev");
    }

    /** Warn once per installed dev version, unless the user asked not to be warned again. */
    static boolean shouldWarn(String installed, String acknowledged, boolean muted) {
        if (muted || !isDevBuild(installed)) return false;
        return acknowledged == null || !acknowledged.equals(installed);
    }

    /** The joke roll is only consumed when the notice is about to be shown. */
    static boolean isJoke(int roll) {
        return roll == 0;
    }

    static String installedVersionName(Context context) {
        try {
            PackageInfo info =
                    context.getPackageManager().getPackageInfo(UpdateRepository.PACKAGE, 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return "";
        }
    }

    static Bundle preferences(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, 0);
        String installed = installedVersionName(context);
        String acknowledged = prefs.getString(PREF_ACKNOWLEDGED, "");
        if (acknowledged == null) acknowledged = "";
        boolean muted = prefs.getBoolean(PREF_MUTED, false);
        Bundle result = new Bundle();
        result.putString("installed", installed);
        result.putString("acknowledged", acknowledged);
        result.putBoolean("muted", muted);
        boolean show = shouldWarn(installed, acknowledged, muted);
        result.putBoolean("show", show);
        result.putBoolean(
                "joke",
                show
                        && isJoke(
                                java.util.concurrent.ThreadLocalRandom.current()
                                        .nextInt(JOKE_CHANCE)));
        return result;
    }

    /** Stores the answer: the installed version that was acknowledged, or a global mute. */
    static synchronized Bundle acknowledge(Context context, Bundle extras) {
        SharedPreferences.Editor edit = context.getSharedPreferences(PREFS, 0).edit();
        if (extras != null && extras.getBoolean("muted")) {
            edit.putBoolean(PREF_MUTED, true);
        } else if (extras != null) {
            String version = extras.getString("version", "");
            if (version != null && !version.isEmpty()) edit.putString(PREF_ACKNOWLEDGED, version);
        }
        Bundle result = new Bundle();
        result.putBoolean("saved", edit.commit());
        return result;
    }
}
