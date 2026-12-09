package dev.denver.dressroomadvanced;

import android.appwidget.AppWidgetHostView;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/** A drawn child can extend beyond Samsung's original parent hit rectangle after free placement. */
final class WidgetTouchBounds {
    private static final String HOST_CONTAINER =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer";
    private static final Map<View, WeakReference<View>> gestures =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> adjusted =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Delivery> delivery = new ThreadLocal<>();
    private static final java.util.Set<Class<?>> monitoredHosts =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new WeakHashMap<>()));

    private static final class Delivery {
        final Delivery parent;
        final View target;
        boolean hostDown, gridDown;
        View receivedHost;
        Delivery(Delivery parent, View target) { this.parent = parent; this.target = target; }
    }

    @FunctionalInterface interface NativeDispatch { boolean send(MotionEvent event) throws Throwable; }

    private WidgetTouchBounds() {}

    static void monitor(Class<?> host) { monitoredHosts.add(host); }

    /** Observe actual RemoteViews delivery, rather than a grid gesture detector's return value. */
    static void hostEvent(View host, MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return;
        for (Delivery scope = delivery.get(); scope != null; scope = scope.parent) {
            scope.hostDown = true;
            scope.receivedHost = host;
        }
    }

    static void gridEvent(View grid, MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return;
        for (Delivery scope = delivery.get(); scope != null; scope = scope.parent)
            if (scope.target != null && descendant(scope.target, grid)) scope.gridDown = true;
    }

    static boolean dispatchNative(View root, MotionEvent event, NativeDispatch nativeDispatch,
            java.util.function.Consumer<String> trace) throws Throwable {
        Boolean owned = continueGesture(root, event);
        if (owned != null) return owned;
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return nativeDispatch.send(event);
        boolean custom = active(root);
        if (!custom && trace == null)
            return nativeDispatch.send(event);
        Matrix matrix = new Matrix(); root.transformMatrixToGlobal(matrix);
        float[] point = {event.getX(), event.getY()}; matrix.mapPoints(point);
        Delivery previous = delivery.get();
        Delivery scope = new Delivery(previous, find(root, point[0], point[1], matrix, new float[2]));
        delivery.set(scope);
        try {
            boolean handled = nativeDispatch.send(event);
            boolean repaired = false, interrupted = false;
            boolean nativeHostDown = scope.hostDown;
            // A clock/button may legitimately consume an overlapping tap. Only replace a
            // consumed stream when the candidate's grid saw DOWN but no widget host did.
            if (custom && scope.target != null && !scope.hostDown
                    && (!handled || (scope.gridDown && monitoredHosts.contains(scope.target.getClass())))) {
                interrupted = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                try { cancel.setAction(MotionEvent.ACTION_CANCEL); nativeDispatch.send(cancel); }
                finally { cancel.recycle(); }
                repaired = dispatch(root, scope.target, event, false);
                if (repaired) gestures.put(root, new WeakReference<>(scope.target));
            }
            if (trace != null) trace.accept("entry=" + root.getClass().getSimpleName()
                    + " adjusted=" + custom + " native=" + handled + " hostDown=" + scope.hostDown
                    + " nativeHostDown=" + nativeHostDown + " gridDown=" + scope.gridDown + " repaired=" + repaired
                    + " monitored=" + (scope.target != null && monitoredHosts.contains(scope.target.getClass()))
                    + " host=" + describe(scope.receivedHost != null ? scope.receivedHost : scope.target));
            return interrupted ? repaired : handled;
        } finally {
            if (previous == null) delivery.remove(); else delivery.set(previous);
        }
    }

    private static String describe(View host) {
        if (host == null) return "none";
        String display = "unknown";
        try {
            for (Class<?> type = host.getClass(); type != null; type = type.getSuperclass())
                for (java.lang.reflect.Field field : type.getDeclaredFields())
                    if (field.getType().getName().equals(
                            "com.samsung.android.clockpack.plugins.briefwidget.WidgetDisplayType")) {
                        field.setAccessible(true); display = String.valueOf(field.get(host));
                    }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return host.getClass().getSimpleName() + ":" + display + ":enabled=" + host.isEnabled()
                + ":clickTargets=" + clickTargets(host);
    }

    private static int clickTargets(View view) {
        int count = view.hasOnClickListeners() ? 1 : 0;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) count += clickTargets(group.getChildAt(i));
        return count;
    }

    private static boolean descendant(View view, View ancestor) {
        for (View current = view; current != null;
                current = current.getParent() instanceof View parent ? parent : null)
            if (current == ancestor) return true;
        return false;
    }

    static void configure(View root, android.os.Bundle settings) {
        if (root == null) return;
        if (settings != null && (settings.getBoolean("layout") || settings.getInt("anchor") != 0
                || Math.abs(settings.getFloat("scale", 1f) - 1f) > .001f)) adjusted.put(root, true);
        else adjusted.remove(root);
    }

    static boolean active(View root) {
        if (WidgetPlacement.isCustomPlacement(root)) return true;
        synchronized (adjusted) {
            if (adjusted.isEmpty()) return false;
            for (View view = root; view != null;
                    view = view.getParent() instanceof View parent ? parent : null)
                if (adjusted.containsKey(view)) return true;
            for (View child : adjusted.keySet())
                for (View view = child; view != null;
                        view = view.getParent() instanceof View parent ? parent : null)
                    if (view == root) return true;
        }
        return false;
    }

    static boolean contains(View root, float globalX, float globalY) {
        return root != null && active(root)
                && find(root, globalX, globalY, new Matrix(), new float[2]) != null;
    }

    static RectF globalBounds(View root) {
        RectF out = new RectF();
        if (root == null || root.getVisibility() != View.VISIBLE || root.getAlpha() <= 0f) {
            return out;
        }
        collectGlobalBounds(root, new Matrix(), new RectF(), out);
        return out;
    }

    static boolean containsOrInBounds(View root, float globalX, float globalY) {
        if (root == null || !active(root)) return false;
        if (find(root, globalX, globalY, new Matrix(), new float[2]) != null) return true;
        RectF bounds = globalBounds(root);
        return !bounds.isEmpty() && bounds.contains(globalX, globalY);
    }

    static boolean dispatchTspTap(View root, int touchX, int touchY, Runnable wakeUp) {
        if (root == null || !active(root)) return false;
        Matrix matrix = new Matrix();
        float[] point = new float[2];
        View target = find(root, touchX, touchY, matrix, point);
        if (target == null) {
            target = findHostContainer(root, touchX, touchY, matrix, point);
        }
        if (target == null) return false;
        matrix.reset();
        target.transformMatrixToGlobal(matrix);
        if (!matrix.invert(matrix)) return false;
        point[0] = touchX;
        point[1] = touchY;
        matrix.mapPoints(point);
        if (wakeUp != null) wakeUp.run();
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, point[0], point[1], 0);
        MotionEvent up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, point[0], point[1], 0);
        try {
            if (down != null) {
                down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                target.dispatchTouchEvent(down);
            }
            if (up != null) {
                up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                target.dispatchTouchEvent(up);
            }
            return true;
        } finally {
            if (down != null) down.recycle();
            if (up != null) up.recycle();
        }
    }

    private static void collectGlobalBounds(View view, Matrix matrix, RectF temp, RectF out) {
        if (view == null || view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f) return;
        if (HOST_CONTAINER.equals(view.getClass().getName())) {
            if (isHostContainerOccluded(view)) return;
            int width = view.getWidth();
            int height = view.getHeight();
            if (width <= 0 || height <= 0) return;
            float l = view.getPaddingLeft();
            float t = view.getPaddingTop();
            float r = width - view.getPaddingRight();
            float b = height - view.getPaddingBottom();
            if (r <= l || b <= t) {
                l = 0f;
                t = 0f;
                r = width;
                b = height;
            }
            matrix.reset();
            view.transformMatrixToGlobal(matrix);
            temp.set(l, t, r, b);
            matrix.mapRect(temp);
            out.union(temp);
            return;
        }
        if (view instanceof AppWidgetHostView) {
            if (WidgetMediaOcclusion.active(view)) return;
            if (view.getWidth() > 0 && view.getHeight() > 0) {
                matrix.reset();
                view.transformMatrixToGlobal(matrix);
                temp.set(0f, 0f, view.getWidth(), view.getHeight());
                matrix.mapRect(temp);
                out.union(temp);
            }
            return;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                collectGlobalBounds(group.getChildAt(i), matrix, temp, out);
            }
        }
    }

    private static boolean isHostContainerOccluded(View container) {
        if (WidgetMediaOcclusion.active(container)) return true;
        if (container instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof AppWidgetHostView && WidgetMediaOcclusion.active(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static View findHostContainer(
            View view, float x, float y, Matrix inverse, float[] point) {
        if (view == null
                || view.getVisibility() != View.VISIBLE
                || view.getAlpha() <= 0f
                || !view.isEnabled()) {
            return null;
        }
        if (HOST_CONTAINER.equals(view.getClass().getName())) {
            if (isHostContainerOccluded(view)) return null;
            int width = view.getWidth();
            int height = view.getHeight();
            if (width <= 0 || height <= 0) return null;
            inverse.reset();
            view.transformMatrixToGlobal(inverse);
            if (!inverse.invert(inverse)) return null;
            point[0] = x;
            point[1] = y;
            inverse.mapPoints(point);
            float l = view.getPaddingLeft();
            float t = view.getPaddingTop();
            float r = width - view.getPaddingRight();
            float b = height - view.getPaddingBottom();
            if (r <= l || b <= t) {
                l = 0f;
                t = 0f;
                r = width;
                b = height;
            }
            return point[0] >= l && point[1] >= t && point[0] < r && point[1] < b ? view : null;
        }
        if (view instanceof ViewGroup group) {
            if (group.getClipChildren()) {
                inverse.reset();
                view.transformMatrixToGlobal(inverse);
                if (!inverse.invert(inverse)) return null;
                point[0] = x;
                point[1] = y;
                inverse.mapPoints(point);
                if (point[0] < 0
                        || point[1] < 0
                        || point[0] >= view.getWidth()
                        || point[1] >= view.getHeight()) {
                    return null;
                }
            }
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = findHostContainer(group.getChildAt(i), x, y, inverse, point);
                if (found != null) return found;
            }
        }
        return null;
    }

    static Boolean continueGesture(View root, MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cancel(root, event);
            return null;
        }
        WeakReference<View> reference = gestures.get(root);
        if (reference == null) return null;
        View target = reference.get();
        if (target == null || !active(root) || !visibleWithin(target, root)
                || WidgetMediaOcclusion.active(target)) {
            cancel(root, event);
            return false;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) gestures.remove(root);
        dispatch(root, target, event, false);
        // A child accepted this stream's DOWN. Keep ownership through UP/CANCEL.
        return true;
    }

    static void cancel(View root, MotionEvent event) {
        WeakReference<View> previous = gestures.remove(root);
        View target = previous == null ? null : previous.get();
        if (target != null) dispatch(root, target, event, true);
    }

    private static boolean dispatch(View root, View target, MotionEvent event, boolean cancel) {
        Matrix source = new Matrix(), inverse = new Matrix();
        root.transformMatrixToGlobal(source);
        target.transformMatrixToGlobal(inverse);
        if (!inverse.invert(inverse)) return false;
        source.postConcat(inverse);
        MotionEvent copy = MotionEvent.obtain(event);
        try {
            copy.transform(source);
            if (cancel) copy.setAction(MotionEvent.ACTION_CANCEL);
            return target.dispatchTouchEvent(copy);
        } finally { copy.recycle(); }
    }

    private static View find(View view, float x, float y, Matrix inverse, float[] point) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f || !view.isEnabled()) return null;
        if (view instanceof AppWidgetHostView) {
            // Media can hide widgets with a canvas mask while leaving the View visible.
            // Preserve native input policy rather than reaching behind that cover.
            if (WidgetMediaOcclusion.active(view)) return null;
            inverse.reset(); view.transformMatrixToGlobal(inverse);
            if (!inverse.invert(inverse)) return null;
            point[0] = x; point[1] = y; inverse.mapPoints(point);
            return point[0] >= 0 && point[1] >= 0 && point[0] < view.getWidth()
                    && point[1] < view.getHeight() ? view : null;
        }
        if (view instanceof ViewGroup group) {
            if (group.getClipChildren()) {
                inverse.reset(); view.transformMatrixToGlobal(inverse);
                if (!inverse.invert(inverse)) return null;
                point[0] = x; point[1] = y; inverse.mapPoints(point);
                if (point[0] < 0 || point[1] < 0 || point[0] >= view.getWidth() || point[1] >= view.getHeight())
                    return null;
            }
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = find(group.getChildAt(i), x, y, inverse, point);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean visibleWithin(View target, View root) {
        for (View view = target; view != null;
                view = view.getParent() instanceof View parent ? parent : null) {
            if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0 || !view.isEnabled()) return false;
            if (view == root) return true;
        }
        return false;
    }
}
