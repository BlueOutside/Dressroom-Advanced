package dev.denver.dressroomadvanced.lyrics;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;

/** Follows only the native output button's branch; common parent fades are inherited. */
final class LyricsButtonPresentation implements View.OnAttachStateChangeListener {
    private final View button;
    private WeakReference<ViewGroup> host = new WeakReference<>(null);
    private WeakReference<View> output = new WeakReference<>(null);
    private ViewTreeObserver observer;
    private boolean available = true;
    private final ViewTreeObserver.OnGlobalLayoutListener layout = this::resolve;
    private final ViewTreeObserver.OnPreDrawListener draw = () -> { sync(); return true; };

    LyricsButtonPresentation(View button) {
        this.button = button;
        button.addOnAttachStateChangeListener(this);
    }

    void bind(ViewGroup controls) {
        host = new WeakReference<>(controls);
        resolve();
    }

    void available(boolean value) {
        available = value;
        sync();
    }

    @Override public void onViewAttachedToWindow(View view) {
        unwatch();
        observer = button.getViewTreeObserver();
        observer.addOnGlobalLayoutListener(layout);
        observer.addOnPreDrawListener(draw);
        resolve();
    }

    @Override public void onViewDetachedFromWindow(View view) {
        unwatch();
        output.clear();
    }

    private void unwatch() {
        if (observer != null && observer.isAlive()) {
            observer.removeOnGlobalLayoutListener(layout);
            observer.removeOnPreDrawListener(draw);
        }
        observer = null;
    }

    private void resolve() {
        ViewGroup controls = host.get();
        View source = find(controls, "now_bar_media_output");
        if (source == null) source = find(controls, "facewidget_music_page_media_output_btn");
        if (source == null) source = find(controls, "now_bar_media_output_background");
        output = new WeakReference<>(source);
        sync();
    }

    private void sync() {
        ViewGroup controls = host.get();
        View source = output.get();
        float alpha = 1f;
        int visibility = View.VISIBLE;
        if (controls != null && source != null) {
            View current = source;
            for (; current != null && current != controls;
                    current = current.getParent() instanceof View parent ? parent : null) {
                alpha *= current.getAlpha();
                if (current.getVisibility() != View.VISIBLE) visibility = current.getVisibility();
            }
            if (current != controls) { alpha = 1f; visibility = View.VISIBLE; }
        }
        alpha = Float.isFinite(alpha) ? Math.max(0f, Math.min(1f, alpha)) : 0f;
        if (!available) visibility = View.GONE;
        else if (visibility == View.VISIBLE && alpha == 0f) visibility = View.INVISIBLE;
        if (button.getAlpha() != alpha) button.setAlpha(alpha);
        if (button.getVisibility() != visibility) button.setVisibility(visibility);
    }

    private View find(View view, String name) {
        if (view == null || view == button) return null;
        try {
            if (view.getId() != View.NO_ID
                    && name.equals(view.getResources().getResourceEntryName(view.getId()))) return view;
        } catch (android.content.res.Resources.NotFoundException ignored) {}
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
