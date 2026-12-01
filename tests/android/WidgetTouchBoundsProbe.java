package dev.denver.dressroomadvanced;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.os.Bundle;
import android.view.MotionEvent;
import android.widget.FrameLayout;

/** A translated/scaled widget beyond an unchanged parent must receive one normal event stream. */
public final class WidgetTouchBoundsProbe {
    public static void run(Context context) throws Throwable {
        FrameLayout root = new FrameLayout(context), oldParent = new FrameLayout(context),
                grid = new FrameLayout(context);
        oldParent.setClipChildren(false); grid.setClipChildren(false);
        AppWidgetHostView host = new AppWidgetHostView(context);
        root.addView(oldParent); oldParent.addView(grid); grid.addView(host);
        root.layout(50, 40, 250, 140); oldParent.layout(0, 0, 200, 100);
        grid.layout(0, 0, 200, 100); grid.setTranslationY(150);
        host.layout(20, 0, 100, 60); host.setPivotX(0); host.setPivotY(0);
        host.setScaleX(.8f); host.setScaleY(1.2f);
        int[] calls = {0}, lastAction = {-1}; float[] local = new float[2];
        host.setOnTouchListener((view, event) -> {
            WidgetTouchBounds.hostEvent(view, event);
            calls[0]++; local[0] = event.getX(); local[1] = event.getY();
            lastAction[0] = event.getActionMasked(); return true;
        });
        Bundle placement = new Bundle(); placement.putInt("anchor", 5);
        WidgetPlacement.apply(root, placement, null);
        MotionEvent down = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, 40, 170, 0);
        MotionEvent up = MotionEvent.obtain(100, 150, MotionEvent.ACTION_UP, 40, 170, 0);
        try {
            boolean nativeHandled = root.dispatchTouchEvent(down);
            check(!nativeHandled && calls[0] == 0, "Fixture did not reproduce the stale ancestor hit bounds");
            check(WidgetTouchBounds.contains(root, 90, 210), "Moved/scaled widget is missing from global hit bounds");
            check(!WidgetTouchBounds.contains(root, 55, 60), "Empty original parent area became a widget hit");
            check(WidgetTouchBounds.dispatchNative(root, down, root::dispatchTouchEvent, null), "Moved widget rejected fallback DOWN");
            check(calls[0] == 1 && Math.abs(local[0] - 25) < .1 && Math.abs(local[1] - 16.6667) < .1,
                    "Fallback did not map the event into the widget's actual local coordinates");
            check(Boolean.TRUE.equals(WidgetTouchBounds.continueGesture(root, up)) && calls[0] == 2
                    && lastAction[0] == MotionEvent.ACTION_UP, "Accepted gesture lost its UP");
            check(WidgetTouchBounds.continueGesture(root, up) == null, "Finished gesture retained ownership");
            int before = calls[0];
            check(WidgetTouchBounds.dispatchNative(root, down, event -> true, null) && calls[0] == before,
                    "Already handled native input was dispatched twice");
            check(WidgetTouchBounds.dispatchNative(root, down, root::dispatchTouchEvent, null), "Second gesture failed");
            WidgetTouchBounds.cancel(root, down);
            check(lastAction[0] == MotionEvent.ACTION_CANCEL && WidgetTouchBounds.continueGesture(root, up) == null,
                    "Enabling the click blocker would leave a pressed widget behind");
            int beforeConsumed = calls[0];
            int[] cancels = {0};
            WidgetTouchBounds.monitor(host.getClass());
            check(WidgetTouchBounds.dispatchNative(root, down, event -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    WidgetTouchBounds.gridEvent(grid, event);
                    return true; // Samsung's grid long-press detector consumes DOWN.
                }
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) cancels[0]++;
                return true;
            }, null), "Consumed grid DOWN did not reach the real host");
            check(calls[0] == beforeConsumed + 1 && cancels[0] == 1,
                    "Grid repair duplicated delivery or failed to cancel the obsolete native gesture");
            check(WidgetTouchBounds.dispatchNative(root, up, event -> {
                throw new AssertionError("Owned UP fell back into native grid detector");
            }, null), "Repaired consumed gesture lost UP");
            int beforeNativeHost = calls[0];
            check(WidgetTouchBounds.dispatchNative(root, down, event -> {
                WidgetTouchBounds.hostEvent(host, event);
                return true;
            }, null) && calls[0] == beforeNativeHost, "Native-delivered host DOWN was sent twice");
            check(WidgetTouchBounds.dispatchNative(root, down, event -> true, null)
                    && calls[0] == beforeNativeHost, "An unrelated native button/clock was preempted");
            int beforeNested = calls[0];
            check(WidgetTouchBounds.dispatchNative(root, down, outer ->
                    WidgetTouchBounds.dispatchNative(root, outer, inner -> {
                        if (inner.getActionMasked() == MotionEvent.ACTION_DOWN) WidgetTouchBounds.gridEvent(grid, inner);
                        return true;
                    }, null), null) && calls[0] == beforeNested + 1,
                    "Nested provider and complication entries duplicated the repaired DOWN");
            WidgetTouchBounds.cancel(root, up);
            // A smaller decorative wrapper must not hide a widget's larger rendered footprint.
            FrameLayout decoration = new FrameLayout(context);
            decoration.setClipChildren(false);
            grid.removeView(host); grid.addView(decoration); decoration.addView(host);
            decoration.layout(20, 0, 30, 10); host.layout(0, 0, 80, 60);
            check(WidgetTouchBounds.contains(root, 90, 210), "Decorative wrapper bounds hid the actual host");
            host.setVisibility(android.view.View.GONE);
            check(!WidgetTouchBounds.contains(root, 90, 210), "Hidden widget retained touch bounds");
            host.setVisibility(android.view.View.VISIBLE);
            WidgetPlacement.clear(root);
            check(!WidgetTouchBounds.contains(root, 90, 210)
                    && !WidgetTouchBounds.dispatchNative(root, down, root::dispatchTouchEvent, null), "Samsung-default placement was overridden");
            Bundle customGrid = new Bundle(); customGrid.putBoolean("layout", true);
            WidgetPlacement.apply(root, customGrid, null);
            check(WidgetTouchBounds.contains(root, 90, 210), "Custom grid lost corrected hit bounds with native attachment");
            WidgetPlacement.clear(root);
            Bundle scaled = new Bundle(); scaled.putFloat("scale", 1.4f);
            WidgetPlacement.apply(root, scaled, null);
            check(WidgetTouchBounds.contains(root, 90, 210), "Scaled widget lost corrected hit bounds with native attachment");
            WidgetPlacement.apply(root, new Bundle(), null);
            check(!WidgetTouchBounds.contains(root, 90, 210), "Restoring defaults retained custom hit testing");
        } finally { WidgetPlacement.clear(root); down.recycle(); up.recycle(); }
        android.util.Log.i("WidgetTouchProbe", "PASS: stale parent reproduction, transformed hits, native event stream and cancellation");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
