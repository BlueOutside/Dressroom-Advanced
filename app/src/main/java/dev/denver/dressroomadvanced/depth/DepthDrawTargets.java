package dev.denver.dressroomadvanced;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * Read-only index for global draw callbacks. Only depth owners are indexed.
 * Parents are still read live because Samsung reparents views during transitions.
 */
final class DepthDrawTargets<K, V> {
    private static final class Slot<K, V> extends WeakReference<K> {
        final WeakReference<V> value;
        final Slot<K, V> next;

        Slot(K key, V value, Slot<K, V> next) {
            super(key);
            this.value = new WeakReference<>(value);
            this.next = next;
        }
    }

    private final Slot<K, V>[] buckets;

    @SuppressWarnings("unchecked")
    DepthDrawTargets(Map<K, V> owners) {
        synchronized (owners) {
            int size = 8;
            while (size < owners.size() * 2) size <<= 1;
            buckets = (Slot<K, V>[]) new Slot<?, ?>[size];
            for (var entry : owners.entrySet()) {
                K key = entry.getKey();
                if (key == null) continue;
                int index = index(key);
                buckets[index] = new Slot<>(key, entry.getValue(), buckets[index]);
            }
        }
    }

    private int index(K key) {
        int hash = System.identityHashCode(key);
        return (hash ^ (hash >>> 16)) & (buckets.length - 1);
    }

    V get(K key) {
        if (key == null) return null;
        for (Slot<K, V> slot = buckets[index(key)]; slot != null; slot = slot.next) {
            if (slot.get() == key) return slot.value.get();
        }
        return null;
    }
}
