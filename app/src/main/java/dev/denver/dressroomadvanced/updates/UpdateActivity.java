package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Executors;

/** Owns the download and installer permission, not the hooked editor process. */
public final class UpdateActivity extends Activity {
    private static final String ACTION_INSTALL_RESULT =
            "dev.denver.dressroomadvanced.action.UPDATE_INSTALL_RESULT";
    private static final java.util.concurrent.ExecutorService worker =
            Executors.newSingleThreadExecutor();
    private volatile boolean cancelled;
    private AlertDialog dialog;
    private File ready;
    private long targetVersionCode = -1L;
    private boolean waiting;
    private boolean installing;
    private ProgressBar progress;
    private TextView percent;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        if (window != null) {
            window.setDimAmount(0f);
            window.setNavigationBarContrastEnforced(false);
        }
        if (handleInstallCallback(getIntent())) return;
        waiting = state != null && state.getBoolean("waiting");
        targetVersionCode = state == null ? -1L : state.getLong("targetVersionCode", -1L);
        org.json.JSONObject release;
        try {
            release = UpdateRepository.authorized(this, getIntent().getStringExtra("token"));
        } catch (Exception error) {
            closeHost();
            return;
        }
        if (state != null && state.getBoolean("ready")) {
            if (targetVersionCode > 0
                    && UpdateRepository.installedVersionCode(this) >= targetVersionCode) {
                closeHost();
                return;
            }
            ready = UpdateRepository.apk(this);
            if (!ready.isFile()) {
                if (waiting) closeHost();
                else error(ModuleStrings.get(this, R.string.update_file_unavailable));
                return;
            }
            if (!waiting) {
                showProgressDialog();
                installReady();
            }
            return;
        }
        showProgressDialog();
        Context appContext = getApplicationContext();
        worker.execute(
                () -> {
                    try {
                        File file =
                                UpdateRepository.download(
                                        appContext,
                                        release,
                                        new UpdateRepository.Progress() {
                                            public boolean cancelled() {
                                                return cancelled;
                                            }

                                            public void update(int value) {
                                                runOnUiThread(
                                                        () -> {
                                                            if (!isDestroyed()) {
                                                                progress.setProgress(value);
                                                                percent.setText(value + "%");
                                                            }
                                                        });
                                            }
                                        });
                        if (cancelled || isDestroyed()) return;
                        long targetCode = UpdateRepository.archiveVersionCode(appContext, file);
                        runOnUiThread(
                                () -> {
                                    if (cancelled || isDestroyed()) return;
                                    ready = file;
                                    targetVersionCode = targetCode;
                                    installReady();
                                });
                    } catch (Exception error) {
                        runOnUiThread(
                                () -> {
                                    if (!cancelled && !isDestroyed()) error(error.getMessage());
                                });
                    }
                });
    }

    private void showProgressDialog() {
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(padding, padding / 2, padding, padding / 2);
        progress =
                new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        percent = new TextView(this);
        percent.setText("0%");
        content.addView(progress, new LinearLayout.LayoutParams(-1, -2));
        content.addView(percent);
        dialog =
                new AlertDialog.Builder(this)
                        .setTitle(ModuleStrings.get(this, R.string.update_downloading_title))
                        .setView(content)
                        .setNegativeButton(
                                ModuleStrings.get(this, R.string.common_cancel),
                                (d, which) -> cancelAndClose())
                        .setOnCancelListener(
                                d -> cancelAndClose())
                        .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    /** Used by both a finished download and a restored updater activity. */
    private void installReady() {
        if (cancelled || isFinishing() || isDestroyed() || installing) return;
        if (targetVersionCode > 0
                && UpdateRepository.installedVersionCode(this) >= targetVersionCode) {
            closeHost();
            return;
        }
        if (ready == null || !ready.isFile()) {
            error(ModuleStrings.get(this, R.string.update_file_unavailable));
            return;
        }
        installing = true;
        if (dialog != null) {
            dialog.setTitle(ModuleStrings.get(this, R.string.update_installing_title));
            progress.setIndeterminate(true);
            percent.setText(ModuleStrings.get(this, R.string.update_checking_root));
        }
        File file = ready;
        long targetCode = targetVersionCode;
        Context appContext = getApplicationContext();
        worker.execute(() -> {
            try {
                // A previous activity can finish installing while this request waits on the worker.
                if (targetCode > 0 && UpdateRepository.installedVersionCode(appContext) >= targetCode) {
                    runOnUiThread(() -> {
                        if (!isDestroyed()) closeHost();
                    });
                    return;
                }
                RootUpdater.CommandResult root = RootUpdater.rootStatus();
                if (cancelled || isDestroyed()) return;
                if (!RootUpdater.isRootOutput(root)) {
                    logRootFallback("Root check", root);
                    fallbackToSystemInstaller();
                    return;
                }
                runOnUiThread(() -> {
                    if (cancelled || isDestroyed() || dialog == null) return;
                    dialog.setCancelable(false);
                    Button negative = dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
                    if (negative != null) negative.setEnabled(false);
                    percent.setText(ModuleStrings.get(this, R.string.update_installing_root));
                });
                RootUpdater.CommandResult result = RootUpdater.installApk(file);
                if (RootUpdater.isInstallSuccess(result)) {
                    runOnUiThread(() -> {
                        if (!isDestroyed()) closeHost();
                    });
                } else {
                    logRootFallback("Root install", result);
                    fallbackToSystemInstaller();
                }
            } catch (RuntimeException error) {
                android.util.Log.w(DressroomModule.TAG, "Root update failed", error);
                fallbackToSystemInstaller();
            }
        });
    }

    private void fallbackToSystemInstaller() {
        runOnUiThread(() -> {
            if (cancelled || isDestroyed()) return;
            installing = false;
            dismissDialog();
            launchSystemInstaller();
        });
    }

    private static void logRootFallback(String stage, RootUpdater.CommandResult result) {
        android.util.Log.w(DressroomModule.TAG, stage + ", falling back to package installer: exit="
                + result.exitCode() + ", timedOut=" + result.timedOut()
                + ", output=" + result.output());
    }

    private void cancelAndClose() {
        cancelled = true;
        closeHost();
    }

    private void launchSystemInstaller() {
        if (isFinishing() || isDestroyed()) return;
        if (ready == null || !ready.isFile()) {
            error(ModuleStrings.get(this, R.string.update_file_unavailable));
            return;
        }
        try {
            if (!getPackageManager().canRequestPackageInstalls()) {
                waiting = true;
                startActivityForResult(
                        new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName())),
                        1);
                return;
            }
            File apk = ready;
            waiting = true;
            Context appContext = getApplicationContext();
            worker.execute(
                    () -> {
                        PackageInstaller installer = appContext.getPackageManager().getPackageInstaller();
                        PackageInstaller.Session session = null;
                        try {
                            PackageInstaller.SessionParams params =
                                    new PackageInstaller.SessionParams(
                                            PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                            params.setAppPackageName(appContext.getPackageName());
                            params.setSize(apk.length());
                            int sessionId = installer.createSession(params);
                            session = installer.openSession(sessionId);
                            try (InputStream in = new FileInputStream(apk);
                                    OutputStream out =
                                            session.openWrite("update.apk", 0, apk.length())) {
                                byte[] buffer = new byte[65536];
                                int read;
                                while ((read = in.read(buffer)) >= 0) {
                                    if (cancelled) {
                                        session.abandon();
                                        return;
                                    }
                                    out.write(buffer, 0, read);
                                }
                                session.fsync(out);
                            }
                            Intent callback =
                                    new Intent(appContext, UpdateActivity.class)
                                            .setAction(ACTION_INSTALL_RESULT);
                            PendingIntent statusReceiver =
                                    PendingIntent.getActivity(
                                            appContext,
                                            sessionId,
                                            callback,
                                            PendingIntent.FLAG_UPDATE_CURRENT
                                                    | PendingIntent.FLAG_MUTABLE);
                            session.commit(statusReceiver.getIntentSender());
                            session.close();
                            session = null;
                        } catch (IOException | RuntimeException error) {
                            if (session != null) {
                                try {
                                    session.abandon();
                                } catch (RuntimeException ignored) {
                                }
                            }
                            runOnUiThread(
                                    () -> {
                                        if (!cancelled && !isDestroyed()) {
                                            error(
                                                    ModuleStrings.get(
                                                            this,
                                                            R.string.update_installer_open_failed));
                                        }
                                    });
                        }
                    });
        } catch (RuntimeException error) {
            error(ModuleStrings.get(this, R.string.update_installer_open_failed));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleInstallCallback(intent);
    }

    private boolean handleInstallCallback(Intent intent) {
        if (intent == null || !ACTION_INSTALL_RESULT.equals(intent.getAction())) return false;
        int status =
                intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            if (confirm == null) {
                error(ModuleStrings.get(this, R.string.update_installer_open_failed));
                return true;
            }
            try {
                waiting = true;
                startActivity(confirm);
            } catch (RuntimeException err) {
                error(ModuleStrings.get(this, R.string.update_installer_open_failed));
            }
            return true;
        }
        waiting = false;
        if (status == PackageInstaller.STATUS_SUCCESS
                || status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            closeHost();
        } else {
            String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            error(
                    detail != null && !detail.isBlank()
                            ? detail
                            : ModuleStrings.get(this, R.string.update_installer_open_failed));
        }
        return true;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        waiting = false;
        if (request == 1) {
            if (getPackageManager().canRequestPackageInstalls()) {
                launchSystemInstaller();
            } else {
                error(ModuleStrings.get(this, R.string.update_allow_install_permission));
            }
        } else if (request == 2) {
            closeHost();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("ready", ready != null);
        state.putBoolean("waiting", waiting);
        state.putLong("targetVersionCode", targetVersionCode);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        cancelled = true;
        dismissDialog();
        super.onDestroy();
    }

    private void dismissDialog() {
        if (dialog != null) {
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (RuntimeException ignored) {
            }
            dialog = null;
        }
    }

    private void closeHost() {
        dismissDialog();
        if (!isFinishing()) finishAndRemoveTask();
    }

    private void error(String message) {
        waiting = false;
        if (cancelled || isFinishing() || isDestroyed()) return;
        dismissDialog();
        dialog =
                new AlertDialog.Builder(this)
                        .setTitle(ModuleStrings.get(this, R.string.update_failed_title))
                        .setMessage(
                                message == null
                                        ? ModuleStrings.get(this, R.string.update_failed_generic)
                                        : message)
                        .setPositiveButton(
                                ModuleStrings.get(this, R.string.common_ok), (d, which) -> closeHost())
                        .setOnCancelListener(d -> closeHost())
                        .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }
}
