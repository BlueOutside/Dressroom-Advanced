package dev.denver.dressroomadvanced;

import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.function.Consumer;

/** Real platform registrations and posted subscriber delivery, without changing device settings. */
public final class AodCoordinatorProbe {
    private static int checks;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ArrayList<AodCoordinator.Subscription> subscriptions = new ArrayList<>();
    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason); checks++;
    }
    private static void later(Consumer<Throwable> complete, Runnable step) {
        main.post(() -> main.post(() -> {
            try { step.run(); }
            catch (Throwable failure) { finish(complete, failure); }
        }));
    }
    private static void finish(Consumer<Throwable> complete, Throwable failure) {
        subscriptions.forEach(AodCoordinator.Subscription::close);
        subscriptions.clear(); complete.accept(failure);
    }
    private static AodCoordinator.Subscription watch(Context context, boolean fractions, Runnable listener) {
        var value = AodCoordinator.watch(context, fractions, listener); subscriptions.add(value); return value;
    }
    private static final class CountingContext extends ContextWrapper {
        int receivers, resolverReads;
        IntentFilter registeredFilter;
        CountingContext(Context context) { super(context); }
        @Override public Context getApplicationContext() { return this; }
        @Override public ContentResolver getContentResolver() { resolverReads++; return super.getContentResolver(); }
        @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags) {
            registeredFilter=filter;
            receivers++; return super.registerReceiver(receiver, filter, flags);
        }
    }

    private static final class DreamPlugin {}

    private static void verifyDeferredDream(AndroidProbeActivity.Scene scene, int display) {
        Object plugin = new DreamPlugin();
        ClassLoader loader = plugin.getClass().getClassLoader();
        AodCoordinatorHooks.observeStart(plugin, scene.root, false, false, true);
        var targets = AodCoordinatorHooks.positionTargets(loader, display);
        check(targets.size() == 1 && targets.get(0).valid(),
                "Tap-to-show dream was lost because AOD did not show pixels immediately");
        var original = targets.get(0);
        android.widget.FrameLayout ignoredRoot = new android.widget.FrameLayout(scene.root.getContext());
        scene.root.addView(ignoredRoot);
        AodCoordinatorHooks.observeStart(plugin, ignoredRoot, false, true, true);
        check(original.valid(), "Repeated native start replaced an already-bound dream root");
        AodCoordinatorHooks.stopped(plugin);
        check(!original.valid() && AodCoordinatorHooks.positionTargets(loader, display).isEmpty(),
                "Deferred dream survived its native stop");
        AodCoordinatorHooks.observeStart(plugin, scene.root, false, false, false);
        check(AodCoordinatorHooks.positionTargets(loader, display).isEmpty(),
                "Failed native start invented a dream session");
        scene.root.removeView(ignoredRoot);
    }

    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        CountingContext counted = new CountingContext(context);
        int[] stable = {0}, fractions = {0}, closed = {0};
        watch(counted, false, () -> stable[0]++);
        watch(counted, true, () -> fractions[0]++);
        var close = watch(counted, false, () -> closed[0]++);
        int display = scene.root.getDisplay().getDisplayId();
        later(complete, () -> {
            check(counted.receivers == 1, "Subscribers duplicated the process receiver");
            check(counted.registeredFilter.hasAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                    "Shared power observer missed power-saving changes");
            var power=context.getSystemService(android.os.PowerManager.class);
            if(power!=null)check(Boolean.valueOf(power.isPowerSaveMode()).equals(AodCoordinator.powerSaving(counted)),
                    "Cached power-saving observation did not match the platform");
            var before = AodCoordinator.snapshot(scene.root, ScreenIdentity.MAIN);
            check(before.displayId() == display && before.displayState() == scene.root.getDisplay().getState(), "Wrong physical display snapshot");
            int reads = counted.resolverReads;
            for (int i = 0; i < 1000; i++)
                check(AodCoordinator.snapshot(scene.root, ScreenIdentity.MAIN) == before, "Stable read allocated a different snapshot");
            check(reads == counted.resolverReads, "Steady-state snapshots reread settings");
            verifyDeferredDream(scene, display);
            AodCoordinator.startSession(display, 100);
            later(complete, () -> {
                stable[0] = fractions[0] = closed[0] = 0;
                AodCoordinator.plugin(display, 100, null, .1f, .2f);
                AodCoordinator.plugin(display, 100, null, .3f, .4f);
                AodCoordinator.plugin(display, 100, null, .5f, .7f);
                later(complete, () -> {
                    check(stable[0] == 0 && closed[0] == 0, "Fractions restarted stable consumers");
                    check(fractions[0] == 1, "Frame observations were not coalesced");
                    var current = AodCoordinator.snapshot(scene.root, ScreenIdentity.MAIN);
                    check(current.linearDoze() == .5f && current.easedDoze() == .7f, "Notification missed latest native fractions");
                    AodCoordinator.plugin(display, 100, true, null, null);
                    Thread cancel = new Thread(close::close);
                    cancel.start();
                    try { cancel.join(1000); }
                    catch (InterruptedException error) { throw new AssertionError(error); }
                    check(!cancel.isAlive(), "Cross-thread close blocked on main-thread notification");
                    later(complete, () -> {
                        check(stable[0] == 1 && fractions[0] == 2, "Stable transition did not reach both subscriber types");
                        check(closed[0] == 0, "Closed subscriber received an already-posted update");
                        AodCoordinator.startSession(display, 101);
                        AodCoordinator.stopSession(display, 100);
                        AodCoordinator.plugin(display, 100, true, 1f, 1f);
                        later(complete, () -> {
                            var replacement = AodCoordinator.snapshot(scene.root, ScreenIdentity.MAIN);
                            check(replacement.dreamActive() && replacement.pluginDozing() == null
                                    && replacement.linearDoze() == null, "Retired session polluted replacement");
                            AodCoordinator.stopSession(display, 101);
                            later(complete, () -> {
                                check(!AodCoordinator.snapshot(scene.root, ScreenIdentity.MAIN).dreamActive(), "Current session did not stop");
                                check(counted.receivers == 1, "Transition installed another receiver");
                                System.out.println("Ambient platform observer, cached reads and subscriber lifecycle: " + checks + " checks passed");
                                finish(complete, null);
                            });
                        });
                    });
                });
            });
        });
    }
}
