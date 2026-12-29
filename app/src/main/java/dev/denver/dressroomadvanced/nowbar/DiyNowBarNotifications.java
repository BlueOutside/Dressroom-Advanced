package dev.denver.dressroomadvanced;

import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.LruCache;
import android.widget.RemoteViews;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Bridges SystemUI's active Android notifications into DIY Now Bar Notification Hub cards and
 * optionally hides mirrored notifications from the default lockscreen card stack.
 */
final class DiyNowBarNotifications {
    static final String ACTION_SNAPSHOT_INVALIDATED =
            "dev.denver.dressroomadvanced.DIY_NOTI_SNAPSHOT_INVALIDATED";
    // Android assigns each user's app UIDs a range of 100,000 identifiers.
    private static final int UID_USER_RANGE = 100_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService NOTI_IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "Dressroom-noti-io");
                        t.setDaemon(true);
                        return t;
                    });

    private static final NotificationCollection<NotiItem> collection = new NotificationCollection<>();
    private static final Map<String, NotiItem> activeMap = collection.items;
    private static volatile Map<String, Integer> systemRanks = Collections.emptyMap();
    private static volatile Set<String> suspendedKeys = Collections.emptySet();
    private static final AtomicBoolean seedPending = new AtomicBoolean();
    private static final Object NOTIFY_LOCK = new Object();
    private static long notifyAt = Long.MAX_VALUE;
    private record PrivacySnapshot(NotiItem source, NotiItem safe, long generation) {}
    private static volatile Map<String, PrivacySnapshot> privacySnapshots = Collections.emptyMap();
    private static volatile Object visibilityProvider;
    private static volatile Object sensitivityCoordinator;
    private static volatile DiyNotificationPrivacyBinding sensitivityBinding;
    private static volatile Method visibilityMethod;
    private static volatile Object privacyListenerOwner;
    private static volatile boolean privacyReceiverRegistered;
    private static volatile boolean screenOff;
    private static volatile boolean externalSnapshotUpdatesEnabled;
    private static final AtomicLong privacyEpoch = new AtomicLong();
    private static final Consumer<String> PRIVACY_CHANGED = ignored -> {
        privacyEpoch.incrementAndGet();
        scheduleNotify(0L);
    };
    private static final ThreadLocal<Boolean> READING_PRIVACY =
            ThreadLocal.withInitial(() -> false);
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static final LruCache<String, String> APP_LABEL_CACHE = new LruCache<>(64);
    private static final LruCache<String, Bitmap> ITEM_ICON_CACHE = new LruCache<>(72);
    private static final LruCache<String, Bitmap> APP_CHIP_ICON_CACHE = new LruCache<>(64);

    private static volatile Context hostAppContext;
    private static Field listenerContextField;
    private static boolean listenerContextResolved;

    private static final Field FIELD_CONTENT_VIEW;
    private static final Field FIELD_BIG_CONTENT_VIEW;

    static {
        Field cv = null;
        Field bcv = null;
        try {
            cv = Notification.class.getDeclaredField("contentView");
            cv.setAccessible(true);
        } catch (Throwable ignored) {
        }
        try {
            bcv = Notification.class.getDeclaredField("bigContentView");
            bcv.setAccessible(true);
        } catch (Throwable ignored) {
        }
        FIELD_CONTENT_VIEW = cv;
        FIELD_BIG_CONTENT_VIEW = bcv;
    }

    private static volatile WeakReference<NotificationListenerService> listenerRef =
            new WeakReference<>(null);
    private static volatile boolean installed;
    private static volatile boolean seeded;
    private static volatile long lastSeedAt;
    private static volatile boolean anyCardHidesLockscreenCards;
    private static volatile List<HideRule> hideRules = Collections.emptyList();

    private static Field entrySbnField;
    private static Method entrySbnMethod;
    private static boolean entrySbnResolved;

    private static final Runnable notifyRunnable =
            () -> {
                synchronized (NOTIFY_LOCK) { notifyAt = Long.MAX_VALUE; }
                refreshPrivacySnapshot();
                for (Runnable r : listeners) {
                    try {
                        r.run();
                    } catch (Throwable ignored) {
                    }
                }
                if (externalSnapshotUpdatesEnabled) {
                    Context ctx = hostAppContext;
                    if (ctx != null) {
                        try {
                            ctx.sendBroadcast(new Intent(ACTION_SNAPSHOT_INVALIDATED)
                                    .setPackage(DiyNowBarCard.PACKAGE_ID));
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };

    private static final class HideRule {
        final int filterMode;
        final List<String> packages;
        final boolean includeOngoing;

        HideRule(int filterMode, List<String> packages, boolean includeOngoing) {
            this.filterMode = filterMode;
            this.packages = packages;
            this.includeOngoing = includeOngoing;
        }
    }

    static final class NotiAction {
        final String title;
        final Icon icon;
        final PendingIntent intent;
        final boolean isReply;
        final boolean authenticationRequired;

        NotiAction(String title, Icon icon, PendingIntent intent, boolean isReply) {
            this(title, icon, intent, isReply, true);
        }

        NotiAction(String title, Icon icon, PendingIntent intent, boolean isReply,
                boolean authenticationRequired) {
            this.title = title == null ? "" : title;
            this.icon = icon;
            this.intent = intent;
            this.isReply = isReply;
            this.authenticationRequired = authenticationRequired;
        }
    }

    static final class NotiItem {
        final String key;
        final String packageName;
        final String appLabel;
        final long postTime;
        final long whenMs;
        final boolean showWhen;
        final boolean usesChronometer;
        final boolean chronometerCountDown;
        final String title;
        final String text;
        final String subText;
        final int messageCount;
        final boolean ongoing;
        final boolean clearable;
        final int progress;
        final int progressMax;
        final boolean progressIndeterminate;
        final boolean hasProgress;
        final boolean isLive;
        final boolean isSensitive;
        final boolean redacted;
        final int userId;
        final int accentColor;
        final Icon smallIcon;
        final Icon largeIcon;
        final PendingIntent contentIntent;
        final List<NotiAction> actions;
        final RemoteViews customRemoteViews;
        final List<String> messageLines;
        final Icon pictureIcon;
        final Bitmap pictureBitmap;
        final String contentHash;

        NotiItem(
                String key,
                String packageName,
                String appLabel,
                long postTime,
                long whenMs,
                boolean showWhen,
                boolean usesChronometer,
                boolean chronometerCountDown,
                String title,
                String text,
                String subText,
                int messageCount,
                boolean ongoing,
                boolean clearable,
                int progress,
                int progressMax,
                boolean progressIndeterminate,
                boolean hasProgress,
                boolean isLive,
                boolean isSensitive,
                int accentColor,
                Icon smallIcon,
                Icon largeIcon,
                PendingIntent contentIntent,
                List<NotiAction> actions,
                RemoteViews customRemoteViews) {
            this(
                    key,
                    packageName,
                    appLabel,
                    postTime,
                    whenMs,
                    showWhen,
                    usesChronometer,
                    chronometerCountDown,
                    title,
                    text,
                    subText,
                    messageCount,
                    ongoing,
                    clearable,
                    progress,
                    progressMax,
                    progressIndeterminate,
                    hasProgress,
                    isLive,
                    isSensitive,
                    accentColor,
                    smallIcon,
                    largeIcon,
                    contentIntent,
                    actions,
                    customRemoteViews,
                    Collections.emptyList(),
                    null,
                    null);
        }

        NotiItem(
                String key,
                String packageName,
                String appLabel,
                long postTime,
                long whenMs,
                boolean showWhen,
                boolean usesChronometer,
                boolean chronometerCountDown,
                String title,
                String text,
                String subText,
                int messageCount,
                boolean ongoing,
                boolean clearable,
                int progress,
                int progressMax,
                boolean progressIndeterminate,
                boolean hasProgress,
                boolean isLive,
                boolean isSensitive,
                int accentColor,
                Icon smallIcon,
                Icon largeIcon,
                PendingIntent contentIntent,
                List<NotiAction> actions,
                RemoteViews customRemoteViews,
                List<String> messageLines,
                Icon pictureIcon,
                Bitmap pictureBitmap) {
            this(key, packageName, appLabel, postTime, whenMs, showWhen, usesChronometer,
                    chronometerCountDown, title, text, subText, messageCount, ongoing, clearable,
                    progress, progressMax, progressIndeterminate, hasProgress, isLive, isSensitive,
                    accentColor, smallIcon, largeIcon, contentIntent, actions, customRemoteViews,
                    messageLines, pictureIcon, pictureBitmap, -10000, false);
        }

        private NotiItem(
                String key, String packageName, String appLabel, long postTime, long whenMs,
                boolean showWhen, boolean usesChronometer, boolean chronometerCountDown,
                String title, String text, String subText, int messageCount, boolean ongoing,
                boolean clearable, int progress, int progressMax, boolean progressIndeterminate,
                boolean hasProgress, boolean isLive, boolean isSensitive, int accentColor,
                Icon smallIcon, Icon largeIcon, PendingIntent contentIntent, List<NotiAction> actions,
                RemoteViews customRemoteViews, List<String> messageLines, Icon pictureIcon,
                Bitmap pictureBitmap, int userId, boolean redacted) {
            this.userId = userId;
            this.redacted = redacted;
            this.key = key == null ? "" : key;
            this.packageName = packageName == null ? "" : packageName;
            this.appLabel = appLabel == null ? "" : appLabel;
            this.postTime = postTime;
            this.whenMs = whenMs;
            this.showWhen = showWhen;
            this.usesChronometer = usesChronometer;
            this.chronometerCountDown = chronometerCountDown;
            this.title = title == null ? "" : title;
            this.text = text == null ? "" : text;
            this.subText = subText == null ? "" : subText;
            this.messageCount = messageCount;
            this.ongoing = ongoing;
            this.clearable = clearable;
            this.progress = progress;
            this.progressMax = progressMax;
            this.progressIndeterminate = progressIndeterminate;
            this.hasProgress = hasProgress;
            this.isLive = isLive;
            this.isSensitive = isSensitive;
            this.accentColor = accentColor;
            this.smallIcon = smallIcon;
            this.largeIcon = largeIcon;
            this.contentIntent = contentIntent;
            this.actions =
                    actions == null
                            ? Collections.emptyList()
                            : Collections.unmodifiableList(actions);
            this.customRemoteViews = customRemoteViews;
            this.messageLines =
                    messageLines == null || messageLines.isEmpty()
                            ? Collections.emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(messageLines));
            this.pictureIcon = pictureIcon;
            this.pictureBitmap = pictureBitmap;
            this.contentHash =
                    Integer.toHexString(
                            Objects.hash(
                                    this.key,
                                    this.appLabel,
                                    this.postTime,
                                    this.whenMs,
                                    this.usesChronometer,
                                    this.title,
                                    this.text,
                                    this.subText,
                                    this.messageCount,
                                    this.messageLines.size(),
                                    this.pictureIcon != null || this.pictureBitmap != null,
                                    this.ongoing,
                                    this.clearable,
                                    this.progress,
                                    this.progressMax,
                                    this.progressIndeterminate,
                                    this.hasProgress,
                                    actionSignature(this.actions),
                                    this.customRemoteViews != null,
                                    this.redacted,
                                    this.userId));
        }
    }

    private static int actionSignature(List<NotiAction> actions) {
        int hash = 1;
        for (NotiAction action : actions)
            hash = 31 * hash + Objects.hash(action.title, action.intent, action.isReply,
                    action.authenticationRequired);
        return hash;
    }

    private DiyNowBarNotifications() {}

    static void enableExternalSnapshotUpdates() {
        externalSnapshotUpdatesEnabled = true;
    }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed || module == null || loader == null) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> listenerCls =
                    Class.forName("com.android.systemui.statusbar.NotificationListener", false, loader);

            Method onConnected = listenerCls.getDeclaredMethod("onListenerConnected");
            hooks.add(
                    module.hook(onConnected)
                            .setId("dressroom-advanced.diy-noti-connected")
                            .intercept(
                                    chain -> {
                                        Object res = chain.proceed();
                                        if (chain.getThisObject()
                                                instanceof NotificationListenerService nls) {
                                            captureListenerIfNeeded(nls);
                                            seedFromListenerAsync(nls);
                                        }
                                        return res;
                                    })
                            ::unhook);
            module.deoptimize(onConnected);

            Method onPosted =
                    listenerCls.getDeclaredMethod(
                            "onNotificationPosted",
                            StatusBarNotification.class,
                            NotificationListenerService.RankingMap.class);
            hooks.add(
                    module.hook(onPosted)
                            .setId("dressroom-advanced.diy-noti-posted")
                            .intercept(
                                    chain -> {
                                        Object res = chain.proceed();
                                        if (chain.getThisObject()
                                                instanceof NotificationListenerService nls) {
                                            captureListenerIfNeeded(nls);
                                        }
                                        if (chain.getArg(0) instanceof StatusBarNotification sbn) {
                                            handlePosted(chain.getThisObject(), sbn);
                                        }
                                        updateRanking(chain.getArg(1));
                                        return res;
                                    })
                            ::unhook);
            module.deoptimize(onPosted);

            int removeHooks = 0;
            try {
                Method onRemoved3 =
                        listenerCls.getDeclaredMethod(
                                "onNotificationRemoved",
                                StatusBarNotification.class,
                                NotificationListenerService.RankingMap.class,
                                int.class);
                hooks.add(
                        module.hook(onRemoved3)
                                .setId("dressroom-advanced.diy-noti-removed-3")
                                .intercept(
                                        chain -> {
                                            Object res = chain.proceed();
                                            if (chain.getArg(0)
                                                    instanceof StatusBarNotification sbn) {
                                                handleRemoved(sbn.getKey());
                                            }
                                            updateRanking(chain.getArg(1));
                                            return res;
                                        })
                                ::unhook);
                module.deoptimize(onRemoved3);
                removeHooks++;
            } catch (NoSuchMethodException ignored) {
            }

            try {
                Method onRemoved2 =
                        listenerCls.getDeclaredMethod(
                                "onNotificationRemoved",
                                StatusBarNotification.class,
                                NotificationListenerService.RankingMap.class);
                hooks.add(
                        module.hook(onRemoved2)
                                .setId("dressroom-advanced.diy-noti-removed-2")
                                .intercept(
                                        chain -> {
                                            Object res = chain.proceed();
                                            if (chain.getArg(0)
                                                    instanceof StatusBarNotification sbn) {
                                                handleRemoved(sbn.getKey());
                                            }
                                            updateRanking(chain.getArg(1));
                                            return res;
                                        })
                                ::unhook);
                module.deoptimize(onRemoved2);
                removeHooks++;
            } catch (NoSuchMethodException ignored) {
            }

            if (removeHooks == 0) {
                throw new NoSuchMethodException("NotificationListener.onNotificationRemoved");
            }

            try {
                Method onRanking =
                        listenerCls.getDeclaredMethod(
                                "onNotificationRankingUpdate",
                                NotificationListenerService.RankingMap.class);
                hooks.add(
                        module.hook(onRanking)
                                .setId("dressroom-advanced.diy-noti-ranking")
                                .intercept(
                                        chain -> {
                                            Object res = chain.proceed();
                                            if (chain.getThisObject()
                                                    instanceof NotificationListenerService nls) {
                                                captureListenerIfNeeded(nls);
                                            }
                                            if (chain.getArg(0) instanceof NotificationListenerService.RankingMap) {
                                                updateRanking(chain.getArg(0));
                                                scheduleNotify(0L);
                                            }
                                            return res;
                                        })
                                ::unhook);
                module.deoptimize(onRanking);
            } catch (NoSuchMethodException ignored) {
            }

            installKeyguardVisibilityHook(module, loader, hooks);
            installSensitivityHook(module, loader, hooks);
            hooks.commit();
            installed = true;
            android.util.Log.i(DressroomModule.TAG, "Live Now Bar Notification Hub hooks installed");
        } catch (Throwable error) {
            module.report("Optional live notification hub hooks unavailable", error);
        }
    }

    private static void installKeyguardVisibilityHook(
            DressroomModule module, ClassLoader loader, HookTransaction hooks) {
        try {
            Class<?> visClass =
                    Class.forName(
                            "com.android.systemui.statusbar.notification.interruption"
                                    + ".KeyguardNotificationVisibilityProviderImpl",
                            false,
                            loader);
            Class<?> entryClass =
                    Class.forName(
                            "com.android.systemui.statusbar.notification.collection"
                                    + ".NotificationEntry",
                            false,
                            loader);
            Method shouldHide = visClass.getDeclaredMethod("shouldHideNotification", entryClass);
            shouldHide.setAccessible(true);
            visibilityMethod = shouldHide;
            hooks.add(
                    module.hook(shouldHide)
                            .setId("dressroom-advanced.diy-noti-hide-lockscreen")
                            .intercept(
                                    chain -> {
                                        captureVisibilityProvider(chain.getThisObject());
                                        // Always preserve the system result before applying our optional
                                        // duplicate-card suppression. Privacy reads bypass only our rule.
                                        Object result = chain.proceed();
                                        if (!READING_PRIVACY.get() && anyCardHidesLockscreenCards
                                                && Boolean.TRUE.equals(policyBoolean(
                                                        chain.getThisObject(), "isLockedOrLocking"))) {
                                            StatusBarNotification sbn = extractEntrySbn(chain.getArg(0));
                                            if (sbn != null && isCoveredByLockscreenHidePolicy(sbn)) {
                                                return true;
                                            }
                                        }
                                        return result;
                                    })
                            ::unhook);
            module.deoptimize(shouldHide);
        } catch (Throwable error) {
            DressroomModule.note("Keyguard notification hide hook unavailable", error);
        }
    }

    private static void installSensitivityHook(
            DressroomModule module, ClassLoader loader, HookTransaction hooks) {
        try {
            Class<?> coordinator = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.coordinator"
                            + ".SensitiveContentCoordinatorImpl", false, loader);
            Method render = coordinator.getDeclaredMethod("onBeforeRenderList", List.class);
            Class<?> rune = Class.forName("com.android.systemui.NotiRune", false, loader);
            Field alwaysHideSensitive = Reflect.findField(rune, "NOTI_LOCKSCREEN_ALWAYS_HIDE_SENSITIVE");
            Field appLockEnabled = Reflect.findField(rune, "NOTI_STYLE_APP_LOCK");
            // 9.5 switches this one input to the scene state. Older APKs also declare
            // canSwipeToEnter, but their render method does not read it.
            boolean readsSceneUnlock = DexSignatures.body(render).reads().stream().anyMatch(
                    read -> read.field().owner().equals(DexSignatures.descriptor(coordinator))
                            && read.field().name().equals("canSwipeToEnter"));
            Field sceneContainer = readsSceneUnlock ? Reflect.findField(
                    Class.forName("com.android.systemui.QpRune", false, loader),
                    "QUICK_PANEL_BLOCK_SCENE_CONTAINER") : null;
            hooks.add(module.hook(render)
                    .setId("dressroom-advanced.diy-noti-privacy")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        sensitivityCoordinator = chain.getThisObject();
                        if (sensitivityBinding == null
                                || sensitivityBinding.coordinator != sensitivityCoordinator) {
                            try {
                                // Samsung has now used NotiRune itself. Reading its values in
                                // onPackageReady would initialize QpRune before Dependency exists.
                                sensitivityBinding = new DiyNotificationPrivacyBinding(
                                        sensitivityCoordinator, alwaysHideSensitive.getBoolean(null),
                                        appLockEnabled.getBoolean(null),
                                        sceneContainer != null && !sceneContainer.getBoolean(null));
                            } catch (ReflectiveOperationException error) {
                                DressroomModule.note("Native notification privacy binding unavailable", error);
                            }
                        }
                        privacyEpoch.incrementAndGet();
                        // Runs after SystemUI updates sensitivity, including work challenges,
                        // dynamic unlock, Samsung app lock and screen sharing protection.
                        scheduleNotify(32L);
                        return result;
                    })::unhook);
            module.deoptimize(render);
        } catch (Throwable error) {
            DressroomModule.note("Notification sensitivity policy unavailable", error);
        }
    }

    private static void captureVisibilityProvider(Object provider) {
        visibilityProvider = provider;
        if (provider == null || privacyListenerOwner == provider) return;
        try {
            Reflect.call(Reflect.field(provider, "onStateChangedListeners"),
                    "addIfAbsent", PRIVACY_CHANGED);
            privacyListenerOwner = provider;
        } catch (Throwable ignored) {
            // The coordinator refresh still applies policy when this listener API differs.
        }
    }

    private static synchronized void registerPrivacyReceiver(Context ctx) {
        if (ctx == null || privacyReceiverRegistered) return;
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_USER_UNLOCKED);
            filter.addAction("android.intent.action.USER_SWITCHED");
            filter.addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE);
            filter.addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) screenOff = true;
                    if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())
                            || Intent.ACTION_USER_PRESENT.equals(intent.getAction())) screenOff = false;
                    privacyEpoch.incrementAndGet();
                    scheduleNotify(0L);
                    if (!screenOff) syncFromSystem();
                }
            }, filter, Context.RECEIVER_NOT_EXPORTED);
            privacyReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private static Object lockscreenPolicy() {
        for (Object source : new Object[] {visibilityProvider, sensitivityCoordinator}) {
            if (source == null) continue;
            try {
                return Reflect.field(source, "lockscreenUserManager");
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Boolean policyBoolean(Object target, String method, Object... args) {
        if (target == null) return null;
        try {
            Object value = Reflect.call(target, method, args);
            return value instanceof Boolean b ? b : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Boolean deviceLocked(Context ctx) {
        try {
            if (screenOff) return true;
            KeyguardManager km = ctx == null ? null : ctx.getSystemService(KeyguardManager.class);
            return km == null ? null : km.isDeviceLocked();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Reject worker results built before lock/profile/sensitivity changed. */
    static long privacyGeneration() {
        long generation = privacyEpoch.get();
        return generation * 4L + (screenOff ? 2L : 0L)
                + (Boolean.FALSE.equals(deviceLocked(resolveHostContext(null))) ? 0L : 1L);
    }

    private static Boolean profileLocked(Context ctx, int userId, int currentUser) {
        if (userId == currentUser || userId == -1) return false;
        if (userId < 0 || currentUser < 0 || ctx == null) return null;
        try {
            UserManager users = ctx.getSystemService(UserManager.class);
            UserHandle profile = userHandle(userId);
            Boolean quiet = policyBoolean(users, "isQuietModeEnabled", profile);
            if (!Boolean.FALSE.equals(quiet)) return true;
            if (!Boolean.TRUE.equals(policyBoolean(users, "isUserUnlocked", profile))) {
                return true;
            }
            return policyBoolean(ctx.getSystemService(KeyguardManager.class), "isDeviceLocked", userId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static UserHandle userHandle(int userId) {
        long uid = (long) userId * UID_USER_RANGE;
        if (userId < 0 || uid > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid user ID");
        // Public SDK API also works in the unprivileged fullscreen recipient process.
        return UserHandle.getUserHandleForUid((int) uid);
    }

    /** Native SettingsHelper and collection policy are main-thread-only. Never block a publisher. */
    private static void refreshPrivacySnapshot() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            scheduleNotify(0L);
            return;
        }
        long generation = privacyGeneration();
        Map<String, PrivacySnapshot> next = new java.util.HashMap<>();
        for (NotiItem item : activeMap.values()) {
            next.put(item.key, new PrivacySnapshot(item, readSystemPrivacy(item), generation));
        }
        if (privacyGeneration() != generation) {
            privacySnapshots = Collections.emptyMap();
            scheduleNotify(0L);
            return;
        }
        privacySnapshots = Collections.unmodifiableMap(next);
    }

    private static NotiItem applySystemPrivacy(NotiItem item) {
        if (item == null) return null;
        if (Looper.myLooper() == Looper.getMainLooper()) return readSystemPrivacy(item);
        PrivacySnapshot snapshot = privacySnapshots.get(item.key);
        if (snapshot != null && snapshot.generation == privacyGeneration()
                && activeMap.get(item.key) == snapshot.source
                && (item == snapshot.source || item == snapshot.safe)) return snapshot.safe;
        // The next main-loop refresh will republish authorized content. Do not make
        // native policy calls or wait on the main thread from the publisher's worker.
        scheduleNotify(0L);
        return redactedItem(item);
    }

    private static NotiItem readSystemPrivacy(NotiItem item) {
        if (item == null) return null;
        Context ctx = resolveHostContext(null);
        Object manager = lockscreenPolicy();
        Boolean currentProfile = policyBoolean(manager, "isCurrentProfile", item.userId);
        if (!Boolean.TRUE.equals(currentProfile)) return null;
        try {
            int currentUser = ((Number) Reflect.field(manager, "mCurrentUserId")).intValue();
            Object pipeline = Reflect.call(Reflect.field(manager, "mCommonNotifCollectionLazy"), "get");
            Object collection;
            try {
                collection = Reflect.field(pipeline, "mNotifCollection");
            } catch (Throwable ignored) {
                collection = pipeline;
            }
            Object entry = Reflect.call(collection, "getEntry", item.key);
            StatusBarNotification sbn = extractEntrySbn(entry);
            // Never authorize old cached content with a different post's policy state.
            if (sbn == null || sbn.getPostTime() != item.postTime) {
                DressroomModule.note("Notification privacy waiting for matching native entry", null);
                return redactedItem(item);
            }
            DiyNotificationPrivacyBinding binding = sensitivityBinding;
            if (binding == null) return redactedItem(item);
            if (binding.hidesForScreenshare(entry, android.os.SystemClock.uptimeMillis())) return null;
            Boolean hidden = null;
            Object provider = visibilityProvider;
            Method method = visibilityMethod;
            if (provider != null && method != null) {
                READING_PRIVACY.set(true);
                try {
                    Object value = method.invoke(provider, entry);
                    if (value instanceof Boolean b) hidden = b;
                } finally {
                    READING_PRIVACY.remove();
                }
            }
            // mSensitive starts true and is only updated for rowExists entries in the
            // native render list. It is not authoritative for our independently drawn hub.
            boolean sensitive = binding.sensitive(entry, item.userId, currentUser);
            // Once per process and decision, with no notification identifiers or payloads.
            DressroomModule.note(sensitive ? "Native notification policy: protected content"
                    : "Native notification policy: content allowed", null);
            int decision = DiyNotificationPrivacyPolicy.evaluate(currentProfile, hidden, sensitive,
                    profileLocked(ctx, item.userId, currentUser));
            if (decision == DiyNotificationPrivacyPolicy.HIDE) return null;
            return decision == DiyNotificationPrivacyPolicy.SHOW && !item.redacted
                    ? item : redactedItem(item);
        } catch (Throwable error) {
            DressroomModule.note("Native notification privacy read unavailable", error);
            return redactedItem(item);
        }
    }

    private static NotiItem redactedItem(NotiItem item) {
        // Use the installed package label, never the app-supplied substituted name.
        String label = resolveAppLabel(resolveHostContext(null), null, Bundle.EMPTY, item.packageName);
        return new NotiItem(item.key, item.packageName, label, item.postTime, 0L,
                false, false, false, "", "", "", 0, item.ongoing, item.clearable,
                0, 0, false, false, false, true, item.accentColor,
                null, null, null, Collections.emptyList(), null,
                Collections.emptyList(), null, null, item.userId, true);
    }

    /** Drop every notification-owned payload when an IPC snapshot loses authentication. */
    static List<NotiItem> redactSnapshotItems(List<NotiItem> items) {
        List<NotiItem> redacted = new ArrayList<>();
        if (items == null) return redacted;
        for (NotiItem item : items) {
            if (item != null) redacted.add(redactedItem(item));
        }
        return redacted;
    }

    /** Re-check stale IPC snapshots locally before any view, icon or action can use them. */
    static List<NotiItem> privacyFilteredItems(Context ctx, List<NotiItem> items) {
        List<NotiItem> safe = new ArrayList<>();
        if (items == null) return safe;
        Boolean locked = deviceLocked(ctx);
        int currentUser = android.os.Process.myUid() / UID_USER_RANGE;
        for (NotiItem item : items) {
            if (item == null) continue;
            Boolean member = null;
            try {
                UserManager users = ctx == null ? null : ctx.getSystemService(UserManager.class);
                if (users != null && item.userId >= 0) {
                    member = users.getUserProfiles().contains(userHandle(item.userId));
                } else if (item.userId == -1 && currentUser >= 0) {
                    member = true;
                }
            } catch (Throwable ignored) {
            }
            if (Boolean.FALSE.equals(member)) continue;
            boolean authenticated = Boolean.FALSE.equals(locked)
                    && Boolean.TRUE.equals(member)
                    && Boolean.FALSE.equals(profileLocked(ctx, item.userId, currentUser));
            safe.add(authenticated && !item.redacted ? item : redactedItem(item));
        }
        return safe;
    }

    private static StatusBarNotification extractEntrySbn(Object entry) {
        if (entry == null) return null;
        if (!entrySbnResolved) {
            entrySbnResolved = true;
            Class<?> cls = entry.getClass();
            while (cls != null && cls != Object.class && entrySbnField == null) {
                try {
                    Field f = cls.getDeclaredField("mSbn");
                    if (f.getType() == StatusBarNotification.class) {
                        f.setAccessible(true);
                        entrySbnField = f;
                        break;
                    }
                } catch (NoSuchFieldException ignored) {
                }
                cls = cls.getSuperclass();
            }
            if (entrySbnField == null) {
                try {
                    Method m = entry.getClass().getMethod("getSbn");
                    if (m.getReturnType() == StatusBarNotification.class) {
                        m.setAccessible(true);
                        entrySbnMethod = m;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            if (entrySbnField != null) {
                return (StatusBarNotification) entrySbnField.get(entry);
            }
            if (entrySbnMethod != null) {
                return (StatusBarNotification) entrySbnMethod.invoke(entry);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static void setHostContext(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        hostAppContext = app != null ? app : ctx;
        registerPrivacyReceiver(hostAppContext);
    }

    private static Context resolveHostContext(Object listenerObj) {
        Context cached = hostAppContext;
        if (cached != null) {
            registerPrivacyReceiver(cached);
            return cached;
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getMethod("currentApplication");
            Object app = m.invoke(null);
            if (app instanceof Context ctx) {
                Context appCtx = ctx.getApplicationContext();
                hostAppContext = appCtx != null ? appCtx : ctx;
                registerPrivacyReceiver(hostAppContext);
                return hostAppContext;
            }
        } catch (Throwable ignored) {
        }
        if (listenerObj != null) {
            if (!listenerContextResolved) {
                listenerContextResolved = true;
                Class<?> cls = listenerObj.getClass();
                while (cls != null && cls != Object.class && listenerContextField == null) {
                    try {
                        Field f = cls.getDeclaredField("mContext");
                        if (Context.class.isAssignableFrom(f.getType())) {
                            f.setAccessible(true);
                            listenerContextField = f;
                            break;
                        }
                    } catch (NoSuchFieldException ignored) {
                    }
                    cls = cls.getSuperclass();
                }
            }
            if (listenerContextField != null) {
                try {
                    Object val = listenerContextField.get(listenerObj);
                    if (val instanceof Context c && c.getPackageManager() != null) {
                        Context appCtx = c.getApplicationContext();
                        hostAppContext = appCtx != null ? appCtx : c;
                        registerPrivacyReceiver(hostAppContext);
                        return hostAppContext;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (listenerObj instanceof android.content.ContextWrapper cw && cw.getBaseContext() != null) {
            return cw.getBaseContext();
        }
        return null;
    }

    private static void captureListenerIfNeeded(NotificationListenerService nls) {
        if (nls == null) return;
        if (listenerRef.get() != nls) {
            listenerRef = new WeakReference<>(nls);
            seeded = false;
            try {
                updateRanking(nls.getCurrentRanking());
            } catch (RuntimeException | LinkageError unavailable) {
                // SystemUI can deliver the first ranking map after connecting.
                DressroomModule.note("Initial notification ranking unavailable", null);
            }
        }
        if (!seeded) seedFromListenerAsync(nls);
    }

    static void syncFromSystem() {
        seedFromListenerAsync(listenerRef.get());
    }

    private static void updateRanking(Object value) {
        if (!(value instanceof NotificationListenerService.RankingMap ranking)) return;
        Map<String, Integer> ranks = new LinkedHashMap<>();
        Set<String> suspended = new java.util.HashSet<>();
        NotificationListenerService.Ranking entry = new NotificationListenerService.Ranking();
        String[] keys = ranking.getOrderedKeys();
        if (keys == null) return;
        for (int i = 0; i < keys.length; i++) {
            ranks.put(keys[i], i);
            if (ranking.getRanking(keys[i], entry) && entry.isSuspended()) suspended.add(keys[i]);
        }
        systemRanks = Map.copyOf(ranks);
        suspendedKeys = Set.copyOf(suspended);
    }

    private static void seedFromListenerAsync(NotificationListenerService nls) {
        seedFromListenerAsync(nls, 0);
    }

    private static void retrySnapshot(NotificationListenerService nls, int attempt) {
        seedPending.set(false);
        if (listenerRef.get() != nls) {
            syncFromSystem();
        } else if (attempt < 3) {
            long failedAt = lastSeedAt;
            MAIN.postDelayed(() -> {
                if (listenerRef.get() == nls && lastSeedAt == failedAt)
                    seedFromListenerAsync(nls, attempt + 1);
            }, 300L << attempt);
        } else {
            DressroomModule.note("Notification snapshot unavailable after retries", null);
        }
    }

    private static void seedFromListenerAsync(NotificationListenerService nls, int attempt) {
        if (nls == null || attempt == 0 && seeded && SystemClock.uptimeMillis() - lastSeedAt < 1000L
                || !seedPending.compareAndSet(false, true)) return;
        lastSeedAt = SystemClock.uptimeMillis();
        Context hostCtx = resolveHostContext(nls);
        NOTI_IO.execute(() -> {
            NotificationCollection.Read read = collection.beginRead();
            try {
                StatusBarNotification[] list = nls.getActiveNotifications();
                if (list == null) {
                    collection.endRead(read);
                    retrySnapshot(nls, attempt);
                    return; // A failed read is not an empty collection.
                }
                Context buildCtx = hostCtx != null ? hostCtx : resolveHostContext(nls);
                Map<String, NotiItem> snapshot = new LinkedHashMap<>();
                for (StatusBarNotification sbn : list) {
                    if (sbn == null || sbn.getKey() == null) continue;
                    NotiItem item = buildItemSafely(buildCtx, sbn);
                    if (item != null) snapshot.put(sbn.getKey(), item);
                }
                MAIN.post(() -> {
                    if (listenerRef.get() == nls) {
                        collection.reconcile(read, snapshot, null);
                        seeded = true;
                        scheduleNotify(0L);
                    } else collection.endRead(read);
                    seedPending.set(false);
                    if (listenerRef.get() != nls) syncFromSystem();
                });
            } catch (RuntimeException | LinkageError ignored) {
                collection.endRead(read);
                retrySnapshot(nls, attempt);
            }
        });
    }

    private static void handlePosted(Object listenerObj, StatusBarNotification sbn) {
        if (sbn == null || sbn.getKey() == null) return;
        NotiItem item = buildItemSafely(resolveHostContext(listenerObj), sbn);
        collection.put(sbn.getKey(), item);
        scheduleNotify(80L);
    }

    private static void handleRemoved(String key) {
        if (key == null || key.isEmpty()) return;
        // Record removals even before the initial Binder snapshot finishes.
        collection.put(key, null);
        scheduleNotify(0L);
    }

    private static void scheduleNotify(long delayMs) {
        // Throttle bursts to the earliest pending deadline. A busy download must
        // never push every other notification's update further into the future.
        long due = SystemClock.uptimeMillis() + Math.max(0L, delayMs);
        synchronized (NOTIFY_LOCK) {
            if (due >= notifyAt) return;
            notifyAt = due;
            MAIN.removeCallbacks(notifyRunnable);
            MAIN.postAtTime(notifyRunnable, due);
        }
    }

    static void addListener(Runnable r) {
        if (r != null && listeners.addIfAbsent(r)) syncFromSystem();
    }

    static void removeListener(Runnable r) {
        if (r != null) listeners.remove(r);
    }

    static void updateHidePolicy(List<DiyNowBarCard> cards) {
        if (cards == null || cards.isEmpty()) {
            anyCardHidesLockscreenCards = false;
            hideRules = Collections.emptyList();
            return;
        }
        List<HideRule> next = new ArrayList<>();
        for (DiyNowBarCard c : cards) {
            if (c != null
                    && c.enabled
                    && c.type == DiyNowBarCard.TYPE_NOTIFICATIONS
                    && c.notiHideLockscreenCards) {
                next.add(
                        new HideRule(
                                c.notiFilterMode,
                                new ArrayList<>(c.notiPackages),
                                c.notiIncludeOngoing));
            }
        }
        hideRules = next.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(next);
        anyCardHidesLockscreenCards = !hideRules.isEmpty();
    }

    private static boolean isCoveredByLockscreenHidePolicy(StatusBarNotification sbn) {
        List<HideRule> rules = hideRules;
        if (rules.isEmpty() || sbn == null) return false;
        Notification n = sbn.getNotification();
        if (n == null) return false;
        Bundle extras = n.extras != null ? n.extras : Bundle.EMPTY;
        boolean hasMedia =
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token.class)
                        != null;
        boolean hasSamsungOngoing =
                extras.getInt("android.ongoingActivityNoti.style", 0) > 0
                        || extras.getBoolean("android.requestPromotedOngoing", false);
        int max = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        boolean indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        boolean hasProgress = max > 0 || indeterminate;
        boolean usesChrono =
                n.when > 0L && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false);
        String pkg = sbn.getPackageName();
        boolean systemSilent =
                ("android".equals(pkg) || "com.android.systemui".equals(pkg))
                        && sbn.isOngoing()
                        && !hasProgress
                        && !usesChrono;
        if (DiyNowBarCard.shouldIgnoreNotification(
                pkg, n.flags, hasMedia, hasSamsungOngoing, systemSilent)) {
            return false;
        }
        for (HideRule rule : rules) {
            if (DiyNowBarCard.matchesNotificationFilter(
                    pkg,
                    sbn.isOngoing(),
                    hasProgress,
                    usesChrono,
                    rule.filterMode,
                    rule.packages,
                    rule.includeOngoing)) {
                return true;
            }
        }
        return false;
    }

    private static NotiItem buildItemSafely(Context ctx, StatusBarNotification sbn) {
        try {
            return buildItem(ctx, sbn);
        } catch (RuntimeException | LinkageError ignored) {
            // Extras belong to the posting application. An unreadable payload must not
            // escape our listener hook into SystemUI or stop the remaining seed entries.
            // Do not log its exception: app-supplied messages can contain private text.
            DressroomModule.note("Notification payload unavailable", null);
            return null;
        }
    }

    private static NotiItem buildItem(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n == null) return null;
        String pkg = sbn.getPackageName();
        Bundle extras = n.extras != null ? n.extras : Bundle.EMPTY;
        boolean hasMedia =
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token.class)
                        != null;
        boolean hasSamsungOngoing =
                extras.getInt("android.ongoingActivityNoti.style", 0) > 0
                        || extras.getBoolean("android.requestPromotedOngoing", false);
        int progressMax = Math.max(0, extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0));
        int progress = Math.max(0, extras.getInt(Notification.EXTRA_PROGRESS, 0));
        boolean progressIndeterminate =
                extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        boolean hasProgress = progressMax > 0 || progressIndeterminate;
        boolean usesChrono =
                n.when > 0L && extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false);
        boolean chronoCountDown =
                extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false);
        boolean systemSilent =
                ("android".equals(pkg) || "com.android.systemui".equals(pkg))
                        && sbn.isOngoing()
                        && !hasProgress
                        && !usesChrono;
        if (DiyNowBarCard.shouldIgnoreNotification(
                pkg, n.flags, hasMedia, hasSamsungOngoing, systemSilent)) {
            return null;
        }

        String title = charSeq(extras.getCharSequence(Notification.EXTRA_TITLE));
        String bigText = charSeq(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String bodyText = charSeq(extras.getCharSequence(Notification.EXTRA_TEXT));
        String text = !bigText.isEmpty() ? bigText : bodyText;
        String subText = charSeq(extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        int messageCount = 0;
        List<String> messageLines = Collections.emptyList();

        Parcelable[] messages =
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (messages != null && messages.length > 0) {
            messageCount = messages.length;
            String convoTitle = charSeq(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
            if (messages.length > 1) {
                int startIdx = Math.max(0, messages.length - 3);
                List<String> linesOut = new ArrayList<>(messages.length - startIdx);
                for (int i = startIdx; i < messages.length; i++) {
                    if (!(messages[i] instanceof Bundle mb)) continue;
                    String mt = charSeq(mb.getCharSequence("text"));
                    if (mt.isEmpty()) continue;
                    String sn = extractSenderName(mb);
                    if (!convoTitle.isEmpty() && !sn.isEmpty()) {
                        linesOut.add(sn + ": " + mt);
                    } else {
                        linesOut.add(mt);
                    }
                }
                if (linesOut.size() > 1) messageLines = linesOut;
            }
            Parcelable lastP = messages[messages.length - 1];
            if (lastP instanceof Bundle msgBundle) {
                String msgText = charSeq(msgBundle.getCharSequence("text"));
                String senderName = extractSenderName(msgBundle);
                if (!convoTitle.isEmpty()) {
                    title = convoTitle;
                    if (!senderName.isEmpty() && !msgText.isEmpty()) {
                        text = senderName + ": " + msgText;
                    } else if (!msgText.isEmpty()) {
                        text = msgText;
                    }
                } else {
                    if (!senderName.isEmpty()) title = senderName;
                    if (!msgText.isEmpty()) text = msgText;
                }
            }
        } else if (text.isEmpty()) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) {
                StringBuilder inbox = new StringBuilder();
                int picked = 0;
                for (CharSequence line : lines) {
                    String s = charSeq(line);
                    if (s.isEmpty()) continue;
                    if (picked > 0) inbox.append(" \u00B7 ");
                    inbox.append(s);
                    picked++;
                    if (picked >= 2) break;
                }
                if (inbox.length() > 0) text = inbox.toString();
            }
        }

        Icon pictureIcon = extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
        Bitmap pictureBitmap = null;
        if (pictureIcon == null) {
            Bitmap rawPic = extras.getParcelable("android.picture", Bitmap.class);
            if (rawPic != null && !rawPic.isRecycled()) {
                int w = rawPic.getWidth();
                int h = rawPic.getHeight();
                if (w > 144 || h > 144) {
                    float scale = 144f / Math.max(w, h);
                    pictureBitmap =
                            Bitmap.createScaledBitmap(
                                    rawPic,
                                    Math.max(1, Math.round(w * scale)),
                                    Math.max(1, Math.round(h * scale)),
                                    true);
                } else {
                    pictureBitmap = rawPic;
                }
            }
        }

        String appLabel = resolveAppLabel(ctx, sbn, extras, pkg);
        if (title.isEmpty()) title = appLabel;
        if (!text.isEmpty() && text.equals(title)) text = "";
        if (title.isEmpty() && text.isEmpty() && !hasProgress && !usesChrono) {
            return null;
        }

        RemoteViews rv = readCustomRemoteViews(n);
        boolean isLive = hasProgress || usesChrono;
        boolean showWhen = n.when > 0L && extras.getBoolean(Notification.EXTRA_SHOW_WHEN, true);
        boolean isSensitive = n.visibility != Notification.VISIBILITY_PUBLIC;
        int accent = DiyNowBarCard.normalizeNotificationAccent(n.color, 0xFF3B82F6);

        List<NotiAction> actions = new ArrayList<>();
        if (n.actions != null) {
            for (Notification.Action act : n.actions) {
                if (act == null || actions.size() >= 3) break;
                String actTitle = act.title == null ? "" : act.title.toString().trim();
                if (actTitle.isEmpty()) continue;
                boolean isReply = act.getRemoteInputs() != null && act.getRemoteInputs().length > 0;
                if (act.actionIntent == null && !isReply) continue;
                actions.add(
                        new NotiAction(
                                actTitle, act.getIcon(), act.actionIntent, isReply,
                                act.isAuthenticationRequired()));
            }
        }

        return new NotiItem(
                sbn.getKey(),
                pkg,
                appLabel,
                sbn.getPostTime(),
                n.when,
                showWhen,
                usesChrono,
                chronoCountDown,
                title,
                text,
                subText,
                messageCount,
                sbn.isOngoing(),
                sbn.isClearable(),
                progress,
                progressMax,
                progressIndeterminate,
                hasProgress,
                isLive,
                isSensitive,
                accent,
                n.getSmallIcon(),
                n.getLargeIcon(),
                n.contentIntent,
                actions,
                rv,
                messageLines,
                pictureIcon,
                pictureBitmap,
                sbn.getUserId(),
                false);
    }

    private static String extractSenderName(Bundle msgBundle) {
        if (msgBundle == null) return "";
        Person sender = msgBundle.getParcelable("sender_person", Person.class);
        if (sender != null && sender.getName() != null) {
            return sender.getName().toString().trim();
        }
        return charSeq(msgBundle.getCharSequence("sender"));
    }

    private static RemoteViews readCustomRemoteViews(Notification n) {
        if (n == null) return null;
        try {
            if (FIELD_BIG_CONTENT_VIEW != null) {
                Object bcv = FIELD_BIG_CONTENT_VIEW.get(n);
                if (bcv instanceof RemoteViews rv) return rv;
            }
            if (FIELD_CONTENT_VIEW != null) {
                Object cv = FIELD_CONTENT_VIEW.get(n);
                if (cv instanceof RemoteViews rv) return rv;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String charSeq(CharSequence cs) {
        return cs == null ? "" : cs.toString().replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static String resolveAppLabel(
            Context ctx, StatusBarNotification sbn, Bundle extras, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        if (extras != null) {
            String subst = charSeq(extras.getCharSequence("android.substName"));
            if (!subst.isEmpty() && !subst.equals(pkg)) return subst;
        }
        String cached = APP_LABEL_CACHE.get(pkg);
        if (cached != null && !cached.isEmpty() && !cached.equals(pkg)) return cached;

        Context realCtx = ctx != null ? ctx : resolveHostContext(null);
        PackageManager pm = null;
        if (realCtx != null) {
            try {
                pm = realCtx.getPackageManager();
            } catch (Throwable ignored) {
            }
        }
        String label = "";
        if (pm != null && extras != null) {
            try {
                ApplicationInfo ai = extras.getParcelable("android.appInfo", ApplicationInfo.class);
                if (ai != null) {
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null) label = cs.toString().trim();
                }
            } catch (Throwable ignored) {
            }
        }
        if (pm != null && (label.isEmpty() || label.equals(pkg))) {
            try {
                ApplicationInfo ai =
                        pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
                CharSequence cs = pm.getApplicationLabel(ai);
                if (cs != null) label = cs.toString().trim();
            } catch (Throwable ignored) {
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null) label = cs.toString().trim();
                } catch (Throwable ignored2) {
                }
            }
        }
        if (realCtx != null
                && (label.isEmpty() || label.equals(pkg))
                && sbn != null
                && sbn.getUser() != null) {
            try {
                Object ctxObj =
                        Reflect.call(
                                realCtx,
                                "createPackageContextAsUser",
                                pkg,
                                0,
                                sbn.getUser());
                if (ctxObj instanceof Context userCtx) {
                    PackageManager upm = userCtx.getPackageManager();
                    if (upm != null) {
                        CharSequence cs = upm.getApplicationLabel(upm.getApplicationInfo(pkg, 0));
                        if (cs != null) label = cs.toString().trim();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!label.isEmpty() && !label.equals(pkg)) {
            APP_LABEL_CACHE.put(pkg, label);
            return label;
        }
        return pkg;
    }

    static List<NotiItem> queryForCard(
            int filterMode, List<String> packages, boolean includeOngoing, int maxItems) {
        List<NotiItem> matching = new ArrayList<>();
        Set<String> suspended = suspendedKeys;
        for (NotiItem item : activeMap.values()) {
            if (item == null || suspended.contains(item.key)) continue;
            if (DiyNowBarCard.matchesNotificationFilter(
                    item.packageName,
                    item.ongoing,
                    item.hasProgress,
                    item.usesChronometer,
                    filterMode,
                    packages,
                    includeOngoing)) {
                NotiItem safe = applySystemPrivacy(item);
                if (safe != null) matching.add(safe);
            }
        }
        Map<String, Integer> ranks = systemRanks;
        Map<String, Long> arrivalOrder = collection.orderSnapshot();
        matching.sort((a, b) -> {
            int tierA = DiyNowBarCard.notificationPriorityTier(a.hasProgress, a.usesChronometer, a.ongoing);
            int tierB = DiyNowBarCard.notificationPriorityTier(b.hasProgress, b.usesChronometer, b.ongoing);
            int order = Integer.compare(tierA, tierB);
            if (order != 0) return order;
            // Live updates keep their slot until removal, regardless of repost time
            // or ranking changes caused by another download's progress.
            if (tierA == 0) order = Long.compare(arrivalOrder.getOrDefault(a.key, Long.MAX_VALUE),
                    arrivalOrder.getOrDefault(b.key, Long.MAX_VALUE));
            else order = Integer.compare(ranks.getOrDefault(a.key, Integer.MAX_VALUE),
                    ranks.getOrDefault(b.key, Integer.MAX_VALUE));
            if (order == 0) order = Long.compare(b.postTime, a.postTime);
            return order != 0 ? order : a.key.compareTo(b.key);
        });
        int cap = Math.max(1, maxItems);
        if (matching.size() > cap) {
            return new ArrayList<>(matching.subList(0, cap));
        }
        return matching;
    }

    static String contentSignature(List<NotiItem> items, boolean masked) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(masked ? '1' : '0').append('|').append(items == null ? 0 : items.size());
        if (items != null) {
            for (NotiItem item : items) {
                if (item != null) sb.append('|').append(item.contentHash);
            }
        }
        return sb.toString();
    }

    static boolean shouldMaskSensitive(
            Context ctx, boolean cardHideOnLock, boolean cardMaskSensitive) {
        // Per-entry system privacy is mandatory. Only the explicit hide-on-lock card
        // preference strengthens it; the legacy sensitivity toggle is not a mask-all rule.
        if (!cardHideOnLock) return false;
        return !Boolean.FALSE.equals(deviceLocked(ctx));
    }

    static Icon resolvePillIcon(
            Context ctx, NotiItem top, DiyNowBarCard fallbackCard) {
        if (top != null) {
            Bitmap bmp = resolvePillIconBitmap(ctx, top, 128);
            if (bmp != null) {
                return Icon.createWithBitmap(bmp);
            }
        }
        return DiyNowBarIcons.pillIcon(ctx, fallbackCard);
    }

    static Bitmap resolvePillIconBitmap(Context ctx, NotiItem top, int sizePx) {
        if (top == null) return null;
        if (top.redacted) return resolveAppChipIconBitmap(ctx, top.packageName, sizePx);
        Context realCtx = ctx != null ? ctx : resolveHostContext(null);
        if (realCtx == null) return null;
        int s = Math.max(36, sizePx);
        String cacheKey =
                "pillclean:"
                        + top.packageName
                        + ":"
                        + s
                        + ":"
                        + (top.largeIcon != null ? top.key : "app");
        Bitmap cached = ITEM_ICON_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) return cached;

        Bitmap base = loadBaseVisualBitmap(realCtx, top, s);
        if (base == null) return null;
        ITEM_ICON_CACHE.put(cacheKey, base);
        return base;
    }

    static Bitmap resolvePictureThumbBitmap(Context ctx, NotiItem item, int sizePx) {
        if (item == null || item.redacted || (item.pictureBitmap == null && item.pictureIcon == null)) {
            return null;
        }
        Context realCtx = ctx != null ? ctx : resolveHostContext(null);
        if (realCtx == null) return null;
        int s = Math.max(28, sizePx);
        String cacheKey = "pic:" + item.key + ":" + s;
        Bitmap cached = ITEM_ICON_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) return cached;

        Drawable d = null;
        if (item.pictureBitmap != null && !item.pictureBitmap.isRecycled()) {
            d = new BitmapDrawable(realCtx.getResources(), item.pictureBitmap);
        } else if (item.pictureIcon != null) {
            try {
                d = item.pictureIcon.loadDrawable(realCtx);
            } catch (Throwable ignored) {
            }
        }
        if (d == null) return null;
        Bitmap bmp = DiyNowBarIcons.drawableToClippedBitmap(d, s, 0.22f);
        if (bmp != null) ITEM_ICON_CACHE.put(cacheKey, bmp);
        return bmp;
    }

    static Bitmap resolveTileAvatarBitmap(Context ctx, NotiItem item, int sizePx) {
        if (item == null) return null;
        if (item.redacted) return resolveAppChipIconBitmap(ctx, item.packageName, sizePx);
        Context realCtx = ctx != null ? ctx : resolveHostContext(null);
        if (realCtx == null) return null;
        int s = Math.max(32, sizePx);
        String cacheKey =
                "tile:" + item.packageName + ":" + s + ":" + (item.largeIcon != null ? item.key : "app");
        Bitmap cached = ITEM_ICON_CACHE.get(cacheKey);
        if (cached != null && !cached.isRecycled()) return cached;

        Bitmap base = loadBaseVisualBitmap(realCtx, item, s);
        if (base == null) return null;
        ITEM_ICON_CACHE.put(cacheKey, base);
        return base;
    }

    static Bitmap resolveAppChipIconBitmap(Context ctx, String pkg, int sizePx) {
        if (pkg == null || pkg.isEmpty()) return null;
        Context realCtx = ctx != null ? ctx : resolveHostContext(null);
        if (realCtx == null) return null;
        int s = Math.max(20, sizePx);
        String key = pkg + ":" + s;
        Bitmap cached = APP_CHIP_ICON_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        Drawable d = DiyNowBarIcons.loadAppIcon(realCtx, pkg);
        if (d == null) return null;
        Bitmap bmp = DiyNowBarIcons.drawableToClippedBitmap(d, s, 0.28f);
        if (bmp != null) APP_CHIP_ICON_CACHE.put(key, bmp);
        return bmp;
    }

    static Bitmap resolveItemIconBitmap(Context ctx, NotiItem item, int sizePx) {
        return resolveTileAvatarBitmap(ctx, item, sizePx);
    }

    private static Bitmap loadBaseVisualBitmap(Context ctx, NotiItem item, int sizePx) {
        Drawable d = null;
        boolean circular = false;
        if (item.largeIcon != null) {
            try {
                d = item.largeIcon.loadDrawable(ctx);
                if (d != null) circular = true;
            } catch (Throwable ignored) {
            }
        }
        if (d == null && !item.packageName.isEmpty()) {
            d = DiyNowBarIcons.loadAppIcon(ctx, item.packageName);
        }
        if (d == null && item.smallIcon != null) {
            try {
                d = item.smallIcon.loadDrawable(ctx);
            } catch (Throwable ignored) {
            }
        }
        if (d == null) return null;
        return DiyNowBarIcons.drawableToClippedBitmap(d, sizePx, circular ? 0.5f : 0.28f);
    }

    static void dismiss(String key) {
        dismiss(key, accepted -> {});
    }

    static void dismiss(String key, Consumer<Boolean> accepted) {
        if (key == null || key.isEmpty()) { accepted.accept(false); return; }
        NotificationListenerService nls = listenerRef.get();
        if (nls == null) { accepted.accept(false); return; }
        NOTI_IO.execute(
                () -> {
                    try {
                        nls.cancelNotification(key);
                        // Keep the collection authoritative. The panel hides its
                        // outgoing row until the removal callback or reconciliation.
                        MAIN.post(() -> accepted.accept(true));
                        reconcileDismissed(nls,List.of(key));
                    } catch (RuntimeException error) {
                        MAIN.post(() -> accepted.accept(false));
                    }
                });
    }

    static void dismissAll(List<String> keys) {
        if (keys == null || keys.isEmpty()) return;
        List<String> snapshot = new ArrayList<>(keys);
        NotificationListenerService nls = listenerRef.get();
        if (nls == null) return;
        NOTI_IO.execute(
                () -> {
                    List<String> accepted = new ArrayList<>();
                    for (String k : snapshot) {
                        if (k == null || k.isEmpty()) continue;
                        try {
                            nls.cancelNotification(k);
                            accepted.add(k);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    if (!accepted.isEmpty()) reconcileDismissed(nls,accepted);
                });
    }

    private static void reconcileDismissed(NotificationListenerService nls, List<String> keys) {
        Set<String> requested = Set.copyOf(keys);
        MAIN.postDelayed(() -> NOTI_IO.execute(() -> {
            NotificationCollection.Read read = collection.beginRead();
            try {
                StatusBarNotification[] active = nls.getActiveNotifications(requested.toArray(new String[0]));
                if (active == null) { collection.endRead(read); return; }
                Map<String, NotiItem> stillActive = new LinkedHashMap<>();
                for (StatusBarNotification sbn : active) if (sbn != null && requested.contains(sbn.getKey())) {
                    NotiItem item = buildItemSafely(resolveHostContext(nls), sbn);
                    if (item != null) stillActive.put(sbn.getKey(), item);
                }
                MAIN.post(() -> {
                    if (listenerRef.get() == nls) {
                        collection.reconcile(read, stillActive, requested);
                        scheduleNotify(0L);
                    } else collection.endRead(read);
                });
            } catch (RuntimeException | LinkageError ignored) {
                collection.endRead(read);
            }
        }), 600L);
    }

    static void fireDismissCapability(Context ctx, PendingIntent pi, Consumer<Boolean> accepted) {
        // These capabilities come only from the verified SystemUI snapshot channel.
        if (pi == null || !pi.isBroadcast() || !"com.android.systemui".equals(pi.getCreatorPackage())) {
            accepted.accept(false);
            return;
        }
        accepted.accept(sendPendingIntentDirect(ctx,pi));
    }

    static void firePendingIntent(Context ctx, PendingIntent pi, boolean ignoreBouncer) {
        firePendingIntent(ctx, pi, ignoreBouncer, accepted -> {});
    }

    static void fireNotificationAction(Context ctx, NotiAction action, PendingIntent target,
            Consumer<Boolean> accepted) {
        if (ctx == null || target == null || action == null) { accepted.accept(false); return; }
        // Match SystemUI's action policy: authentication-required actions and
        // activity launches still use keyguard. A visible, permitted broadcast
        // action such as Mark as read does not need an unlock round trip.
        if (action.authenticationRequired || target.isActivity()) {
            firePendingIntent(ctx, target, false, accepted);
        } else {
            accepted.accept(sendPendingIntentDirect(ctx, target));
        }
    }

    private static void firePendingIntent(Context ctx, PendingIntent pi, boolean ignoreBouncer,
            Consumer<Boolean> accepted) {
        if (ctx == null || pi == null) { accepted.accept(false); return; }
        try {
            KeyguardManager km = ctx.getSystemService(KeyguardManager.class);
            if (km == null) { accepted.accept(false); return; }
            if (km.isDeviceLocked()) {
                if (ctx instanceof android.app.Activity act) {
                    km.requestDismissKeyguard(act, new KeyguardManager.KeyguardDismissCallback() {
                        @Override
                        public void onDismissSucceeded() {
                            accepted.accept(Boolean.FALSE.equals(deviceLocked(ctx))
                                    && sendPendingIntentDirect(ctx, pi));
                        }
                        @Override public void onDismissCancelled() { accepted.accept(false); }
                        @Override public void onDismissError() { accepted.accept(false); }
                    });
                } else {
                    android.content.Intent fill = new android.content.Intent();
                    fill.putExtra("dismissIfInsecure", true);
                    Reflect.call(km, "semSetPendingIntentAfterUnlock", pi, fill);
                    // This only queues a request. Do not claim that it was delivered.
                    accepted.accept(false);
                }
                return;
            }
            accepted.accept(sendPendingIntentDirect(ctx, pi));
        } catch (Throwable ignored) {
            // Authentication failures must never fall back to an immediate send.
            accepted.accept(false);
        }
    }

    private static boolean sendPendingIntentDirect(Context ctx, PendingIntent pi) {
        try {
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS);
            pi.send(ctx, 0, null, null, null, null, opts.toBundle());
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    static ArrayList<Bundle> toSnapshotBundles(
            List<NotiItem> items, Map<String, PendingIntent> dismissIntents) {
        ArrayList<Bundle> out = new ArrayList<>();
        if (items == null || items.isEmpty()) return out;
        int limit = Math.min(20, items.size());
        for (int i = 0; i < limit; i++) {
            NotiItem item = applySystemPrivacy(items.get(i));
            if (item == null) continue;
            Bundle b = new Bundle();
            b.putInt("pv", 1);
            b.putInt("ui", item.userId);
            b.putBoolean("rd", item.redacted);
            b.putString("k", item.key);
            b.putString("p", item.packageName);
            b.putString("al", item.appLabel);
            b.putLong("pt", item.postTime);
            b.putLong("wm", item.whenMs);
            b.putBoolean("sw", item.showWhen);
            b.putBoolean("uc", item.usesChronometer);
            b.putBoolean("cd", item.chronometerCountDown);
            b.putString("ti", item.title);
            b.putString("tx", item.text);
            b.putString("st", item.subText);
            b.putInt("mc", item.messageCount);
            b.putBoolean("og", item.ongoing);
            b.putBoolean("cl", item.clearable);
            b.putInt("pr", item.progress);
            b.putInt("pm", item.progressMax);
            b.putBoolean("pi", item.progressIndeterminate);
            b.putBoolean("hp", item.hasProgress);
            b.putBoolean("lv", item.isLive);
            b.putBoolean("sn", item.isSensitive);
            b.putInt("ac", item.accentColor);
            if (!item.redacted && item.smallIcon != null && item.smallIcon.getType() == Icon.TYPE_RESOURCE) {
                b.putParcelable("si", item.smallIcon);
            }
            if (item.contentIntent != null) b.putParcelable("ci", item.contentIntent);
            if (!item.redacted && dismissIntents != null) {
                PendingIntent di = dismissIntents.get(item.key);
                if (di != null) b.putParcelable("di", di);
            }
            if (!item.actions.isEmpty()) {
                int actCap = Math.min(3, item.actions.size());
                ArrayList<String> titles = new ArrayList<>(actCap);
                ArrayList<PendingIntent> intents = new ArrayList<>(actCap);
                boolean[] reply = new boolean[actCap];
                boolean[] authentication = new boolean[actCap];
                for (int a = 0; a < actCap; a++) {
                    NotiAction act = item.actions.get(a);
                    titles.add(act.title);
                    intents.add(act.intent);
                    reply[a] = act.isReply;
                    authentication[a] = act.authenticationRequired;
                }
                b.putStringArrayList("at", titles);
                b.putParcelableArrayList("ap", intents);
                b.putBooleanArray("ar", reply);
                b.putBooleanArray("aa", authentication);
            }
            if (!item.messageLines.isEmpty()) {
                b.putStringArrayList("ml", new ArrayList<>(item.messageLines));
            }
            out.add(b);
        }
        return out;
    }

    static List<NotiItem> fromSnapshotBundles(
            List<Bundle> bundles, Map<String, PendingIntent> outDismissIntents) {
        return parseSnapshotBundles(bundles, outDismissIntents, false);
    }

    /** Only for a fresh response from the verified SystemUI-created snapshot capability. */
    static List<NotiItem> fromFreshSnapshotBundles(
            List<Bundle> bundles, Map<String, PendingIntent> outDismissIntents) {
        return parseSnapshotBundles(bundles, outDismissIntents, true);
    }

    private static List<NotiItem> parseSnapshotBundles(
            List<Bundle> bundles, Map<String, PendingIntent> outDismissIntents, boolean fresh) {
        List<NotiItem> out = new ArrayList<>();
        if (bundles == null || bundles.isEmpty()) {
            if (outDismissIntents != null) outDismissIntents.clear();
            return out;
        }
        for (Bundle b : bundles.subList(0, Math.min(20, bundles.size()))) {
            if (b == null || b.getInt("pv", 0) != 1) continue;
            String key = b.getString("k", "");
            String pkg = b.getString("p", "");
            if (key == null || key.isEmpty() || pkg == null || pkg.isEmpty()
                    || b.getInt("ui", -10000) < -1) continue;
            PendingIntent ci = b.getParcelable("ci", PendingIntent.class);
            PendingIntent di = b.getParcelable("di", PendingIntent.class);
            if (outDismissIntents != null && !key.isEmpty() && di != null) {
                outDismissIntents.put(key, di);
            }
            ArrayList<String> titles = b.getStringArrayList("at");
            ArrayList<PendingIntent> intents =
                    b.getParcelableArrayList("ap", PendingIntent.class);
            boolean[] replies = b.getBooleanArray("ar");
            boolean[] authentication = b.getBooleanArray("aa");
            List<NotiAction> actions = Collections.emptyList();
            if (titles != null && !titles.isEmpty()) {
                List<NotiAction> parsed = new ArrayList<>(titles.size());
                for (int i = 0; i < Math.min(3, titles.size()); i++) {
                    PendingIntent ai =
                            intents != null && i < intents.size() ? intents.get(i) : null;
                    boolean rep = replies != null && i < replies.length && replies[i];
                    boolean auth = authentication == null || i >= authentication.length || authentication[i];
                    parsed.add(new NotiAction(titles.get(i), null, ai, rep, auth));
                }
                actions = parsed;
            }
            ArrayList<String> msgLines = b.getStringArrayList("ml");
            if (msgLines != null && msgLines.size() > 3) {
                msgLines = new ArrayList<>(msgLines.subList(0, 3));
            }
            out.add(
                    new NotiItem(
                            key,
                            pkg,
                            b.getString("al", ""),
                            b.getLong("pt", 0L),
                            b.getLong("wm", 0L),
                            b.getBoolean("sw", false),
                            b.getBoolean("uc", false),
                            b.getBoolean("cd", false),
                            b.getString("ti", ""),
                            b.getString("tx", ""),
                            b.getString("st", ""),
                            b.getInt("mc", 0),
                            b.getBoolean("og", false),
                            b.getBoolean("cl", false),
                            b.getInt("pr", 0),
                            b.getInt("pm", 0),
                            b.getBoolean("pi", false),
                            b.getBoolean("hp", false),
                            b.getBoolean("lv", false),
                            b.getBoolean("sn", false),
                            b.getInt("ac", 0),
                            b.getBoolean("rd", true) ? null : b.getParcelable("si", Icon.class),
                            null,
                            ci,
                            actions,
                            null,
                            msgLines,
                            null,
                            null,
                            b.getInt("ui", -10000),
                            b.getBoolean("rd", true)));
        }
        List<NotiItem> safe;
        if (fresh) {
            safe = new ArrayList<>(out.size());
            for (NotiItem item : out) safe.add(item.redacted ? redactedItem(item) : item);
        } else {
            safe = privacyFilteredItems(resolveHostContext(null), out);
        }
        if (outDismissIntents != null) {
            List<String> allowedDismissKeys = new ArrayList<>();
            for (NotiItem item : safe) {
                if (!item.redacted && item.clearable) allowedDismissKeys.add(item.key);
            }
            // Also discard intents for profiles/items omitted entirely by the privacy filter.
            outDismissIntents.keySet().retainAll(allowedDismissKeys);
        }
        return safe;
    }

    static List<NotiItem> samplePreviewItems(Context ctx) {
        long now = System.currentTimeMillis();
        Icon bell =
                Icon.createWithBitmap(DiyNowBarIcons.drawSymbolGlyph("bell", 64, Color.WHITE));
        Icon bolt =
                Icon.createWithBitmap(DiyNowBarIcons.drawSymbolGlyph("bolt", 64, Color.WHITE));
        Icon cal =
                Icon.createWithBitmap(DiyNowBarIcons.drawSymbolGlyph("calendar", 64, Color.WHITE));

        List<NotiAction> chatActions =
                List.of(
                        new NotiAction("Mark read", null, null, false),
                        new NotiAction("Reply", null, null, true));
        List<NotiAction> deliveryActions =
                List.of(new NotiAction("Call driver", null, null, false));
        List<NotiAction> calActions =
                List.of(new NotiAction("Snooze 5m", null, null, false));

        List<NotiItem> samples = new ArrayList<>(3);
        samples.add(
                new NotiItem(
                        "preview:uber",
                        "com.ubercab.eats",
                        "Uber Eats",
                        now - 40_000L,
                        now - 40_000L,
                        true,
                        false,
                        false,
                        "Order arriving soon",
                        "Driver is 4 min away \u00B7 On the way",
                        "ETA 18:40",
                        0,
                        true,
                        false,
                        72,
                        100,
                        false,
                        true,
                        true,
                        false,
                        0xFF10B981,
                        bolt,
                        null,
                        null,
                        deliveryActions,
                        null));
        samples.add(
                new NotiItem(
                        "preview:wa",
                        "com.whatsapp",
                        "WhatsApp",
                        now - 125_000L,
                        now - 125_000L,
                        true,
                        false,
                        false,
                        "Alex",
                        "Are we still on for 7? I brought the charger",
                        "3 messages",
                        3,
                        false,
                        true,
                        0,
                        0,
                        false,
                        false,
                        false,
                        true,
                        0xFF25D366,
                        bell,
                        null,
                        null,
                        chatActions,
                        null,
                        List.of(
                                "Hey! Just landed",
                                "Picking up my bags now",
                                "Are we still on for 7? I brought the charger"),
                        null,
                        null));
        samples.add(
                new NotiItem(
                        "preview:cal",
                        "com.samsung.android.calendar",
                        "Calendar",
                        now - 15_000L,
                        now - 15_000L,
                        true,
                        false,
                        false,
                        "Team Design Sync",
                        "Starts in 10 min \u00B7 Studio Room",
                        "",
                        0,
                        false,
                        true,
                        0,
                        0,
                        false,
                        false,
                        false,
                        false,
                        0xFF3B82F6,
                        cal,
                        null,
                        null,
                        calActions,
                        null));
        return samples;
    }
}
