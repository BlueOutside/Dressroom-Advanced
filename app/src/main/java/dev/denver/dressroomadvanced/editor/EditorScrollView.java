package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.ViewTreeObserver;
import android.widget.ScrollView;

final class EditorScrollView extends ScrollView {
    private final Rect visible = new Rect();
    private ViewTreeObserver observer;
    private boolean touching;
    private final ViewTreeObserver.OnPreDrawListener viewportChanged =
            () -> !updateBottomSpacing();

    EditorScrollView(Context context) {
        super(context);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        updateBottomSpacing();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        observer = getViewTreeObserver();
        // Sheet translations can change clipping without a child layout. Resolve
        // that before painting, never while dispatching a tap into the old frame.
        observer.addOnPreDrawListener(viewportChanged);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (observer != null && observer.isAlive())
            observer.removeOnPreDrawListener(viewportChanged);
        observer = null;
        touching = false;
        super.onDetachedFromWindow();
    }

    private boolean updateBottomSpacing() {
        if (touching || getChildCount() == 0 || !getLocalVisibleRect(visible)) return false;
        int padding = Math.max(0, getHeight() + getScrollY() - visible.bottom);
        if (getPaddingBottom() != padding) {
            setPadding(getPaddingLeft(), getPaddingTop(), getPaddingRight(), padding);
            scrollTo(getScrollX(), getScrollY());
            return true;
        }
        return false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touching = true;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        }
        boolean handled = false;
        try {
            handled = super.dispatchTouchEvent(event);
            return handled;
        } finally {
            if (!handled || event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                touching = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                invalidate(); // Reconcile deferred clipping on the next drawn frame.
            }
        }
    }
}
