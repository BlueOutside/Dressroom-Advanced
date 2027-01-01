package dev.denver.dressroomadvanced;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Display;
import android.view.View;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** One process-local platform observer shared by ambient media and depth consumers. */
final class AodCoordinator {
    private static final AodState state = new AodState();
    private static final Set<Subscription> listeners = new LinkedHashSet<>(); // main thread
    private static Backend backend;
    private static boolean notifying;
    private static boolean stableChange;
    private static final class Main { static final Handler handler = new Handler(Looper.getMainLooper()); }

    static final class Subscription implements AutoCloseable {
        private final Runnable listener;
        private final boolean fractions;
        private volatile boolean closed;
        private Subscription(Runnable listener, boolean fractions) { this.listener = listener; this.fractions = fractions; }
        @Override public void close() {
            closed = true;
            runMain(() -> listeners.remove(this));
        }
    }

    private AodCoordinator() {}

    static Subscription watch(Context context, Runnable listener) {
        return watch(context, false, listener);
    }

    static Subscription watch(Context context, boolean fractions, Runnable listener) {
        ensure(context);
        Subscription result = new Subscription(listener, fractions);
        runMain(() -> { if (!result.closed) listeners.add(result); });
        return result;
    }

    static AodState.Snapshot snapshot(View view, int screen) {
        ensure(view.getContext());
        Display display = view.getDisplay();
        int id = display == null ? AodState.UNKNOWN_DISPLAY : display.getDisplayId();
        return state.snapshot(id, screen == ScreenIdentity.SUB);
    }

    static AodState.Snapshot snapshot(Context context, int display, int screen) {
        ensure(context);
        return state.snapshot(display, screen == ScreenIdentity.SUB);
    }

    static boolean displayOff(int display) {
        return state.snapshot(display, false).displayOff();
    }

    static boolean interactive() {
        return state.snapshot(AodState.UNKNOWN_DISPLAY, false).interactiveOr(true);
    }

    static Boolean powerSaving(Context context) {
        ensure(context);
        Backend current = backend;
        return current == null ? null : current.powerSaving;
    }

    static Boolean screenOffObservation(String action, Boolean previous) {
        return Intent.ACTION_SCREEN_OFF.equals(action) ? Boolean.TRUE
                : Intent.ACTION_SCREEN_ON.equals(action) ? Boolean.FALSE : previous;
    }

    private static synchronized void ensure(Context context) {
        if (backend != null || context == null) return;
        // app_process geometry probes can have a resolver-less synthetic Context.
        try {
            Context app = context.getApplicationContext();
            Backend next = new Backend(app == null ? context : app);
            next.start();
            backend = next;
        } catch (RuntimeException | LinkageError unavailable) {
            // Unknown inputs retain each consumer's native fallback. Retry on a later bind.
        }
    }

    static void wakefulness(int value) { changed(state.wakefulness(value)); }
    static void panelDozing(int display, boolean value) { changed(state.panel(display, value)); }
    static void startSession(int display, long token) { changed(state.startSession(display, token)); }
    static void plugin(int display, long token, Boolean dozing, Float linear, Float eased) {
        changed(state.plugin(display, token, dozing, linear, eased), dozing == null);
    }
    static void stopSession(int display, long token) { changed(state.stopSession(display, token)); }
    static boolean ownsSession(int display, long token) { return state.ownsSession(display, token); }

    private static void runMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run(); else Main.handler.post(action);
    }

    private static void changed(boolean changed) {
        changed(changed, false);
    }

    private static void changed(boolean changed, boolean fractionOnly) {
        if (!changed) return;
        runMain(() -> {
            if (!fractionOnly) stableChange = true;
            if (notifying) return;
            notifying = true;
            // Native dispatch can continue updating several owners. Notify after it returns.
            Main.handler.post(() -> {
                notifying = false;
                boolean stable = stableChange;
                stableChange = false;
                for (Subscription subscription : new ArrayList<>(listeners)) {
                    if (subscription.closed || !stable && !subscription.fractions) continue;
                    try { subscription.listener.run(); }
                    catch (RuntimeException | LinkageError error) {
                        DressroomModule.note("Ambient state subscriber", error);
                    }
                }
            });
        });
    }

    private static final class Backend {
        final Context context;
        final PowerManager power;
        final DisplayManager displays;
        volatile Boolean powerSaving;
        final ContentObserver settings = new ContentObserver(Main.handler) {
            @Override public void onChange(boolean selfChange) { readPolicy(); }
        };
        final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) { readDisplay(id); }
            @Override public void onDisplayChanged(int id) { readDisplay(id); readPower(state.screenOff()); }
            @Override public void onDisplayRemoved(int id) { changed(state.removeDisplay(id)); }
        };
        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                String action = intent.getAction();
                // Never capture video, touch surfaces, or invoke consumers inside a broadcast.
                Main.handler.post(() -> readPower(screenOffObservation(action, state.screenOff())));
            }
        };

        Backend(Context context) {
            this.context = context;
            power = context.getSystemService(PowerManager.class);
            displays = context.getSystemService(DisplayManager.class);
        }

        void start() {
            readPower(null);
            readPolicy();
            try {
                if (displays != null) {
                    for (Display display : displays.getDisplays()) readDisplay(display.getDisplayId());
                    displays.registerDisplayListener(displayListener, Main.handler);
                }
            } catch (RuntimeException unavailable) {
                DressroomModule.note("Ambient display observations", unavailable);
            }
            try {
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
                filter.addAction(Intent.ACTION_SCREEN_OFF);
                filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } catch (RuntimeException unavailable) {
                DressroomModule.note("Ambient power observations", unavailable);
            }
            boolean settingsRegistered = false;
            try {
                var resolver = context.getContentResolver();
                for (String name : new String[]{WallpaperAod.MAIN, WallpaperAod.COVER, "aod_mode"}) {
                    resolver.registerContentObserver(Settings.System.getUriFor(name), false, settings);
                    settingsRegistered = true;
                }
            } catch (RuntimeException unavailable) {
                if (settingsRegistered) {
                    try { context.getContentResolver().unregisterContentObserver(settings); }
                    catch (RuntimeException ignored) {}
                }
                DressroomModule.note("Ambient wallpaper observations", unavailable);
            }
        }

        void readPower(Boolean off) {
            Boolean interactive = null;
            try { if (power != null) interactive = power.isInteractive(); }
            catch (RuntimeException ignored) {}
            Boolean saving = null;
            try { if (power != null) saving = power.isPowerSaveMode(); }
            catch (RuntimeException ignored) {}
            powerSaving = saving;
            changed(state.power(interactive, off));
        }

        void readPolicy() {
            changed(state.policy(setting(WallpaperAod.MAIN), setting(WallpaperAod.COVER), setting("aod_mode")));
        }

        Integer setting(String name) {
            try { return Settings.System.getInt(context.getContentResolver(), name); }
            catch (Settings.SettingNotFoundException | RuntimeException unavailable) { return null; }
        }

        void readDisplay(int id) {
            try {
                Display display = displays.getDisplay(id);
                if (display != null) changed(state.display(id, display.getState()));
            } catch (RuntimeException ignored) {}
        }
    }
}
