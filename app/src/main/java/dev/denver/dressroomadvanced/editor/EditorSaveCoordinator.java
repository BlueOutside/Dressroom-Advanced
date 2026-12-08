package dev.denver.dressroomadvanced;

import io.github.libxposed.api.XposedInterface.HookHandle;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** Native save entry/completion and depth hold ownership, separate from profile persistence. */
final class EditorSaveCoordinator {
    interface Prepare {
        void run() throws Exception;
    }

    private final DressroomModule module;
    private final Supplier<Object> activity;
    private final Prepare prepare;
    private final Runnable cancel;
    private final Consumer<Exception> failed;
    private final Runnable committed;
    private final Consumer<HookHandle> record;
    private boolean active;
    private int depthHolds;

    EditorSaveCoordinator(DressroomModule module, Supplier<Object> activity,
            Prepare prepare, Runnable cancel, Consumer<Exception> failed,
            Runnable committed, Consumer<HookHandle> record) {
        this.module = module;
        this.activity = activity;
        this.prepare = prepare;
        this.cancel = cancel;
        this.failed = failed;
        this.committed = committed;
        this.record = record;
    }

    boolean holdsDepth() {
        return depthHolds != 0;
    }

    void reset() {
        depthHolds = 0;
        active = false;
    }

    boolean beginCommit() {
        if (!active) return false;
        active = false;
        return true;
    }

    void finishCommit() {
        depthHolds = Math.max(0, depthHolds - 1);
    }

    private void release() {
        active = false;
        depthHolds = Math.max(0, depthHolds - 1);
        cancel.run();
    }

    void install(ClassLoader loader)
            throws ReflectiveOperationException {
        // Both entry points and every field come from the same checked DEX contract.
        // A missing or ambiguous role aborts installation instead of guessing an alias.
        EditorSaveCompletion binding = new EditorSaveCompletion(loader);
        record.accept(
                module.hook(binding.started)
                        .setId("dressroom-advanced.preflight-apply")
                        .intercept(
                                chain -> {
                                    Object mediator = chain.getThisObject();
                                    if (!binding.belongsTo(mediator, activity.get()))
                                        return chain.proceed();
                                    if (active) return null;
                                    try {
                                        prepare.run();
                                    } catch (Exception error) {
                                        cancel.run();
                                        failed.accept(error);
                                        return null;
                                    }
                                    active = true;
                                    depthHolds++;
                                    try {
                                        Object result = chain.proceed();
                                        // Native validation can return before it starts the
                                        // component batch.
                                        if (active && !binding.running(mediator))
                                            release();
                                        return result;
                                    } catch (Throwable error) {
                                        if (active) release();
                                        throw error;
                                    }
                                }));
        module.deoptimize(binding.started);
        record.accept(
                module.hook(binding.completed)
                        .setId("dressroom-advanced.complete-wallpaper-save")
                        .intercept(
                                chain -> {
                                    try {
                                        if (active
                                                && binding.finished(
                                                        chain.getThisObject(),
                                                        activity.get()))
                                            committed.run();
                                    } catch (Exception error) {
                                        module.report("Final wallpaper save check failed", error);
                                    }
                                    return chain.proceed();
                                }));
        module.deoptimize(binding.completed);
    }

}
