package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.SystemClock;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Real UI-thread animator with native-shaped tint recipients; no SystemUI hooks or settings. */
public final class MediaStatusBarToneProbe {
    private static int checks;
    private static Field field(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name); f.setAccessible(true); return f;
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message); checks++;
    }
    public interface Listener { void onWallpaperUpdated(); }
    public static final class Helper {
        public int color, type;
        public float intensity;
        public Listener listener;
    }
    public static final class Battery {
        int color; float intensity;
        public void onDarkChanged(ArrayList<?> bounds, float amount, int tint) { color = tint; intensity = amount; }
    }
    public static final class Notifications {
        int color, type;
        public void update(int tint) { color = tint; }
        public void type(int value) { type = value; }
    }
    @SuppressWarnings("unchecked")
    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        try {
            Class<?> owner = MediaStatusBarContrast.class;
            Class<?> stateClass = Class.forName(owner.getName() + "$State");
            Class<?> toneClass = Class.forName(owner.getName() + "$Tone");
            var ctor = stateClass.getDeclaredConstructor(); ctor.setAccessible(true);
            Object state = ctor.newInstance();
            var target = toneClass.getDeclaredMethod("target", boolean.class, boolean.class); target.setAccessible(true);
            var animate = owner.getDeclaredMethod("animateTone", stateClass, toneClass, toneClass); animate.setAccessible(true);
            Helper helper = new Helper(); Battery battery = new Battery(); Notifications notifications = new Notifications();
            field(owner, "typeField").set(null, Helper.class.getField("type"));
            field(owner, "colorField").set(null, Helper.class.getField("color"));
            field(owner, "intensityField").set(null, Helper.class.getField("intensity"));
            field(owner, "listenerField").set(null, Helper.class.getField("listener"));
            field(owner, "onWallpaperUpdatedMethod").set(null, Listener.class.getMethod("onWallpaperUpdated"));
            field(owner, "batteryOnDarkChangedMethod").set(null, Battery.class.getMethod("onDarkChanged", ArrayList.class, float.class, int.class));
            field(owner, "nioUpdateIconColorMethod").set(null, Notifications.class.getMethod("update", int.class));
            field(owner, "nioSetWallpaperColorTypeMethod").set(null, Notifications.class.getMethod("type", int.class));
            ((List<WeakReference<Object>>) field(stateClass, "appliedHelpers").get(state)).add(new WeakReference<>(helper));
            ((List<WeakReference<Object>>) field(stateClass, "appliedAodBatteries").get(state)).add(new WeakReference<>(battery));
            ((List<WeakReference<Object>>) field(stateClass, "appliedNioContainers").get(state)).add(new WeakReference<>(notifications));
            field(stateClass, "appliedDark").set(state, true);
            android.widget.TextClock clock = new android.widget.TextClock(context);
            clock.setVisibility(android.view.View.VISIBLE);
            scene.attach(clock, 160, 80);
            field(dev.denver.dressroomadvanced.lyrics.LyricsController.class, "statusClockRef")
                    .set(null, new WeakReference<>(clock));
            int[] frames = {0};
            helper.listener = () -> frames[0]++;
            Object light = target.invoke(null, false, false), dark = target.invoke(null, true, false);
            animate.invoke(null, state, light, dark);
            long started = SystemClock.uptimeMillis();
            scene.root.postOnAnimation(new Runnable() {
                boolean intermediate;
                @Override public void run() {
                    try {
                        check(helper.color == battery.color && battery.color == notifications.color,
                                "Status bar recipients received different frame colors");
                        check(helper.intensity == battery.intensity, "Battery used another dark-intensity timeline");
                        check(clock.getCurrentTextColor() == helper.color, "Lyrics status clock lagged behind native status icons");
                        intermediate |= helper.intensity > 0f && helper.intensity < 1f;
                        if (SystemClock.uptimeMillis() - started < 260) { scene.root.postOnAnimation(this); return; }
                        check(intermediate, "Status bar snapped without intermediate frames");
                        check(frames[0] > 2, "Native wallpaper listener was not refreshed during the fade");
                        check(helper.color == MediaStatusBarContrast.DARK_STATUS_COLOR && helper.intensity == 1f,
                                "Status bar failed to settle at its dark endpoint");
                        // Cancellation must stop all recipients, including the lyrics status clock.
                        Object current = field(stateClass, "tone").get(state);
                        animate.invoke(null, state, current, light);
                        var animator = (android.animation.ValueAnimator) field(stateClass, "toneAnimator").get(state);
                        animator.cancel();
                        int cancelledColor = helper.color;
                        scene.root.postDelayed(() -> {
                            try {
                                check(helper.color == cancelledColor, "Cancelled status bar transition kept writing tint");
                                System.out.println("Shared status-bar frames, endpoints and cancellation: " + checks + " checks passed");
                                complete.accept(null);
                            } catch (Throwable failure) { complete.accept(failure); }
                        }, 220);
                    } catch (Throwable failure) { complete.accept(failure); }
                }
            });
        } catch (Throwable failure) { complete.accept(failure); }
    }
}
