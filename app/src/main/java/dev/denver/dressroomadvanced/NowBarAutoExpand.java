package dev.denver.dressroomadvanced;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
            android.util.Log.i(
                    DressroomModule.TAG,
                    "NowBarAutoExpand: SystemUI root hook installed");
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
            install(module, loader);
        } catch (ClassNotFoundException | LinkageError | RuntimeException unavailable) {
            // This loader does not contain the Samsung face-widget plugin classes.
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
                        module.hook(contract.wakeStarted())
                                .setId("dressroom-advanced.nowbar-auto-expand-wake")
                                .intercept(
                                        chain -> {
                                            Object result = chain.proceed();
                                            Main.HANDLER.postDelayed(
                                                    () -> state.expandAttachedCards(true), 250L);
                                            return result;
                                        })
                                ::unhook);

                hooks.commit();
            }
            INSTALLED.put(loader, Boolean.TRUE);
            RuntimeExtras.listen(state.settingsChanged);
            android.util.Log.i(DressroomModule.TAG, "NowBarAutoExpand: native card hooks installed");
        } catch (ReflectiveOperationException
                | java.io.IOException
                | LinkageError
                | RuntimeException error) {
            module.report("Now Bar media auto-expand unavailable", error);
        }
    }

    private static final class State implements View.OnAttachStateChangeListener {
        private final DressroomModule module;
        private final OneUi9MediaAutoExpandBinding.Contract contract;
        private final Map<View, String> expandedTrackByCard = new WeakHashMap<>();
        private final AtomicBoolean invocationErrorReported = new AtomicBoolean();
        private final Runnable mediaChanged =
                () -> Main.HANDLER.post(() -> expandAttachedCards(false));
        private final Runnable settingsChanged =
                () -> Main.HANDLER.post(this::onSettingsChanged);
        private final WeakHashMap<View, Boolean> observedCards = new WeakHashMap<>();
        private WeakReference<Context> lastContext = new WeakReference<>(null);
        private boolean trackingMedia;

        State(
                DressroomModule module,
                OneUi9MediaAutoExpandBinding.Contract contract) {
            this.module = module;
            this.contract = contract;
        }

        void onCardAttached(View view) {
            if (observedCards.put(view, Boolean.TRUE) == null) {
                view.addOnAttachStateChangeListener(this);
            }
            Context context = applicationContext(view.getContext());
            lastContext = new WeakReference<>(context);
            if (enabled(context)) {
                startTracking(context);
                expandCard(view, false);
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
                expandCard(view, false);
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
            expandedTrackByCard.remove(view);
            if (observedCards.isEmpty()) stopTracking();
        }

        private void onSettingsChanged() {
            Context context = lastContext.get();
            if (context == null) return;
            if (enabled(context)) {
                startTracking(context);
                expandAttachedCards(true);
            } else {
                stopTracking();
            }
        }

        private void startTracking(Context context) {
            if (trackingMedia) return;
            try {
                LiveMediaTracker.addListener(context, mediaChanged);
                trackingMedia = true;
                expandAttachedCards(false);
            } catch (RuntimeException error) {
                reportInvocationError(error);
            }
        }

        private void stopTracking() {
            if (!trackingMedia) return;
            LiveMediaTracker.removeListener(mediaChanged);
            trackingMedia = false;
        }

        private void expandAttachedCards(boolean force) {
            Context context = lastContext.get();
            if (!enabled(context)) return;
            ArrayList<View> snapshot = new ArrayList<>(observedCards.keySet());
            for (View card : snapshot) expandCard(card, force);
        }

        private void expandCard(View card, boolean force) {
            Context context = applicationContext(card.getContext());
            if (!enabled(context) || !isVisibleLockscreenCard(card, context)) return;

            String trackKey = activeTrackKey();
            if (trackKey == null) {
                expandedTrackByCard.remove(card);
                return;
            }
            if (!force && trackKey.equals(expandedTrackByCard.get(card))) return;

            try {
                Object updateUseCase = contract.updateUseCaseGetter().invoke(card);
                if (updateUseCase == null) return;
                // The second native argument enables Samsung's own expansion animation.
                contract.setExpanded().invoke(updateUseCase, true, true);
                expandedTrackByCard.put(card, trackKey);
            } catch (IllegalAccessException | InvocationTargetException | RuntimeException error) {
                reportInvocationError(error);
            }
        }

        private static String activeTrackKey() {
            try {
                MediaController controller = LiveMediaTracker.activeController();
                if (controller == null) return null;
                PlaybackState playback = controller.getPlaybackState();
                if (playback == null
                        || playback.getState() == PlaybackState.STATE_NONE
                        || playback.getState() == PlaybackState.STATE_STOPPED
                        || playback.getState() == PlaybackState.STATE_ERROR) return null;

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

        private static String firstNonEmpty(String... values) {
            if (values == null) return "";
            for (String value : values) {
                if (value != null && !value.isBlank()) return value.trim();
            }
            return "";
        }

        private static boolean isVisibleLockscreenCard(View card, Context context) {
            if (!card.isAttachedToWindow()
                    || !card.isShown()
                    || card.getWindowVisibility() != View.VISIBLE) return false;
            android.app.KeyguardManager keyguard =
                    context.getSystemService(android.app.KeyguardManager.class);
            if (keyguard == null || !keyguard.isKeyguardLocked()) return false;
            PowerManager power = context.getSystemService(PowerManager.class);
            return power != null && power.isInteractive();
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
    }
}
