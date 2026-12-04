package dev.denver.dressroomadvanced;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/** One queued check per native window; no frame loop or independently computed positions. */
final class AodPositionUpdates {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<View, Pending> pending = new WeakHashMap<>(); // main thread
    private AodPositionUpdates() {}

    static void changed(ClassLoader provider, Integer display) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> changed(provider, display)); return;
        }
        for (var target : AodCoordinatorHooks.positionTargets(provider, display)) {
            View window = target.window();
            if (window == null) continue;
            Pending current = pending.get(window);
            if (current != null) { current.target = target; continue; }
            current = new Pending(window, target);
            pending.put(window, current);
            window.addOnAttachStateChangeListener(current);
            if (!window.post(current)) current.clear();
        }
    }

    private static final class Pending implements Runnable, ViewTreeObserver.OnPreDrawListener,
            View.OnAttachStateChangeListener {
        final WeakReference<View> window;
        AodCoordinatorHooks.PositionTarget target;
        ViewTreeObserver observer;
        Pending(View view, AodCoordinatorHooks.PositionTarget target) {
            window = new WeakReference<>(view); this.target = target;
        }
        @Override public void run() {
            View view = window.get();
            if (!valid(view)) { clear(); return; }
            if (view.isLayoutRequested()) {
                observer = view.getViewTreeObserver();
                observer.addOnPreDrawListener(this);
            } else flush(view);
        }
        private boolean valid(View view) {
            return view != null && pending.get(view) == this && target.valid()
                    && view.isAttachedToWindow() && view.isShown()
                    && view.getWindowVisibility() == View.VISIBLE
                    && !AodCoordinator.snapshot(view, ScreenIdentity.current()).displayOff();
        }
        @Override public boolean onPreDraw() {
            View view = window.get();
            if (valid(view)) flush(view); else clear();
            return true;
        }
        private void flush(View view) {
            clear();
            // The mapping is computed from each actual view, not a shared clock/widget offset.
            try { DepthEffects.nativePositionChanged(view); }
            catch (RuntimeException | LinkageError error) { DressroomModule.note("Native position depth refresh", error); }
            try { ClockBlurMotion.nativePositionChanged(view); }
            catch (RuntimeException | LinkageError error) { DressroomModule.note("Native position blur refresh", error); }
        }
        void clear() {
            View view = window.get();
            if (view != null) {
                if (pending.get(view) == this) pending.remove(view);
                view.removeCallbacks(this); view.removeOnAttachStateChangeListener(this);
            }
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
        }
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) { clear(); }
    }
}
