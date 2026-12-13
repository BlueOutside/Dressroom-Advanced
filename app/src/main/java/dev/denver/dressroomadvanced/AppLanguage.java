package dev.denver.dressroomadvanced;

import android.app.LocaleConfig;
import android.app.LocaleManager;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Module language preference. Host lookups are memory-only; provider reads run on a worker. */
final class AppLanguage {
    static final String READ = "getAppLanguage";
    private static final String TAGS = "languageTags";
    private static final Uri URI = SettingsProvider.URI.buildUpon().appendPath("language").build();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "dressroom-language");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile LocaleList hostSelection;
    private static volatile long nextRefresh;
    private static boolean refreshing;
    private static boolean observing;

    private AppLanguage() {}

    static LocaleList selection(Context context) {
        LocaleManager manager = context.getSystemService(LocaleManager.class);
        return manager == null ? LocaleList.getEmptyLocaleList() : manager.getApplicationLocales();
    }

    static LocaleList available(Context context) {
        LocaleList supported = new LocaleConfig(context).getSupportedLocales();
        return supported == null || supported.isEmpty() ? LocaleList.forLanguageTags("en") : supported;
    }

    static void select(Context context, String languageTag) {
        if (!ModuleStrings.MODULE_PACKAGE.equals(context.getPackageName())) {
            throw new SecurityException("Only the module can change its app language");
        }
        LocaleManager manager = context.getSystemService(LocaleManager.class);
        if (manager != null) {
            // Android persists this choice, updates all module activities, and exposes it in Settings.
            manager.setApplicationLocales(LocaleList.forLanguageTags(languageTag));
            context.getContentResolver().notifyChange(URI, null);
        }
    }

    static Bundle preferences(Context context) {
        Bundle result = new Bundle();
        result.putString(TAGS, selection(context).toLanguageTags());
        return result;
    }

    static LocaleList hostLocales(Context context) {
        long now = SystemClock.uptimeMillis();
        if (now >= nextRefresh) refresh(context, now);
        return hostSelection;
    }

    private static synchronized void refresh(Context context, long now) {
        if (refreshing || now < nextRefresh) return;
        refreshing = true;
        // Also catches language changes made in Android Settings, outside the module picker.
        nextRefresh = now + 30_000L;
        Context application = context.getApplicationContext();
        Context safe = application == null ? context : application;
        WORKER.execute(() -> {
            try {
                if (!observing) {
                    safe.getContentResolver().registerContentObserver(URI, false,
                            new ContentObserver(null) {
                                @Override public void onChange(boolean selfChange) {
                                    nextRefresh = 0;
                                    refresh(safe, SystemClock.uptimeMillis());
                                }
                            });
                    observing = true;
                }
                Bundle result = safe.getContentResolver().call(SettingsProvider.URI, READ, null, null);
                if (result != null) {
                    hostSelection = LocaleList.forLanguageTags(result.getString(TAGS, ""));
                }
            } catch (RuntimeException unavailable) {
                // Keep the last known choice; the first lookup follows the native host locale.
            } finally {
                synchronized (AppLanguage.class) { refreshing = false; }
            }
        });
    }
}
