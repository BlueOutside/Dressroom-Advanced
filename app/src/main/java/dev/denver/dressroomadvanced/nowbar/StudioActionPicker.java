package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** App/URL selection UI. The activity retains worker lifetime and card-edit ownership. */
final class StudioActionPicker {
    record AppEntry(String label, String packageName, Drawable icon) {}

    private final Activity activity;
    private final DiyStudioUi ui;
    private final ExecutorService worker;
    private List<AppEntry> cachedApps;

    StudioActionPicker(Activity activity, DiyStudioUi ui, ExecutorService worker) {
        this.activity = activity;
        this.ui = ui;
        this.worker = worker;
    }

    void showUrl(String existing, Consumer<String> onOk) {
        EditText edit =
                ui.rawInput(
                        "https://example.com",
                        existing,
                        240,
                        false,
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                        null);
        FrameLayout wrap = new FrameLayout(activity);
        wrap.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), 0);
        wrap.addView(edit);
        new AlertDialog.Builder(activity)
                .setTitle(str(R.string.nowbar_enter_url_title))
                .setView(wrap)
                .setPositiveButton(
                        str(R.string.common_save),
                        (d, which) -> {
                            String v = edit.getText().toString().trim();
                            if (!v.isEmpty()) onOk.accept(v);
                        })
                .setNegativeButton(str(R.string.common_cancel), null)
                .show();
    }

    void showShellCommand(String existing, Consumer<String> onOk) {
        EditText edit =
                ui.rawInput(
                        str(R.string.nowbar_shell_command_hint),
                        existing,
                        240,
                        false,
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                        null);
        edit.setTypeface(Typeface.MONOSPACE);
        FrameLayout wrap = new FrameLayout(activity);
        wrap.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), 0);
        wrap.addView(edit);
        new AlertDialog.Builder(activity)
                .setTitle(str(R.string.nowbar_shell_command_title))
                .setView(wrap)
                .setPositiveButton(
                        str(R.string.common_save),
                        (d, which) -> {
                            String v = edit.getText().toString().trim();
                            if (!v.isEmpty()) onOk.accept(v);
                        })
                .setNegativeButton(str(R.string.common_cancel), null)
                .show();
    }

    void showSingleChoiceWithDisabled(
            String title,
            String[] labels,
            boolean[] enabledFlags,
            int checkedIndex,
            IntConsumer onPick,
            Runnable onDisabledTap) {
        ArrayAdapter<String> adapter =
                new ArrayAdapter<>(
                        activity, android.R.layout.simple_list_item_single_choice, labels) {
                    @Override
                    public boolean isEnabled(int position) {
                        return enabledFlags == null
                                || position < 0
                                || position >= enabledFlags.length
                                || enabledFlags[position];
                    }

                    @Override
                    public View getView(int position, View convertView, ViewGroup parent) {
                        View v = super.getView(position, convertView, parent);
                        boolean enabled = isEnabled(position);
                        if (v instanceof CheckedTextView ctv) {
                            ctv.setChecked(position == checkedIndex);
                        }
                        v.setAlpha(enabled ? 1f : 0.42f);
                        return v;
                    }
                };
        AlertDialog dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(title)
                        .setSingleChoiceItems(adapter, checkedIndex, null)
                        .setNegativeButton(str(R.string.common_cancel), null)
                        .create();
        dialog.setOnShowListener(
                d -> {
                    ListView lv = dialog.getListView();
                    if (lv == null) return;
                    lv.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
                    if (checkedIndex >= 0 && checkedIndex < labels.length) {
                        lv.setItemChecked(checkedIndex, true);
                    }
                    lv.setOnItemClickListener(
                            (parent, view, position, id) -> {
                                boolean enabled =
                                        enabledFlags == null
                                                || position < 0
                                                || position >= enabledFlags.length
                                                || enabledFlags[position];
                                if (!enabled) {
                                    if (checkedIndex >= 0 && checkedIndex < labels.length) {
                                        lv.setItemChecked(checkedIndex, true);
                                    }
                                    if (onDisabledTap != null) onDisabledTap.run();
                                    return;
                                }
                                dialog.dismiss();
                                if (onPick != null) onPick.accept(position);
                            });
                });
        dialog.show();
    }

    void showChoiceListWithDisabled(
            String title,
            String[] labels,
            boolean[] enabledFlags,
            IntConsumer onPick,
            Runnable onDisabledTap) {
        ArrayAdapter<String> adapter =
                new ArrayAdapter<>(activity, android.R.layout.select_dialog_item, labels) {
                    @Override
                    public View getView(int position, View convertView, ViewGroup parent) {
                        View v = super.getView(position, convertView, parent);
                        boolean enabled =
                                enabledFlags == null
                                        || position < 0
                                        || position >= enabledFlags.length
                                        || enabledFlags[position];
                        v.setAlpha(enabled ? 1f : 0.42f);
                        return v;
                    }
                };
        AlertDialog dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(title)
                        .setAdapter(adapter, null)
                        .setNegativeButton(str(R.string.common_cancel), null)
                        .create();
        dialog.setOnShowListener(
                d -> {
                    ListView lv = dialog.getListView();
                    if (lv == null) return;
                    lv.setOnItemClickListener(
                            (parent, view, position, id) -> {
                                boolean enabled =
                                        enabledFlags == null
                                                || position < 0
                                                || position >= enabledFlags.length
                                                || enabledFlags[position];
                                if (!enabled) {
                                    if (onDisabledTap != null) onDisabledTap.run();
                                    return;
                                }
                                dialog.dismiss();
                                if (onPick != null) onPick.accept(position);
                            });
                });
        dialog.show();
    }

    void showApps(Consumer<AppEntry> onSelect) {
        if (cachedApps != null) {
            presentAppPickerDialog(cachedApps, onSelect);
            return;
        }
        Toast.makeText(activity, str(R.string.nowbar_loading_apps), Toast.LENGTH_SHORT).show();
        worker.execute(
                () -> {
                    List<AppEntry> loaded = queryInstalledApps();
                    activity.runOnUiThread(
                            () -> {
                                if (activity.isDestroyed()) return;
                                cachedApps = loaded;
                                presentAppPickerDialog(loaded, onSelect);
                            });
                });
    }

    void showMultiApps(Set<String> preselected, Consumer<List<String>> onSave) {
        if (cachedApps != null) {
            presentMultiAppPickerDialog(cachedApps, preselected, onSave);
            return;
        }
        Toast.makeText(activity, str(R.string.nowbar_loading_apps), Toast.LENGTH_SHORT).show();
        worker.execute(
                () -> {
                    List<AppEntry> loaded = queryInstalledApps();
                    activity.runOnUiThread(
                            () -> {
                                if (activity.isDestroyed()) return;
                                cachedApps = loaded;
                                presentMultiAppPickerDialog(loaded, preselected, onSave);
                            });
                });
    }

    private List<AppEntry> queryInstalledApps() {
        PackageManager pm = activity.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
        Map<String, AppEntry> dedup = new LinkedHashMap<>();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg == null || dedup.containsKey(pkg)) continue;
            CharSequence labelCs = ri.loadLabel(pm);
            String label = labelCs == null ? pkg : labelCs.toString();
            Drawable icon = null;
            try {
                icon = ri.loadIcon(pm);
            } catch (Throwable ignored) {
            }
            dedup.put(pkg, new AppEntry(label, pkg, icon));
        }
        List<AppEntry> list = new ArrayList<>(dedup.values());
        list.sort(Comparator.comparing(e -> e.label().toLowerCase(Locale.ROOT)));
        return list;
    }

    private void presentAppPickerDialog(List<AppEntry> apps, Consumer<AppEntry> onSelect) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));

        EditText search =
                ui.rawInput(
                        str(R.string.nowbar_search_apps_hint),
                        "",
                        60,
                        false,
                        InputType.TYPE_CLASS_TEXT,
                        null);
        content.addView(search);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout listLayout = new LinearLayout(activity);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listLayout);
        content.addView(
                scroll,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(340)));

        AlertDialog dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(str(R.string.nowbar_choose_app_title))
                        .setView(content)
                        .setNegativeButton(str(R.string.common_cancel), null)
                        .create();

        Runnable populate =
                () -> {
                    listLayout.removeAllViews();
                    String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                    for (AppEntry app : apps) {
                        if (!q.isEmpty()
                                && !app.label().toLowerCase(Locale.ROOT).contains(q)
                                && !app.packageName().toLowerCase(Locale.ROOT).contains(q)) {
                            continue;
                        }
                        LinearLayout row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10));
                        row.setBackground(ui.listRowRecoil());
                        row.setClickable(true);
                        ui.applyRecoil(row, "sesl_recoil_list_selector", 0.99f);
                        row.setOnClickListener(
                                v -> {
                                    dialog.dismiss();
                                    onSelect.accept(app);
                                });

                        ImageView iv = new ImageView(activity);
                        if (app.icon() != null) iv.setImageDrawable(app.icon());
                        row.addView(iv, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));

                        TextView tv = new TextView(activity);
                        tv.setText(app.label());
                        tv.setTextColor(ui.primaryText);
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                        tv.setSingleLine(true);
                        tv.setEllipsize(TextUtils.TruncateAt.END);
                        LinearLayout.LayoutParams tlp =
                                new LinearLayout.LayoutParams(
                                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        tlp.setMarginStart(ui.dp(12));
                        row.addView(tv, tlp);
                        listLayout.addView(row);
                    }
                };
        populate.run();
        search.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        populate.run();
                    }

                    @Override
                    public void afterTextChanged(Editable s) {}
                });
        dialog.show();
    }

    private void presentMultiAppPickerDialog(
            List<AppEntry> apps, Set<String> preselected, Consumer<List<String>> onSave) {
        Set<String> selected = new LinkedHashSet<>();
        if (preselected != null) selected.addAll(preselected);

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));

        EditText search =
                ui.rawInput(
                        str(R.string.nowbar_search_apps_hint),
                        "",
                        60,
                        false,
                        InputType.TYPE_CLASS_TEXT,
                        null);
        content.addView(search);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout listLayout = new LinearLayout(activity);
        listLayout.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listLayout);
        content.addView(
                scroll,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(340)));

        AlertDialog dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(str(R.string.nowbar_noti_pick_apps_title))
                        .setView(content)
                        .setNeutralButton(str(R.string.common_clear), null)
                        .setNegativeButton(str(R.string.common_cancel), null)
                        .setPositiveButton(
                                str(R.string.common_save),
                                (d, which) -> {
                                    List<String> out = new ArrayList<>(selected);
                                    out.sort(String::compareTo);
                                    if (onSave != null) onSave.accept(out);
                                })
                        .create();

        Runnable populate =
                () -> {
                    listLayout.removeAllViews();
                    String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
                    List<AppEntry> ordered = new ArrayList<>(apps.size());
                    if (q.isEmpty()) {
                        for (AppEntry app : apps) {
                            if (selected.contains(app.packageName())) ordered.add(app);
                        }
                        for (AppEntry app : apps) {
                            if (!selected.contains(app.packageName())) ordered.add(app);
                        }
                    } else {
                        for (AppEntry app : apps) {
                            if (app.label().toLowerCase(Locale.ROOT).contains(q)
                                    || app.packageName().toLowerCase(Locale.ROOT).contains(q)) {
                                ordered.add(app);
                            }
                        }
                    }
                    for (AppEntry app : ordered) {
                        LinearLayout row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10));
                        row.setBackground(ui.listRowRecoil());
                        row.setClickable(true);
                        ui.applyRecoil(row, "sesl_recoil_list_selector", 0.99f);

                        ImageView iv = new ImageView(activity);
                        if (app.icon() != null) iv.setImageDrawable(app.icon());
                        row.addView(iv, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));

                        LinearLayout texts = new LinearLayout(activity);
                        texts.setOrientation(LinearLayout.VERTICAL);
                        LinearLayout.LayoutParams tlp =
                                new LinearLayout.LayoutParams(
                                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        tlp.setMarginStart(ui.dp(12));
                        tlp.setMarginEnd(ui.dp(8));

                        TextView tv = new TextView(activity);
                        tv.setText(app.label());
                        tv.setTextColor(ui.primaryText);
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                        tv.setSingleLine(true);
                        tv.setEllipsize(TextUtils.TruncateAt.END);
                        texts.addView(tv);

                        TextView pkgTv = new TextView(activity);
                        pkgTv.setText(app.packageName());
                        pkgTv.setTextColor(ui.secondaryText);
                        pkgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                        pkgTv.setSingleLine(true);
                        pkgTv.setEllipsize(TextUtils.TruncateAt.END);
                        texts.addView(pkgTv);
                        row.addView(texts, tlp);

                        CheckBox cb = new CheckBox(activity);
                        cb.setClickable(false);
                        cb.setFocusable(false);
                        cb.setChecked(selected.contains(app.packageName()));
                        row.addView(
                                cb,
                                new LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT));

                        row.setOnClickListener(
                                v -> {
                                    String pkg = app.packageName();
                                    boolean nowSelected;
                                    if (selected.contains(pkg)) {
                                        selected.remove(pkg);
                                        nowSelected = false;
                                    } else {
                                        selected.add(pkg);
                                        nowSelected = true;
                                    }
                                    cb.setChecked(nowSelected);
                                });
                        listLayout.addView(row);
                    }
                };
        populate.run();
        search.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        populate.run();
                    }

                    @Override
                    public void afterTextChanged(Editable s) {}
                });
        dialog.setOnShowListener(
                d -> {
                    View clearBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
                    if (clearBtn != null) {
                        clearBtn.setOnClickListener(
                                v -> {
                                    selected.clear();
                                    populate.run();
                                });
                    }
                });
        dialog.show();
    }

    private String str(int resId) {
        return ModuleStrings.get(activity, resId);
    }
}
