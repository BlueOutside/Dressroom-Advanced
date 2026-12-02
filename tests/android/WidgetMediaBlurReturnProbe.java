package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

/** Verifies widget blur unclip cleanup and covered-host visibility ownership on clear. */
public final class WidgetMediaBlurReturnProbe {
    private static int checks;

    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
        checks++;
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static Object newHost(View clock, View blur, boolean covered) throws Exception {
        Class<?> hostType = Class.forName(VideoDepthBlur.class.getName() + "$Host");
        Constructor<?> ctor =
                hostType.getDeclaredConstructor(
                        View.class, View.class, Object.class, float.class, float.class);
        ctor.setAccessible(true);
        Object state = ctor.newInstance(clock, blur, new Object(), 0f, 0f);
        field(hostType, "covered").setBoolean(state, covered);
        return state;
    }

    @SuppressWarnings("unchecked")
    private static void registerCovered(
            Map<View, Object> hosts,
            Map<View, WeakReference<Object>> owners,
            View clock,
            View blur,
            boolean covered)
            throws Exception {
        Object state = newHost(clock, blur, covered);
        hosts.put(clock, state);
        owners.put(blur, new WeakReference<>(state));
    }

    @SuppressWarnings("unchecked")
    private static void run() throws Exception {
        Looper.prepareMainLooper();
        Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
        memory.getMethod("setInstance", memory)
                .invoke(null, memory.getMethod("create").invoke(null));
        Class<?> at = Class.forName("android.app.ActivityThread");
        Context context =
                (Context)
                        at.getMethod("getSystemContext")
                                .invoke(at.getMethod("systemMain").invoke(null));

        // 1. VideoDepthBlur.cleared must release only visibility owned by cover clipping.
        FrameLayout root = new FrameLayout(context);
        View clockA = new View(context), clockB = new View(context);
        View blur = new View(context), other = new View(context);
        root.addView(clockA);
        root.addView(clockB);
        root.addView(blur);
        root.addView(other);
        Map<View, Object> hosts = (Map<View, Object>) field(VideoDepthBlur.class, "hosts").get(null);
        Map<View, WeakReference<Object>> owners =
                (Map<View, WeakReference<Object>>) field(VideoDepthBlur.class, "owners").get(null);

        blur.setVisibility(View.INVISIBLE);
        other.setVisibility(View.INVISIBLE);
        registerCovered(hosts, owners, clockA, blur, true);
        registerCovered(hosts, owners, clockB, other, true);

        VideoDepthBlur.cleared(blur);
        check(
                blur.getVisibility() == View.VISIBLE,
                "Clear forgot the cover-owned invisible state");
        check(
                !hosts.containsKey(clockA) && !owners.containsKey(blur),
                "Cleared blur host retained stale ownership");
        check(
                other.getVisibility() == View.INVISIBLE && owners.containsKey(other),
                "Clearing one surface exposed another covered surface");

        blur.setVisibility(View.INVISIBLE);
        VideoDepthBlur.cleared(blur);
        check(blur.getVisibility() == View.INVISIBLE, "Unowned Samsung invisibility was overridden");

        registerCovered(hosts, owners, clockA, blur, true);
        blur.setVisibility(View.GONE);
        VideoDepthBlur.cleared(blur);
        check(blur.getVisibility() == View.GONE, "Native GONE state was overridden");

        blur.setVisibility(View.INVISIBLE);
        blur.setAlpha(.37f);
        registerCovered(hosts, owners, clockA, blur, true);
        VideoDepthBlur.cleared(blur);
        check(
                blur.getVisibility() == View.VISIBLE && blur.getAlpha() == .37f,
                "Return lost Samsung's current alpha");

        registerCovered(hosts, owners, clockA, blur, false);
        blur.setVisibility(View.INVISIBLE);
        VideoDepthBlur.cleared(blur);
        check(
                blur.getVisibility() == View.INVISIBLE && !owners.containsKey(blur),
                "Uncovered host clear overrode Samsung invisibility");

        VideoDepthBlur.cleared(other);
        check(other.getVisibility() == View.VISIBLE, "Second surface could not independently return");

        // 2. WidgetDepthBlur.watch(root, false) must clean clippedBlur even without geometry state.
        FrameLayout widgetRoot = new FrameLayout(context);
        View widgetBlur = new View(context);
        widgetBlur.setTag("BlurView");
        widgetRoot.addView(widgetBlur);
        View outsideBlur = new View(context);
        outsideBlur.setTag("BlurView");
        Set<View> clipped = (Set<View>) field(WidgetDepthBlur.class, "clippedBlur").get(null);
        Map<View, Object> geometry =
                (Map<View, Object>) field(WidgetDepthBlur.class, "geometry").get(null);
        clipped.add(widgetBlur);
        clipped.add(outsideBlur);
        geometry.remove(widgetBlur);
        WidgetDepthBlur.watch(widgetRoot, false);
        check(!clipped.contains(widgetBlur), "watch(false) leaked clippedBlur on widget tree");
        check(clipped.contains(outsideBlur), "watch(false) cleared an unrelated widget blur");
        clipped.remove(outsideBlur);

        // 3. WidgetDepthClip.container(false) must clear outline clipping on children.
        FrameLayout container = new FrameLayout(context);
        View child = new View(context);
        container.addView(child);
        WidgetDepthClip.container(container, false);
        check(
                !container.getClipToOutline() && !child.getClipToOutline(),
                "Disabling WidgetDepthClip left clipToOutline enabled");

        System.out.println("Widget media blur return: " + checks + " checks passed");
    }

    public static void main(String[] args) {
        try {
            run();
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace(System.out);
            System.exit(1);
        }
    }
}
