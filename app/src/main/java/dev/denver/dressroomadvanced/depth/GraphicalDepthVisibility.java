package dev.denver.dressroomadvanced;

import android.view.View;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/** Passive window/traversal observations. No invalidation, frame request or timer. Main thread only. */
final class GraphicalDepthVisibility {
    private final Map<View, Boolean> views = new WeakHashMap<>();
    private final Map<View, Watch> roots = new WeakHashMap<>();
    private final Predicate<View> visible;
    private final Runnable changed;

    GraphicalDepthVisibility(Predicate<View> visible, Runnable changed) {
        this.visible = visible; this.changed = changed;
    }

    void sync(Iterable<View> targets) {
        Set<View> keep = Collections.newSetFromMap(new IdentityHashMap<>());
        for (View target : targets) keep.add(target);
        views.keySet().retainAll(keep);
        Set<View> windows = Collections.newSetFromMap(new IdentityHashMap<>());
        for (View target : keep) {
            views.put(target, visible.test(target));
            if (target.isAttachedToWindow()) windows.add(target.getRootView());
        }
        roots.entrySet().removeIf(item -> {
            if (windows.contains(item.getKey())) return false;
            item.getValue().close(); return true;
        });
        for (View root : windows) roots.computeIfAbsent(root, Watch::new);
    }

    private void check() {
        boolean dirty = false;
        for (var item : views.entrySet()) {
            boolean next = visible.test(item.getKey());
            if (next != item.getValue()) { item.setValue(next); dirty = true; }
        }
        if (dirty) changed.run();
    }

    void clear() { sync(java.util.List.of()); }

    private final class Watch implements View.OnAttachStateChangeListener {
        final WeakReference<View> root;
        final WeakReference<ViewTreeObserver> tree;
        final ViewTreeObserver.OnPreDrawListener draw = () -> { check(); return true; };
        final ViewTreeObserver.OnGlobalLayoutListener layout = GraphicalDepthVisibility.this::check;
        // Window callbacks may precede View's cached visibility update. Check on the posted tick.
        final ViewTreeObserver.OnWindowVisibilityChangeListener window = visibility -> changed.run();

        Watch(View view) {
            root = new WeakReference<>(view);
            ViewTreeObserver observer = view.getViewTreeObserver(); tree = new WeakReference<>(observer);
            view.addOnAttachStateChangeListener(this);
            observer.addOnPreDrawListener(draw);
            observer.addOnGlobalLayoutListener(layout);
            observer.addOnWindowVisibilityChangeListener(window);
        }
        public void onViewAttachedToWindow(View view) { changed.run(); }
        public void onViewDetachedFromWindow(View view) { changed.run(); }
        void close() {
            View view = root.get();
            if (view != null) view.removeOnAttachStateChangeListener(this);
            ViewTreeObserver observer = tree.get();
            if (observer != null && observer.isAlive()) {
                observer.removeOnPreDrawListener(draw);
                observer.removeOnGlobalLayoutListener(layout);
                observer.removeOnWindowVisibilityChangeListener(window);
            }
        }
    }
}
