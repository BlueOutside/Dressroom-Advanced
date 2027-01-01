package dev.denver.dressroomadvanced;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

final class MediaInteraction {
    private static final Map<View, Target> targets = new WeakHashMap<>();
    private static final Map<View, Boolean> rejected = new WeakHashMap<>();
    private static final Set<Class<?>> stacks = Collections.newSetFromMap(new WeakHashMap<>());
    private static DressroomModule hookModule;
    private static final Map<Method, Runnable> touchHooks = new HashMap<>();
    private static final View.OnAttachStateChangeListener attachment =
            new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    syncTouchHook();
                }

                @Override public void onViewDetachedFromWindow(View view) {
                    Target target = targets.get(view);
                    if (target != null) target.outside = false;
                    syncTouchHook(view);
                }
            };
    private static boolean touchActive;

    private static final class Target {
        final WeakReference<Object> holder;
        final WeakReference<View> title;
        final OneUi9MediaBinding.HolderContract contract;
        final Method dispatch;
        final Rect bounds = new Rect();
        boolean outside, moved;
        float x, y;

        Target(Object holder, View title, OneUi9MediaBinding.HolderContract contract, Method dispatch) {
            this.dispatch = dispatch;
            this.holder = new WeakReference<>(holder);
            this.title = new WeakReference<>(title);
            this.contract = contract;
        }
    }

    static synchronized void bind(DressroomModule module, Object holder, View root)
            throws ReflectiveOperationException {
        OneUi9MediaBinding.HolderContract contract =
                OneUi9MediaBinding.holderContract(holder.getClass().getClassLoader());
        if (!(root instanceof ViewGroup)) return;
        // An inherited dispatch resolves to ViewGroup only on hosts without an override.
        Method dispatch = root.getClass().getMethod("dispatchTouchEvent", MotionEvent.class);
        Target target = new Target(holder, (View) contract.titleArtist().get(holder), contract, dispatch);
        if (targets.put(root, target) == null) root.addOnAttachStateChangeListener(attachment);
        hookModule = module;
        syncTouchHook();
    }

    static synchronized void setActive(boolean active) {
        if (touchActive == active) return;
        touchActive = active;
        syncTouchHook();
    }

    private static void syncTouchHook() {
        syncTouchHook(null);
    }

    private static synchronized void syncTouchHook(View detaching) {
        if (hookModule == null) return;
        Set<Method> needed = new HashSet<>();
        if (touchActive) {
            for (var entry : targets.entrySet()) {
                View root = entry.getKey();
                Target target = entry.getValue();
                if (root != null && root != detaching && root.isAttachedToWindow()
                        && target.holder.get() != null) needed.add(target.dispatch);
            }
        }
        DressroomModule module = hookModule;
        for (var it = touchHooks.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            if (needed.remove(entry.getKey())) continue;
            try {
                entry.getValue().run();
                it.remove();
            } catch (RuntimeException | LinkageError error) {
                module.report("Media touch cleanup unavailable", error);
            }
        }
        for (Method dispatch : needed) {
            try (HookTransaction hooks = new HookTransaction()) {
                var handle = module.hook(dispatch)
                        .setId("dressroom-advanced.media-artwork-touch")
                        .intercept(chain -> onTouch(module, dispatch, chain));
                hooks.add(handle::unhook);
                HookPreparation.deoptimize(dispatch, module::deoptimize);
                touchHooks.put(dispatch, handle::unhook);
                hooks.commit();
            } catch (RuntimeException | LinkageError error) {
                HookHealth.Failure.TOUCH.record();
                module.report("Media touch hook unavailable", error);
            }
        }
    }

    private static Object onTouch(DressroomModule module, Method dispatch,
            io.github.libxposed.api.XposedInterface.Chain chain) throws Throwable {
        if (!touchActive) return chain.proceed();
        // Mixed hosts may hook both an override and its super method. Handle each root once.
        View rootView = (View) chain.getThisObject();
        Target target = targets.get(rootView);
        if (target == null || !dispatch.equals(target.dispatch)
                || target.holder.get() == null || !rootView.isAttachedToWindow())
            return chain.proceed();
        MotionEvent event = (MotionEvent) chain.getArg(0);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            target.outside = false;
            if (!RuntimeExtras.enabled(
                    rootView.getContext(), "fullscreenArt"))
                return chain.proceed();
            View title = target.title.get();
            Rect bounds = target.bounds;
            target.outside =
                    title == null
                            || !title.getGlobalVisibleRect(
                                    bounds)
                            || !bounds.contains(
                                    (int) event.getRawX(),
                                    (int) event.getRawY());
            target.x = event.getRawX();
            target.y = event.getRawY();
            target.moved = false;
        }
        if (!target.outside) return chain.proceed();
        if (action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_UP) {
            float dx = event.getRawX() - target.x;
            float dy = event.getRawY() - target.y;
            int slop =
                    ViewConfiguration.get(rootView.getContext())
                            .getScaledTouchSlop();
            target.moved |= dx * dx + dy * dy > slop * slop;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            target.moved = true;
        }
        if (action == MotionEvent.ACTION_UP) {
            target.outside = false;
            Object holderObject = target.holder.get();
            if (holderObject != null && !target.moved
                    && RuntimeExtras.enabled(rootView.getContext(), "fullscreenArt")) {
                try {
                    if (!Boolean.TRUE.equals(target.contract.showing().get(holderObject))) {
                        Object model = target.contract.viewModel().get(holderObject);
                        target.contract.viewModelExpand().invoke(model);
                    }
                } catch (Exception error) {
                    module.report("Native media outside-close unavailable", error);
                }
            }
        } else if (action == MotionEvent.ACTION_CANCEL)
            target.outside = false;
        return true;
    }

    static synchronized void installStack(DressroomModule module, ClassLoader loader)
            throws ReflectiveOperationException {
        Class<?> stack =
                Class.forName(
                        "com.samsung.android.app.facewidget.utils.NowBarCardStackView",
                        false,
                        loader);
        if (stacks.contains(stack)) return;
        Method bounds = OneUi9MediaBinding.pillBounds(loader);
        try (HookTransaction hooks = new HookTransaction()) {
            var boundsHook = module.hook(bounds)
                    .setId("dressroom-advanced.native-pill-content-bounds")
                    .intercept(
                            chain -> {
                                if (!stack.isInstance(chain.getArg(0))) return chain.proceed();
                                try {
                                    Boolean inside =
                                            PillTouchBounds.contains(
                                                    (ViewGroup) chain.getArg(0),
                                                    ((Number) chain.getArg(1)).intValue(),
                                                    ((Number) chain.getArg(2)).intValue());
                                    if (inside != null) return inside;
                                } catch (ReflectiveOperationException ignored) {
                                }
                                return chain.proceed();
                            });
            hooks.add(boundsHook::unhook);
            HookPreparation.deoptimize(bounds, module::deoptimize);
            module.deoptimize(
                    Class.forName(
                                    "com.samsung.android.app.facewidget.FaceWidgetViewModel",
                                    false,
                                    loader)
                            .getDeclaredMethod("isInContentBounds", float.class, float.class));
            Method dispatch = stack.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
            var dispatchHook = module.hook(dispatch)
                    .setId("dressroom-advanced.native-pill-touch-bounds")
                    .intercept(
                            chain -> {
                                ViewGroup root = (ViewGroup) chain.getThisObject();
                                MotionEvent event = (MotionEvent) chain.getArg(0);
                                int action = event.getActionMasked();
                                if (action == MotionEvent.ACTION_DOWN) {
                                    rejected.remove(root);
                                    try {
                                        if (Boolean.FALSE.equals(
                                                PillTouchBounds.contains(
                                                        root,
                                                        (int) event.getRawX(),
                                                        (int) event.getRawY())))
                                            rejected.put(root, true);
                                    } catch (Exception ignored) {
                                    }
                                }
                                boolean ignore = Boolean.TRUE.equals(rejected.get(root));
                                if (action == MotionEvent.ACTION_UP
                                        || action == MotionEvent.ACTION_CANCEL) rejected.remove(root);
                                return ignore ? false : chain.proceed();
                            });
            hooks.add(dispatchHook::unhook);
            HookPreparation.deoptimize(dispatch, module::deoptimize);
            hooks.commit();
        }
        stacks.add(stack);
    }
}
