package dev.denver.dressroomadvanced;

import android.view.View;
import android.view.ViewGroup;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Named plugin callbacks with optional anchored dream ownership, separate from visible AOD. */
final class AodCoordinatorHooks {
    private static final Set<ClassLoader> installed = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<Object, Session> sessions = new WeakHashMap<>();
    private static long nextSession;

    private static final class Session {
        final WeakReference<View> root;
        long token;
        int display = AodState.UNKNOWN_DISPLAY;
        Session(View root) { this.root = new WeakReference<>(root); token = ++nextSession; }
        int display() {
            View view = root.get();
            if (view != null && view.getDisplay() != null && view.getDisplay().getDisplayId() != display) {
                if (display >= 0) {
                    AodCoordinator.stopSession(display, token);
                    token = ++nextSession;
                }
                display = view.getDisplay().getDisplayId();
                AodCoordinator.startSession(display, token);
            }
            return display;
        }
    }

    private AodCoordinatorHooks() {}

    static void started(Object plugin, View root) {
        synchronized (sessions) {
            Session previous = sessions.put(plugin, new Session(root));
            if (previous != null) AodCoordinator.stopSession(previous.display, previous.token);
            sessions.get(plugin).display();
        }
    }

    static void stopped(Object plugin) {
        synchronized (sessions) {
            Session previous = sessions.remove(plugin);
            if (previous != null) AodCoordinator.stopSession(previous.display, previous.token);
        }
    }

    static void observeStart(Object plugin, View root, boolean result, Boolean before, Boolean after) {
        if (root != null && AodDreamSessionBinding.shouldObserveStart(result, before, after))
            started(plugin, root);
    }

    private static Boolean nativeSession(AodDreamSessionBinding binding, Object plugin) {
        if (binding == null) return null;
        try { return binding.started(plugin); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return null; }
    }

    static final class PositionTarget {
        private final WeakReference<Object> plugin;
        private final Session session;
        private final long token;
        private final int display;
        private final WeakReference<View> window;
        PositionTarget(Object plugin, Session session, View window) {
            this.plugin = new WeakReference<>(plugin); this.session = session;
            token = session.token; display = session.display;
            this.window = new WeakReference<>(window);
        }
        View window() { return window.get(); }
        boolean valid() {
            synchronized (sessions) {
                Object owner = plugin.get(); View root = session.root.get(), view = window.get();
                return owner != null && sessions.get(owner) == session && session.token == token
                        && AodCoordinator.ownsSession(display, token) && root != null && view != null
                        && root.isAttachedToWindow() && root.getRootView() == view
                        && root.getDisplay() != null && root.getDisplay().getDisplayId() == display;
            }
        }
    }

    static List<PositionTarget> positionTargets(ClassLoader provider, Integer display) {
        Map<View, PositionTarget> windows = new IdentityHashMap<>();
        synchronized (sessions) {
            for (var item : sessions.entrySet()) {
                Object plugin = item.getKey(); Session session = item.getValue();
                View root = session.root.get();
                if (plugin.getClass().getClassLoader() != provider || root == null
                        || !root.isAttachedToWindow()) continue;
                int current = session.display();
                if (!AodCoordinator.ownsSession(current, session.token)
                        || display != null && display != current) continue;
                View window = root.getRootView();
                if (window.isShown() && window.getWindowVisibility() == View.VISIBLE)
                    windows.put(window, new PositionTarget(plugin, session, window));
            }
        }
        // A non-display-aware Context cannot choose among active displays/windows.
        if (display == null && windows.size() != 1) return List.of();
        return new ArrayList<>(windows.values());
    }

    static synchronized void installProvider(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        try {
            Class<?> plugin = Class.forName("com.samsung.android.app.aodservice.plugin.PluginAODImpl", false, loader);
            Class<?> config = Class.forName("com.android.systemui.plugins.aod.PluginAODSystemUIConfiguration", false, loader);
            Method start = NativeContract.method(plugin, "onDreamingStarted", boolean.class, ViewGroup.class, config);
            Method stop = NativeContract.method(plugin, "onDreamingStopped", void.class);
            Method dozing = NativeContract.method(plugin, "setIsDozing", void.class, boolean.class, boolean.class);
            Method amount = NativeContract.method(plugin, "onDozeAmountChanged", void.class, float.class, float.class);
            Method destroy = NativeContract.method(plugin, "onDestroy", void.class);
            AodDreamSessionBinding resolvedSession = null;
            try { resolvedSession = AodDreamSessionBinding.resolve(start); }
            catch (Exception | LinkageError unavailable) {
                DressroomModule.note("Optional deferred ambient session observation", unavailable);
            }
            final AodDreamSessionBinding sessionBinding = resolvedSession;
            try (HookTransaction transaction = new HookTransaction()) {
                var handle = module.hook(start).setId("dressroom-advanced.ambient-session-start").intercept(chain -> {
                    Boolean before = nativeSession(sessionBinding, chain.getThisObject());
                    Object result = chain.proceed();
                    if (chain.getArg(0) instanceof View root) {
                        try {
                            // The result reports starting AOD presentation, not binding
                            // the dream. Tap-to-show may bind now and show pixels later.
                            observeStart(chain.getThisObject(), root, Boolean.TRUE.equals(result),
                                    before, nativeSession(sessionBinding, chain.getThisObject()));
                        } catch (RuntimeException | LinkageError error) {
                            DressroomModule.note("Ambient session observation", error);
                        }
                    }
                    return result;
                }); transaction.add(handle::unhook);
                for (Method end : new Method[]{stop, destroy}) {
                    var endHandle = module.hook(end).setId("dressroom-advanced.ambient-session-" + end.getName()).intercept(chain -> {
                        Session previous;
                        int display;
                        long token;
                        synchronized (sessions) {
                            previous = sessions.get(chain.getThisObject());
                            display = previous == null ? -1 : previous.display;
                            token = previous == null ? 0 : previous.token;
                        }
                        try { return chain.proceed(); }
                        finally {
                            try {
                                synchronized (sessions) {
                                    // Native teardown may reenter a new dream or transfer its root.
                                    // Retire only the exact session that existed at entry.
                                    if (previous != null && previous.token == token
                                            && sessions.get(chain.getThisObject()) == previous)
                                        sessions.remove(chain.getThisObject());
                                    AodCoordinator.stopSession(display, token);
                                }
                            } catch (RuntimeException | LinkageError error) {
                                DressroomModule.note("Ambient session cleanup", error);
                            }
                        }
                    }); transaction.add(endHandle::unhook);
                }
                var dozeHandle = module.hook(dozing).setId("dressroom-advanced.ambient-plugin-doze").intercept(chain -> {
                    Object result = chain.proceed();
                    observe(chain.getThisObject(), Boolean.TRUE.equals(chain.getArg(0)), null, null);
                    return result;
                }); transaction.add(dozeHandle::unhook);
                var amountHandle = module.hook(amount).setId("dressroom-advanced.ambient-plugin-fraction").intercept(chain -> {
                    Object result = chain.proceed();
                    observe(chain.getThisObject(), null, ((Number) chain.getArg(0)).floatValue(), ((Number) chain.getArg(1)).floatValue());
                    return result;
                }); transaction.add(amountHandle::unhook);
                transaction.commit();
                installed.add(loader);
                android.util.Log.i(DressroomModule.TAG, "Ambient coordinator plugin observations installed");
            }
        } catch (ClassNotFoundException absent) {
            // Some Clock Style/provider-only APKs have no AOD session implementation.
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            DressroomModule.note("Optional ambient plugin observations", unavailable);
        }
    }

    private static void observe(Object plugin, Boolean dozing, Float linear, Float eased) {
        try {
            synchronized (sessions) {
                Session session = sessions.get(plugin);
                if (session != null) AodCoordinator.plugin(session.display(), session.token, dozing, linear, eased);
            }
        } catch (RuntimeException | LinkageError error) {
            DressroomModule.note("Ambient plugin state observation", error);
        }
    }
}
