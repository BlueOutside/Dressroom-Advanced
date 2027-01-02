package dev.denver.dressroomadvanced;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class DeferredDiscovery<T> {
    // Only a handful of providers per process. Compare by identity without keeping
    // replaced loaders alive after their queued installation finishes.
    private final ArrayList<WeakReference<T>> seen = new ArrayList<>();
    private final Consumer<Runnable> post;
    private final Predicate<T> install;

    DeferredDiscovery(Consumer<Runnable> post, Predicate<T> install) {
        this.post = post;
        this.install = install;
    }

    void offer(T key) {
        WeakReference<T> ticket;
        synchronized (this) {
            seen.removeIf(ref -> ref.get() == null);
            for (WeakReference<T> ref : seen) if (ref.get() == key) return;
            ticket = new WeakReference<>(key);
            seen.add(ticket);
        }
        try {
            post.accept(
                    () -> {
                        boolean done = false;
                        try {
                            done = install.test(key);
                        } finally {
                            synchronized (this) {
                                if (!done) seen.remove(ticket);
                            }
                        }
                    });
        } catch (RuntimeException | LinkageError e) {
            synchronized (this) {
                seen.remove(ticket);
            }
            throw e;
        }
    }
}
