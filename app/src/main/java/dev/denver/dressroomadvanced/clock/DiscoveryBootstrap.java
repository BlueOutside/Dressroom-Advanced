package dev.denver.dressroomadvanced;

/** Release a global discovery hook as soon as its provider is known, including install races. */
final class DiscoveryBootstrap {
    private boolean installing, discovered;
    private Runnable release;

    synchronized boolean begin() {
        if (installing || discovered || release != null) return false;
        installing = true;
        return true;
    }

    void installed(Runnable unhook) {
        boolean stop;
        synchronized (this) {
            installing = false;
            release = unhook;
            stop = discovered;
        }
        if (stop) discovered();
    }

    synchronized void failed() { installing = false; }

    void discovered() {
        Runnable unhook;
        synchronized (this) {
            discovered = true;
            unhook = release;
            release = null;
        }
        if (unhook == null) return;
        try { unhook.run(); }
        catch (RuntimeException | LinkageError error) {
            synchronized (this) { if (release == null) release = unhook; }
            throw error;
        }
    }
}
