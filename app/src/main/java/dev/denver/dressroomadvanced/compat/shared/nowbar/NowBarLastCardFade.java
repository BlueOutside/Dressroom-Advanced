package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;

import java.lang.reflect.Method;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fades the last Now Bar card out. Samsung animates a card that leaves others behind, but clears an
 * emptied stack in one frame.
 */
final class NowBarLastCardFade extends AnimatorListenerAdapter
        implements ValueAnimator.AnimatorUpdateListener {
    /** Samsung's own timing for hiding an expanded card. */
    private static final long DURATION_MS = 250;
    private static final PathInterpolator CURVE = new PathInterpolator(.17f, .17f, .4f, 1f);

    /** Main thread only. */
    private static ValueAnimator running;

    private final ViewGroup stack;
    private final View[] cards;
    private final Drawable[] blurs;
    private final float[] alphas;
    private final int minimumWidth, minimumHeight;

    private NowBarLastCardFade(NowBarStackBinding binding, ViewGroup stack)
            throws ReflectiveOperationException {
        this.stack = stack;
        minimumWidth = stack.getMinimumWidth();
        minimumHeight = stack.getMinimumHeight();
        int count = stack.getChildCount();
        cards = new View[count];
        blurs = new Drawable[count];
        alphas = new float[count];
        for (int i = 0; i < count; i++) {
            View card = cards[i] = stack.getChildAt(i);
            alphas[i] = card.getAlpha();
            View blur = (View) binding.blur.invoke(card);
            if (blur != null) blurs[i] = blur.getBackground();
        }
    }

    static void install(DressroomModule module, NowBarStackBinding binding) {
        Method refresh = binding.refresh;
        module.hook(refresh)
                .setId("dressroom-advanced.stack-last-card-fade")
                .intercept(chain -> {
                    NowBarLastCardFade fade = null;
                    try {
                        ViewGroup stack = (ViewGroup) chain.getThisObject();
                        var items = (CopyOnWriteArrayList<?>)
                                chain.getArg(binding.refreshItemsArgument());
                        if (items.isEmpty() && visible(binding, stack)) {
                            // Restores the size the previous fade may still be holding.
                            if (running != null) running.end();
                            fade = new NowBarLastCardFade(binding, stack);
                            fade.stopNative(binding);
                            // Android keeps drawing these after Samsung removes them.
                            for (View card : fade.cards) stack.startViewTransition(card);
                        }
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        module.report("Now Bar last card fade unavailable", error);
                    }
                    boolean removed = false;
                    try {
                        Object result = chain.proceed();
                        removed = fade != null && fade.stack.getChildCount() == 0;
                        return result;
                    } finally {
                        if (removed) fade.start();
                        // Samsung skipped the refresh or runs its own animation.
                        else if (fade != null) fade.release();
                    }
                });
        module.deoptimize(refresh);
    }

    private static boolean visible(NowBarStackBinding binding, ViewGroup stack)
            throws ReflectiveOperationException {
        return stack.getChildCount() > 0
                && stack.isShown()
                && stack.getWindowVisibility() == View.VISIBLE
                && ValueAnimator.areAnimatorsEnabled()
                // Samsung clears this while the screen is off.
                && binding.animationsEnabled.getBoolean(binding.animationManager.get(stack))
                && !binding.dragging.getBoolean(stack)
                && !binding.reordering.getBoolean(stack)
                && !binding.dismissing.getBoolean(stack)
                && (binding.expanding == null || !binding.expanding.getBoolean(stack))
                && !Boolean.TRUE.equals(binding.expanded.invoke(stack));
    }

    /** A card removed while still appearing would otherwise keep fading in. */
    private void stopNative(NowBarStackBinding binding) throws ReflectiveOperationException {
        for (int i = 0; i < cards.length; i++) {
            Object data = binding.data.invoke(cards[i]);
            Animator active = data == null ? null : (Animator) binding.animator.get(data);
            if (active == null || !active.isStarted()) continue;
            active.cancel();
            apply(i, alphas[i]);
        }
    }

    private void start() {
        // The containers wrap their content and would collapse around the card.
        stack.setMinimumWidth(stack.getWidth());
        stack.setMinimumHeight(stack.getHeight());
        ValueAnimator animator = ValueAnimator.ofFloat(1f, 0f);
        animator.setDuration(DURATION_MS);
        animator.setInterpolator(CURVE);
        animator.addUpdateListener(this);
        animator.addListener(this);
        running = animator;
        animator.start();
    }

    @Override
    public void onAnimationUpdate(ValueAnimator animation) {
        float remaining = (float) animation.getAnimatedValue();
        for (int i = 0; i < cards.length; i++) apply(i, alphas[i] * remaining);
        // Removed cards have no parent left to ask for a redraw.
        stack.invalidate();
    }

    private void apply(int index, float alpha) {
        cards[index].setAlpha(alpha);
        // The compositor draws the blur separately and ignores the card's own alpha.
        if (blurs[index] != null) blurs[index].setAlpha(Math.round(255 * alpha));
    }

    @Override
    public void onAnimationEnd(Animator animation) {
        running = null;
        release();
        // Backgrounds can share their state with the next card's.
        for (int i = 0; i < cards.length; i++) apply(i, 1);
        stack.setMinimumWidth(minimumWidth);
        stack.setMinimumHeight(minimumHeight);
    }

    private void release() {
        for (View card : cards) stack.endViewTransition(card);
    }
}
