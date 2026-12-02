package dev.denver.dressroomadvanced;

import android.appwidget.AppWidgetHostView;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Blocks lockscreen widget taps and AOD TSP clicks when enabled, while allowing
 * swipe gestures over the widget area to reach the lockscreen and shade.
 */
final class WidgetClickBlock {
    static final String KEY = "disableWidgetClicks";
    static final String KEYGUARD_CONTAINER =
            "com.samsung.android.app.facewidget.complication.KeyguardComplicationWidgetContainer";
    static final String COMPLICATION_CONTAINER =
            "com.samsung.android.app.facewidget.complication.ComplicationContainer";
    private static final String PLUGIN_CONTROLLER =
            "com.samsung.android.app.facewidget.complication.ComplicationWidgetPluginController";
    private static final String COMPLICATION_MANAGER =
            "com.samsung.android.app.facewidget.complication.ComplicationManager";
    private static final String GRID_ITEM_VIEW =
            "com.samsung.android.app.aodservice.common.grid.view.GridItemView";
    private static final String PROVIDER_VIEW = "com.samsung.android.app.facewidget.SecKeyguardStatusView";
    private static int traceBudget = 32;
    private static int rootTraceBudget = 8;
    private static final Set<View> tracedRoots = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<ViewGroup> scannedRoots = Collections.newSetFromMap(new WeakHashMap<>());

    private static java.util.function.Consumer<String> trace(DressroomModule module) {
        return traceBudget > 0 ? message -> {
            if (traceBudget-- > 0) module.widgetTapTrace(message);
        } : null;
    }

    private static final Set<ClassLoader> installed =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Class<?>> observedHostViews =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Method> hookedHostMethods =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    record Targets(
            Method keyguardDispatchTouch,
            Method keyguardContainsTouchable,
            List<Method> keyguardOnTsp,
            Method complicationContainsTouchable,
            List<Method> complicationOnTsp,
            Method controllerDispatchTsp,
            Method managerInContentBounds,
            Field managerContainer,
            Method gridItemDispatchTouch) {}

    private WidgetClickBlock() {}

    static boolean shouldSuppressTouch(boolean disabled, int actionMasked) {
        return disabled && actionMasked != MotionEvent.ACTION_CANCEL;
    }

    static boolean isLockscreenContainerName(String className) {
        return KEYGUARD_CONTAINER.equals(className) || COMPLICATION_CONTAINER.equals(className);
    }

    static boolean isInLockscreenComplication(View view) {
        for (View current = view;
                current != null;
                current = current.getParent() instanceof View parent ? parent : null) {
            if (isLockscreenContainerName(current.getClass().getName())) return true;
        }
        return false;
    }

    static Targets resolveTargets(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> keyguardContainer = Class.forName(KEYGUARD_CONTAINER, false, loader);
        Method keyguardDispatchTouch =
                NativeContract.method(
                        keyguardContainer, "dispatchTouchEvent", boolean.class, MotionEvent.class);
        Method keyguardContainsTouchable =
                NativeContract.method(
                        keyguardContainer,
                        "containsTouchableRect",
                        boolean.class,
                        int.class,
                        int.class);
        List<Method> keyguardOnTsp = onTspMethods(keyguardContainer);

        Method complicationContainsTouchable = null;
        List<Method> complicationOnTsp = List.of();
        try {
            Class<?> complicationContainer = Class.forName(COMPLICATION_CONTAINER, false, loader);
            complicationContainsTouchable =
                    NativeContract.method(
                            complicationContainer,
                            "containsTouchableRect",
                            boolean.class,
                            int.class,
                            int.class);
            complicationOnTsp = onTspMethods(complicationContainer);
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
        }

        Method controllerDispatchTsp = null;
        try {
            Class<?> pluginController = Class.forName(PLUGIN_CONTROLLER, false, loader);
            controllerDispatchTsp =
                    NativeContract.method(
                            pluginController,
                            "dispatchTspEventToWidget",
                            void.class,
                            View.class,
                            int.class,
                            int.class);
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
        }

        Method managerInContentBounds = null;
        Field managerContainer = null;
        try {
            Class<?> complicationManager = Class.forName(COMPLICATION_MANAGER, false, loader);
            managerInContentBounds =
                    NativeContract.method(
                            complicationManager,
                            "isInContentBounds",
                            boolean.class,
                            float.class,
                            float.class);
            managerContainer =
                    NativeContract.assignableField(complicationManager, "container", ViewGroup.class);
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException ignored) {
        }

        Method gridItemDispatchTouch = null;
        try {
            Class<?> gridItemView = Class.forName(GRID_ITEM_VIEW, false, loader);
            gridItemDispatchTouch =
                    NativeContract.method(
                            gridItemView, "dispatchTouchEvent", boolean.class, MotionEvent.class);
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
        }

        return new Targets(
                keyguardDispatchTouch,
                keyguardContainsTouchable,
                keyguardOnTsp,
                complicationContainsTouchable,
                complicationOnTsp,
                controllerDispatchTsp,
                managerInContentBounds,
                managerContainer,
                gridItemDispatchTouch);
    }

    private static List<Method> onTspMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        for (Method method : type.getDeclaredMethods()) {
            // Parameter 2 uses an obfuscated AOD TSP event class that differs by release.
            if (!method.isBridge() && method.getName().equals("onTspEvent")) {
                methods.add(method);
            }
        }
        return List.copyOf(methods);
    }

    private static boolean enabled(View view) {
        return view != null
                && view.getContext() != null
                && RuntimeExtras.enabled(view.getContext(), KEY);
    }

    private static boolean suppressTouch(View view, Object motionEventArg) {
        if (!enabled(view)) return false;
        int action =
                motionEventArg instanceof MotionEvent ev
                        ? ev.getActionMasked()
                        : MotionEvent.ACTION_DOWN;
        return shouldSuppressTouch(true, action);
    }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (module.inEditorProcess() || loader == null || installed.contains(loader)) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Targets targets = resolveTargets(loader);
            boolean providerEntry = false;
            try {
                Class<?> hostContainer = Class.forName(
                        "com.samsung.android.app.facewidget.complication.ComplicationWidgetHostViewContainer", false, loader);
                Method added = NativeContract.method(hostContainer, "onViewAdded", void.class, View.class);
                hooks.add(module.hook(added).setId("dressroom-advanced.widget-touch-host-added")
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            Object addedView = chain.getArg(0);
                            if (addedView instanceof AppWidgetHostView host)
                                installHostViewHook(module, host.getClass());
                            else if (addedView instanceof ViewGroup nested)
                                hookHostViews(module, nested);
                            return result;
                        })::unhook);
                module.deoptimize(added);
            } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
                // Root observation still discovers existing hosts.
            }
            try {
                Class<?> provider = Class.forName(PROVIDER_VIEW, false, loader);
                Method entry = NativeContract.method(provider, "dispatchTouchEvent", boolean.class, MotionEvent.class);
                hooks.add(module.hook(entry).setId("dressroom-advanced.widget-touch-provider-entry")
                        .intercept(chain -> {
                            View root = (View) chain.getThisObject();
                            MotionEvent event = (MotionEvent) chain.getArg(0);
                            if (event == null) return chain.proceed();
                            if (enabled(root)) {
                                WidgetTouchBounds.cancel(root, event);
                                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                                    var report = trace(module);
                                    if (report != null) report.accept("entry=provider blocked=true");
                                }
                                return chain.proceed();
                            }
                            return WidgetTouchBounds.dispatchNative(root, event,
                                    next -> Boolean.TRUE.equals(next == event ? chain.proceed()
                                            : root.dispatchTouchEvent(next)),
                                    event.getActionMasked() == MotionEvent.ACTION_DOWN ? trace(module) : null);
                        })::unhook);
                module.deoptimize(entry);
                providerEntry = true;
            } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
                // Older providers retain their complication-container entry point.
            }
            hookDispatchSuppress(
                    module,
                    hooks,
                    "dressroom-advanced.widget-click-block-dispatch",
                    targets.keyguardDispatchTouch(),
                    false);
            hookContainsTouchable(
                    module,
                    hooks,
                    "dressroom-advanced.widget-click-block-tsp-hit",
                    targets.keyguardContainsTouchable(),
                    targets.keyguardOnTsp());
            hookContainsTouchable(
                    module,
                    hooks,
                    "dressroom-advanced.widget-click-block-container-tsp-hit",
                    targets.complicationContainsTouchable(),
                    targets.complicationOnTsp());
            if (targets.controllerDispatchTsp() != null) {
                hooks.add(
                        module.hook(targets.controllerDispatchTsp())
                                .setId("dressroom-advanced.widget-click-block-tsp-dispatch")
                                .intercept(
                                        chain -> {
                                            if (chain.getArg(0) instanceof View view
                                                    && enabled(view)) {
                                                return null;
                                            }
                                            return chain.proceed();
                                        })
                                ::unhook);
                module.deoptimize(targets.controllerDispatchTsp());
            }
            if (targets.managerInContentBounds() != null && targets.managerContainer() != null) {
                Field containerField = targets.managerContainer();
                hooks.add(
                        module.hook(targets.managerInContentBounds())
                                .setId("dressroom-advanced.widget-click-block-bounds")
                                .intercept(
                                        chain -> {
                                            View container = null;
                                            try {
                                                Object raw = containerField.get(chain.getThisObject());
                                                if (raw instanceof View view) container = view;
                                            } catch (IllegalAccessException | RuntimeException ignored) {
                                            }
                                            if (container != null && enabled(container)) return false;
                                            Object result = chain.proceed();
                                            return Boolean.FALSE.equals(result) && container != null
                                                    && WidgetTouchBounds.contains(container,
                                                            ((Number) chain.getArg(0)).floatValue(),
                                                            ((Number) chain.getArg(1)).floatValue())
                                                    ? true : result;
                                        })
                                ::unhook);
                module.deoptimize(targets.managerInContentBounds());
            }
            hookDispatchSuppress(
                    module,
                    hooks,
                    "dressroom-advanced.widget-click-block-grid-item",
                    targets.gridItemDispatchTouch(),
                    true);
            hooks.commit();
            installed.add(loader);
            module.widgetTapTrace("ready revision=9 provider-entry=" + providerEntry);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            module.report("Optional lockscreen widget click block unavailable", error);
        }
    }

    private static void hookDispatchSuppress(
            DressroomModule module,
            HookTransaction hooks,
            String id,
            Method method,
            boolean requireComplicationParent) {
        if (method == null) return;
        hooks.add(
                module.hook(method)
                        .setId(id)
                        .intercept(
                                chain -> {
                                    View root = chain.getThisObject() instanceof View view ? view : null;
                                    MotionEvent event = chain.getArg(0) instanceof MotionEvent ev ? ev : null;
                                    boolean inScope = root != null && (requireComplicationParent
                                            ? isInLockscreenComplication(root)
                                            : KEYGUARD_CONTAINER.equals(root.getClass().getName()));
                                    if (!inScope) return chain.proceed();
                                    if (event != null) {
                                        if (root instanceof AppWidgetHostView) WidgetTouchBounds.hostEvent(root, event);
                                        else if (GRID_ITEM_VIEW.equals(root.getClass().getName()))
                                            WidgetTouchBounds.gridEvent(root, event);
                                    }
                                    if (chain.getThisObject() instanceof View view
                                            && (!requireComplicationParent
                                                    || isInLockscreenComplication(view))
                                            && suppressTouch(view, chain.getArg(0))) {
                                        if (!requireComplicationParent && event != null)
                                            WidgetTouchBounds.cancel(view, event);
                                        if (!requireComplicationParent && event != null
                                                && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                                            var report = trace(module);
                                            if (report != null) report.accept("entry=complication blocked=true");
                                        }
                                        return false;
                                    }
                                    if (!requireComplicationParent && root != null && event != null) {
                                        return WidgetTouchBounds.dispatchNative(root, event,
                                                next -> Boolean.TRUE.equals(next == event ? chain.proceed()
                                                        : root.dispatchTouchEvent(next)),
                                                event.getActionMasked() == MotionEvent.ACTION_DOWN ? trace(module) : null);
                                    }
                                    return chain.proceed();
                                })
                        ::unhook);
        module.deoptimize(method);
    }

    private static void hookContainsTouchable(
            DressroomModule module,
            HookTransaction hooks,
            String id,
            Method containsTouchable,
            List<Method> onTsp) {
        if (containsTouchable == null) return;
        hooks.add(
                module.hook(containsTouchable)
                        .setId(id)
                        .intercept(
                                chain -> {
                                    if (enabled((View) chain.getThisObject())) {
                                        return false;
                                    }
                                    return chain.proceed();
                                })
                        ::unhook);
        module.deoptimize(containsTouchable);
        for (Method method : onTsp) {
            module.deoptimize(method);
        }
    }

    static void observeRoot(DressroomModule module, ViewGroup root) {
        if (module.inEditorProcess() || root == null) return;
        if (rootTraceBudget > 0 && root.getParent() != null && tracedRoots.add(root)) {
            rootTraceBudget--;
            StringBuilder chain = new StringBuilder();
            View current = root;
            for (int i = 0; current != null && i < 7; i++) {
                if (i > 0) chain.append(" -> ");
                chain.append(current.getClass().getSimpleName()).append('(')
                        .append(current.getWidth()).append('x').append(current.getHeight()).append(')');
                current = current.getParent() instanceof View parent ? parent : null;
            }
            module.widgetTapTrace("root-chain=" + chain);
        }
        // Dark-amount/layout callbacks can run every animation frame. Future hosts are
        // covered by onViewAdded; scan each populated root only once.
        if (!scannedRoots.contains(root) && hookHostViews(module, root)) scannedRoots.add(root);
    }

    private static boolean hookHostViews(DressroomModule module, ViewGroup group) {
        boolean found = false;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null) continue;
            if (child instanceof AppWidgetHostView) {
                installHostViewHook(module, child.getClass());
                found = true;
            } else if (child instanceof ViewGroup nested) {
                found |= hookHostViews(module, nested);
            }
        }
        return found;
    }

    private static void installHostViewHook(DressroomModule module, Class<?> hostClass) {
        synchronized (observedHostViews) {
            if (!observedHostViews.add(hostClass)) return;
        }
        Method dispatch = findHostTouchMethod(hostClass, "dispatchTouchEvent");
        if (dispatch != null) {
            boolean alreadyHooked;
            synchronized (hookedHostMethods) {
                alreadyHooked = !hookedHostMethods.add(dispatch);
            }
            if (alreadyHooked) {
                WidgetTouchBounds.monitor(hostClass);
                return;
            }
            try (HookTransaction hooks = new HookTransaction()) {
                hookDispatchSuppress(
                        module,
                        hooks,
                        "dressroom-advanced.widget-click-block-host-dispatch",
                        dispatch,
                        true);
                hooks.commit();
                WidgetTouchBounds.monitor(hostClass);
                return;
            } catch (RuntimeException | LinkageError ignored) {
                hookedHostMethods.remove(dispatch);
            }
        }
        Method intercept = findHostTouchMethod(hostClass, "onInterceptTouchEvent");
        if (intercept == null) return;
        boolean alreadyHooked;
        synchronized (hookedHostMethods) {
            alreadyHooked = !hookedHostMethods.add(intercept);
        }
        if (alreadyHooked) {
            WidgetTouchBounds.monitor(hostClass);
            return;
        }
        try (HookTransaction hooks = new HookTransaction()) {
            hooks.add(
                    module.hook(intercept)
                            .setId("dressroom-advanced.widget-click-block-host-intercept")
                            .intercept(
                                    chain -> {
                                        if (chain.getThisObject() instanceof View view
                                                && isInLockscreenComplication(view)
                                                && chain.getArg(0) instanceof MotionEvent event)
                                            WidgetTouchBounds.hostEvent(view, event);
                                        if (chain.getThisObject() instanceof View view
                                                && isInLockscreenComplication(view)
                                                && !view.isClickable()
                                                && !view.isLongClickable()
                                                && !view.isContextClickable()
                                                && suppressTouch(view, chain.getArg(0))) {
                                            return true;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);
            module.deoptimize(intercept);
            hooks.commit();
            WidgetTouchBounds.monitor(hostClass);
        } catch (RuntimeException | LinkageError ignored) {
            hookedHostMethods.remove(intercept);
        }
    }

    private static Method findHostTouchMethod(Class<?> hostClass, String name) {
        // Walk up to AppWidgetHostView inclusive; never hook generic FrameLayout/ViewGroup/View.
        for (Class<?> cursor = hostClass;
                cursor != null && AppWidgetHostView.class.isAssignableFrom(cursor);
                cursor = cursor.getSuperclass()) {
            try {
                return cursor.getDeclaredMethod(name, MotionEvent.class);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }
}
