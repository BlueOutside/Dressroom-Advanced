package dev.denver.dressroomadvanced;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;

public final class RuntimeExtras {
    private static Bundle cached, lastKnown;
    private static int screen = -1;
    private static boolean foldObserved;
    private static final java.util.Map<Integer, Bundle> committed = new java.util.HashMap<>();
    private static final Bundle defaults = ExtrasPreferences.clean(null);
    private static Context context;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ArrayList<Runnable> listeners = new ArrayList<>();
    private static boolean observing;
    private static final Runnable retry = () -> {
        synchronized (RuntimeExtras.class) {
            if (cached != null) return;
            load();
            if (cached == null) return;
        }
        changed();
    };
    private static long retryAt;
    private static int failures;

    private RuntimeExtras() {}

    static Bundle defaults() { return defaults; }

    public static synchronized Bundle get(Context c) {
        if (context == null) {
            context = c.getApplicationContext();
            if (context == null) context = c;
        }
        if (!foldObserved) {
            foldObserved = true;
            ScreenIdentity.observe(() -> main.post(() -> {
                synchronized (RuntimeExtras.class) { load(); }
                changed();
            }));
        }
        boolean retrying = failures > 0;
        load();
        // An ordinary settings read can beat the scheduled retry to recovery.
        if (retrying && cached != null) main.post(RuntimeExtras::changed);
        return cached != null ? cached : lastKnown != null ? lastKnown : defaults;
    }

    private static void switchScreen() {
        int next = ScreenIdentity.current();
        if (next == screen) return;
        main.removeCallbacks(retry);
        screen = next;
        cached = null;
        lastKnown = committed.get(next);
        retryAt = 0;
        failures = 0;
    }

    private static void load() {
        switchScreen();
        if (cached != null || context == null || SystemClock.uptimeMillis() < retryAt) return;
        try {
            if (!observing) {
                context.getContentResolver()
                        .registerContentObserver(
                                SettingsProvider.URI,
                                false,
                                new ContentObserver(main) {
                                    @Override
                                    public void onChange(boolean selfChange) {
                                        synchronized (RuntimeExtras.class) {
                                            main.removeCallbacks(retry);
                                            cached = null;
                                            retryAt = 0;
                                            failures = 0;
                                            load();
                                        }
                                        changed();
                                    }
                                });
                observing = true;
            }
            Bundle value = ExtrasPreferences.read(context, true);
            if (failures != 0) main.removeCallbacks(retry);
            cached = value;
            lastKnown = value;
            committed.put(screen, value);
            failures = 0;
            retryAt = 0;
        } catch (RuntimeException error) {
            failures++;
            long delay = failures <= 5 ? Math.min(4000, 250L << (failures - 1)) : 30000;
            retryAt = SystemClock.uptimeMillis() + delay;
            if (failures == 1)
                android.util.Log.w(
                        DressroomModule.TAG,
                        "Extra provider restarting; retaining committed settings",
                        error);
            // Always replace the previous deadline. Fold changes and provider
            // notifications can reset the backoff while a retry is pending.
            main.removeCallbacks(retry);
            main.postAtTime(retry, retryAt);
        }
    }

    private static void changed() {
        ArrayList<Runnable> snapshot;
        synchronized (listeners) {
            snapshot = new ArrayList<>(listeners);
        }
        for (Runnable listener : snapshot)
            try {
                listener.run();
            } catch (RuntimeException error) {
                android.util.Log.w(DressroomModule.TAG, "Extra refresh listener failed", error);
            }
    }

    /** No provider read during hook discovery. Only trust a live, observed profile for this screen. */
    static synchronized Boolean observedFlag(String key) {
        if (!observing || cached == null || screen != ScreenIdentity.current()) return null;
        return cached.getBoolean(key);
    }

    public static boolean enabled(Context c, String key) {
        return get(c).getBoolean(key);
    }

    public static void listen(Runnable listener) {
        if (listener == null) return;
        synchronized (listeners) {
            if (!listeners.contains(listener)) listeners.add(listener);
        }
    }
}
