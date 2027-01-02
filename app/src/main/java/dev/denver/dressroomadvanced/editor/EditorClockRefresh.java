package dev.denver.dressroomadvanced;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

final class EditorClockRefresh {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<View, Pending> queued =
            Collections.synchronizedMap(new WeakHashMap<>());

    private EditorClockRefresh() {}

    static void cancelAll() {
        synchronized (queued) {
            for (Pending task : queued.values()) task.release();
            queued.clear();
        }
    }

    static void cancel(View clock) {
        Pending old = queued.remove(clock);
        if (old != null) old.release();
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
        Pending old = queued.get(clock);
        if (!clock.isAttachedToWindow()) {
            cancel(clock);
            return;
        }
        if (old != null && !old.started) {
            old.layout |= layout;
            if (layout) old.afterDraw = afterDraw;
            return;
        }
        cancel(clock);
        Pending task = new Pending(clock, layout, afterDraw);
        queued.put(clock, task);
        clock.addOnAttachStateChangeListener(task);
        if (!main.post(task)) cancel(clock);
    }

    private static final class Pending implements Runnable, View.OnAttachStateChangeListener {
        final View clock;
        boolean layout, started;
        Runnable afterDraw;
        final Runnable finish = this::finish;
        final Runnable frame = () -> main.post(finish);

        Pending(View clock, boolean layout, Runnable afterDraw) {
            this.clock = clock;
            this.layout = layout;
            this.afterDraw = afterDraw;
        }

        @Override public void onViewAttachedToWindow(View view) {}

        @Override public void onViewDetachedFromWindow(View view) {
            if (queued.remove(clock, this)) release();
        }

        void release() {
            clock.removeOnAttachStateChangeListener(this);
            main.removeCallbacks(this);
            clock.removeCallbacks(frame);
            main.removeCallbacks(finish);
            afterDraw = null;
        }

        @Override public void run() {
            if (queued.get(clock) != this) return;
            if (!clock.isAttachedToWindow()) {
                cancel(clock);
                return;
            }
            started = true;
            if (layout) {
                DateEffects.apply(clock);
                clock.requestLayout();
            }
            if (queued.get(clock) != this) return;
            if (!clock.isAttachedToWindow()) {
                cancel(clock);
                return;
            }
            clock.invalidate();
            // The traversal following this animation callback must finish before reading glyphs.
            clock.postOnAnimation(frame);
        }

        private void finish() {
            if (!queued.remove(clock, this)) return;
            clock.removeOnAttachStateChangeListener(this);
            if (!clock.isAttachedToWindow()) return;
            try {
                Reflect.call(clock, "setClockTextBlur");
            } catch (NoSuchMethodException legacy) {
                // Early clock providers have no text blur layer.
            } catch (Exception error) {
                android.util.Log.w(DressroomModule.TAG, "Native blur refresh unavailable", error);
            }
            if (afterDraw != null && !queued.containsKey(clock)) afterDraw.run();
        }
    }
}
