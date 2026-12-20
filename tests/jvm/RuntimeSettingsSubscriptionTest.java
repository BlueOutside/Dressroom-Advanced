package dev.denver.dressroomadvanced;

import java.util.ArrayList;
import java.util.List;

public final class RuntimeSettingsSubscriptionTest {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        List<Runnable> tasks = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        int[] calls = {0}, errors = {0}, recoveries = {0};
        var watch = new RuntimeSettingsSubscription((task, delay) -> {tasks.add(task);delays.add(delay);},
                () -> recoveries[0]++, error -> errors[0]++);
        Runnable unavailable = () -> {calls[0]++;throw new IllegalStateException("provider starting");};
        watch.ensure(unavailable);
        check(!watch.registered() && calls[0] == 1, "Failed registration became ready");
        for (int i = 0; i < 50; i++) watch.ensure(unavailable);
        check(calls[0] == 1 && tasks.size() == 1, "Layout retries duplicated registrations");
        watch.ensure(() -> calls[0]++);
        tasks.remove(0).run();
        check(watch.registered() && calls[0] == 2, "Retry missed the latest registration context");
        check(recoveries[0] == 1 && errors[0] == 1, "Recovery did not refresh tracked clocks exactly once");
        watch.ensure(unavailable);
        check(calls[0] == 2 && tasks.isEmpty(), "Ready subscription registered again");
        var bounded = new RuntimeSettingsSubscription((task, delay) -> {tasks.add(task);delays.add(delay);},
                () -> recoveries[0]++, error -> errors[0]++);
        delays.clear(); calls[0] = 0;
        bounded.ensure(unavailable);
        while (!tasks.isEmpty()) tasks.remove(0).run();
        check(calls[0] == 7, "Startup observer retries were not bounded");
        check(delays.equals(List.of(250L,500L,1000L,2000L,4000L,8000L)), "Observer backoff changed");
        check(errors[0] == 2, "Repeated startup failures spammed the reporter");
        bounded.ensure(() -> calls[0]++);
        check(bounded.registered() && recoveries[0] == 2,
                "A later wake/attach could not recover after the retry window");
        var immediate = new RuntimeSettingsSubscription((task, delay) -> tasks.add(task),
                () -> recoveries[0]++, error -> errors[0]++);
        immediate.ensure(() -> calls[0]++);
        check(immediate.registered() && recoveries[0] == 2 && tasks.isEmpty(),
                "Initial success scheduled redundant work");
        System.out.println("Runtime settings subscription recovery: " + checks + " checks passed");
    }
}
