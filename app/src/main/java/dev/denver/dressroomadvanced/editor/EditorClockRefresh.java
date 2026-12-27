package dev.denver.dressroomadvanced;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

final class EditorClockRefresh {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<View, Runnable> queued =
            Collections.synchronizedMap(new WeakHashMap<>());

    private EditorClockRefresh() {}

    static void cancelAll() {
        synchronized (queued) {
            for (Runnable task : queued.values()) main.removeCallbacks(task);
            queued.clear();
        }
    }

    static void cancel(View clock) {
        Runnable old = queued.remove(clock);
        if (old != null) main.removeCallbacks(old);
    }

    static void request(View clock) {
        request(clock, null);
    }

    static void requestBlur(View clock) {
        if (!queued.containsKey(clock)) schedule(clock, false, null);
    }

    static void request(View clock, Runnable afterDraw) {
        schedule(clock, true, afterDraw);
    }

    private static void schedule(View clock, boolean layout, Runnable afterDraw) {
        cancel(clock);
        if (!clock.isAttachedToWindow()) return;
        Runnable task =
                new Runnable() {
                    @Override
                    public void run() {
                        if (queued.get(clock) != this) return;
                        if (!clock.isAttachedToWindow()) {
                            queued.remove(clock, this);
                            return;
                        }
                        if (layout) {
                            DateEffects.apply(clock);
                            clock.requestLayout();
                        }
                        if (queued.get(clock) != this || !clock.isAttachedToWindow()) {
                            queued.remove(clock, this);
                            return;
                        }
                        clock.invalidate();
                        // Animation callbacks precede traversal. Read glyphs after that
                        // frame has laid out and drawn the new font and labels.
                        clock.postOnAnimation(() -> main.post(this::finish));
                    }

                    private void finish() {
                        if (!queued.remove(clock, this) || !clock.isAttachedToWindow()) return;
                        try {
                            Reflect.call(clock, "setClockTextBlur");
                        } catch (NoSuchMethodException legacy) {
                            // Early clock providers have no text blur layer.
                        } catch (Exception error) {
                            android.util.Log.w(DressroomModule.TAG,
                                    "Native blur refresh unavailable", error);
                        }
                        if (afterDraw != null && !queued.containsKey(clock)) afterDraw.run();
                    }
                };
        queued.put(clock, task);
        main.post(task);
    }
}
