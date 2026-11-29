package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Warns once per installed dev build that the module is an automated pre-release.
 *
 * <p>Shown by the editor host the same way as the update prompt: one dialog per activity, the
 * same wait for window focus, and neither a tap outside nor the back gesture dismisses it. The
 * deferred check that follows runs once the warning is answered, so the two dialogs cannot
 * stack.
 */
final class DevBuildNotice {
    private static final Set<Activity> checked = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<Activity, WeakReference<AlertDialog>> dialogs = new WeakHashMap<>();
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private DevBuildNotice() {}

    static void check(Activity activity, Runnable next) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!checked.add(activity)) return;
        WeakReference<Activity> host = new WeakReference<>(activity);
        Context context = activity.getApplicationContext();
        worker.execute(
                () -> {
                    Bundle state = read(context);
                    new Handler(Looper.getMainLooper())
                            .post(
                                    () -> {
                                        Activity current = host.get();
                                        if (current == null) return;
                                        decide(current, state, next);
                                    });
                });
    }

    private static Bundle read(Context context) {
        try {
            return context.getContentResolver()
                    .call(SettingsProvider.URI, "getDevBuildNotice", null, null);
        } catch (RuntimeException error) {
            android.util.Log.i(
                    DressroomModule.TAG,
                    "Dev build notice unavailable: " + error.getClass().getSimpleName());
            return null;
        }
    }

    private static void decide(Activity host, Bundle state, Runnable next) {
        if (host.isFinishing() || host.isDestroyed() || !checked.contains(host)) return;
        if (state == null || !state.getBoolean("show")) {
            proceed(next);
            return;
        }
        show(host, state.getString("installed", ""), state.getBoolean("joke"), next, 0);
    }

    private static void show(
            Activity host, String installed, boolean joke, Runnable next, int attempt) {
        if (host.isFinishing() || host.isDestroyed()) return;
        WeakReference<AlertDialog> reference = dialogs.get(host);
        AlertDialog shown = reference == null ? null : reference.get();
        if (shown != null && shown.isShowing()) return;
        if (!host.hasWindowFocus() && attempt < 10) {
            host.getWindow()
                    .getDecorView()
                    .postDelayed(() -> show(host, installed, joke, next, attempt + 1), 500);
            return;
        }
        boolean[] answered = {false};
        AlertDialog dialog =
                new AlertDialog.Builder(host)
                        .setTitle(
                                ModuleStrings.getOrFallback(
                                        host,
                                        R.string.dev_notice_title,
                                        "Dressroom Advanced dev build"))
                        .setMessage(
                                joke ? jokeMessage(host) : warningMessage(host, installed))
                        .setPositiveButton(
                                ModuleStrings.getOrFallback(
                                        host, R.string.dev_notice_button_ack, "I understand"),
                                (ignored, which) -> {
                                    answered[0] = true;
                                    save(host, installed, false);
                                })
                        .setNeutralButton(
                                ModuleStrings.getOrFallback(
                                        host, R.string.dev_notice_button_mute, "Do not show again"),
                                (ignored, which) -> {
                                    answered[0] = true;
                                    save(host, installed, true);
                                })
                        .create();
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(
                ignored -> {
                    dialogs.remove(host);
                    if (answered[0]) proceed(next);
                });
        try {
            dialog.show();
        } catch (RuntimeException error) {
            android.util.Log.w(DressroomModule.TAG, "Dev build notice could not attach", error);
            proceed(next);
            return;
        }
        dialogs.put(host, new WeakReference<>(dialog));
    }

    private static String warningMessage(Activity host, String installed) {
        return ModuleStrings.getOrFallback(
                host,
                R.string.dev_notice_message,
                "You are running %1$s, an automated build of the dev branch."
                        + "\n\nDev builds ship unfinished features, can misbehave at any time, and"
                        + " get no support. Switch off Pre-release updates in Advanced > Extras >"
                        + " Updates, or install a stable release from GitHub, when you want a build"
                        + " meant for daily use.",
                installed);
    }

    /** One dev build in a thousand gets asked politely instead. */
    private static String jokeMessage(Activity host) {
        return ModuleStrings.getOrFallback(
                host,
                R.string.dev_notice_message_joke,
                "yo saar, dis dev build, we might uninstall your systemUi if we want to");
    }

    private static void save(Activity host, String version, boolean muted) {
        Context context = host.getApplicationContext();
        worker.execute(
                () -> {
                    Bundle extras = new Bundle();
                    extras.putString("version", version);
                    extras.putBoolean("muted", muted);
                    try {
                        context.getContentResolver()
                                .call(
                                        SettingsProvider.URI,
                                        "acknowledgeDevBuildNotice",
                                        null,
                                        extras);
                    } catch (RuntimeException error) {
                        android.util.Log.i(
                                DressroomModule.TAG,
                                "Dev build notice was not saved: "
                                        + error.getClass().getSimpleName());
                    }
                });
    }

    private static void proceed(Runnable next) {
        if (next == null) return;
        try {
            next.run();
        } catch (RuntimeException error) {
            android.util.Log.w(DressroomModule.TAG, "Deferred update check failed", error);
        }
    }

    static void close(Activity activity) {
        checked.remove(activity);
        WeakReference<AlertDialog> reference = dialogs.remove(activity);
        AlertDialog dialog = reference == null ? null : reference.get();
        if (dialog == null) return;
        try {
            dialog.dismiss();
        } catch (RuntimeException error) {
            android.util.Log.w(DressroomModule.TAG, "Dev build notice cleanup failed", error);
        }
    }
}
