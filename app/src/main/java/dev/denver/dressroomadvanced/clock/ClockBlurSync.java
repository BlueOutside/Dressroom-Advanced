package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

final class ClockBlurSync {
    private static final Map<View, Consumer<View>> pending =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Consumer<View>> after =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<View> rebuilding = new ThreadLocal<>();
    private static DressroomModule hookModule;
    private static volatile Runnable drawUnhook;
    private static boolean drawDeoptimized;
    private static boolean installed;

    static synchronized void install(DressroomModule module) throws ReflectiveOperationException {
        if (installed) return;
        hookModule = module;
        installed = true;
        syncHook();
    }

    static synchronized void syncHook() {
        if (!installed || hookModule == null) return;
        boolean needed = !pending.isEmpty() || !after.isEmpty() || ClockBlurMotion.hasMovingClocks();
        if (needed && drawUnhook == null) {
            try (HookTransaction hooks = new HookTransaction()) {
                java.lang.reflect.Method draw =
                        ViewGroup.class.getDeclaredMethod("dispatchDraw", Canvas.class);
                var handle =
                        hookModule
                                .hook(draw)
                                .setId("dressroom-advanced.media-clock-glyph-drawn")
                                .intercept(
                                        chain -> {
                                            ClockBlurContinuity.beforeDraw(
                                                    (View) chain.getThisObject());
                                            Object result = chain.proceed();
                                            if (!pending.isEmpty() || !after.isEmpty())
                                                drawn((View) chain.getThisObject());
                                            return result;
                                        });
                // A failed deoptimization must not leave an untracked global
                // dispatchDraw hook behind for the next retry to duplicate.
                hooks.add(handle::unhook);
                if (!drawDeoptimized) {
                    hookModule.deoptimize(draw);
                    drawDeoptimized = true;
                }
                drawUnhook = handle::unhook;
                hooks.commit();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                hookModule.report("Clock blur draw synchronization unavailable", error);
            }
        } else if (!needed && drawUnhook != null) {
            Runnable unhook = drawUnhook;
            drawUnhook = null;
            unhook.run();
        }
    }

    static boolean rebuilding(View clock) {
        return rebuilding.get() == clock;
    }

    static boolean pending(View clock) {
        return pending.containsKey(clock);
    }

    static boolean defer(View clock, Consumer<View> work) {
        if (!installed || !clock.isAttachedToWindow()) {
            cancel(clock);
            return false;
        }
        pending.put(clock, work);
        if (drawUnhook == null) syncHook();
        if (drawUnhook == null) {
            pending.remove(clock, work);
            return false;
        }
        clock.invalidate();
        return true;
    }

    static boolean deferAfter(View clock, Consumer<View> work) {
        if (!installed || !clock.isAttachedToWindow()) {
            after.remove(clock);
            if (pending.isEmpty() && after.isEmpty()) syncHook();
            return false;
        }
        after.put(clock, work);
        if (drawUnhook == null) syncHook();
        if (drawUnhook == null) {
            after.remove(clock, work);
            return false;
        }
        clock.invalidate();
        return true;
    }

    static void drawn(View clock) {
        Consumer<View> work = pending.get(clock);
        Consumer<View> secondary = after.get(clock);
        if (work == null && secondary == null) return;
        if (!clock.isAttachedToWindow()) {
            cancel(clock);
            return;
        }
        if (clock.isLayoutRequested()) {
            clock.invalidate();
            return;
        }
        pending.remove(clock);
        after.remove(clock);
        View previous = rebuilding.get();
        rebuilding.set(clock);
        try {
            if (work != null) {
                try {
                    work.accept(clock);
                } catch (RuntimeException ignored) {
                }
            }
            if (secondary != null) {
                try {
                    secondary.accept(clock);
                } catch (RuntimeException ignored) {
                }
            }
        } finally {
            if (previous == null) rebuilding.remove();
            else rebuilding.set(previous);
            if (pending.isEmpty() && after.isEmpty()) syncHook();
        }
    }

    static void cancel(View clock) {
        boolean removed = pending.remove(clock) != null;
        removed |= after.remove(clock) != null;
        if (removed && pending.isEmpty() && after.isEmpty()) syncHook();
    }
}
