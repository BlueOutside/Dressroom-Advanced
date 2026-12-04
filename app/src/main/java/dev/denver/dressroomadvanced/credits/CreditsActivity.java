package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Module-owned credits: no Samsung app dependency or hooks in host processes. */
public final class CreditsActivity extends Activity {
    private CreditsGalaxyView galaxy;
    private LinearLayout details;
    private android.app.Dialog creditDialog;
    private int selected;
    private java.util.List<CreditsCatalog.Entry> entries;
    private final java.util.concurrent.ExecutorService wallpaperWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> wallpaperTask;
    private android.widget.ImageView wallpaper;
    private View wallpaperBlur;
    private CreditsSemBlur semBlur;
    private android.graphics.Bitmap wallpaperImage;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setNavigationBarContrastEnforced(false);
        getWindow().getDecorView().getWindowInsetsController().setSystemBarsAppearance(0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        FrameLayout root = new FrameLayout(this);
        wallpaper = new android.widget.ImageView(this);
        wallpaper.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        wallpaper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        wallpaper.setAlpha(0f);
        root.addView(wallpaper, new FrameLayout.LayoutParams(-1, -1));
        wallpaperBlur = new View(this);
        wallpaperBlur.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(wallpaperBlur, new FrameLayout.LayoutParams(-1, -1));
        View tint = new View(this);
        tint.setBackgroundColor(0x66202028);
        tint.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(tint, new FrameLayout.LayoutParams(-1, -1));
        entries = CreditsCatalog.read(this);
        galaxy = new CreditsGalaxyView(this, entries, this::select);
        root.addView(galaxy, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button back = new Button(this);
        back.setText("\u2039");
        back.setTextColor(Color.WHITE);
        back.setTextSize(28);
        back.setContentDescription(getString(R.string.nowbar_navigate_up));
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(56), dp(56)));
        header.addView(text(getString(R.string.credits_title), 22, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action("\u2212", R.string.credits_zoom_out, () -> galaxy.zoomBy(.8f)));
        header.addView(action("+", R.string.credits_zoom_in, () -> galaxy.zoomBy(1.25f)));
        header.addView(action("\u2316", R.string.credits_reset_view, galaxy::resetView));
        page.addView(header);
        View sceneSpace = new View(this);
        sceneSpace.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) ->
                galaxy.setSceneBounds(l, t, r, b));
        page.addView(sceneSpace, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = text(getString(R.string.credits_hint), 12, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(16), dp(8), dp(16), dp(24));
        page.addView(hint);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        selected = state == null ? 0 : state.getInt("credit", 0);
        selected = Math.max(0, Math.min(entries.size() - 1, selected));
        galaxy.select(selected);
        if (state != null) galaxy.restoreViewport(state.getFloatArray("viewport"));
        wallpaperTask = wallpaperWorker.submit(() -> {
            final android.graphics.Bitmap image;
            try { image = CreditsWallpaper.load(getApplicationContext()); }
            catch (RuntimeException | LinkageError error) {
                android.util.Log.w("DressroomCredits", "Wallpaper preview unavailable", error);
                return;
            }
            if (image == null) return;
            android.util.Log.d("DressroomCredits", "Loaded wallpaper preview "
                    + image.getWidth() + "x" + image.getHeight());
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) { image.recycle(); return; }
                wallpaperImage = image;
                wallpaper.setImageBitmap(image);
                galaxy.setWallpaper(image);
                if (semBlur != null) semBlur.applyCaptured(wallpaperBlur, image, dp(60));
                if (galaxy.motionEnabled()) wallpaper.animate().alpha(1).setDuration(350).start();
                else wallpaper.setAlpha(1f);
            });
        });
    }

    private void select(int index) {
        selected = Math.max(0, Math.min(entries.size() - 1, index));
        galaxy.select(selected);
        if (creditDialog != null) creditDialog.dismiss();
        details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setPadding(dp(24), dp(20), dp(24), dp(20));
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(0xff252528);
        panel.setCornerRadius(dp(28));
        details.setBackground(panel);
        CreditsCatalog.Entry entry = entries.get(selected);
        TextView title = text(entry.name(), 20, true);
        title.setAccessibilityHeading(true);
        details.addView(title);
        TextView body = text(entry.description(), 14, false);
        body.setPadding(0, dp(8), 0, dp(8));
        details.addView(body);
        var links = entry.links().isEmpty()
                ? java.util.List.of(new CreditsCatalog.Link(getString(R.string.credits_open_link), entry.url()))
                : entry.links();
        for (var link : links) addLink(link);
        for (var section : entry.sections()) {
            TextView heading = text(section.title(), 18, true);
            heading.setPadding(0, dp(24), 0, dp(8));
            heading.setAccessibilityHeading(true);
            details.addView(heading);
            TextView description = text(section.description(), 14, false);
            description.setPadding(0, 0, 0, dp(8));
            details.addView(description);
            for (var link : section.links()) addLink(link);
        }
        var metrics = getWindowManager().getCurrentWindowMetrics();
        var bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        int availableHeight = metrics.getBounds().height() - bars.top - bars.bottom;
        final int maxHeight = Math.max(dp(120), Math.round(availableHeight * .72f));
        ScrollView scroll = new ScrollView(this) {
            @Override protected void onMeasure(int width, int height) {
                int limit = View.MeasureSpec.getMode(height) == View.MeasureSpec.UNSPECIFIED
                        ? maxHeight : Math.min(maxHeight, View.MeasureSpec.getSize(height));
                super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST));
            }
        };
        details.setBackground(null);
        scroll.setBackground(panel);
        scroll.setClipToOutline(true);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.addView(details);
        creditDialog = new android.app.Dialog(this);
        creditDialog.setContentView(scroll);
        var window = creditDialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setGravity(Gravity.BOTTOM);
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.15f);
        }
        creditDialog.show();
        if (window != null) window.setLayout(Math.min(metrics.getBounds().width() - bars.left - bars.right - dp(32), dp(480)), -2);

    }

    private void addLink(CreditsCatalog.Link link) {
        Button button = new Button(this);
        button.setText(link.title());
        button.setAllCaps(false);
        button.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link.url()))); }
            catch (android.content.ActivityNotFoundException ignored) {
                android.widget.Toast.makeText(this, R.string.credits_no_browser,
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        button.setMinHeight(dp(48));
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, -2);
        spacing.topMargin = dp(6);
        spacing.bottomMargin = dp(6);
        details.addView(button, spacing);
    }

    private Button action(String glyph, int label, Runnable click) {
        Button button = new Button(this);
        button.setText(glyph);
        button.setTextSize(22);
        button.setTextColor(Color.WHITE);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff), null, null));
        button.setContentDescription(getString(label));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(56)));
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(v -> click.run());
        return button;
    }

    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(bold ? Color.WHITE : 0xffd0c9e6);
        view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return view;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    @Override protected void onResume() {
        super.onResume();
        if (semBlur != null) semBlur.clear(wallpaperBlur);
        semBlur = CreditsSemBlur.create(this);
        if (semBlur != null && wallpaperImage != null)
            semBlur.applyCaptured(wallpaperBlur, wallpaperImage, dp(60));
        // If native blur is unavailable, respect system policy and retain a dim backdrop.
        if (galaxy != null) { galaxy.setSemBlur(semBlur); galaxy.setRunning(true); }
    }
    @Override protected void onPause() { if (galaxy != null) galaxy.setRunning(false); super.onPause(); }
    @Override protected void onDestroy() {
        if (wallpaperTask != null) wallpaperTask.cancel(true);
        wallpaperWorker.shutdownNow();
        if (wallpaper != null) { wallpaper.animate().cancel(); wallpaper.setImageDrawable(null); }
        if (semBlur != null) semBlur.clear(wallpaperBlur);
        if (creditDialog != null) creditDialog.dismiss();
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("credit", selected);
        state.putFloatArray("viewport", galaxy.viewport());
        super.onSaveInstanceState(state);
    }
}
