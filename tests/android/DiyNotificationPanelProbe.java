package dev.denver.dressroomadvanced;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Attached notification rows preserve viewport and resize ownership across updates. */
public final class DiyNotificationPanelProbe {
    private static int checks;
    private static Field field(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static Object field(Object owner, String name) throws Exception {
        return field(owner.getClass(), name).get(owner);
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message); checks++;
    }
    private static DiyNowBarNotifications.NotiItem item(int i) {
        return new DiyNowBarNotifications.NotiItem("fixture-" + i, "example.app", "Example app",
                1000 + i, 0, false, false, false, "Notification " + i,
                "A notification message for stable scroll placement", "", 0, false, true,
                0, 0, false, false, false, false, Color.BLUE, null, null, null, List.of(), null);
    }
    public static final class Host extends FrameLayout {
        final FrameLayout container, expanded;
        float current = 1600f, target;
        Host(Context context) {
            super(context);
            container = new FrameLayout(context); expanded = new FrameLayout(context);
            addView(container, new FrameLayout.LayoutParams(-1, -1));
            container.addView(expanded, new FrameLayout.LayoutParams(-1, -2));
        }
        public ViewGroup getExpandContentRootView() { return expanded; }
        public int getExpandCardWidth() { return getWidth(); }
        public int getCardState() { return 1; }
        public float getCurrentHeight() { return current; }
        public void setCurrentHeight(float value) { current = value; }
        public void setExpandCardHeight(float value) { target = value; }
        public View getCardViewContainer() { return container; }
        public float getCurrentRadius() { return 24; }
    }
    @SuppressWarnings("unchecked")
    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        try {
            Host host = new Host(context);
            DiyNowBarNotificationPanel panel = new DiyNowBarNotificationPanel(context, true, true);
            List<DiyNowBarNotifications.NotiItem> pool = (List<DiyNowBarNotifications.NotiItem>) field(panel, "previewSamplePool");
            pool.clear(); for (int i = 0; i < 20; i++) pool.add(item(i));
            host.expanded.addView(panel, new FrameLayout.LayoutParams(-1, -2));
            scene.attach(host, Math.min(scene.root.getWidth(), 700), Math.min(scene.root.getHeight(), 1800));
            panel.bind(host, "fixture", "A long translated notification heading", Color.BLUE,
                    DiyNowBarCard.NOTI_FILTER_ALL, List.of(), true, false, false, false, false,
                    25, new DiyNowBarCard(), false);
            ScrollView scroll = (ScrollView) field(panel, "listScroll");
            LinearLayout rows = (LinearLayout) field(panel, "listHost");
            var dismiss = DiyNowBarNotificationPanel.class.getDeclaredMethod("completeSingleDismiss", DiyNowBarNotifications.NotiItem.class);
            dismiss.setAccessible(true);
            panel.postOnAnimation(() -> panel.postOnAnimation(() -> {
                try {
                    check(rows.getChildCount() == 20, "Fixture notification rows did not attach");
                    View anchor = rows.getChildAt(5);
                    scroll.scrollTo(0, anchor.getTop() + 10);
                    int offset = anchor.getTop() - scroll.getScrollY();
                    dismiss.invoke(panel, pool.get(0));
                    // A second update before layout must retain the original viewport anchor.
                    dismiss.invoke(panel, pool.get(0));
                    panel.postOnAnimation(() -> panel.postOnAnimation(() -> {
                        try {
                            View same = rows.getChildAt(3);
                            check(Math.abs(same.getTop() - scroll.getScrollY() - offset) <= 1,
                                    "Notification removal jumped the viewport to another row");
                            resizeChecks(host, panel);
                            var title = (android.widget.TextView) field(panel, "titleTv");
                            check(title.getWidth() > 0 && title.getRight() <= ((View) title.getParent()).getWidth(),
                                    "Long notification header escaped its available width");
                            System.out.println("Notification viewport, translated header and resize ownership: " + checks + " checks passed");
                            complete.accept(null);
                        } catch (Throwable failure) { complete.accept(failure); }
                    }));
                } catch (Throwable failure) { complete.accept(failure); }
            }));
        } catch (Throwable failure) { complete.accept(failure); }
    }
    @SuppressWarnings("unchecked")
    private static void resizeChecks(Host host, DiyNowBarNotificationPanel panel) throws Exception {
        Map<View, ValueAnimator> animators = (Map<View, ValueAnimator>) field(DiyNowBarLiveViews.class, "heightAnimators").get(null);
        DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
        ValueAnimator first = animators.get(host);
        check(first != null, "Expanded host did not animate its changed height");
        first.setCurrentPlayTime(90);
        float current = host.current;
        DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
        check(animators.get(host) == first && Math.abs(host.current - current) < .1f,
                "Same-size rebind cancelled the resize or snapped it to the old endpoint");
        panel.setPadding(panel.getPaddingLeft(), panel.getPaddingTop(), panel.getPaddingRight(), panel.getPaddingBottom() + 40);
        DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
        ValueAnimator second = animators.get(host);
        check(second != null && second != first, "Changed host target did not replace the resize");
        check(Math.abs(host.current - current) < .1f, "Cancelled resize applied its old final height");
        first.cancel();
        check(animators.get(host) == second, "Old animator removed the new resize owner");
        second.end();
        check(Math.abs(host.current - host.target) < .1f && !animators.containsKey(host),
                "Expanded host did not settle at the latest target");
        host.current = host.target - 100f; // Native RemoteViews rebind measured a fallback height.
        DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
        ValueAnimator repair = animators.get(host);
        check(repair != null, "Cached panel geometry ignored a native fallback height reset");
        repair.end();
        check(Math.abs(host.current - host.target) < .1f,
                "Native fallback height was not restored to the measured panel");
    }
}
