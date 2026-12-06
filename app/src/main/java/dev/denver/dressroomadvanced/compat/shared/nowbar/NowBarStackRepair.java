package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Refresh fixes for the supported native stacks. Samsung still owns card order and animations. */
final class NowBarStackRepair {
    private final Method data, item, key, blur, expanded, normalContent;
    private final Field state, animator, dragging, reordering, dismissing, expanding;
    private final Set<ViewGroup> layoutWatched =
            Collections.newSetFromMap(new WeakHashMap<>());

    private NowBarStackRepair(NowBarStackBinding binding) {
        data = binding.data;
        item = binding.item;
        key = binding.key;
        blur = binding.blur;
        expanded = binding.expanded;
        normalContent = binding.content;
        state = binding.state;
        animator = binding.animator;
        dragging = binding.dragging;
        reordering = binding.reordering;
        dismissing = binding.dismissing;
        expanding = binding.expanding;
    }

    private void watchLayout(DressroomModule module, ViewGroup stackView) {
        if (stackView == null || !layoutWatched.add(stackView)) return;
        stackView.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) ->
                        updatePivotsSafely(module, (ViewGroup) v));
    }

    static void install(DressroomModule module, NowBarStackBinding binding)
            throws ReflectiveOperationException {
        Class<?> stack = binding.stack;
        NowBarStackRepair repair = new NowBarStackRepair(binding);
        Method refresh = binding.refresh;
        Method animate = binding.animate;
        try (HookTransaction hooks = new HookTransaction()) {
            for (Constructor<?> ctor : stack.getDeclaredConstructors()) {
                hooks.add(
                        module.hook(ctor)
                                        .setId("dressroom-advanced.stack-pill-pivot")
                                        .intercept(
                                                chain -> {
                                                    Object result = chain.proceed();
                                                    if (chain.getThisObject()
                                                            instanceof ViewGroup root)
                                                        repair.watchLayout(module, root);
                                                    return result;
                                                })
                                ::unhook);
            }
            hooks.add(
                    module.hook(refresh)
                                    .setId("dressroom-advanced.stack-refresh")
                                    .intercept(
                                            chain -> {
                                                ViewGroup root = (ViewGroup) chain.getThisObject();
                                                repair.watchLayout(module, root);
                                                try {
                                                    repair.beforeRefresh(
                                                            root,
                                                            (CopyOnWriteArrayList<?>)
                                                                    chain.getArg(binding.refreshItemsArgument()));
                                                } catch (ReflectiveOperationException
                                                        | RuntimeException error) {
                                                    module.report(
                                                            "Now Bar refresh repair unavailable",
                                                            error);
                                                }
                                                Object result = chain.proceed();
                                                repair.updatePivotsSafely(module, root);
                                                return result;
                                            })
                            ::unhook);
            hooks.add(
                    module.hook(animate)
                                    .setId("dressroom-advanced.stack-move-opacity")
                                    .intercept(
                                            chain -> {
                                                View view = (View) chain.getArg(0);
                                                boolean interruptedShow = false;
                                                try {
                                                    Object previous = repair.data.invoke(view);
                                                    interruptedShow =
                                                            repair.isMove(chain.getArg(1))
                                                                    && previous != null
                                                                    && repair.name(previous)
                                                                            .startsWith("SHOW_");
                                                } catch (ReflectiveOperationException
                                                        | RuntimeException error) {
                                                    module.report(
                                                            "Now Bar appearance state unavailable",
                                                            error);
                                                }
                                                Object result = chain.proceed();
                                                if (interruptedShow) {
                                                    try {
                                                        // MOVE_OTHER animates scale/Y only.
                                                        // Cancelling a SHOW fade otherwise
                                                        // leaves the card (and sometimes its blur
                                                        // drawable) partly invisible.
                                                        view.setAlpha(1f);
                                                        View background =
                                                                (View) repair.blur.invoke(view);
                                                        Drawable drawable =
                                                                background == null
                                                                        ? null
                                                                        : background
                                                                                .getBackground();
                                                        if (drawable != null)
                                                            drawable.setAlpha(255);
                                                    } catch (ReflectiveOperationException
                                                            | RuntimeException error) {
                                                        module.report(
                                                                "Now Bar appearance completion"
                                                                        + " unavailable",
                                                                error);
                                                    }
                                                }
                                                return result;
                                            })
                            ::unhook);
            module.deoptimize(refresh);
            module.deoptimize(animate);
            hooks.commit();
        }
        android.util.Log.i(
                DressroomModule.TAG, "Native Now Bar refresh and pill-pivot repair installed");
    }

    private void updatePivotsSafely(DressroomModule module, ViewGroup stack) {
        try {
            if ((expanding != null && expanding.getBoolean(stack))
                    || Boolean.TRUE.equals(expanded.invoke(stack))) return;
            for (int i = 0; i < stack.getChildCount(); i++) {
                View child = stack.getChildAt(i);
                updatePillPivot(child, (View) normalContent.invoke(child));
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            module.report("Now Bar pill pivot unavailable", error);
        }
    }

    static boolean updatePillPivot(View card, View content) {
        // Media nests its normal content inside the pill background. Both the
        // native stack and extra layers must scale around that same ancestor.
        while (content != null
                && content.getParent() instanceof View parent
                && parent != card) content = parent;
        if (content == null
                || content.getParent() != card
                || content.getWidth() <= 0
                || content.getHeight() <= 0) return false;
        float x = content.getLeft() + content.getWidth() * .5f;
        float y = content.getTop() + content.getHeight() * .5f;
        if (Math.abs(card.getPivotX() - x) > .01f) card.setPivotX(x);
        if (Math.abs(card.getPivotY() - y) > .01f) card.setPivotY(y);
        return true;
    }

    private String name(Object model) throws IllegalAccessException {
        return ((Enum<?>) state.get(model)).name();
    }

    private boolean isMove(Object model) throws IllegalAccessException {
        String value = name(model);
        return value.equals("MOVE_OTHER") || value.equals("MOVE_OTHER_DELAY");
    }

    private void beforeRefresh(ViewGroup stack, CopyOnWriteArrayList<?> incoming)
            throws ReflectiveOperationException {
        if (dragging.getBoolean(stack)
                || reordering.getBoolean(stack)
                || dismissing.getBoolean(stack)
                || (expanding != null && expanding.getBoolean(stack))
                || Boolean.TRUE.equals(expanded.invoke(stack))) return;
        HashSet<Object> retained = new HashSet<>();
        for (Object value : incoming) if (value != null) retained.add(key.invoke(null, value));
        for (int i = 0; i < stack.getChildCount(); i++) {
            View child = stack.getChildAt(i);
            Object previous = data.invoke(child);
            if (previous == null || !isMove(previous)) continue;
            Object value = item.invoke(child);
            if (value == null || !retained.contains(key.invoke(null, value))) continue;
            Animator active = (Animator) animator.get(previous);
            if (active == null || !active.isStarted()) continue;
            float x = child.getScaleX(), y = child.getScaleY(), offset = child.getTranslationY();
            // The same-depth refresh writes its resting pose without stopping this animator.
            // Cancel before Samsung refreshes it, preserving the start pose for a changed slot.
            active.cancel();
            child.setScaleX(x);
            child.setScaleY(y);
            child.setTranslationY(offset);
            animator.set(previous, null);
        }
    }
}
