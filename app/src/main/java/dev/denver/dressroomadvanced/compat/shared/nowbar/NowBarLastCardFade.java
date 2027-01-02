package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;

import java.lang.reflect.Method;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Animates the last Now Bar card out. Samsung animates a card that leaves others behind, but clears
 * an emptied stack in one frame. This reverses how a lone card appears: as bare frosted glass that
 * grows from 70% while its contents fade in.
 */
final class NowBarLastCardFade extends AnimatorListenerAdapter
        implements ValueAnimator.AnimatorUpdateListener {
    private static final long DURATION_MS = 300;
    /** Half the distance Samsung's card grows when it appears. */
    private static final float SHRINK = .15f;
    /** The contents are gone by this point, and only then does the glass fade. */
    private static final float GLASS_ONLY = 2 / 3f;
    private static final PathInterpolator CURVE = new PathInterpolator(.33f, 0, .67f, 1);

    /** Main thread only. */
    private static ValueAnimator running;

    private final ViewGroup stack;
    private final View[] cards;
    private final Drawable[] blurs;
    private final float[] alphas;
    private final Matrix matrix = new Matrix();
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
            cards[i].setAlpha(alphas[i]);
        }
    }

    private void start() {
        // The containers wrap their content and would collapse around the card.
        stack.setMinimumWidth(stack.getWidth());
        stack.setMinimumHeight(stack.getHeight());
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(DURATION_MS);
        animator.setInterpolator(null);
        animator.addUpdateListener(this);
        animator.addListener(this);
        running = animator;
        animator.start();
    }

    @Override
    public void onAnimationUpdate(ValueAnimator animation) {
        float time = (float) animation.getAnimatedValue();
        float contents = Math.max(0, 1 - time / GLASS_ONLY);
        float glass = Math.min(1, (1 - time) / (1 - GLASS_ONLY));
        float scale = 1 - SHRINK * CURVE.getInterpolation(time);
        for (int i = 0; i < cards.length; i++) {
            View card = cards[i];
            card.setAlpha(alphas[i] * contents);
            // The compositor draws the glass separately and ignores the card's own alpha.
            setGlass(i, glass);
            // Separate from the scale property, which Samsung's springs may still be driving.
            matrix.setScale(scale, scale, card.getPivotX() + card.getTranslationX(),
                    card.getPivotY() + card.getTranslationY());
            card.setAnimationMatrix(matrix);
        }
        // Removed cards have no parent left to ask for a redraw.
        stack.invalidate();
    }

    private void setGlass(int index, float alpha) {
        if (blurs[index] != null) blurs[index].setAlpha(Math.round(255 * alpha));
    }

    @Override
    public void onAnimationEnd(Animator animation) {
        running = null;
        release();
        // Backgrounds can share their state with the next card's.
        for (int i = 0; i < cards.length; i++) {
            cards[i].setAlpha(1);
            cards[i].setAnimationMatrix(null);
            setGlass(i, 1);
        }
        stack.setMinimumWidth(minimumWidth);
        stack.setMinimumHeight(minimumHeight);
    }

    private void release() {
        for (View card : cards) stack.endViewTransition(card);
    }
}
