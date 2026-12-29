package dev.denver.dressroomadvanced;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.RelativeLayout;
import java.lang.ref.WeakReference;
import java.util.function.Supplier;
import java.util.function.BooleanSupplier;

/** Module entry point only while the main lockscreen editor has no native toolbar. */
final class EditorAdvancedFallback {
    private static final String TAG = "dressroom.advanced.hidden-toolbar";
    static void install(Activity activity, EditorWidgets editor) {
        int rootId = id(activity, "editor_root"), previewId = id(activity, "lock_preview");
        if (rootId == 0 || previewId == 0 || !(activity.findViewById(rootId) instanceof RelativeLayout root)
                || root.findViewWithTag(TAG) != null) return;
        int homeId = id(activity, "home_preview"), panelId = id(activity, "panel_scrim"),
                progressId = id(activity, "progress_layout"), menuId = id(activity, "menu_container"),
                styleId = id(activity, "style_effect_bottom");
        Button advanced = new Button(activity); advanced.setTag(TAG);
        advanced.setText(ModuleStrings.getOrFallback(activity, R.string.common_advanced, "Advanced"));
        advanced.setAllCaps(false); advanced.setVisibility(View.INVISIBLE);
        RelativeLayout.LayoutParams placement = new RelativeLayout.LayoutParams(-2, -2);
        placement.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        placement.addRule(RelativeLayout.CENTER_HORIZONTAL);
        root.addView(advanced, placement);
        WeakReference<Activity> host = new WeakReference<>(activity);
        new Controller(root, advanced, () -> {
            Activity owner = host.get();
            if (owner == null || owner.isFinishing() || owner.isDestroyed()) return null;
            View window = owner.getWindow().getDecorView();
            // panel_scrim is a sibling of editor_root, not its descendant.
            return new Surface(window, window.findViewById(previewId), find(window, homeId),
                    find(window, panelId), find(window, progressId), find(window, menuId), editor.nativeToolbarView(window),
                    find(window, styleId), () -> { Activity current = host.get(); return current != null && editor.entryTargetsLock(current); });
        }, () -> { Activity owner = host.get(); if (owner != null) editor.openFromClock(owner); });
    }

    static final class Surface {
        final View window, preview, home, panel, progress, menu, toolbar, style;
        final BooleanSupplier lockTarget;
        private final Rect visible = new Rect();
        Surface(View window, View preview, View home, View panel, View progress, View menu, View toolbar, View style, BooleanSupplier lockTarget) {
            this.window = window; this.preview = preview; this.home = home;
            this.panel = panel; this.progress = progress; this.menu = menu; this.toolbar = toolbar;
            this.style = style; this.lockTarget = lockTarget;
        }
        boolean eligible(boolean typing) {
            if (typing || !lockTarget.getAsBoolean() || !window.hasWindowFocus() || !painted(preview) || previewContent(home)
                    || present(panel) || present(style) || present(progress) || present(toolbar)) return false;
            if (present(menu) && menu instanceof ViewGroup group)
                for (int i = 0; i < group.getChildCount(); i++) if (present(group.getChildAt(i))) return false;
            return true;
        }
        private boolean present(View view) {
            // An alpha-zero scrim can still own an opening/closing or floating panel.
            return view != null && view.isAttachedToWindow() && view.isShown()
                    && view.getWindowVisibility() == View.VISIBLE && view.getRootView() == window.getRootView();
        }
        private boolean painted(View view) {
            if (!present(view) || view.getWidth() <= 0 || view.getHeight() <= 0) return false;
            float alpha = 1f;
            for (View current = view; current != null;
                    current = current.getParent() instanceof View parent ? parent : null) {
                alpha *= current.getAlpha();
                if (!Float.isFinite(alpha) || alpha <= .01f) return false;
            }
            return view.getGlobalVisibleRect(visible) && !visible.isEmpty();
        }
        private boolean previewContent(View view) {
            if (!painted(view)) return false;
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) if (previewContent(group.getChildAt(i))) return true;
                return false; // The always-visible empty home_preview placeholder is not home mode.
            }
            return true;
        }
    }

    /** Passive native traversals/focus events; no polling or forced preview redraws. */
    static final class Controller implements View.OnAttachStateChangeListener {
        private final RelativeLayout root;
        private final Button button;
        private final Supplier<Surface> resolve;
        private final Runnable open;
        private Surface surface;
        private ViewTreeObserver observer;
        private boolean pending;
        private final Runnable reveal = this::revealIfStable;
        private final ViewTreeObserver.OnGlobalLayoutListener layout = this::refresh;
        private final ViewTreeObserver.OnPreDrawListener draw = () -> { update(); return true; };
        private final ViewTreeObserver.OnWindowFocusChangeListener focus = focused -> update();

        Controller(RelativeLayout root, Button button, Supplier<Surface> resolve, Runnable open) {
            this.root = root; this.button = button; this.resolve = resolve; this.open = open;
            button.setVisibility(View.INVISIBLE);
            button.setOnClickListener(view -> {
                if (button.getVisibility() == View.VISIBLE && eligible()) open.run();
            });
            root.addOnAttachStateChangeListener(this);
            if (root.isAttachedToWindow()) onViewAttachedToWindow(root);
        }
        public void onViewAttachedToWindow(View view) {
            unwatch(); observer = root.getViewTreeObserver();
            observer.addOnGlobalLayoutListener(layout); observer.addOnPreDrawListener(draw);
            observer.addOnWindowFocusChangeListener(focus); refresh();
        }
        public void onViewDetachedFromWindow(View view) {
            unwatch(); surface = null; button.setVisibility(View.INVISIBLE);
        }
        private void unwatch() {
            root.removeCallbacks(reveal);
            pending = false;
            if (observer != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(layout); observer.removeOnPreDrawListener(draw);
                observer.removeOnWindowFocusChangeListener(focus);
            }
            observer = null;
        }
        private void refresh() { surface = resolve.get(); update(); }
        private boolean eligible() {
            WindowInsets insets = root.getRootWindowInsets();
            return surface != null && surface.eligible(insets != null && insets.isVisible(WindowInsets.Type.ime()));
        }
        void revealIfStable() {
            if (!pending) return;
            pending = false;
            root.removeCallbacks(reveal);
            if (!root.isAttachedToWindow()) return;
            surface = resolve.get();
            if (eligible()) button.setVisibility(View.VISIBLE);
        }
        private void update() {
            // Keep the child measured. GONE changes RelativeLayout's layout and can
            // make the native toolbar and the fallback continually replace each other.
            if (!eligible()) {
                if (pending) root.removeCallbacks(reveal);
                pending = false;
                if (button.getVisibility() != View.INVISIBLE) button.setVisibility(View.INVISIBLE);
                return;
            }
            if (!pending && button.getVisibility() != View.VISIBLE)
                pending = root.postDelayed(reveal, 150);
            WindowInsets insets = root.getRootWindowInsets();
            int bottom = Math.round(8 * root.getResources().getDisplayMetrics().density);
            if (insets != null) bottom += Math.max(insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom,
                    insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom);
            if (button.getTranslationY() != -bottom) button.setTranslationY(-bottom);
        }
    }

    private static View find(View root, int id) { return id == 0 ? null : root.findViewById(id); }
    static boolean lockTarget(Object data) {
        if (data == null) return false;
        try { return Reflect.call(data, "getWhich") instanceof Number which && (which.intValue() & 2) != 0; }
        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return false; }
    }
    private static int id(Activity activity, String name) { return activity.getResources().getIdentifier(name, "id", activity.getPackageName()); }
}
