package dev.denver.dressroomadvanced;

public final class DiscoveryBootstrapTest {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    public static void main(String[] args) throws Exception {
        var boot = new DiscoveryBootstrap();
        int[] released = {0};
        check(boot.begin() && !boot.begin(), "Duplicate global discovery installation");
        boot.installed(() -> released[0]++);
        check(released[0] == 0 && !boot.begin(), "Discovery hook released before provider appeared");
        boot.discovered(); boot.discovered();
        check(released[0] == 1 && !boot.begin(), "Resolved provider retained/reinstalled its global hook");
        var reentrant = new DiscoveryBootstrap();
        check(reentrant.begin(), "Race fixture could not begin");
        reentrant.discovered();
        reentrant.installed(() -> released[0]++);
        check(released[0] == 2, "Discovery during hook installation leaked the returned handle");
        var failed = new DiscoveryBootstrap();
        check(failed.begin(), "Failure fixture could not begin");
        failed.failed(); check(failed.begin(), "Failed registration could not retry");
        int[] attempts = {0};
        failed.installed(() -> {if (attempts[0]++ == 0) throw new IllegalStateException("temporary");});
        try {failed.discovered(); throw new AssertionError("Expected unhook failure");}
        catch (IllegalStateException expected) {checks++;}
        failed.discovered();
        check(attempts[0] == 2, "Failed cleanup lost its handle");
        var outsideLock = new DiscoveryBootstrap(); outsideLock.begin();
        outsideLock.installed(() -> {
            Thread other = new Thread(() -> outsideLock.discovered());
            other.start();
            try {other.join(2000);} catch (InterruptedException error) {throw new AssertionError(error);}
            if (other.isAlive()) throw new AssertionError("Unhook held the discovery monitor");
        });
        outsideLock.discovered(); checks++;
        var parallel = new DiscoveryBootstrap(); parallel.begin();
        var count = new java.util.concurrent.atomic.AtomicInteger(); parallel.installed(count::incrementAndGet);
        Thread a = new Thread(parallel::discovered), b = new Thread(parallel::discovered);
        a.start();b.start();a.join();b.join();
        check(count.get() == 1, "Concurrent loader callbacks unhooked twice");
        System.out.println("Early discovery hook release and races: " + checks + " checks passed");
    }
}
