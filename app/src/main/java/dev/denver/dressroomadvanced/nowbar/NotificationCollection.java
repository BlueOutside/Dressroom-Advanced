package dev.denver.dressroomadvanced;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Listener events win over older Binder snapshots, including post/remove/repost races. */
final class NotificationCollection<T> {
    final Map<String, T> items = new ConcurrentHashMap<>();
    private final Map<String, Long> versions = new HashMap<>();
    private final Map<String, Long> snapshotVersions = new HashMap<>();
    private final Map<String, Long> arrivalOrder = new HashMap<>();
    private final Map<Long, Long> reads = new HashMap<>();
    private long revision, readId, nextOrder;

    record Read(long id, long revision) {}

    synchronized void put(String key, T item) {
        versions.put(key, ++revision);
        if (item == null) {
            items.remove(key);
            arrivalOrder.remove(key);
        } else {
            items.put(key, item);
            arrivalOrder.computeIfAbsent(key, ignored -> ++nextOrder);
        }
        if (item == null) pruneRemovedVersions();
    }

    synchronized Map<String, Long> orderSnapshot() {
        return Map.copyOf(arrivalOrder);
    }

    synchronized long order(String key) {
        return arrivalOrder.getOrDefault(key, Long.MAX_VALUE);
    }

    synchronized Read beginRead() {
        Read read = new Read(++readId, revision);
        reads.put(read.id, read.revision);
        return read;
    }

    /** A null key set denotes an authoritative full collection, including removals. */
    synchronized void reconcile(Read read, Map<String, T> snapshot, Set<String> keys) {
        if (!reads.containsKey(read.id)) return;
        Set<String> affected = keys;
        if (affected == null) {
            affected = new HashSet<>(items.keySet());
            affected.addAll(snapshot.keySet());
        }
        // Assign initial slots in the system's snapshot order, rather than HashMap order.
        for (String key : snapshot.keySet())
            if (affected.contains(key) && canApply(read, key))
                arrivalOrder.computeIfAbsent(key, ignored -> ++nextOrder);
        for (String key : affected) {
            if (!canApply(read, key)) continue;
            T item = snapshot.get(key);
            if (item == null) {
                items.remove(key);
                arrivalOrder.remove(key);
            } else items.put(key, item);
            // Snapshot application is not a newer listener event. A later read
            // already in flight must still be allowed to correct this snapshot.
            snapshotVersions.put(key, read.id);
        }
        endRead(read);
    }

    synchronized void endRead(Read read) {
        reads.remove(read.id);
        pruneRemovedVersions();
    }

    private boolean canApply(Read read, String key) {
        return versions.getOrDefault(key, 0L) <= read.revision
                && snapshotVersions.getOrDefault(key, 0L) <= read.id;
    }

    private void pruneRemovedVersions() {
        if (!reads.isEmpty()) return;
        versions.keySet().removeIf(key -> !items.containsKey(key));
        snapshotVersions.keySet().removeIf(key -> !items.containsKey(key));
    }
}
