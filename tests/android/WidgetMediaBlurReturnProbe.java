package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

/** A native media clear must release only the visibility owned by cover clipping. */
public final class WidgetMediaBlurReturnProbe {
    private static int checks;
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
        checks++;
    }
    private static Field field(String name) throws Exception {
        Field result = WidgetDepthBlur.class.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }
    @SuppressWarnings("unchecked")
    private static void run() throws Exception {
        Looper.prepareMainLooper();
        Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
        memory.getMethod("setInstance", memory).invoke(null, memory.getMethod("create").invoke(null));
        Class<?> at = Class.forName("android.app.ActivityThread");
        Context context = (Context) at.getMethod("getSystemContext")
                .invoke(at.getMethod("systemMain").invoke(null));
        FrameLayout root = new FrameLayout(context);
        View blur = new View(context), other = new View(context);
        root.addView(blur); root.addView(other);
        Set<View> hidden = (Set<View>) field("fastHidden").get(null);
        Set<View> clipped = (Set<View>) field("clippedBlur").get(null);
        Map<View, Object> originals = (Map<View, Object>) field("originals").get(null);
        blur.setVisibility(View.INVISIBLE);
        other.setVisibility(View.INVISIBLE);
        hidden.add(blur); hidden.add(other); clipped.add(blur); originals.put(blur, new Object());
        WidgetDepthBlur.clearNativeRequest(blur);
        check(blur.getVisibility() == View.VISIBLE, "Media clear forgot the cover-owned invisible state");
        check(!hidden.contains(blur) && !clipped.contains(blur) && !originals.containsKey(blur),
                "Cleared native request retained stale clip/blur ownership");
        check(other.getVisibility() == View.INVISIBLE && hidden.contains(other),
                "Clearing one surface exposed another covered widget");
        blur.setVisibility(View.INVISIBLE);
        WidgetDepthBlur.clearNativeRequest(blur);
        check(blur.getVisibility() == View.INVISIBLE, "Unowned Samsung invisibility was overridden");
        hidden.add(blur); blur.setVisibility(View.GONE);
        WidgetDepthBlur.clearNativeRequest(blur);
        check(blur.getVisibility() == View.GONE, "Native GONE state was overridden");
        blur.setVisibility(View.INVISIBLE); blur.setAlpha(.37f); hidden.add(blur);
        WidgetDepthBlur.clearNativeRequest(blur);
        check(blur.getVisibility() == View.VISIBLE && blur.getAlpha() == .37f,
                "Return lost Samsung's current alpha");
        hidden.add(blur); blur.setVisibility(View.VISIBLE);
        WidgetDepthBlur.clearNativeRequest(blur);
        check(blur.getVisibility() == View.VISIBLE && !hidden.contains(blur),
                "An already restored surface kept stale ownership");
        WidgetDepthBlur.clearNativeRequest(other);
        check(other.getVisibility() == View.VISIBLE, "Second widget could not independently return");
        System.out.println("Widget media blur return: " + checks + " checks passed");
    }
    public static void main(String[] args) {
        try { run(); System.exit(0); }
        catch (Throwable error) { error.printStackTrace(System.out); System.exit(1); }
    }
}
