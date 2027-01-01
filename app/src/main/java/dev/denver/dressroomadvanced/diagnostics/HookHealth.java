package dev.denver.dressroomadvanced;

import java.util.concurrent.atomic.AtomicInteger;

/** Process-local aggregate counters. No views, class names or exception text are retained. */
final class HookHealth {
    enum Failure {
        PROVIDER(0, "Clock provider", "Provider discovery may retry"),
        WIDGETS(1, "Widget bindings", "Some widget adjustments may be unavailable"),
        STACK(2, "Now Bar stack", "Custom stack controls unavailable on this attempt"),
        SECONDS(3, "Inline seconds", "Samsung clock interaction retained"),
        CLOCK_BLUR(4, "Clock blur synchronization", "Native refresh requested"),
        GROUP(5, "Group depth", "Other depth hooks remain independent"),
        CLOCK(6, "Whole-clock depth", "Group and text hooks remain independent"),
        TEXT(7, "Text depth", "Owner-level clipping may still apply"),
        CAPTURE(8, "Editor wallpaper capture", "Native blur retained"),
        WEATHER(9, "Media weather", "Clock text hooks remain independent"),
        CONTRAST(10, "Media contrast", "Custom glyph contrast may be unavailable"),
        TOUCH(11, "Artwork tap", "Native touch routing retained"),
        ART(12, "Artwork resolution", "Native artwork retained"),
        WIDGET_BLUR(13, "Widget blur", "Custom clipping may be unavailable");

        final int bit;
        final String title, fallback;
        Failure(int id, String title, String fallback) {
            bit = 1 << id;
            this.title = title;
            this.fallback = fallback;
        }

        void record() {
            if ((failures.get() & bit) == 0) failures.getAndUpdate(value -> value | bit);
        }
    }

    static final AtomicInteger failures = new AtomicInteger();
    static final AtomicInteger installs = new AtomicInteger(), removals = new AtomicInteger();
    static volatile long installMs = -1;
    static int scans, hits, warm, queryMs;
    // Approximate UI-thread samples. Never synchronize or allocate on a text draw.
    static int visits, walks, steps, misses;

    static synchronized void provider(long elapsed, DexSignatures.SessionStats stats) {
        if (installMs >= 0 || stats == null) return;
        queryMs = (int) Math.min(Integer.MAX_VALUE, DexSignatures.sessionQueryMillis());
        scans = stats.queryScans();
        hits = stats.queryHits();
        warm = stats.warmSources();
        installMs = elapsed;
    }

    static final String[] KEYS = {"hookIssues", "drawInstalls", "drawRemovals", "providerMs",
            "dexScans", "dexHits", "warmSources", "parentSamples", "parentSteps", "parentMisses", "queryMs"};

    static int[] values() {
        return new int[] {failures.get(), installs.get(), removals.get(),
                (int) Math.min(Integer.MAX_VALUE, installMs), scans, hits, warm, walks, steps, misses, queryMs};
    }
}
