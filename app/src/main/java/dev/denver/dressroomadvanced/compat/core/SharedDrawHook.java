package dev.denver.dressroomadvanced;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

/** One framework interception for depth and one partner per draw method. */
final class SharedDrawHook {
    private final DrawHookLeases leases = new DrawHookLeases();
    private final String id;
    private final int partner;

    SharedDrawHook(String id, int partner) {
        this.id = id;
        this.partner = partner;
    }

    int active() {
        return leases.active();
    }

    Runnable acquire(XposedModule module, int owner, Method draw, XposedInterface.Hooker callback) {
        if (owner != DrawHookLeases.DEPTH && owner != partner)
            throw new IllegalArgumentException("Invalid owner for " + id);
        try (HookTransaction hooks = new HookTransaction()) {
            Runnable release = leases.acquire(owner, () -> {
                var handle = module.hook(draw).setId(id).intercept(callback);
                HookHealth.installs.incrementAndGet();
                return () -> {
                    handle.unhook();
                    HookHealth.removals.incrementAndGet();
                };
            });
            hooks.add(release);
            if (owner == partner) HookPreparation.deoptimize(draw, module::deoptimize);
            hooks.commit();
            return release;
        }
    }
}
