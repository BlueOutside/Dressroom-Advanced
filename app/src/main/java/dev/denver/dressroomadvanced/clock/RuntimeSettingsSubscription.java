package dev.denver.dressroomadvanced;

import java.util.function.Consumer;

/** Recover a temporarily unavailable settings authority without duplicate observers. */
final class RuntimeSettingsSubscription {
    interface Scheduler { void post(Runnable task, long delay); }
    private final Scheduler scheduler;
    private final Runnable recovered;
    private final Consumer<RuntimeException> failed;
    private Runnable registration;
    private boolean registered, pending;
    private int failures;

    RuntimeSettingsSubscription(Scheduler scheduler, Runnable recovered,
            Consumer<RuntimeException> failed) {
        this.scheduler = scheduler;
        this.recovered = recovered;
        this.failed = failed;
    }

    synchronized boolean registered() { return registered; }

    synchronized void ensure(Runnable registration) {
        if (registered) return;
        this.registration = registration;
        if (!pending) attempt();
    }

    private void attempt() {
        try {
            registration.run();
        } catch (RuntimeException error) {
            if (failures++ == 0) failed.accept(error);
            if (failures <= 6) {
                pending = true;
                scheduler.post(this::retry, 250L << (failures - 1));
            }
            return;
        }
        registered = true;
        registration = null;
        if (failures > 0) recovered.run();
    }

    private synchronized void retry() {
        pending = false;
        if (!registered) attempt();
    }
}
