package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.AnimationUtils;
import android.widget.ImageView;

import java.util.function.Consumer;

/**
 * Moves and scales one shortcut through its animation matrix. Samsung animates the same view's
 * alpha and scale properties, which this leaves alone. Main thread only.
 */
final class ShortcutIconController implements Choreographer.FrameCallback {
    /** SystemUI applies the new layout within a frame or two of the visibility change. */
    private static final long LAYOUT_TIMEOUT_MS = 500;
    private static final long WATCHDOG_MS = 250;
    /** Samsung's own launch timeout message and delay. */
    private static final int MESSAGE_RESET = 1001;
    private static final long RESET_DELAY_MS = 1500;
    private static final int CLIPPING_PARENTS = 3;

    private final ImageView view;
    private final ShortcutInteractions.Binding binding;
    private final DressroomModule module;
    private final ShortcutMotion motion = new ShortcutMotion();
    private final Matrix matrix = new Matrix();
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable watchdog = this::checkHeld;
    private final Runnable launch = this::activate;
    private boolean scheduled, transformed;
    private float drawnScale = 1;
    private long lastFrame;

    private boolean resizePending, resizeApplied;
    private long resizeAt;
    private float oldSize, oldCentreX, oldCentreY;

    /** owned: this gesture started here, so Samsung's swipe code must not see the rest of it. */
    private boolean owned, held, launching, activated;
    private float downX, downY;

    ShortcutIconController(
            ImageView view, ShortcutInteractions.Binding binding, DressroomModule module) {
        this.view = view;
        this.binding = binding;
        this.module = module;
        glow.setColor(Color.WHITE);
        // The icon is drawn outside its final bounds while it shrinks or is held.
        ViewParent parent = view.getParent();
        for (int i = 0; i < CLIPPING_PARENTS && parent instanceof ViewGroup group; i++) {
            group.setClipChildren(false);
            group.setClipToPadding(false);
            parent = group.getParent();
        }
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View attached) {}

            @Override public void onViewDetachedFromWindow(View detached) {
                detached.removeOnAttachStateChangeListener(this);
                detach();
            }
        });
    }

    private void detach() {
        finish();
        Choreographer.getInstance().removeFrameCallback(this);
        scheduled = false;
        motion.snap();
        apply();
        ShortcutInteractions.forget(view);
    }

    private boolean onScreen() {
        return view.isShown() && view.getWindowVisibility() == View.VISIBLE;
    }

    // Now Bar resize

    /** Remember what is on screen before Samsung applies the final layout in one step. */
    void captureResize() {
        // Repeated calls can arrive before the layout; keep the first picture.
        if (resizePending && SystemClock.uptimeMillis() - resizeAt < LAYOUT_TIMEOUT_MS) return;
        resizePending = view.isLaidOut() && onScreen() && view.getWidth() > 0;
        resizeApplied = false;
        if (!resizePending) return;
        resizeAt = SystemClock.uptimeMillis();
        oldSize = view.getWidth() * motion.sizeScale();
        oldCentreX = centre(true) + motion.x();
        oldCentreY = centre(false) + motion.y();
    }

    void cardChanged(boolean visible) {
        motion.card(visible);
        if (held) schedule();
    }

    void laidOut() {
        if (!resizePending) return;
        int width = view.getWidth();
        if (SystemClock.uptimeMillis() - resizeAt >= LAYOUT_TIMEOUT_MS || width <= 0) {
            resizePending = false;
            return;
        }
        float from = oldSize / width;
        // A second pass in the same traversal may still move the parents, so recompute.
        if (!resizeApplied && Math.abs(from - motion.sizeScale()) < .001f) return;
        resizeApplied = true;
        motion.resize(from, oldCentreX - centre(true), oldCentreY - centre(false));
        try {
            // Samsung sized the blur corners for the old width and will not repeat it itself.
            binding.updateBlur(view);
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Shortcut blur refresh failed", error);
        }
        apply();
        schedule();
    }

    private float centre(boolean horizontal) {
        float position = (horizontal ? view.getWidth() : view.getHeight()) / 2f;
        View current = view;
        while (true) {
            position += horizontal ? current.getLeft() : current.getTop();
            if (!(current.getParent() instanceof View parent)) return position;
            current = parent;
        }
    }

    // Long press

    boolean owned() {
        return owned;
    }

    /** @return null when Samsung should handle the event */
    Boolean touch(MotionEvent event, boolean enabled) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            finish();
            owned = false;
            if (!enabled || view.getAlpha() == 0 || view.getImageAlpha() == 0 || !view.isEnabled())
                return null;
            return begin(event) ? Boolean.TRUE : null;
        }
        if (!owned) return null;
        if (!held) return Boolean.TRUE;
        if (action == MotionEvent.ACTION_MOVE) {
            float limit = ShortcutMotion.CANCEL_DISTANCE_DP
                    * view.getResources().getDisplayMetrics().density;
            if (!activated && Math.hypot(event.getX() - downX, event.getY() - downY) > limit)
                finish();
        } else if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN) {
            finish();
        }
        return Boolean.TRUE;
    }

    private boolean begin(MotionEvent event) {
        try {
            if (!binding.claimGesture(view)) return false;
            binding.handler(view).removeMessages(MESSAGE_RESET);
            // Ending a stale press above may have cleared the target for this one.
            binding.keepTarget(view);
            motion.card(binding.cardVisible(view));
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Shortcut long press unavailable", error);
            return false;
        }
        owned = held = true;
        activated = false;
        downX = event.getX();
        downY = event.getY();
        motion.press();
        schedule();
        view.postDelayed(watchdog, WATCHDOG_MS);
        return true;
    }

    private void activate() {
        if (!held || activated) return;
        activated = true;
        try {
            if (!binding.interactive(view)) {
                finish();
                return;
            }
            Consumer<Boolean> vibration = binding.vibration(view);
            if (vibration != null) vibration.accept(true);
            else view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            Animator.AnimatorListener action = binding.launch(view);
            action.onAnimationEnd(null);
            // Launching a toggle drops the touch target, which would lose the finger lifting.
            if (held) binding.keepTarget(view);
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Shortcut long press failed", error);
            finish();
        }
    }

    /** SystemUI can clear its touch target mid-press, and then the finger lifting never arrives. */
    private void checkHeld() {
        if (!held) return;
        boolean alive = false;
        try {
            alive = onScreen() && binding.interactive(view) && binding.isTarget(view);
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Shortcut touch state unavailable", error);
        }
        if (alive) view.postDelayed(watchdog, WATCHDOG_MS);
        else finish();
    }

    private void finish() {
        if (!held) return;
        held = launching = false;
        view.removeCallbacks(watchdog);
        view.removeCallbacks(launch);
        motion.release();
        schedule();
        try {
            if (!activated) {
                // Also clears the launch flag that pauses biometric unlock.
                binding.resetHelper(view);
            } else if (!binding.taskShortcut(view)) {
                Handler handler = binding.handler(view);
                handler.removeMessages(MESSAGE_RESET);
                handler.sendEmptyMessageDelayed(MESSAGE_RESET, RESET_DELAY_MS);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Shortcut release failed", error);
        }
    }

    // Frames

    private void schedule() {
        if (scheduled) return;
        scheduled = true;
        lastFrame = AnimationUtils.currentAnimationTimeMillis() * 1_000_000L;
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        scheduled = false;
        if (resizeApplied) resizePending = resizeApplied = false;
        motion.step((frameTimeNanos - lastFrame) / 1_000_000_000f);
        apply();
        if (held && !launching && motion.heldLongEnough()) {
            // The action blocks the main thread for several frames. Let this one be drawn first.
            launching = true;
            view.post(launch);
        }
        if (!scheduled && (!motion.settled() || held && !launching)) {
            scheduled = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
        lastFrame = frameTimeNanos;
    }

    private void apply() {
        if (motion.identity()) {
            if (!transformed) return;
            transformed = false;
            drawnScale = 1;
            view.setAnimationMatrix(null);
        } else {
            transformed = true;
            drawnScale = motion.scale();
            float x = motion.x(), y = motion.y();
            if (binding.isBlur(view.getBackground())) {
                drawnScale = ShortcutMotion.wholePixels(drawnScale, view.getWidth());
                x = Math.round(x);
                y = Math.round(y);
            }
            matrix.setScale(drawnScale, drawnScale, view.getWidth() / 2f, view.getHeight() / 2f);
            matrix.postTranslate(x, y);
            view.setAnimationMatrix(matrix);
        }
        blurCorners();
        view.invalidate();
    }

    /** The compositor scales the blur region with the matrix but not its corner radius. */
    void blurCorners() {
        Drawable background = view.getBackground();
        if (!binding.isBlur(background)) return;
        try {
            binding.corners(background, Math.max(1, drawnScale) * view.getWidth() / 2f);
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Shortcut blur corners unavailable", error);
        }
    }

    boolean transformed() {
        return transformed;
    }

    void drawGlow(Canvas canvas) {
        int alpha = Math.round(255 * motion.glowAlpha());
        if (alpha <= 0) return;
        glow.setAlpha(alpha);
        canvas.drawCircle(view.getWidth() / 2f, view.getHeight() / 2f, view.getWidth() / 2f, glow);
    }

    /** Monochrome glyphs have one fixed size in both states; only their circle resizes. */
    float glyphScale() {
        return view.getScaleType() == ImageView.ScaleType.CENTER
                ? motion.pressScale() / drawnScale : 1;
    }
}
