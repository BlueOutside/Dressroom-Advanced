package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.LocaleList;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Module-wide tools opened from the editor's More tab. */
public final class ModuleSettingsActivity extends Activity {
    static final String PAGE = "page";
    static final String LANGUAGE = "language";
    static final String STATUS = "status";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private DiyStudioUi ui;
    private LinearLayout body;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new DiyStudioUi(this);
        boolean status = STATUS.equals(getIntent().getStringExtra(PAGE));
        int title = status ? R.string.status_title : R.string.app_language;
        setTitle(title);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(ui.pageBg);
        page.setLayoutDirection(View.LAYOUT_DIRECTION_LOCALE);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        page.addView(ui.toolbar(getString(title), this::finish));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, 0, 0, ui.dp(24));
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(page);
        page.requestApplyInsets();
        int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        if (getWindow().getInsetsController() != null) {
            getWindow().getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : appearance, appearance);
        }
        if (status) refreshStatus();
        else renderLanguage();
    }

    private void renderLanguage() {
        body.removeAllViews();
        body.addView(ui.footerNote(getString(R.string.app_language_summary)));
        LocaleList available = AppLanguage.available(this);
        LocaleList selected = AppLanguage.selection(this);
        LinearLayout group = ui.cardGroup();
        addLanguage(group, getString(R.string.app_language_system), "", selected.isEmpty());
        for (int i = 0; i < available.size(); i++) {
            Locale locale = available.get(i);
            group.addView(ui.insetDivider());
            addLanguage(group, locale.getDisplayName(locale), locale.toLanguageTag(),
                    !selected.isEmpty() && locale.equals(selected.get(0)));
        }
        body.addView(group);
        LinearLayout translate = ui.cardGroup();
        translate.addView(ui.prefRow(getString(R.string.app_language_translate), null, true, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://crowdin.com/project/dressroom")));
            } catch (android.content.ActivityNotFoundException unavailable) {
                Toast.makeText(this, R.string.credits_no_browser, Toast.LENGTH_SHORT).show();
            }
        }));
        body.addView(translate);
    }

    @Override protected void onResume() {
        super.onResume();
        UpdateProcessRelaunch.check(this, false, () -> {});
    }

    private void addLanguage(LinearLayout group, String label, String tag, boolean checked) {
        LinearLayout row = ui.prefRow(label, null, false, () -> {
            AppLanguage.select(this, tag);
            renderLanguage();
        });
        row.addView(ui.createRadioButton(checked));
        row.setStateDescription(getString(checked ? R.string.common_on : R.string.common_off));
        group.addView(row);
    }

    private void refreshStatus() {
        body.removeAllViews();
        body.addView(ui.footerNote(getString(R.string.status_loading)));
        worker.execute(() -> {
            CompatibilityStatus.Report report;
            try { report = CompatibilityStatus.collect(getApplicationContext()); }
            catch (RuntimeException unavailable) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    body.removeAllViews();
                    body.addView(ui.footerNote(getString(R.string.status_unavailable)));
                    addStatusActions(null);
                });
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                body.removeAllViews();
                addStatusActions(report);
                String section = "";
                LinearLayout group = null;
                for (CompatibilityStatus.Row row : report.rows()) {
                    if (!row.section().equals(section)) {
                        section = row.section();
                        body.addView(ui.sectionHeader(section, ""));
                        group = ui.cardGroup();
                        body.addView(group);
                    } else group.addView(ui.insetDivider());
                    group.addView(ui.prefRow(row.title(), row.detail(), false, null));
                }
                body.addView(ui.footerNote(getString(R.string.status_footer)));
            });
        });
    }

    private void addStatusActions(CompatibilityStatus.Report report) {
        LinearLayout actions = ui.cardGroup();
        if (report != null) {
            actions.addView(ui.prefRow(getString(R.string.status_copy),
                    getString(R.string.status_copy_summary), true, () -> {
                        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                        if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText(
                                getString(R.string.status_title), report.text()));
                    }));
            actions.addView(ui.insetDivider());
        }
        actions.addView(ui.prefRow(getString(R.string.status_refresh), null, true, this::refreshStatus));
        body.addView(actions);
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
