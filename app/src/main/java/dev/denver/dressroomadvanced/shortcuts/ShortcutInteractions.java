package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Centred Now Bar resizing and long press for the two lockscreen shortcuts. */
final class ShortcutInteractions {
    static final String RESIZE_KEY = "shortcutCentredResize";
    static final String LONG_PRESS_KEY = "shortcutLongPress";

    private static final Map<ImageView, ShortcutIconController> controllers = new WeakHashMap<>();
    private static boolean installed;

    private ShortcutInteractions() {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> type = Class.forName(
                    "com.android.systemui.statusbar.KeyguardSecAffordanceView", false, loader);
            Binding binding = new Binding(type);
            Touch touch = null;
            try {
                touch = new Touch(type);
            } catch (ReflectiveOperationException | LinkageError error) {
                module.report("Shortcut long press unavailable", error);
            }
            binding.touch = touch;

            Method visibility = NativeContract.method(type, "setNowBarVisibility", void.class,
                    Consumer.class, boolean.class, boolean.class);
            hooks.add(module.hook(visibility).setId("dressroom-advanced.shortcut-resize")
                    .intercept(chain -> {
                        ImageView view = (ImageView) chain.getThisObject();
                        boolean visible = (Boolean) chain.getArg(1);
                        if (!(Boolean) chain.getArg(2) || !binding.interactive(view)
                                || !RuntimeExtras.enabled(view.getContext(), RESIZE_KEY)) {
                            Object result = chain.proceed();
                            ShortcutIconController current = controllers.get(view);
                            if (current != null) current.cardChanged(visible);
                            return result;
                        }
                        ShortcutIconController controller = controller(view, binding, module);
                        if (binding.cardVisible(view) != visible) controller.captureResize();
                        // Samsung's springs relayout and rebuild the blur three times a frame.
                        Object result = chain.proceed(
                                new Object[] {chain.getArg(0), visible, false});
                        controller.cardChanged(visible);
                        return result;
                    })::unhook);
            Method layout = NativeContract.method(type, "onLayout", void.class,
                    boolean.class, int.class, int.class, int.class, int.class);
            hooks.add(module.hook(layout).setId("dressroom-advanced.shortcut-layout")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        ShortcutIconController controller = controllers.get(chain.getThisObject());
                        if (controller != null) controller.laidOut();
                        return result;
                    })::unhook);
            hooks.add(module.hook(binding.updateBlur).setId("dressroom-advanced.shortcut-blur")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        ShortcutIconController controller = controllers.get(chain.getThisObject());
                        if (controller != null && controller.transformed()) controller.blurCorners();
                        return result;
                    })::unhook);
            Method draw = NativeContract.method(type, "onDraw", void.class, Canvas.class);
            hooks.add(module.hook(draw).setId("dressroom-advanced.shortcut-draw")
                    .intercept(chain -> {
                        ShortcutIconController controller = controllers.get(chain.getThisObject());
                        if (controller == null || !controller.transformed()) return chain.proceed();
                        controller.drawGlow((Canvas) chain.getArg(0));
                        // SystemUI rewrites this field from its alpha updates, so lend it a value
                        // for this draw only.
                        Object view = chain.getThisObject();
                        float scale = binding.imageScale.getFloat(view);
                        binding.imageScale.setFloat(view, scale * controller.glyphScale());
                        try {
                            return chain.proceed();
                        } finally {
                            binding.imageScale.setFloat(view, scale);
                        }
                    })::unhook);
            if (touch != null) {
                Method event = NativeContract.method(
                        type, "onTouchEvent", boolean.class, MotionEvent.class);
                hooks.add(module.hook(event).setId("dressroom-advanced.shortcut-long-press")
                        .intercept(chain -> {
                            ImageView view = (ImageView) chain.getThisObject();
                            ShortcutIconController controller = controllers.get(view);
                            boolean enabled =
                                    RuntimeExtras.enabled(view.getContext(), LONG_PRESS_KEY);
                            if (!enabled && (controller == null || !controller.owned()))
                                return chain.proceed();
                            if (controller == null) controller = controller(view, binding, module);
                            Boolean handled =
                                    controller.touch((MotionEvent) chain.getArg(0), enabled);
                            return handled == null ? chain.proceed() : handled;
                        })::unhook);
            }
            hooks.commit();
            installed = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            module.report("Lockscreen shortcut animation unavailable", error);
        }
    }

    private static ShortcutIconController controller(
            ImageView view, Binding binding, DressroomModule module) {
        ShortcutIconController controller = controllers.get(view);
        if (controller == null) {
            controller = new ShortcutIconController(view, binding, module);
            controllers.put(view, controller);
        }
        return controller;
    }

    /** Controllers refer to their view, so they must not outlive its window. */
    static void forget(ImageView view) {
        controllers.remove(view);
    }

    /** Members resolved once at installation. */
    static final class Binding {
        final Method updateBlur;
        final Field imageScale;
        private final Field cardVisible, interactive, keyguardState;
        private final Method keyguardVisible;
        private final Class<?> blur;
        private final Method corners;
        private Touch touch;

        Binding(Class<?> type) throws ReflectiveOperationException {
            updateBlur = NativeContract.method(type, "updateBgBlur", void.class, boolean.class);
            imageScale = NativeContract.field(type, "mImageScale", float.class);
            cardVisible = NativeContract.field(type, "mIsNowBarVisible", boolean.class);
            interactive = NativeContract.field(type, "mDeviceInteractive", boolean.class);
            keyguardState = Reflect.findField(type, "mKeyguardStateController");
            keyguardVisible = keyguardState.getType().getMethod("isVisible");
            blur = Class.forName("com.android.internal.graphics.drawable.BackgroundBlurDrawable");
            corners = NativeContract.method(blur, "setCornerRadius", void.class, float.class);
        }

        boolean cardVisible(ImageView view) throws IllegalAccessException {
            return cardVisible.getBoolean(view);
        }

        boolean interactive(ImageView view) throws IllegalAccessException {
            return interactive.getBoolean(view);
        }

        void updateBlur(ImageView view) throws ReflectiveOperationException {
            updateBlur.invoke(view, keyguardVisible.invoke(keyguardState.get(view)));
        }

        boolean isBlur(Drawable drawable) {
            return blur.isInstance(drawable);
        }

        void corners(Drawable drawable, float radius) throws ReflectiveOperationException {
            corners.invoke(drawable, radius);
        }

        /** Take the gesture from the panel, as Samsung does when its swipe starts. */
        boolean claimGesture(ImageView view) throws ReflectiveOperationException {
            Object panel = touch.panel(view);
            if (panel == null || touch.helper.get(panel) == null) return false;
            ((ViewGroup) touch.panelView.get(panel)).requestDisallowInterceptTouchEvent(true);
            touch.onlyAffordance.setBoolean(panel, true);
            return true;
        }

        @SuppressWarnings("unchecked")
        Consumer<Boolean> vibration(ImageView view) throws IllegalAccessException {
            return (Consumer<Boolean>) touch.vibration.get(view);
        }

        Animator.AnimatorListener launch(ImageView view) throws IllegalAccessException {
            return (Animator.AnimatorListener) touch.launch.get(view);
        }

        Handler handler(ImageView view) throws IllegalAccessException {
            return (Handler) touch.handler.get(view);
        }

        boolean taskShortcut(ImageView view) throws IllegalAccessException {
            return touch.task.getBoolean(view);
        }

        boolean isTarget(ImageView view) throws ReflectiveOperationException {
            Object helper = helper(view);
            return helper != null && touch.target.get(helper) == view;
        }

        void keepTarget(ImageView view) throws ReflectiveOperationException {
            Object helper = helper(view);
            if (helper == null) return;
            touch.target.set(helper, view);
            touch.cancelled.setBoolean(helper, false);
        }

        void resetHelper(ImageView view) throws ReflectiveOperationException {
            Object helper = helper(view);
            if (helper != null) touch.reset.invoke(helper, false);
        }

        private Object helper(ImageView view) throws ReflectiveOperationException {
            Object panel = touch.panel(view);
            return panel == null ? null : touch.helper.get(panel);
        }
    }

    private static final class Touch {
        private final Field callback, owner, helper, panelView, onlyAffordance;
        private final Field target, cancelled, vibration, launch, handler, task;
        private final Method reset;

        Touch(Class<?> type) throws ReflectiveOperationException {
            ClassLoader loader = type.getClassLoader();
            Class<?> panel = Class.forName(
                    "com.android.systemui.shade.NotificationPanelViewController", false, loader);
            Class<?> callbackType = Class.forName(
                    panel.getName() + "$KeyguardAffordanceHelperCallback", false, loader);
            callback = Reflect.findField(type, "mHelperCallback");
            owner = NativeContract.field(callbackType, "this$0", panel);
            helper = Reflect.findField(panel, "mSecAffordanceHelper");
            panelView = Reflect.findField(panel, "mView");
            onlyAffordance = NativeContract.field(
                    panel, "mOnlyAffordanceInThisMotion", boolean.class);
            target = NativeContract.field(helper.getType(), "touchedShortcutView", type);
            cancelled = NativeContract.field(helper.getType(), "motionCancelled", boolean.class);
            reset = NativeContract.method(helper.getType(), "reset", void.class, boolean.class);
            vibration = NativeContract.field(type, "mVibrationListener", Consumer.class);
            launch = NativeContract.assignableField(
                    type, "mShortcutLaunchAnimatorEndListener", Animator.AnimatorListener.class);
            handler = NativeContract.assignableField(type, "mHandler", Handler.class);
            task = NativeContract.field(type, "mIsTaskTypeShortcut", boolean.class);
        }

        Object panel(ImageView view) throws IllegalAccessException {
            Object current = callback.get(view);
            return owner.getDeclaringClass().isInstance(current) ? owner.get(current) : null;
        }
    }
}
