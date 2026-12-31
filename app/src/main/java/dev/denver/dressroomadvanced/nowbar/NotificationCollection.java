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
    private long revision, readId, nextOrder, lastFullRead;
    private Map<String, Long> cachedOrder;

    private void assignSlot(String key) {
        if (arrivalOrder.containsKey(key)) return;
        arrivalOrder.put(key, ++nextOrder);
        cachedOrder = null;
    }

    private void removeSlot(String key) {
        if (arrivalOrder.remove(key) != null) cachedOrder = null;
    }

    record Read(long id, long revision) {}

    synchronized void put(String key, T item) {
        versions.put(key, ++revision);
        if (item == null) {
            items.remove(key);
            removeSlot(key);
        } else {
            items.put(key, item);
            assignSlot(key);
        }
        if (item == null && reads.isEmpty()) {
            versions.remove(key);
            snapshotVersions.remove(key);
        }
    }

    synchronized Map<String, Long> orderSnapshot() {
        if (cachedOrder == null) cachedOrder = Map.copyOf(arrivalOrder);
        return cachedOrder;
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
        // A newer full read also rules out keys we have never seen locally.
        if (read.id < lastFullRead) {
            endRead(read);
            return;
        }
        if (keys == null) lastFullRead = read.id;
        Set<String> affected = keys;
        if (affected == null) {
            affected = new HashSet<>(items.keySet());
            affected.addAll(snapshot.keySet());
        }
        // Assign initial slots in the system's snapshot order, rather than HashMap order.
        for (String key : snapshot.keySet())
            if (affected.contains(key) && canApply(read, key))
                assignSlot(key);
        for (String key : affected) {
            if (!canApply(read, key)) continue;
            T item = snapshot.get(key);
            if (item == null) {
                items.remove(key);
                removeSlot(key);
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
