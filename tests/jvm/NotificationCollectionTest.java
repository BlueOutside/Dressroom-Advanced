package dev.denver.dressroomadvanced;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class NotificationCollectionTest {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    public static void main(String[] args) {
        NotificationCollection<String> state = new NotificationCollection<>();
        state.put("stale", "old");
        var first = state.beginRead();
        Map<String, String> initial = new LinkedHashMap<>();
        initial.put("download-a", "10%"); initial.put("download-b", "20%");
        state.reconcile(first, initial, null);
        check(!state.items.containsKey("stale"), "Full sync retained a missing system notification");
        long a = state.order("download-a"), b = state.order("download-b");
        check(a < b, "Initial snapshot order was not retained");
        var slots = state.orderSnapshot();
        for (int i = 0; i < 100; i++) {
            state.put(i % 2 == 0 ? "download-a" : "download-b", i + "%");
            check(state.order("download-a") == a && state.order("download-b") == b,
                    "Progress update changed a live notification's slot");
        }
        check(state.orderSnapshot() == slots, "Progress updates copied the order map");
        var older = state.beginRead();
        state.put("download-a", "finished");
        state.put("download-b", null);
        state.put("raced", "new"); state.put("raced", null);
        state.reconcile(older, Map.of("download-a", "30%", "download-b", "20%", "raced", "old"), null);
        check("finished".equals(state.items.get("download-a")), "Snapshot overwrote a newer post");
        check(!state.items.containsKey("download-b"), "Snapshot resurrected a removed download");
        check(!state.items.containsKey("raced"), "Snapshot resurrected a post/remove absent at read start");
        var targeted = state.beginRead();
        state.reconcile(targeted, Map.of(), Set.of("download-a"));
        check(state.items.isEmpty(), "Targeted dismissal reconciliation retained stale content");
        state.put("download-b", "new download");
        check(state.order("download-b") > b, "A new lifecycle inherited the old live slot");
        var failed = state.beginRead(); state.endRead(failed);
        check(state.items.containsKey("download-b"), "Failed read was treated as an empty collection");
        var slow = state.beginRead();
        var newer = state.beginRead();
        state.put("download-b", null);
        state.endRead(newer);
        state.reconcile(slow, Map.of("download-b", "stale"), null);
        check(state.items.isEmpty(), "Ending another read discarded a live removal tombstone");
        var oldRead = state.beginRead();
        var newRead = state.beginRead();
        state.reconcile(oldRead, Map.of("key", "old snapshot"), null);
        state.reconcile(newRead, Map.of("key", "latest snapshot"), null);
        check("latest snapshot".equals(state.items.get("key")), "Older read blocked a newer read already in flight");
        oldRead = state.beginRead(); newRead = state.beginRead();
        state.reconcile(newRead, Map.of(), null);
        state.reconcile(oldRead, Map.of("key", "out of order"), null);
        check(state.items.isEmpty(), "Out-of-order read resurrected a removal confirmed by a newer read");
        oldRead = state.beginRead(); newRead = state.beginRead();
        state.reconcile(newRead, Map.of(), null);
        state.reconcile(oldRead, Map.of("unknown", "gone"), Set.of("unknown"));
        check(state.items.isEmpty(), "Late partial snapshot resurrected an unseen notification");
        oldRead = state.beginRead(); newRead = state.beginRead();
        state.reconcile(newRead, Map.of(), Set.of("unrelated"));
        state.reconcile(oldRead, Map.of("added", "still active"), null);
        check(state.orderSnapshot().containsKey("added"), "Partial read blocked unrelated keys");
        check(slots.size() == 2 && !slots.containsKey("added"), "Published order changed in place");
        System.out.println("Notification collection races and stable live ordering: " + checks + " checks passed");
    }
}
