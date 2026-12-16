package dev.denver.dressroomadvanced;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewParent;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Expands Samsung's own Now Bar media state while a lock-screen media session is active. */
final class NowBarAutoExpand {
    static final String KEY = "autoExpandNowBarMedia";

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static final Map<ClassLoader, Boolean> INSTALLED = new WeakHashMap<>();
    private static final Map<ClassLoader, Boolean> ROOT_INSTALLED = new WeakHashMap<>();

    private NowBarAutoExpand() {}

    static void installFromPluginContext(
            DressroomModule module, Context pluginContext, Object pluginController) {
        if (android.os.Build.VERSION.SDK_INT < 37 || pluginContext == null) return;
        installIfAvailable(module, pluginContext.getClassLoader());
        if (pluginController != null) {
            installIfAvailable(module, pluginController.getClass().getClassLoader());
        }
    }

    /** Resolves the SystemUI plugin entry point that owns the native media card. */
    static synchronized void installSystemUiRoot(DressroomModule module, ClassLoader systemUiLoader) {
        if (android.os.Build.VERSION.SDK_INT < 37 || systemUiLoader == null) return;
        if (ROOT_INSTALLED.containsKey(systemUiLoader)) return;
        trace(module, "SystemUI root hook requested");
        try {
            Class<?> bridge =
                    Class.forName(
                            "com.android.systemui.facewidget.plugin.FaceWidgetNotificationControllerWrapper",
                            false,
                            systemUiLoader);
            Class<?> plugin =
                    Class.forName(
                            "com.android.systemui.plugins.keyguardstatusview.PluginNotificationController",
                            false,
                            systemUiLoader);
            Method init = bridge.getDeclaredMethod("initPlugin", plugin, Context.class);
            init.setAccessible(true);
            try (HookTransaction hooks = new HookTransaction()) {
                hooks.add(
                        module.hook(init)
                                .setId("dressroom-advanced.nowbar-auto-expand-host")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getArg(1) instanceof Context context) {
                                                trace(module, "SystemUI plugin initialization observed");
                                                installFromPluginContext(
                                                        module, context, chain.getArg(0));
                                            }
                                            return result;
                                        })
                                ::unhook);
                module.deoptimize(init);
                hooks.commit();
            }
            ROOT_INSTALLED.put(systemUiLoader, Boolean.TRUE);
            trace(module, "SystemUI root hook installed");
        } catch (ReflectiveOperationException
                | LinkageError
                | RuntimeException error) {
            module.report("Now Bar media auto-expand host unavailable", error);
        }
    }

    private static void installIfAvailable(DressroomModule module, ClassLoader loader) {
        if (loader == null) return;
        try {
            Class.forName(OneUi9MediaAutoExpandBinding.cardClassName(), false, loader);
            trace(module, "Samsung Now Bar media card class found");
            install(module, loader);
        } catch (ClassNotFoundException unavailable) {
            // This loader does not contain the Samsung face-widget plugin classes.
            trace(module, "Samsung Now Bar media card class absent from a plugin loader");
        } catch (LinkageError | RuntimeException unavailable) {
            module.report("Now Bar media auto-expand class lookup failed", unavailable);
        }
    }

    private static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (INSTALLED.containsKey(loader)) return;
        try {
            OneUi9MediaAutoExpandBinding.Contract contract =
                    OneUi9MediaAutoExpandBinding.resolve(loader);
            State state = new State(module, contract);

            try (HookTransaction hooks = new HookTransaction()) {
                hooks.add(
                        module.hook(contract.cardAttached())
                                .setId("dressroom-advanced.nowbar-auto-expand-card")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (chain.getThisObject() instanceof View view) {
                                                state.onCardAttached(view);
                                            }
                                            return result;
                                        })
                                ::unhook);

                if (contract.cardItemUpdated() != null) {
                    hooks.add(
                            module.hook(contract.cardItemUpdated())
                                    .setId("dressroom-advanced.nowbar-auto-expand-item")
                                    .intercept(
                                            chain -> {
                                                Object result = chain.proceed();
                                                if (chain.getThisObject() instanceof View view) {
                                                    state.onMediaCardUpdated(view);
                                                }
                                                return result;
                                            })
                                    ::unhook);
                }

                hooks.add(
                        module.hook(contract.nativeExpansionTransition())
                                .setId("dressroom-advanced.nowbar-auto-expand-manual-state")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            if (Boolean.TRUE.equals(chain.getArg(0))) {
                                                state.onNativeCollapse(chain.getThisObject());
                                            }
                                            return result;
                                        })
                                ::unhook);

                hooks.add(
                        module.hook(contract.wakeStarted())
                                .setId("dressroom-advanced.nowbar-auto-expand-wake")
                                .intercept(
                                        chain -> {
                                            // Timestamp the wake before proceeding so collapses
                                            // caused by the PIN/fingerprint screen are recognised.
                                            state.onWake();
                                            Object result = chain.proceed();
                                            Main.HANDLER.postDelayed(
                                                    state::expandAttachedCards, 250L);
                                            return result;
                                        })
                                ::unhook);

                hooks.commit();
            }
            INSTALLED.put(loader, Boolean.TRUE);
            RuntimeExtras.listen(state.settingsChanged);
            trace(module, "native media card and wake hooks installed");
        } catch (ReflectiveOperationException
                | java.io.IOException
                | LinkageError
                | RuntimeException error) {
            module.report("Now Bar media auto-expand unavailable", error);
        }
    }

    private static void trace(DressroomModule module, String message) {
        module.log(
                android.util.Log.INFO,
                DressroomModule.TAG,
                "NowBarAutoExpand: " + message);
    }

    private static final class State implements View.OnAttachStateChangeListener {
        private final DressroomModule module;
        private final OneUi9MediaAutoExpandBinding.Contract contract;
        private final Map<View, String> expandedTrackByCard = new WeakHashMap<>();
        private final Map<Class<?>, java.lang.reflect.Field> listenerViewModelFields =
                new WeakHashMap<>();
        private final AtomicBoolean invocationErrorReported = new AtomicBoolean();
        private final AtomicBoolean cardAttachedReported = new AtomicBoolean();
        private final AtomicBoolean settingDisabledReported = new AtomicBoolean();
        private final AtomicBoolean lockscreenGateReported = new AtomicBoolean();
        private final AtomicBoolean noActiveMediaReported = new AtomicBoolean();
        private final AtomicBoolean activeMediaReported = new AtomicBoolean();
        private final AtomicBoolean artworkMetadataReported = new AtomicBoolean();
        private final AtomicBoolean nativeTargetUnavailableReported = new AtomicBoolean();
        private final AtomicBoolean nativeExpansionReported = new AtomicBoolean();
        private final AtomicBoolean nativeCollapseReported = new AtomicBoolean();
        private final AtomicBoolean mediaListenerReported = new AtomicBoolean();
        private final Runnable mediaChanged =
                () -> Main.HANDLER.post(this::expandAttachedCards);
        private final Runnable settingsChanged =
                () -> Main.HANDLER.post(this::onSettingsChanged);
        private final WeakHashMap<View, Boolean> observedCards = new WeakHashMap<>();
        private WeakReference<Context> lastContext = new WeakReference<>(null);
        private boolean trackingMedia;
        private final CollapseGuard guard = new CollapseGuard();
        private boolean applyingAutomaticTransition;
        private boolean screenOffReceiverRegistered;
        private final AtomicBoolean wakeTransitionReported = new AtomicBoolean();
        private final android.content.BroadcastReceiver screenOffReceiver =
                new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, android.content.Intent intent) {
                        guard.onScreenOff();
                        Main.HANDLER.postDelayed(State.this::expandAttachedCards, 700L);
                    }
                };

        State(
                DressroomModule module,
                OneUi9MediaAutoExpandBinding.Contract contract) {
            this.module = module;
            this.contract = contract;
        }

        void onCardAttached(View view) {
            if (observedCards.put(view, Boolean.TRUE) == null) {
                view.addOnAttachStateChangeListener(this);
                traceOnce(cardAttachedReported, "Now Bar media card attached");
            }
            Context context = applicationContext(view.getContext());
            lastContext = new WeakReference<>(context);
            if (enabled(context)) {
                startTracking(context);
                expandCard(view);
            } else {
                traceOnce(settingDisabledReported, "auto-expand setting is disabled or unreadable");
            }
        }

        void onMediaCardUpdated(View view) {
            if (!view.isAttachedToWindow()) return;
            if (!observedCards.containsKey(view)) {
                onCardAttached(view);
                return;
            }
            Context context = applicationContext(view.getContext());
            if (enabled(context)) {
                lastContext = new WeakReference<>(context);
                startTracking(context);
                expandCard(view);
            } else {
                traceOnce(settingDisabledReported, "auto-expand setting is disabled or unreadable");
            }
        }

        @Override
        public void onViewAttachedToWindow(View view) {
            onCardAttached(view);
        }

        @Override
        public void onViewDetachedFromWindow(View view) {
            view.removeOnAttachStateChangeListener(this);
            observedCards.remove(view);
            if (observedCards.isEmpty()) stopTracking();
        }

        private void onSettingsChanged() {
            Context context = lastContext.get();
            if (context == null) return;
            if (enabled(context)) {
                startTracking(context);
                expandAttachedCards();
            } else {
                stopTracking();
            }
        }

        private void startTracking(Context context) {
            if (trackingMedia) return;
            // Every enable path (card attach and settings change) must arm the screen-off
            // reset, otherwise a collapse latched after enabling could never be released.
            registerScreenOffReceiver(context);
            try {
                LiveMediaTracker.addListener(context, mediaChanged);
                trackingMedia = true;
                traceOnce(mediaListenerReported, "media-session listener registered");
                expandAttachedCards();
            } catch (RuntimeException error) {
                reportInvocationError(error);
            }
        }

        private void stopTracking() {
            if (!trackingMedia) return;
            LiveMediaTracker.removeListener(mediaChanged);
            trackingMedia = false;
        }

        private void expandAttachedCards() {
            Context context = lastContext.get();
            if (!enabled(context)) return;
            ArrayList<View> snapshot = new ArrayList<>(observedCards.keySet());
            for (View card : snapshot) expandCard(card);
        }

        private void expandCard(View card) {
            Context context = applicationContext(card.getContext());
            if (!enabled(context)) {
                traceOnce(settingDisabledReported, "auto-expand setting is disabled or unreadable");
                return;
            }
            String lockscreenGateFailure = lockscreenCardGateFailure(card, context);
            if (lockscreenGateFailure != null) {
                traceOnce(
                        lockscreenGateReported,
                        "media card expansion deferred: " + lockscreenGateFailure);
                return;
            }

            String trackKey = activeTrackKey();
            if (trackKey == null) {
                if (expandedTrackByCard.remove(card) != null) collapseCard(card);
                traceOnce(noActiveMediaReported, "no active playback is available");
                return;
            }
            if (guard.isManualCollapse()) return;
            traceOnce(activeMediaReported, "active media session detected");
            traceOnce(artworkMetadataReported, artworkMetadataSummary());

            try {
                NativeTarget target = resolveNativeTarget(card);
                if (target == null) {
                    traceOnce(
                            nativeTargetUnavailableReported,
                            "native expansion deferred: media card is not the top card or its view model is unavailable");
                    return;
                }
                if ("EXPANDED".equals(target.expansionState())) return;

                // This is the same view-model transition used by Samsung's real card click.
                invokeNativeTransition(target.viewModel(), false);
                expandedTrackByCard.put(card, trackKey);
                traceOnce(nativeExpansionReported, "Samsung native media-card expansion transition invoked");
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException error) {
                reportInvocationError(error);
            } catch (ReflectiveOperationException error) {
                reportInvocationError(error);
            }
        }

        private void collapseCard(View card) {
            try {
                NativeTarget target = resolveNativeTarget(card);
                if (target == null || !"EXPANDED".equals(target.expansionState())) return;
                invokeNativeTransition(target.viewModel(), true);
                traceOnce(nativeCollapseReported, "Samsung native media-card collapse transition invoked");
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException error) {
                reportInvocationError(error);
            } catch (ReflectiveOperationException error) {
                reportInvocationError(error);
            }
        }

        private void invokeNativeTransition(Object viewModel, boolean collapse)
                throws IllegalAccessException, InvocationTargetException {
            applyingAutomaticTransition = true;
            try {
                contract.nativeExpansionTransition().invoke(viewModel, collapse, true);
            } finally {
                applyingAutomaticTransition = false;
            }
        }

        void onWake() {
            guard.onWake(android.os.SystemClock.uptimeMillis());
        }

        void onNativeCollapse(Object viewModel) {
            if (applyingAutomaticTransition
                    || !screenOffReceiverRegistered
                    || viewModel == null) return;
            for (View card : new ArrayList<>(observedCards.keySet())) {
                try {
                    NativeTarget target = resolveNativeTarget(card);
                    if (target != null && target.viewModel() == viewModel) {
                        if (guard.onNativeCollapse(android.os.SystemClock.uptimeMillis())) {
                            trace(module, "manual Now Bar collapse held until screen-off");
                        } else {
                            traceOnce(
                                    wakeTransitionReported,
                                    "native Now Bar collapse ignored during a wake or keyguard transition");
                        }
                        return;
                    }
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // A stale card is not enough evidence to suppress automatic expansion.
                }
            }
        }

        private void registerScreenOffReceiver(Context context) {
            if (screenOffReceiverRegistered) return;
            try {
                context.registerReceiver(
                        screenOffReceiver,
                        new android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
                        Context.RECEIVER_NOT_EXPORTED);
                screenOffReceiverRegistered = true;
            } catch (RuntimeException error) {
                reportInvocationError(error);
            }
        }

        private NativeTarget resolveNativeTarget(View card) throws ReflectiveOperationException {
            Object stack = findStack(card);
            if (stack == null || contract.stackTopCard().invoke(stack) != card) return null;

            Object listener = contract.stackOnChangeListener().invoke(stack);
            if (listener == null) return null;
            Class<?> listenerClass = listener.getClass();
            java.lang.reflect.Field viewModelField = listenerViewModelFields.get(listenerClass);
            if (viewModelField == null) {
                viewModelField =
                        OneUi9MediaAutoExpandBinding.resolveListenerViewModelField(
                                listenerClass, contract.viewModelClass());
                listenerViewModelFields.put(listenerClass, viewModelField);
            }
            Object viewModel = viewModelField.get(listener);
            if (viewModel == null) return null;
            Object state = contract.viewModelExpansionState().get(viewModel);
            if (!(state instanceof Enum<?> enumState)) return null;
            String expansionState = enumState.name();
            if (!"EXPANDED".equals(expansionState)
                    && !"COLLAPSED".equals(expansionState)) return null;
            return new NativeTarget(viewModel, expansionState);
        }

        private Object findStack(View card) {
            ViewParent parent = card.getParent();
            while (parent instanceof View parentView) {
                if (contract.stackClass().isInstance(parentView)) return parentView;
                parent = parentView.getParent();
            }
            return null;
        }

        private record NativeTarget(Object viewModel, String expansionState) {}

        private static String activeTrackKey() {
            try {
                MediaController controller = LiveMediaTracker.activeController();
                if (controller == null) return null;
                PlaybackState playback = controller.getPlaybackState();
                if (playback == null || !isActivePlaybackState(playback.getState())) return null;

                MediaMetadata metadata = controller.getMetadata();
                String title = "";
                String artist = "";
                String mediaId = "";
                if (metadata != null) {
                    title = firstNonEmpty(
                            metadata.getString(MediaMetadata.METADATA_KEY_TITLE),
                            metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
                    artist = firstNonEmpty(
                            metadata.getString(MediaMetadata.METADATA_KEY_ARTIST),
                            metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                            metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE));
                    mediaId = firstNonEmpty(
                            metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
                            metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_URI));
                }
                return controller.getPackageName()
                        + '|'
                        + controller.getSessionToken().hashCode()
                        + '|'
                        + (mediaId.isEmpty() ? artist + '|' + title : mediaId);
            } catch (RuntimeException unavailable) {
                return null;
            }
        }

        private static boolean isActivePlaybackState(int state) {
            return state == PlaybackState.STATE_PLAYING
                    || state == PlaybackState.STATE_BUFFERING
                    || state == PlaybackState.STATE_CONNECTING
                    || state == PlaybackState.STATE_FAST_FORWARDING
                    || state == PlaybackState.STATE_REWINDING
                    || state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
                    || state == PlaybackState.STATE_SKIPPING_TO_NEXT
                    || state == PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM;
        }

        private static String firstNonEmpty(String... values) {
            if (values == null) return "";
            for (String value : values) {
                if (value != null && !value.isBlank()) return value.trim();
            }
            return "";
        }

        private static String lockscreenCardGateFailure(View card, Context context) {
            if (!card.isAttachedToWindow()) return "Now Bar card is detached";
            android.app.KeyguardManager keyguard =
                    context.getSystemService(android.app.KeyguardManager.class);
            if (keyguard == null) return "Keyguard service is unavailable";
            if (!keyguard.isKeyguardLocked()) return "device is not locked";
            return null;
        }

        private static String artworkMetadataSummary() {
            MediaController controller = LiveMediaTracker.activeController();
            MediaMetadata metadata = controller == null ? null : controller.getMetadata();
            if (metadata == null) return "active session has no media metadata";
            return "session artwork metadata keys: art="
                    + metadata.containsKey(MediaMetadata.METADATA_KEY_ART)
                    + ", albumArt="
                    + metadata.containsKey(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    + ", displayIcon="
                    + metadata.containsKey(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                    + ", artUri="
                    + metadata.containsKey(MediaMetadata.METADATA_KEY_ART_URI)
                    + ", albumArtUri="
                    + metadata.containsKey(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                    + ", displayIconUri="
                    + metadata.containsKey(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
        }

        private static boolean enabled(Context context) {
            if (context == null) return false;
            try {
                return RuntimeExtras.enabled(context, KEY);
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        private static Context applicationContext(Context context) {
            Context app = context == null ? null : context.getApplicationContext();
            return app != null ? app : context;
        }

        private void reportInvocationError(Throwable error) {
            if (invocationErrorReported.compareAndSet(false, true)) {
                module.report("Native Now Bar media expansion failed", error);
            }
        }

        private void traceOnce(AtomicBoolean reported, String message) {
            if (reported.compareAndSet(false, true)) trace(module, message);
        }
    }

    /**
     * Decides which native collapses suppress automatic expansion until the next screen-off.
     * Collapses inside a short window after startedWakingUp are part of the wake or
     * keyguard transition (the PIN/fingerprint screen opening), not user input, so they
     * must not latch suppression; deliberately collapsing the card later still does.
     * Hook callbacks, the broadcast receiver and expansion polling touch this state from
     * different threads, so every method is synchronized to keep check-then-set atomic.
     */
    static final class CollapseGuard {
        static final long WAKE_COLLAPSE_GRACE_MS = 2_500L;

        private boolean manualCollapse;
        private long lastWakeUptimeMs = -1L;

        synchronized void onWake(long uptimeMillis) {
            lastWakeUptimeMs = uptimeMillis;
        }

        /** True when this collapse is user input and should hold expansion until screen-off. */
        synchronized boolean onNativeCollapse(long uptimeMillis) {
            if (lastWakeUptimeMs >= 0
                    && uptimeMillis - lastWakeUptimeMs < WAKE_COLLAPSE_GRACE_MS) {
                return false;
            }
            manualCollapse = true;
            return true;
        }

        synchronized boolean isManualCollapse() {
            return manualCollapse;
        }

        synchronized void onScreenOff() {
            manualCollapse = false;
        }
    }
}
