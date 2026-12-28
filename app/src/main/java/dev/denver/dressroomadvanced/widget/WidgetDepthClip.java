package dev.denver.dressroomadvanced;

import android.view.View;
import android.view.ViewGroup;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Clip each widget surface once, retaining Samsung's native blur information. */
final class WidgetDepthClip {
    private static final String CONTAINER =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer";
    private static final Map<View, ViewGeometry> geometry =
            Collections.synchronizedMap(new WeakHashMap<>());

    private WidgetDepthClip() {}

    static void apply(View root, boolean enabled) {
        // 8.0 puts non-blurred hosts directly in the grid. Stop at the host
        // so RemoteViews descendants do not each acquire their own clip.
        if (root instanceof android.appwidget.AppWidgetHostView) {
            surface(root, enabled);
            return;
        }
        WidgetContentClip.apply(root, false);
        if (!(root instanceof ViewGroup group)) return;
        if (root.getClass().getName().equals(CONTAINER)) {
            container(group, enabled);
            return;
        }
        for (int i = 0; i < group.getChildCount(); i++) apply(group.getChildAt(i), enabled);
    }

    static void container(ViewGroup container, boolean enabled) {
        WidgetContentClip.apply(container, false);
        for (int i = 0; i < container.getChildCount(); i++)
            surface(container.getChildAt(i), enabled);
    }

    private static void surface(View child, boolean enabled) {
        boolean active = enabled || WidgetMediaOcclusion.active(child);
        boolean changed = WidgetContentClip.apply(child, active);
        if (!active) {
            geometry.remove(child);
            return;
        }
        ViewGeometry state = geometry.computeIfAbsent(child, key -> new ViewGeometry());
        boolean moved = state.update(child, DepthEffects.subjectIdentity(child), WidgetMediaOcclusion.source(child));
        if (changed || moved) WidgetContentClip.refresh(child);
    }
}
