package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Matrix;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

public final class EditorScrollProbe {
    private static int checks;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    private static void layout(FrameLayout root, int height) {
        for (int i = 0; i < 3; i++) {
            root.measure(
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 400, height);
        }
    }

    static void run(Context context, AndroidProbeActivity.Scene scene) {
        checks = 0;
        FrameLayout root = new FrameLayout(context);
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        root.addView(sheet, new FrameLayout.LayoutParams(400, 300));
        sheet.addView(new View(context), new LinearLayout.LayoutParams(-1, 40));
        EditorScrollView scroll = new EditorScrollView(context);
        scroll.setSmoothScrollingEnabled(false);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, 260));
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int base = Math.round(16 * context.getResources().getDisplayMetrics().density);
        content.setPadding(0, 0, 0, base);
        scroll.addView(content);
        content.addView(new View(context), new LinearLayout.LayoutParams(-1, 700));
        View last = new View(context);
        content.addView(last, new LinearLayout.LayoutParams(-1, 40));
        layout(root, 200);
        Rect visible = new Rect();
        check(scroll.getLocalVisibleRect(visible), "Viewport not visible");
        check(visible.height() == 160, "Fixture must clip 100 pixels of the measured viewport");
        check(scroll.getPaddingBottom() == 100, "Scroll range omitted parent clipping");
        scroll.fullScroll(View.FOCUS_DOWN);
        Rect row = new Rect();
        boolean shown = last.getGlobalVisibleRect(row);
        check(
                shown && row.height() == 40,
                "Last row remains clipped at maximum scroll: row="
                        + row
                        + " scroll="
                        + scroll.getScrollY()
                        + " content="
                        + content.getHeight()
                        + " padding="
                        + content.getPaddingBottom()
                        + " last="
                        + last.getTop()
                        + "/"
                        + last.getBottom());
        check(row.bottom <= 200 - base, "Last row has no visible bottom spacing");
        scroll.requestLayout();
        layout(root, 200);
        check(scroll.getPaddingBottom() == 100, "Scrolling changed the clipping inset");
        scroll.requestLayout();
        layout(root, 400);
        check(
                scroll.getPaddingBottom() == 0,
                "Extra scroll range remained after the parent expanded");
        scroll.requestLayout();
        layout(root, 200);
        check(scroll.getPaddingBottom() == 100, "Repeated sheet resizing accumulated padding");
        touchAfterSheetMoves(context, scene);
        System.out.println("Editor clipped viewport: " + checks + " checks passed");
    }

    private static void touchAfterSheetMoves(Context context, AndroidProbeActivity.Scene scene) {
        FrameLayout root = new FrameLayout(context);
        LinearLayout sheet = new LinearLayout(context);
        sheet.setOrientation(LinearLayout.VERTICAL);
        root.addView(sheet, new FrameLayout.LayoutParams(400, 300));
        sheet.addView(new View(context), new LinearLayout.LayoutParams(-1, 40));
        EditorScrollView scroll = new EditorScrollView(context);
        scroll.setSmoothScrollingEnabled(false);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, 260));
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        int[] touched = {-1, -1};
        View last = null;
        for (int i = 0; i < 20; i++) {
            int row = i;
            View button = new View(context) {
                @Override public boolean onTouchEvent(MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) touched[0] = row;
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) touched[1] = row;
                    return super.onTouchEvent(event);
                }
            };
            button.setClickable(true);
            content.addView(button, new LinearLayout.LayoutParams(-1, 40));
            last = button;
        }
        scene.attach(root, 400, 200);
        layout(root, 200);
        scroll.fullScroll(View.FOCUS_DOWN);
        // Native sheets can translate without laying out their children again.
        sheet.setTranslationY(-80);
        Rect drawn = new Rect();
        check(last.getGlobalVisibleRect(drawn) && drawn.height() == 40,
                "Translated sheet must expose the last button");
        float[] point = centerInRoot(root, last);
        int before = scroll.getScrollY();
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP,
                point[0], point[1], 0);
        try {
            root.dispatchTouchEvent(down);
            check(scroll.getScrollY() == before,
                    "Tap moved content before hit testing: " + before + " -> " + scroll.getScrollY());
            root.getViewTreeObserver().dispatchOnPreDraw();
            check(scroll.getScrollY() == before, "Viewport adjustment moved the target during a tap");
            root.dispatchTouchEvent(up);
            check(touched[0] == 19 && touched[1] == 19,
                    "Tap reached another row instead of the drawn button: " + touched[0] + "/" + touched[1]);
        } finally {
            down.recycle();
            up.recycle();
        }
        check(root.getViewTreeObserver().dispatchOnPreDraw(),
                "Changed clipping should defer painting until its layout is updated");
        check(scroll.getPaddingBottom() == 20 && scroll.getScrollY() == before - 80,
                "Translated sheet clipping was not reconciled before drawing");
        layout(root, 200);
        check(!root.getViewTreeObserver().dispatchOnPreDraw(),
                "Settled sheet kept cancelling drawing");
        point = centerInRoot(root, last);
        down = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, point[0], point[1], 0);
        touched[0] = touched[1] = -1;
        try {
            root.dispatchTouchEvent(down);
            root.dispatchTouchEvent(up);
            check(touched[0] == 19 && touched[1] == 19,
                    "Settled button and touch target disagree: " + touched[0] + "/" + touched[1]);
        } finally {
            down.recycle();
            up.recycle();
            scene.root.removeView(root);
        }
    }

    private static float[] centerInRoot(View root, View child) {
        Matrix childToGlobal = new Matrix(), globalToRoot = new Matrix();
        child.transformMatrixToGlobal(childToGlobal);
        root.transformMatrixToGlobal(globalToRoot);
        check(globalToRoot.invert(globalToRoot), "Root matrix must be invertible");
        float[] point = {child.getWidth() / 2f, child.getHeight() / 2f};
        childToGlobal.mapPoints(point);
        globalToRoot.mapPoints(point);
        return point;
    }
}
