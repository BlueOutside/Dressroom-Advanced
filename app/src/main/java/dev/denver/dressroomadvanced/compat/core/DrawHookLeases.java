package dev.denver.dressroomadvanced;

import java.util.Objects;
import java.util.function.Supplier;

/** Each singleton owner holds at most one lease. Drawing only reads the published mask. */
final class DrawHookLeases {
    static final int CLOCK = 1;
    static final int DEPTH = 2;
    static final int CAPTURE = 4;
    static final int MEDIA = 8;

    private volatile int active;
    private Runnable unhook;

    int active() {
        return active;
    }

    synchronized Runnable acquire(int owner, Supplier<Runnable> install) {
        if (owner != CLOCK && owner != DEPTH && owner != CAPTURE && owner != MEDIA)
            throw new IllegalArgumentException("Invalid owner");
        if ((active & owner) != 0) throw new IllegalStateException("Draw lease already held");
        if (unhook == null) unhook = Objects.requireNonNull(install.get());
        active |= owner;
        return new Runnable() {
            private boolean released;

            @Override
            public void run() {
                synchronized (DrawHookLeases.this) {
                    if (released) return;
                    released = true;
                    active &= ~owner;
                    if (active == 0) {
                        unhook.run();
                        unhook = null;
                    }
                }
            }
        };
    }
}
