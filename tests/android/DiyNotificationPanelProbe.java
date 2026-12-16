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
                            dismissalMotionChecks(host,panel,pool,rows);
                            var title = (android.widget.TextView) field(panel, "titleTv");
                            check(title.getWidth() > 0 && title.getRight() <= ((View) title.getParent()).getWidth(),
                                    "Long notification header escaped its available width");
                            System.out.println("Notification viewport, translated header and resize ownership: " + checks + " checks passed");
                            panel.post(() -> {
                                try {
                                    scene.root.removeAllViews();
                                    liveProgressChecks(context, scene, complete);
                                } catch (Throwable failure) { complete.accept(failure); }
                            });
                        } catch (Throwable failure) { complete.accept(failure); }
                    }));
                } catch (Throwable failure) { complete.accept(failure); }
            }));
        } catch (Throwable failure) { complete.accept(failure); }
    }
    private static DiyNowBarNotifications.NotiItem download(int id, int progress) {
        return new DiyNowBarNotifications.NotiItem("download-" + id, "example.downloads", "Downloads",
                3000 + progress, 0, false, false, false, "Download " + id,
                "Transfer in progress", "", 0, true, false,
                progress, 100, false, true, true, false, Color.BLUE, null, null, null, List.of(), null);
    }

    @SuppressWarnings("unchecked")
    private static void liveProgressChecks(Context context, AndroidProbeActivity.Scene scene,
            Consumer<Throwable> complete) throws Exception {
        Host host = new Host(context);
        DiyNowBarNotificationPanel panel = new DiyNowBarNotificationPanel(context, true, true);
        List<DiyNowBarNotifications.NotiItem> pool = (List<DiyNowBarNotifications.NotiItem>) field(panel, "previewSamplePool");
        pool.clear(); pool.add(download(1, 10)); pool.add(download(2, 20));
        for (int i = 0; i < 10; i++) pool.add(item(i));
        host.expanded.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        scene.attach(host, Math.min(scene.root.getWidth(), 700), Math.min(scene.root.getHeight(), 1800));
        panel.bind(host, "downloads", "Notifications", Color.BLUE,
                DiyNowBarCard.NOTI_FILTER_ALL, List.of(), true, false, false, false, false,
                25, new DiyNowBarCard(), false);
        panel.postOnAnimation(() -> panel.postOnAnimation(() -> {
            try {
                LinearLayout rows = (LinearLayout) field(panel, "listHost");
                Map<View, ValueAnimator> animators = (Map<View, ValueAnimator>) field(DiyNowBarLiveViews.class, "heightAnimators").get(null);
                DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
                if (animators.containsKey(host)) animators.get(host).end();
                float height = host.current;
                View first = rows.getChildAt(0), second = rows.getChildAt(1), unaffected = rows.getChildAt(2);
                first.setTranslationX(-35f);
                String geometry = panel.measurementSignature();
                var rebuild = DiyNowBarNotificationPanel.class.getDeclaredMethod("rebuildIfNeeded"); rebuild.setAccessible(true);
                for (int i = 21; i <= 30; i++) {
                    pool.set(i % 2, download(i % 2 + 1, i));
                    rebuild.invoke(panel);
                    DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
                    check(rows.getChildAt(0) == first && rows.getChildAt(1) == second
                                    && rows.getChildAt(2) == unaffected,
                            "Download update replaced live or unrelated notification views");
                    check(first.getTranslationX() == -35f, "Progress update reset an active swipe");
                    check(!animators.containsKey(host) && host.current == height,
                            "Progress update resized the outer notification card");
                    host.current = height - 90f; // Native RemoteViews fallback during this update.
                    DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
                    check(!animators.containsKey(host) && host.current == height,
                            "Native progress rebind animated a redundant height repair");
                }
                check(geometry.equals(panel.measurementSignature()), "Progress update invalidated height measurement");
                var dismiss = DiyNowBarNotificationPanel.class.getDeclaredMethod("completeSingleDismiss", DiyNowBarNotifications.NotiItem.class);
                dismiss.setAccessible(true); dismiss.invoke(panel, pool.get(2));
                DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
                check(!animators.containsKey(host) && host.current == height,
                        "Capped notification list shrank despite another row filling the slot");
                check(geometry.equals(panel.measurementSignature()), "Capped replacement repeated the outer measurement");
                check(rows.getChildAt(0) == first && rows.getChildAt(1) == second,
                        "Dismissal rebuilt both downloads");
                System.out.println("Live notification identity and capped dismissal: " + checks + " checks passed");
                shortListChecks(host, panel, pool, rows, complete);
            } catch (Throwable failure) { complete.accept(failure); }
        }));
    }

    @SuppressWarnings("unchecked")
    private static void shortListChecks(Host host, DiyNowBarNotificationPanel panel,
            List<DiyNowBarNotifications.NotiItem> pool, LinearLayout rows,
            Consumer<Throwable> complete) throws Exception {
        var rebuild = DiyNowBarNotificationPanel.class.getDeclaredMethod("rebuildIfNeeded"); rebuild.setAccessible(true);
        Map<View, ValueAnimator> animators = (Map<View, ValueAnimator>) field(DiyNowBarLiveViews.class, "heightAnimators").get(null);
        pool.clear();
        pool.add(new DiyNowBarNotifications.NotiItem("long", "example.app", "Example app",
                2000, 0, false, false, false, "Long message",
                "A long notification body with enough text to occupy multiple lines. ".repeat(12), "", 0, false, true,
                0, 0, false, false, false, false, Color.BLUE, null, null, null, List.of(), null));
        rebuild.invoke(panel);
        DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
        check(animators.containsKey(host), "Real list shrink did not animate");
        animators.get(host).end();
        panel.postOnAnimation(() -> panel.postOnAnimation(() -> {
            try {
                float collapsed = host.target;
                String geometry = panel.measurementSignature();
                LinearLayout row = (LinearLayout) rows.getChildAt(0);
                LinearLayout center = (LinearLayout) row.getChildAt(1);
                LinearLayout top = (LinearLayout) center.getChildAt(0);
                android.widget.ImageView chevron = null;
                for (int i = 0; i < top.getChildCount(); i++)
                    if (top.getChildAt(i) instanceof android.widget.ImageView image) { chevron = image; break; }
                check(chevron != null && chevron.performClick(), "Fixture expansion action unavailable");
                check(!geometry.equals(panel.measurementSignature()), "Row expansion retained a stale height cache");
                List<ValueAnimator> bodyAnimations = (List<ValueAnimator>) field(panel, "activeRowAnimators");
                check(!bodyAnimations.isEmpty(), "Row expansion did not animate its body");
                pool.add(item(500));
                rebuild.invoke(panel);
                check(rows.getChildCount() == 1, "Collection update interrupted row expansion");
                for (ValueAnimator animation : List.copyOf(bodyAnimations)) animation.end();
                // Preview panels do not drive a real card themselves. Simulate its
                // host bind after the body motion, using the same measurement path.
                DiyNowBarLiveViews.requestResizeExpandedHost(host, panel);
                check(host.target > collapsed && animators.containsKey(host), "Expanded body retained the old host height");
                panel.postOnAnimation(() -> panel.postOnAnimation(() -> {
                    try {
                        check(rows.getChildCount() == 2, "Deferred collection update was lost after expansion");
                        System.out.println("Notification real size changes and expansion continuity: " + checks + " checks passed");
                        host.post(() -> {
                            try { presentationChecks(host, complete); }
                            catch (Throwable failure) { complete.accept(failure); }
                        });
                    } catch (Throwable failure) { complete.accept(failure); }
                }));
            } catch (Throwable failure) { complete.accept(failure); }
        }));
    }

    private static void bindPresentation(DiyNowBarNotificationPanel panel, Host host) {
        panel.bind(host, "presentation-fixture", "Notifications", Color.BLUE,
                DiyNowBarCard.NOTI_FILTER_ALL, List.of(), true, true, false, false, false,
                25, new DiyNowBarCard(), false);
    }

    private static void presentationChecks(Host host, Consumer<Throwable> complete) throws Exception {
        List<DiyNowBarNotifications.NotiItem> source = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) source.add(item(i));
        DiyNowBarNotificationPanel panel = new DiyNowBarNotificationPanel(host.getContext(), false, true);
        panel.setExternalSnapshot(source, Map.of(), null, false);
        host.expanded.removeAllViews();
        host.expanded.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        bindPresentation(panel, host);
        field(panel.getClass(), "selectedPkgFilter").set(panel, "example.app");
        var rebuild = DiyNowBarNotificationPanel.class.getDeclaredMethod("rebuildIfNeeded"); rebuild.setAccessible(true);
        rebuild.invoke(panel);
        panel.postOnAnimation(() -> panel.postOnAnimation(() -> {
            try {
                LinearLayout rows = (LinearLayout) field(panel, "listHost");
                ScrollView scroll = (ScrollView) field(panel, "listScroll");
                scroll.scrollTo(0, rows.getChildAt(5).getTop() + 10);
                int offset = rows.getChildAt(5).getTop() - scroll.getScrollY();
                host.post(() -> {
                    try {
                        // Reproduce a native RemoteViews replacement with a momentarily
                        // empty source, then deliver the current system snapshot.
                        host.expanded.removeAllViews();
                        DiyNowBarNotificationPanel replacement = new DiyNowBarNotificationPanel(host.getContext(), false, true);
                        replacement.setExternalSnapshot(List.of(), Map.of(), null, false);
                        host.expanded.addView(replacement, new FrameLayout.LayoutParams(-1, -2));
                        bindPresentation(replacement, host);
                        check("example.app".equals(field(replacement, "selectedPkgFilter")),
                                "Panel recreation reset the selected app to All");
                        replacement.setExternalSnapshot(source, Map.of(), null, false);
                        rebuild.invoke(replacement);
                        replacement.postOnAnimation(() -> replacement.postOnAnimation(() -> {
                            try {
                                LinearLayout newRows = (LinearLayout) field(replacement, "listHost");
                                ScrollView newScroll = (ScrollView) field(replacement, "listScroll");
                                check("example.app".equals(field(replacement, "selectedPkgFilter")),
                                        "Snapshot arrival reset the restored app filter");
                                check(Math.abs(newRows.getChildAt(5).getTop() - newScroll.getScrollY() - offset) <= 1,
                                        "Panel recreation reset the notification viewport to the top");
                                System.out.println("Notification filter and viewport after panel replacement: " + checks + " checks passed");
                                complete.accept(null);
                            } catch (Throwable failure) { complete.accept(failure); }
                        }));
                    } catch (Throwable failure) { complete.accept(failure); }
                });
            } catch (Throwable failure) { complete.accept(failure); }
        }));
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
        check(repair == null, "Native fallback height started an unnecessary resize animation");
        check(Math.abs(host.current - host.target) < .1f,
                "Native fallback height was not restored to the measured panel");
    }

    @SuppressWarnings("unchecked")
    private static void dismissalMotionChecks(Host host,DiyNowBarNotificationPanel panel,
            List<DiyNowBarNotifications.NotiItem> pool,LinearLayout rows) throws Exception {
        Map<View,ValueAnimator> animators = (Map<View,ValueAnimator>) field(DiyNowBarLiveViews.class,"heightAnimators").get(null);
        java.util.Set<String> dismissing = (java.util.Set<String>) field(panel,"dismissingKeys");
        var rebuild = DiyNowBarNotificationPanel.class.getDeclaredMethod("rebuildIfNeeded"); rebuild.setAccessible(true);
        View originalRow = rows.getChildAt(0);
        int count = rows.getChildCount();
        float height = host.current, target = host.target;
        dismissing.add(pool.get(0).key);
        pool.add(item(100));
        panel.setPadding(panel.getPaddingLeft(),panel.getPaddingTop(),panel.getPaddingRight(),panel.getPaddingBottom()+35);
        rebuild.invoke(panel);
        check(rows.getChildCount()==count && rows.getChildAt(0)==originalRow,
                "Collection update replaced a row during its dismissal animation");
        DiyNowBarLiveViews.requestResizeExpandedHost(host,panel);
        check(!animators.containsKey(host) && host.current==height && host.target==target,
                "Publisher resize measured an intermediate dismissal layout");
        host.current = height-70f;
        DiyNowBarLiveViews.requestResizeExpandedHost(host,panel);
        check(host.current==height && !animators.containsKey(host),
                "Native RemoteViews rebind displaced the held dismissal height");
        dismissing.clear();
        rebuild.invoke(panel);
        check(rows.getChildCount()==count+1,"Deferred collection update was lost at dismissal completion");
        DiyNowBarLiveViews.requestResizeExpandedHost(host,panel);
        ValueAnimator resize = animators.get(host);
        check(resize!=null,"Final dismissal layout did not receive a host resize");
        DiyNowBarLiveViews.requestResizeExpandedHost(host,panel);
        check(animators.get(host)==resize,"Duplicate final update restarted the host resize");
        resize.end();
        check(Math.abs(host.current-host.target)<.1f,"Dismissal did not settle to its final height");
    }
}
