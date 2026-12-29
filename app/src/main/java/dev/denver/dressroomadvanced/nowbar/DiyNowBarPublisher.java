package dev.denver.dressroomadvanced;

import android.app.ActivityManager;
import android.app.Notification;
import android.graphics.Bitmap;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.View;
import android.widget.RemoteViews;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Publishes active DIY Now Bar cards into Samsung's FaceWidgetNotificationControllerWrapper
 * inside SystemUI and handles zero-unlock lockscreen/AOD quick actions in-process.
 */
final class DiyNowBarPublisher {
    static final String SNAPSHOT_REPLY = "noti_snapshot_reply";
    private static final String ACTION_INTERNAL =
            "dev.denver.dressroomadvanced.internal.DIY_NOWBAR_ACTION";
    private static final String EXTRA_CARD_ID = "card_id";
    private static final String EXTRA_OP = "op";
    private static final String EXTRA_INDEX = "index";
    private static final long LIVE_TICK_MS = 30_000L;

    /** Runtime resource IDs resolved from the module APK (no compile-time R.java needed). */
    private static final class DiyRes {
        final int layoutChrono;
        final int layoutExpand;
        final int idChrono;
        final int idExpandIcon;
        final int idExpandTitle;
        final int idExpandSubtitle;
        final int idExpandBadge;
        final int idExpandEditBtn;
        final int idExpandChrono;
        final int idExpandBody;
        final int idExpandProgressGroup;
        final int idExpandProgressLabel;
        final int idExpandProgressValue;
        final int idExpandProgress;
        final int idStatsGrid;
        final int idStatsRow2;
        final int idCheckGroup;
        final int idLaunchRow;
        final int idActionRow;
        final int[] statTileIds = new int[4];
        final int[] statLabelIds = new int[4];
        final int[] statValueIds = new int[4];
        final int[] checkRowIds = new int[DiyNowBarCard.MAX_CHECKLIST];
        final int[] checkIconIds = new int[DiyNowBarCard.MAX_CHECKLIST];
        final int[] checkTextIds = new int[DiyNowBarCard.MAX_CHECKLIST];
        final int[] launchTileIds = new int[DiyNowBarCard.MAX_SHORTCUTS];
        final int[] launchIconIds = new int[DiyNowBarCard.MAX_SHORTCUTS];
        final int[] launchLabelIds = new int[DiyNowBarCard.MAX_SHORTCUTS];
        final int[] btnIds = new int[3];

        private DiyRes(Resources r) {
            layoutChrono = layout(r, "diy_nowbar_chrono");
            layoutExpand = layout(r, "diy_nowbar_expand");
            idChrono = id(r, "diy_chrono");
            idExpandIcon = id(r, "diy_expand_icon");
            idExpandTitle = id(r, "diy_expand_title");
            idExpandSubtitle = id(r, "diy_expand_subtitle");
            idExpandBadge = id(r, "diy_expand_badge");
            idExpandEditBtn = id(r, "diy_expand_edit_btn");
            idExpandChrono = id(r, "diy_expand_chrono");
            idExpandBody = id(r, "diy_expand_body");
            idExpandProgressGroup = id(r, "diy_expand_progress_group");
            idExpandProgressLabel = id(r, "diy_expand_progress_label");
            idExpandProgressValue = id(r, "diy_expand_progress_value");
            idExpandProgress = id(r, "diy_expand_progress");
            idStatsGrid = id(r, "diy_stats_grid");
            idStatsRow2 = id(r, "diy_stats_row_2");
            idCheckGroup = id(r, "diy_check_group");
            idLaunchRow = id(r, "diy_launch_row");
            idActionRow = id(r, "diy_action_row");
            for (int i = 0; i < 4; i++) {
                statTileIds[i] = id(r, "diy_stat_" + i);
                statLabelIds[i] = id(r, "diy_stat_" + i + "_label");
                statValueIds[i] = id(r, "diy_stat_" + i + "_value");
            }
            for (int i = 0; i < DiyNowBarCard.MAX_CHECKLIST; i++) {
                checkRowIds[i] = id(r, "diy_check_row_" + i);
                checkIconIds[i] = id(r, "diy_check_icon_" + i);
                checkTextIds[i] = id(r, "diy_check_text_" + i);
            }
            for (int i = 0; i < DiyNowBarCard.MAX_SHORTCUTS; i++) {
                launchTileIds[i] = id(r, "diy_launch_" + i);
                launchIconIds[i] = id(r, "diy_launch_icon_" + i);
                launchLabelIds[i] = id(r, "diy_launch_label_" + i);
            }
            for (int i = 0; i < 3; i++) {
                btnIds[i] = id(r, "diy_btn_" + i);
            }
        }

        private static int layout(Resources r, String name) {
            return r.getIdentifier(name, "layout", DiyNowBarCard.PACKAGE_ID);
        }

        private static int id(Resources r, String name) {
            return r.getIdentifier(name, "id", DiyNowBarCard.PACKAGE_ID);
        }

        boolean valid() {
            return layoutExpand != 0 && layoutChrono != 0 && idExpandTitle != 0;
        }
    }

    private static DiyRes cachedRes;

    private static DiyRes resolveRes(Context ctx) {
        if (cachedRes != null && cachedRes.valid()) return cachedRes;
        try {
            Context modCtx =
                    ctx.createPackageContext(
                            DiyNowBarCard.PACKAGE_ID, Context.CONTEXT_IGNORE_SECURITY);
            DiyRes r = new DiyRes(modCtx.getResources());
            if (r.valid()) cachedRes = r;
            return r;
        } catch (Throwable error) {
            android.util.Log.w(DressroomModule.TAG, "Could not resolve DIY Now Bar resources", error);
            return null;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService SYNC_IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "Dressroom-nowbar-pub");
                        t.setDaemon(true);
                        return t;
                    });
    private static final Map<String, Object> publishedItems = new LinkedHashMap<>();
    private static final Map<String, String> publishedSignatures = new LinkedHashMap<>();

    private static WeakReference<Object> hostRef = new WeakReference<>(null);
    private static Context appContext;
    private static ClassLoader hostLoader;
    private static boolean receiversBound;
    private static boolean torchOn;
    private static volatile boolean needsPeriodicTick;
    private static volatile boolean hasStatsCard;
    private static volatile boolean hasNotificationCard;
    private static volatile boolean notiListenerBound;
    private static volatile boolean storeLoaded;
    private static List<DiyNowBarCard> cachedCards = Collections.emptyList();
    private static DiyNowBarLabs cachedLabs = new DiyNowBarLabs();

    private static final long SCREEN_ON_SYNC_DELAY_MS = 750L;

    private static final Runnable liveTick =
            new Runnable() {
                @Override
                public void run() {
                    if (!needsPeriodicTick || appContext == null) return;
                    PowerManager pm = appContext.getSystemService(PowerManager.class);
                    if (pm != null && pm.isInteractive()) {
                        scheduleSync(false, false);
                        MAIN.postDelayed(this, LIVE_TICK_MS);
                    }
                }
            };

    private static final Runnable batterySyncRunnable = () -> scheduleSync(false, false);

    private DiyNowBarPublisher() {}

    static synchronized List<Object> activeItems() {
        return new ArrayList<>(publishedItems.values());
    }

    static synchronized void resetHost() {
        publishedItems.clear();
        publishedSignatures.clear();
        storeLoaded = false;
    }

    static void sync(Object host, Context context, ClassLoader loader) {
        if (host == null || context == null || loader == null) return;
        synchronized (DiyNowBarPublisher.class) {
            hostRef = new WeakReference<>(host);
            appContext = resolveHostProcessContext(context);
            DiyNowBarNotifications.setHostContext(appContext);
            hostLoader = loader;
            ensureReceivers(appContext);
        }
        scheduleSync(false, true);
    }

    private static final Object SYNC_LOCK = new Object();
    private static boolean syncRunning, syncDirty, syncForce, syncReload;

    private static void scheduleSync(boolean force, boolean reloadStore) {
        synchronized (SYNC_LOCK) {
            syncDirty = true;
            syncForce |= force;
            syncReload |= reloadStore;
            if (syncRunning) return;
            syncRunning = true;
        }
        SYNC_IO.execute(() -> {
            // One in-flight build plus one latest-state request, even when several
            // downloads post progress faster than RemoteViews can be constructed.
            while (true) {
                boolean nextForce, nextReload;
                synchronized (SYNC_LOCK) {
                    if (!syncDirty) { syncRunning = false; return; }
                    nextForce = syncForce;
                    nextReload = syncReload;
                    syncDirty = syncForce = syncReload = false;
                }
                syncInternal(nextForce, nextReload);
            }
        });
    }

    /**
     * initPlugin passes AOD's pluginContext (com.samsung.android.app.aodservice), but this code
     * runs inside com.android.systemui. Registering our internal BroadcastReceiver and creating
     * broadcast PendingIntents on the host process Application guarantees broadcasts route back
     * to our live in-process receiver.
     */
    private static Context resolveHostProcessContext(Context fallback) {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method curApp = at.getMethod("currentApplication");
            Object app = curApp.invoke(null);
            if (app instanceof Context ctx) return ctx;
        } catch (Throwable ignored) {
        }
        try {
            return fallback.createPackageContext(
                    "com.android.systemui", Context.CONTEXT_IGNORE_SECURITY);
        } catch (Throwable ignored) {
        }
        Context appCtx = fallback.getApplicationContext();
        return appCtx != null ? appCtx : fallback;
    }

    private static void ensureReceivers(Context ctx) {
        if (receiversBound) return;
        receiversBound = true;
        android.util.Log.i(
                DressroomModule.TAG,
                "DIY Now Bar action receiver bound on " + ctx.getPackageName());
        ctx.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        handleActionIntent(c, intent);
                    }
                },
                new IntentFilter(ACTION_INTERNAL),
                Context.RECEIVER_NOT_EXPORTED);

        IntentFilter sysFilter = new IntentFilter();
        sysFilter.addAction(Intent.ACTION_SCREEN_OFF);
        sysFilter.addAction(Intent.ACTION_SCREEN_ON);
        sysFilter.addAction(Intent.ACTION_BATTERY_CHANGED);
        ctx.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        String action = intent == null ? "" : intent.getAction();
                        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                            MAIN.removeCallbacks(liveTick);
                            MAIN.removeCallbacks(batterySyncRunnable);
                        } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                            DiyNowBarTelemetry.invalidateNetwork();
                            if (needsPeriodicTick) {
                                MAIN.removeCallbacks(liveTick);
                                MAIN.postDelayed(liveTick, SCREEN_ON_SYNC_DELAY_MS);
                            }
                        } else if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                            DiyNowBarTelemetry.updateBatteryFromIntent(intent);
                            if (hasStatsCard) {
                                PowerManager pm = c.getSystemService(PowerManager.class);
                                if (pm == null || pm.isInteractive()) {
                                    MAIN.removeCallbacks(batterySyncRunnable);
                                    MAIN.postDelayed(batterySyncRunnable, 2000L);
                                }
                            }
                        }
                    }
                },
                sysFilter,
                Context.RECEIVER_NOT_EXPORTED);
    }

    private static void handleActionIntent(Context context, Intent intent) {
        if (intent == null) return;
        String op = intent.getStringExtra(EXTRA_OP);
        String cardId = intent.getStringExtra(EXTRA_CARD_ID);
        int index = intent.getIntExtra(EXTRA_INDEX, -1);
        if ("noti_snapshot".equals(op)) {
            android.os.ResultReceiver reply = intent.getParcelableExtra(SNAPSHOT_REPLY, android.os.ResultReceiver.class);
            if (reply == null) return;
            DiyNowBarCard definition = null;
            synchronized (DiyNowBarPublisher.class) {
                for (DiyNowBarCard candidate : cachedCards) {
                    if (candidate.id.equals(cardId) && candidate.enabled
                            && candidate.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
                        definition = candidate.copy();
                        break;
                    }
                }
            }
            if (definition == null) { reply.send(-1, Bundle.EMPTY); return; }
            DiyNowBarNotifications.enableExternalSnapshotUpdates();
            List<DiyNowBarNotifications.NotiItem> items = DiyNowBarNotifications.queryForCard(
                    definition.notiFilterMode, definition.notiPackages,
                    definition.notiIncludeOngoing, definition.notiMaxItems);
            boolean masked = DiyNowBarNotifications.shouldMaskSensitive(
                    context, definition.hideOnLock, definition.notiMaskSensitive);
            if (masked) items = DiyNowBarNotifications.redactSnapshotItems(items);
            Map<String, PendingIntent> dismiss = new LinkedHashMap<>();
            for (int i = 0; i < items.size(); i++) {
                DiyNowBarNotifications.NotiItem item = items.get(i);
                if (item.clearable && !item.redacted) dismiss.put(item.key,
                        internalBroadcastPi(context, cardId, "noti_clear_top", i, 600 + i, item.key));
            }
            Bundle result = new Bundle();
            result.putParcelableArrayList(DiyFullscreenCardActivity.EXTRA_NOTI_SNAPSHOT,
                    DiyNowBarNotifications.toSnapshotBundles(items, dismiss));
            result.putBoolean(DiyFullscreenCardActivity.EXTRA_NOTI_MASKED, masked);
            reply.send(0, result);
            return;
        }
        if ("flashlight".equals(op)) {
            toggleFlashlight(context);
            return;
        }
        if ("noti_clear_top".equals(op)) {
            String key = intent.getStringExtra("command");
            DiyNowBarNotifications.dismiss(key);
            return;
        }
        if ("noti_clear_all".equals(op)) {
            ArrayList<String> keys = intent.getStringArrayListExtra("noti_keys");
            DiyNowBarNotifications.dismissAll(keys);
            return;
        }
        if (op != null && op.startsWith("root_")) {
            String cmd = intent.getStringExtra("command");
            SYNC_IO.execute(() -> handleRootAction(context, op, cmd));
            return;
        }
        if (cardId != null && !cardId.isEmpty() && op != null && !op.isEmpty()) {
            SYNC_IO.execute(
                    () -> {
                        boolean changed = DiyNowBarStore.mutate(context, cardId, op, index);
                        if (changed) syncInternal(true, true);
                    });
        }
    }

    private static void handleRootAction(Context ctx, String op, String command) {
        if (ctx == null || op == null) return;
        switch (op) {
            case "root_shell" -> DiyNowBarStore.executeRootControl(ctx, "shell", true, command);
            case "root_wifi" ->
                    DiyNowBarStore.executeRootControl(ctx, "wifi", !isWifiEnabled(ctx), null);
            case "root_data" ->
                    DiyNowBarStore.executeRootControl(ctx, "data", !isMobileDataEnabled(ctx), null);
            case "root_bt" ->
                    DiyNowBarStore.executeRootControl(
                            ctx, "bluetooth", !isBluetoothEnabled(ctx), null);
            case "root_power_saver" ->
                    DiyNowBarStore.executeRootControl(
                            ctx, "power_saver", !isPowerSaverEnabled(ctx), null);
            case "root_refresh_rate" ->
                    DiyNowBarStore.executeRootControl(
                            ctx, "refresh_rate", !isHighRefreshRate(ctx), null);
            default -> {}
        }
    }

    private static boolean isWifiEnabled(Context ctx) {
        try {
            WifiManager wm = ctx.getSystemService(WifiManager.class);
            if (wm != null) return wm.isWifiEnabled();
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isMobileDataEnabled(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), "mobile_data", 1) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isBluetoothEnabled(Context ctx) {
        try {
            BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter != null) return adapter.isEnabled();
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isPowerSaverEnabled(Context ctx) {
        try {
            PowerManager pm = ctx.getSystemService(PowerManager.class);
            if (pm != null) return pm.isPowerSaveMode();
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isHighRefreshRate(Context ctx) {
        try {
            DisplayManager dm = ctx.getSystemService(DisplayManager.class);
            if (dm != null) {
                Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
                if (d != null) return d.getRefreshRate() >= 90f;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static void toggleFlashlight(Context context) {
        try {
            CameraManager cm = context.getSystemService(CameraManager.class);
            if (cm == null) return;
            for (String cameraId : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(cameraId);
                Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash)
                        && (facing == null || facing == CameraCharacteristics.LENS_FACING_BACK)) {
                    torchOn = !torchOn;
                    cm.setTorchMode(cameraId, torchOn);
                    return;
                }
            }
        } catch (Throwable error) {
            android.util.Log.w(DressroomModule.TAG, "Torch toggle unavailable", error);
        }
    }

    private static void syncInternal(boolean force, boolean reloadStore) {
        final Object host;
        final Context ctx;
        final ClassLoader loader;
        synchronized (DiyNowBarPublisher.class) {
            host = hostRef.get();
            ctx = appContext;
            loader = hostLoader;
        }
        if (host == null || ctx == null || loader == null) return;
        try {
            List<DiyNowBarCard> allCards;
            DiyNowBarLabs labs;
            synchronized (DiyNowBarPublisher.class) {
                if (reloadStore || !storeLoaded) {
                    cachedCards = DiyNowBarStore.read(ctx);
                    cachedLabs = DiyNowBarStore.readLabs(ctx);
                    storeLoaded = true;
                }
                allCards = new ArrayList<>(cachedCards);
                labs = cachedLabs;
            }

            boolean rootEnabled = labs != null && labs.rootFeaturesEnabled;
            DiyNowBarNotifications.updateHidePolicy(allCards);
            List<DiyNowBarCard> active = new ArrayList<>();
            boolean wantsTick = false;
            boolean statsPresent = false;
            boolean notiPresent = false;
            int combinedStatsMask = 0;
            boolean rootTemplateUsed = false;
            long now = System.currentTimeMillis();
            for (DiyNowBarCard card : allCards) {
                if (card == null || !card.enabled) continue;
                card.sanitize();
                active.add(card);
                if (card.type == DiyNowBarCard.TYPE_STATS) {
                    wantsTick = true;
                    statsPresent = true;
                    combinedStatsMask |= card.statsMask;
                    if (DiyNowBarCard.templateUsesRootTokens(card.statsFormat)
                            || DiyNowBarCard.templateUsesRootTokens(card.subtitle)) {
                        rootTemplateUsed = true;
                    }
                } else if (card.type == DiyNowBarCard.TYPE_TIMER
                        && card.timerMode == DiyNowBarCard.TIMER_COUNTDOWN
                        && !card.useLiveChronometer(now)) {
                    wantsTick = true;
                } else if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
                    notiPresent = true;
                }
            }
            needsPeriodicTick = wantsTick;
            hasStatsCard = statsPresent;
            boolean notificationActivated = notiPresent && !hasNotificationCard;
            hasNotificationCard = notiPresent;
            final boolean checkNotificationPrivacy = notiPresent;
            final long privacyGeneration = checkNotificationPrivacy
                    ? DiyNowBarNotifications.privacyGeneration() : 0L;
            if (notiPresent && !notiListenerBound) {
                notiListenerBound = true;
                DiyNowBarNotifications.addListener(() -> scheduleSync(false, false));
            } else if (notificationActivated) {
                DiyNowBarNotifications.syncFromSystem();
            }
            MAIN.removeCallbacks(liveTick);
            if (wantsTick) MAIN.postDelayed(liveTick, LIVE_TICK_MS);

            int requestMask =
                    rootTemplateUsed
                            ? (combinedStatsMask | DiyNowBarCard.STAT_ROOT_ALL)
                            : combinedStatsMask;
            StatsSnapshot stats =
                    statsPresent
                            ? DiyNowBarTelemetry.collect(ctx, requestMask, rootEnabled)
                            : null;
            Class<?> itemClass =
                    Class.forName(
                            "com.android.systemui.plugins.keyguardstatusview.NowBarItem",
                            false,
                            loader);

            Map<String, String> snapshotSigs;
            Set<String> existingIds;
            synchronized (DiyNowBarPublisher.class) {
                snapshotSigs = new LinkedHashMap<>(publishedSignatures);
                existingIds = new LinkedHashSet<>(publishedItems.keySet());
            }

            Set<String> keepIds = new LinkedHashSet<>();
            List<Object[]> updates = new ArrayList<>();
            for (DiyNowBarCard card : active) {
                List<DiyNowBarNotifications.NotiItem> notiItems = null;
                boolean notiMasked = false;
                if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
                    notiItems =
                            DiyNowBarNotifications.queryForCard(
                                    card.notiFilterMode,
                                    card.notiPackages,
                                    card.notiIncludeOngoing,
                                    card.notiMaxItems);
                    if (notiItems.isEmpty() && card.notiAutoHideEmpty) {
                        continue;
                    }
                    notiMasked =
                            DiyNowBarNotifications.shouldMaskSensitive(
                                    ctx, card.hideOnLock, card.notiMaskSensitive);
                }
                keepIds.add(card.id);
                String sig = buildSignature(card, stats, notiItems, notiMasked, now, rootEnabled);
                if (!force && sig.equals(snapshotSigs.get(card.id))) continue;
                Object item =
                        buildNowBarItem(
                                ctx, itemClass, card, stats, notiItems, notiMasked, now, rootEnabled);
                updates.add(new Object[] {card.id, item, sig});
            }

            List<String> stale = new ArrayList<>();
            for (String existingId : existingIds) {
                if (!keepIds.contains(existingId)) stale.add(existingId);
            }

            if (updates.isEmpty() && stale.isEmpty()) return;

            MAIN.post(
                    () -> {
                        if (checkNotificationPrivacy && privacyGeneration
                                != DiyNowBarNotifications.privacyGeneration()) {
                            scheduleSync(true, false);
                            return;
                        }
                        synchronized (DiyNowBarPublisher.class) {
                            if (host != hostRef.get()) return;
                            for (Object[] upd : updates) {
                                String id = (String) upd[0];
                                Object item = upd[1];
                                String sig = (String) upd[2];
                                Object prev = publishedItems.get(id);
                                publishedItems.put(id, item);
                                try {
                                    Reflect.call(host, "updateItem", item);
                                    publishedSignatures.put(id, sig);
                                } catch (ReflectiveOperationException | RuntimeException err) {
                                    if (prev != null) publishedItems.put(id, prev);
                                    else publishedItems.remove(id);
                                    android.util.Log.w(
                                            DressroomModule.TAG,
                                            "DIY Now Bar updateItem failed",
                                            err);
                                }
                            }
                            for (String id : stale) {
                                Object old = publishedItems.remove(id);
                                publishedSignatures.remove(id);
                                if (old != null) {
                                    try {
                                        Reflect.call(host, "removeItem", old);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                    });
        } catch (Throwable error) {
            android.util.Log.w(DressroomModule.TAG, "DIY Now Bar sync unavailable", error);
        }
    }

    private static String resolveDisplayAppName(Context ctx) {
        if (ctx != null) {
            try {
                android.content.pm.PackageManager pm = ctx.getPackageManager();
                if (pm != null) {
                    android.content.pm.ApplicationInfo ai =
                            pm.getApplicationInfo(DiyNowBarCard.PACKAGE_ID, 0);
                    return DiyNowBarCard.normalizeDisplayAppName(pm.getApplicationLabel(ai));
                }
            } catch (Throwable ignored) {
            }
        }
        return DiyNowBarCard.DISPLAY_APP_NAME;
    }

    private static Object buildNowBarItem(
            Context ctx,
            Class<?> itemClass,
            DiyNowBarCard card,
            StatsSnapshot stats,
            List<DiyNowBarNotifications.NotiItem> notiItems,
            boolean notiMasked,
            long now,
            boolean rootEnabled)
            throws ReflectiveOperationException {
        Object item = itemClass.getConstructor().newInstance();
        int userId = android.os.Process.myUid() / 100000;

        DiyNowBarNotifications.NotiItem topNoti =
                card.type == DiyNowBarCard.TYPE_NOTIFICATIONS
                                && notiItems != null
                                && !notiItems.isEmpty()
                        ? notiItems.get(0)
                        : null;
        boolean topMasked =
                topNoti != null && (topNoti.redacted || (notiMasked && card.hideOnLock));

        boolean useNotiSummary =
                card.type == DiyNowBarCard.TYPE_NOTIFICATIONS
                        && (card.notiPillMode == DiyNowBarCard.NOTI_PILL_SUMMARY || topNoti == null);

        String pillTitle =
                card.type == DiyNowBarCard.TYPE_NOTIFICATIONS
                        ? (useNotiSummary
                                ? resolvePillTitle(card, stats, now)
                                : resolveNotiPillTitle(card, notiItems, topNoti, topMasked))
                        : resolvePillTitle(card, stats, now);
        String pillSub =
                card.type == DiyNowBarCard.TYPE_NOTIFICATIONS
                        ? resolveNotiPillSubtitle(
                                ctx, card, notiItems, topNoti, topMasked, useNotiSummary)
                        : resolvePillSubtitle(ctx, card, stats, now);
        int pillAccent =
                !useNotiSummary && topNoti != null && topNoti.isLive
                        ? DiyNowBarCard.normalizeNotificationAccent(
                                topNoti.accentColor, card.accentColor)
                        : card.accentColor;
        Bitmap monochromeIcon = topNoti != null && (!useNotiSummary || topMasked)
                ? NotificationCardIcons.preferred(ctx, topNoti, card.notiIconMode, 128, topMasked)
                : null;
        Icon icon;
        if (monochromeIcon != null) {
            icon = Icon.createWithBitmap(monochromeIcon);
        } else if (topMasked && topNoti != null) {
            Bitmap appIcon = DiyNowBarNotifications.resolveAppChipIconBitmap(ctx, topNoti.packageName, 128);
            icon = appIcon != null ? Icon.createWithBitmap(appIcon) : DiyNowBarIcons.pillIcon(ctx, card);
        } else {
            icon = !useNotiSummary && topNoti != null
                    ? DiyNowBarNotifications.resolvePillIcon(ctx, topNoti, card)
                    : DiyNowBarIcons.pillIcon(ctx, card);
        }

        int liveCount = 0;
        if (notiItems != null) {
            for (DiyNowBarNotifications.NotiItem ni : notiItems) {
                if (ni != null && ni.isLive) liveCount++;
            }
        }
        boolean usesNotiTopIcon = !useNotiSummary && topNoti != null;

        Reflect.call(item, "setNotiID", card.notiKey());
        Reflect.call(item, "setNowBarKey", card.nowBarKey());
        Reflect.call(item, "setNowBarPackage", resolveDisplayAppName(ctx));
        Reflect.call(item, "setNowBarViewStyle", 0); // UNDEFINED -> NowBarOngoingCardView
        Reflect.call(item, "setUserId", userId);
        Reflect.call(item, "setCardIcon", icon);
        Reflect.call(item, "setNowbarIcon", icon);
        Reflect.call(item, "setCardIconBg", usesNotiTopIcon ? Color.TRANSPARENT : pillAccent);
        Reflect.call(item, "setChipBackground", pillAccent);
        Reflect.call(item, "setPrimaryInfo", pillTitle);
        Reflect.call(item, "setNowbarPrimaryInfo", pillTitle);
        Reflect.call(item, "setSecondaryInfo", pillSub);
        Reflect.call(item, "setNowbarSecondaryInfo", pillSub);

        Bundle extra = new Bundle();
        extra.putInt("nowbar_key_screen_type", 3);
        extra.putString("nowbar_key_actual_package_name", DiyNowBarCard.PACKAGE_ID);
        if (card.iconShape == DiyNowBarCard.SHAPE_SQUIRCLE || usesNotiTopIcon) {
            extra.putString("nowbar_key_nowbar_icon_type", "squircle");
        }
        if (monochromeIcon != null || (!usesNotiTopIcon && card.iconType == DiyNowBarCard.ICON_SYMBOL)) {
            extra.putBoolean("nowbar_key_only_small_icon", true);
        } else {
            extra.putBoolean("nowbar_key_only_app_icon", true);
            extra.putParcelable("nowbar_key_app_icon", icon);
        }
        if (card.hideOnLock) {
            extra.putBoolean("nowbar_key_need_to_hide_content", true);
        }
        if (card.effect == DiyNowBarCard.EFFECT_GRADIENT_FILL) {
            extra.putIntArray(
                    "nowbar_key_linear_gradient",
                    new int[] {card.effectColor1, card.effectColor2});
        }
        if (!card.secondaryIcon.isEmpty()) {
            Icon subIcon =
                    Icon.createWithBitmap(
                            DiyNowBarIcons.drawSymbolGlyph(card.secondaryIcon, 40, Color.WHITE));
            extra.putParcelable("nowbar_key_second_info_icon", subIcon);
        }
        if (card.ignoreBouncer) {
            extra.putBoolean("nowbar_key_ignore_bouncer", true);
        }
        boolean useFullscreen = card.fullscreenExpand && card.expandable;
        if (useFullscreen) {
            extra.putBoolean("nowbar_key_has_fullscreen_card", true);
            extra.putBoolean("nowbar_key_need_to_fullview", true);
        }
        extra.putInt(DiyNowBarCard.EXTRA_EFFECT, card.effect);
        extra.putInt(DiyNowBarCard.EXTRA_COLOR_1, card.effectColor1);
        extra.putInt(DiyNowBarCard.EXTRA_COLOR_2, card.effectColor2);
        extra.putInt(DiyNowBarCard.EXTRA_ACCENT, card.accentColor);
        extra.putBoolean(DiyNowBarCard.EXTRA_EXPANDABLE, card.expandable);
        extra.putInt(DiyNowBarCard.EXTRA_ICON_SHAPE, card.iconShape);
        extra.putInt(DiyNowBarCard.EXTRA_ICON_TYPE, card.iconType);
        extra.putString(DiyNowBarCard.EXTRA_ICON_VALUE, card.iconValue);
        extra.putString(DiyNowBarCard.EXTRA_CARD_ID, card.id);
        extra.putInt(DiyNowBarCard.EXTRA_CARD_TYPE, card.type);
        extra.putBoolean(DiyNowBarCard.EXTRA_LIVE_VIEW, card.liveExpandedView);
        extra.putBoolean(DiyNowBarCard.EXTRA_IGNORE_BOUNCER, card.ignoreBouncer);
        extra.putBoolean(DiyNowBarCard.EXTRA_FULLSCREEN, useFullscreen);
        extra.putBoolean(DiyNowBarCard.EXTRA_LOCK_EXPANDED_SWIPE, card.lockExpandedSwipe);
        extra.putInt(DiyNowBarCard.EXTRA_STATS_MASK, card.statsMask);
        extra.putInt(DiyNowBarCard.EXTRA_STATS_PRIMARY, card.statsPrimary);
        extra.putInt(DiyNowBarCard.EXTRA_STATS_REFRESH_SEC, card.statsRefreshSec);
        extra.putInt(DiyNowBarCard.EXTRA_CONTROLS_MASK, card.controlsMask);
        extra.putBoolean(DiyNowBarCard.EXTRA_ROOT_ENABLED, rootEnabled);
        extra.putString(DiyNowBarCard.EXTRA_CARD_TITLE, card.title);
        extra.putString(DiyNowBarCard.EXTRA_CARD_SUBTITLE, card.subtitle);
        if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
            extra.putInt(DiyNowBarCard.EXTRA_NOTI_FILTER_MODE, card.notiFilterMode);
            extra.putStringArrayList(
                    DiyNowBarCard.EXTRA_NOTI_PACKAGES, new ArrayList<>(card.notiPackages));
            extra.putBoolean(DiyNowBarCard.EXTRA_NOTI_INCLUDE_ONGOING, card.notiIncludeOngoing);
            extra.putBoolean(
                    DiyNowBarCard.EXTRA_NOTI_SHOW_REMOTE_VIEWS, card.notiShowRemoteViews);
            extra.putBoolean(DiyNowBarCard.EXTRA_NOTI_MASK_SENSITIVE, card.notiMaskSensitive);
            extra.putInt(DiyNowBarCard.EXTRA_NOTI_MAX_ITEMS, card.notiMaxItems);
            extra.putInt(
                    DiyNowBarCard.EXTRA_NOTI_COUNT, notiItems == null ? 0 : notiItems.size());
            extra.putInt(DiyNowBarCard.EXTRA_NOTI_LIVE_COUNT, liveCount);
            extra.putInt(DiyNowBarCard.EXTRA_NOTI_PILL_BADGE, card.notiPillBadge);
            extra.putBoolean(DiyNowBarCard.EXTRA_NOTI_GROUP_BY_APP, card.notiGroupByApp);
            extra.putBoolean(DiyNowBarCard.EXTRA_NOTI_PILL_MARQUEE, card.notiPillMarquee);
            extra.putInt(DiyNowBarCard.EXTRA_NOTI_ICON_MODE, card.notiIconMode);
        }

        DiyRes res = resolveRes(ctx);

        // Live ticking chronometer for Countdown (<24h), Stopwatch, or live Notification chronometer
        if (card.useLiveChronometer(now) && res != null && res.layoutChrono != 0) {
            long baseElapsed = chronometerBaseElapsed(card, now);
            boolean countDown = card.timerMode == DiyNowBarCard.TIMER_COUNTDOWN;
            RemoteViews chronoRv = new RemoteViews(DiyNowBarCard.PACKAGE_ID, res.layoutChrono);
            chronoRv.setChronometer(res.idChrono, baseElapsed, null, true);
            chronoRv.setChronometerCountDown(res.idChrono, countDown);
            Reflect.call(item, "setChronometerView", chronoRv);
            Reflect.call(item, "setChronometerTag", "diy_chrono");
            if (card.bigChronometer) {
                extra.putInt("nowbar_key_chronometerRemoteViewPosition", 1);
                String primarySub = card.subtitle.isEmpty() ? "" : card.subtitle;
                Reflect.call(item, "setSecondaryInfo", primarySub);
                Reflect.call(item, "setNowbarSecondaryInfo", primarySub);
            } else {
                extra.putInt("nowbar_key_chronometerRemoteViewPosition", 2);
                Reflect.call(item, "setSecondaryInfo", "");
                Reflect.call(item, "setNowbarSecondaryInfo", "");
            }
        } else if (!useNotiSummary
                && topNoti != null
                && !topMasked
                && topNoti.usesChronometer
                && topNoti.whenMs > 0L
                && res != null
                && res.layoutChrono != 0) {
            long baseElapsed = SystemClock.elapsedRealtime() - (now - topNoti.whenMs);
            RemoteViews chronoRv = new RemoteViews(DiyNowBarCard.PACKAGE_ID, res.layoutChrono);
            chronoRv.setChronometer(res.idChrono, baseElapsed, null, true);
            chronoRv.setChronometerCountDown(res.idChrono, topNoti.chronometerCountDown);
            Reflect.call(item, "setChronometerView", chronoRv);
            Reflect.call(item, "setChronometerTag", "diy_chrono");
            extra.putInt("nowbar_key_chronometerRemoteViewPosition", 2);
            Reflect.call(item, "setSecondaryInfo", "");
            Reflect.call(item, "setNowbarSecondaryInfo", "");
        }

        // Right-side Quick Action button on collapsed pill (works even on AOD!)
        Notification.Action quickAction = buildPillQuickAction(ctx, card, topNoti, topMasked, now);
        if (quickAction != null) {
            ArrayList<Notification.Action> actions = new ArrayList<>();
            actions.add(quickAction);
            ArrayList<Integer> bgColors = new ArrayList<>();
            bgColors.add(withAlpha(pillAccent, 0x38));
            Reflect.call(item, "setActions", actions);
            Reflect.call(item, "setActionBgColors", bgColors);
            Reflect.call(item, "setPrimaryActionNum", 0);
        } else {
            Reflect.call(item, "setPrimaryActionNum", -1);
        }

        // Tap PendingIntent (Fullscreen card overlay takes priority when enabled so Samsung's
        // NowBarCardStackChangeListener never NPEs on hasFullscreenCard)
        PendingIntent tapPi;
        if (useFullscreen) {
            tapPi = fullscreenCardPendingIntent(ctx, card, notiItems, notiMasked);
        } else if (topNoti != null
                && (card.tapAction == DiyNowBarCard.ACTION_NONE
                        || card.tapAction == DiyNowBarCard.ACTION_AUTO)
                && topNoti.contentIntent != null) {
            tapPi = topNoti.contentIntent;
        } else {
            tapPi = buildActionPendingIntent(ctx, card, card.tapAction, card.tapActionTarget, 700);
        }
        if (tapPi != null) {
            Reflect.call(item, "setPendingIntent", tapPi);
        }

        // Expanded RemoteViews
        if (card.expandable && res != null && res.layoutExpand != 0) {
            try {
                RemoteViews expandRv = buildExpandedRemoteViews(
                        ctx, res, card, stats, notiItems, notiMasked, now, rootEnabled);
                Reflect.call(item, "setOngoingExpandView", expandRv);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                if (card.type != DiyNowBarCard.TYPE_NOTIFICATIONS) throw failure;
                // An unsupported expanded layout must not drop the pill or its siblings.
                DressroomModule.note("Notification expansion unavailable, using compact card", null);
            }
        }

        Reflect.call(item, "setExtraData", extra);
        return item;
    }

    private static RemoteViews buildExpandedRemoteViews(
            Context ctx,
            DiyRes res,
            DiyNowBarCard card,
            StatsSnapshot stats,
            List<DiyNowBarNotifications.NotiItem> notiItems,
            boolean notiMasked,
            long now,
            boolean rootEnabled) {
        RemoteViews rv = new RemoteViews(DiyNowBarCard.PACKAGE_ID, res.layoutExpand);
        rv.setImageViewBitmap(res.idExpandIcon, DiyNowBarIcons.renderBadgeBitmap(ctx, card, 108));
        if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS && notiItems != null && !notiItems.isEmpty()) {
            Bitmap preferred = NotificationCardIcons.preferred(
                    ctx, notiItems.get(0), card.notiIconMode, 108, notiMasked && card.hideOnLock);
            if (preferred != null) rv.setImageViewBitmap(res.idExpandIcon, preferred);
        }
        rv.setTextViewText(res.idExpandTitle, card.title);

        String sub = resolveExpandedSubtitle(card, stats, notiItems, now);
        rv.setTextViewText(res.idExpandSubtitle, sub);
        rv.setViewVisibility(res.idExpandSubtitle, sub.isEmpty() ? View.GONE : View.VISIBLE);

        String badge = resolveExpandedBadge(card, stats, notiItems, now);
        rv.setTextViewText(res.idExpandBadge, badge);
        rv.setViewVisibility(res.idExpandBadge, badge.isEmpty() ? View.GONE : View.VISIBLE);

        rv.setImageViewBitmap(
                res.idExpandEditBtn, DiyNowBarIcons.drawActionGlyph("edit", 48, Color.WHITE));
        rv.setOnClickPendingIntent(res.idExpandEditBtn, editCardPendingIntent(ctx, card.id));

        // Reset optional sections
        rv.setViewVisibility(res.idExpandChrono, View.GONE);
        rv.setViewVisibility(res.idExpandBody, View.GONE);
        rv.setViewVisibility(res.idExpandProgressGroup, View.GONE);
        rv.setViewVisibility(res.idStatsGrid, View.GONE);
        rv.setViewVisibility(res.idCheckGroup, View.GONE);
        rv.setViewVisibility(res.idLaunchRow, View.GONE);
        rv.setViewVisibility(res.idActionRow, View.GONE);

        switch (card.type) {
            case DiyNowBarCard.TYPE_CUSTOM -> bindCustomExpanded(ctx, res, rv, card);
            case DiyNowBarCard.TYPE_TIMER -> bindTimerExpanded(ctx, res, rv, card, now);
            case DiyNowBarCard.TYPE_GOAL -> bindGoalExpanded(ctx, res, rv, card);
            case DiyNowBarCard.TYPE_STATS -> bindStatsExpanded(res, rv, card, stats, rootEnabled);
            case DiyNowBarCard.TYPE_LAUNCHER -> bindLauncherExpanded(ctx, res, rv, card);
            case DiyNowBarCard.TYPE_CHECKLIST -> bindChecklistExpanded(ctx, res, rv, card);
            case DiyNowBarCard.TYPE_CONTROLS -> bindControlsExpanded(ctx, res, rv, card);
            case DiyNowBarCard.TYPE_NOTIFICATIONS ->
                    bindNotificationsExpanded(ctx, res, rv, card, notiItems, notiMasked);
            default -> bindCustomExpanded(ctx, res, rv, card);
        }
        return rv;
    }

    private static void bindCustomExpanded(
            Context ctx, DiyRes res, RemoteViews rv, DiyNowBarCard card) {
        if (!card.body.isEmpty()) {
            rv.setTextViewText(res.idExpandBody, card.body);
            rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
        }
        if (card.showProgress) {
            rv.setViewVisibility(res.idExpandProgressGroup, View.VISIBLE);
            String label =
                    card.progressLabel.isEmpty()
                            ? ModuleStrings.getOrFallback(
                                    ctx, R.string.nowbar_progress_default, "Progress")
                            : card.progressLabel;
            rv.setTextViewText(res.idExpandProgressLabel, label);
            rv.setTextViewText(res.idExpandProgressValue, card.goalSummary());
            rv.setProgressBar(res.idExpandProgress, 100, card.goalPercent(), false);
        }
        List<BtnSpec> buttons = new ArrayList<>();
        PendingIntent tapPi =
                buildActionPendingIntent(ctx, card, card.tapAction, card.tapActionTarget, 501);
        if (tapPi != null) {
            buttons.add(new BtnSpec(actionLabel(ctx, card.tapAction, card.tapActionTarget), tapPi));
        }
        PendingIntent qaPi =
                card.quickAction != DiyNowBarCard.ACTION_AUTO
                        ? buildActionPendingIntent(
                                ctx, card, card.quickAction, card.quickActionTarget, 502)
                        : null;
        if (qaPi != null) {
            buttons.add(
                    new BtnSpec(actionLabel(ctx, card.quickAction, card.quickActionTarget), qaPi));
        }
        bindButtons(res, rv, buttons);
    }

    private static void bindTimerExpanded(
            Context ctx, DiyRes res, RemoteViews rv, DiyNowBarCard card, long now) {
        if (card.useLiveChronometer(now)) {
            rv.setViewVisibility(res.idExpandChrono, View.VISIBLE);
            rv.setChronometer(
                    res.idExpandChrono,
                    chronometerBaseElapsed(card, now),
                    null,
                    true);
            rv.setChronometerCountDown(
                    res.idExpandChrono, card.timerMode == DiyNowBarCard.TIMER_COUNTDOWN);
        } else {
            String readout =
                    card.timerMode == DiyNowBarCard.TIMER_STOPWATCH
                            ? DiyNowBarCard.formatDuration(card.stopwatchElapsedMs(now))
                            : (card.countdownRemainingMs(now) <= 0L
                                    ? ModuleStrings.getOrFallback(
                                            ctx, R.string.nowbar_timer_completed, "Completed")
                                    : DiyNowBarCard.formatDuration(card.countdownRemainingMs(now)));
            rv.setTextViewText(res.idExpandBody, readout);
            rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
        }
        if (card.timerMode == DiyNowBarCard.TIMER_COUNTDOWN) {
            int pct = card.countdownProgress(now);
            rv.setViewVisibility(res.idExpandProgressGroup, View.VISIBLE);
            rv.setTextViewText(
                    res.idExpandProgressLabel,
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_timer_elapsed, "Elapsed"));
            rv.setTextViewText(res.idExpandProgressValue, pct + "%");
            rv.setProgressBar(res.idExpandProgress, 100, pct, false);
            List<BtnSpec> btns = new ArrayList<>();
            if (card.countdownRemainingMs(now) <= 0L) {
                btns.add(
                        new BtnSpec(
                                "+15m",
                                internalBroadcastPi(
                                        ctx, card.id, DiyNowBarCard.MUTATE_TIMER_TOGGLE, -1, 201)));
            }
            btns.add(
                    new BtnSpec(
                            ModuleStrings.getOrFallback(ctx, R.string.common_restart, "Restart"),
                            internalBroadcastPi(
                                    ctx, card.id, DiyNowBarCard.MUTATE_TIMER_RESET, -1, 202)));
            bindButtons(res, rv, btns);
        } else {
            List<BtnSpec> btns = new ArrayList<>();
            btns.add(
                    new BtnSpec(
                            ModuleStrings.getOrFallback(
                                    ctx,
                                    card.timerRunning ? R.string.common_pause : R.string.common_start,
                                    card.timerRunning ? "Pause" : "Start"),
                            internalBroadcastPi(
                                    ctx, card.id, DiyNowBarCard.MUTATE_TIMER_TOGGLE, -1, 203)));
            btns.add(
                    new BtnSpec(
                            ModuleStrings.getOrFallback(ctx, R.string.common_reset, "Reset"),
                            internalBroadcastPi(
                                    ctx, card.id, DiyNowBarCard.MUTATE_TIMER_RESET, -1, 204)));
            bindButtons(res, rv, btns);
        }
    }

    private static void bindGoalExpanded(
            Context ctx, DiyRes res, RemoteViews rv, DiyNowBarCard card) {
        rv.setViewVisibility(res.idExpandProgressGroup, View.VISIBLE);
        rv.setTextViewText(
                res.idExpandProgressLabel,
                card.unit.isEmpty()
                        ? ModuleStrings.getOrFallback(
                                ctx, R.string.nowbar_progress_default, "Progress")
                        : card.unit);
        rv.setTextViewText(res.idExpandProgressValue, card.goalSummary());
        rv.setProgressBar(res.idExpandProgress, 100, card.goalPercent(), false);

        List<BtnSpec> btns = new ArrayList<>();
        btns.add(
                new BtnSpec(
                        "-" + card.stepValue,
                        internalBroadcastPi(ctx, card.id, DiyNowBarCard.MUTATE_GOAL_DEC, -1, 301)));
        btns.add(
                new BtnSpec(
                        "+" + card.stepValue,
                        internalBroadcastPi(ctx, card.id, DiyNowBarCard.MUTATE_GOAL_INC, -1, 302)));
        btns.add(
                new BtnSpec(
                        ModuleStrings.getOrFallback(ctx, R.string.common_reset, "Reset"),
                        internalBroadcastPi(
                                ctx, card.id, DiyNowBarCard.MUTATE_GOAL_RESET, -1, 303)));
        bindButtons(res, rv, btns);
    }

    private static void bindStatsExpanded(
            DiyRes res, RemoteViews rv, DiyNowBarCard card, StatsSnapshot stats, boolean rootEnabled) {
        if (stats == null) return;
        List<Integer> enabled = DiyNowBarCard.enabledStats(card.statsMask, rootEnabled);
        rv.setViewVisibility(res.idStatsGrid, View.VISIBLE);
        rv.setViewVisibility(
                res.idStatsRow2, enabled.size() > 2 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 4; i++) {
            if (i < enabled.size()) {
                int bit = enabled.get(i);
                rv.setViewVisibility(res.statTileIds[i], View.VISIBLE);
                rv.setTextViewText(res.statLabelIds[i], DiyNowBarCard.statName(appContext, bit));
                rv.setTextViewText(res.statValueIds[i], stats.detail(appContext, bit));
            } else {
                rv.setViewVisibility(res.statTileIds[i], View.INVISIBLE);
            }
        }
    }

    private static void bindLauncherExpanded(
            Context ctx, DiyRes res, RemoteViews rv, DiyNowBarCard card) {
        int shown = 0;
        for (int i = 0; i < DiyNowBarCard.MAX_SHORTCUTS && i < card.shortcuts.size(); i++) {
            DiyNowBarCard.ShortcutSlot slot = card.shortcuts.get(i);
            if (slot.action == DiyNowBarCard.ACTION_NONE) {
                rv.setViewVisibility(res.launchTileIds[i], View.GONE);
                continue;
            }
            PendingIntent pi =
                    buildActionPendingIntent(ctx, card, slot.action, slot.target, 400 + i);
            if (pi == null) {
                rv.setViewVisibility(res.launchTileIds[i], View.GONE);
                continue;
            }
            shown++;
            rv.setViewVisibility(res.launchTileIds[i], View.VISIBLE);
            rv.setImageViewBitmap(
                    res.launchIconIds[i],
                    DiyNowBarIcons.renderShortcutBitmap(ctx, slot, card.accentColor, 84));
            String label =
                    slot.label.isEmpty() ? actionLabel(ctx, slot.action, slot.target) : slot.label;
            rv.setTextViewText(res.launchLabelIds[i], label);
            rv.setOnClickPendingIntent(res.launchTileIds[i], pi);
        }
        rv.setViewVisibility(res.idLaunchRow, shown > 0 ? View.VISIBLE : View.GONE);
        if (!card.body.isEmpty()) {
            rv.setTextViewText(res.idExpandBody, card.body);
            rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
        }
    }

    private static void bindChecklistExpanded(
            Context ctx, DiyRes res, RemoteViews rv, DiyNowBarCard card) {
        if (card.checklist.isEmpty()) {
            rv.setTextViewText(
                    res.idExpandBody,
                    ModuleStrings.getOrFallback(
                            ctx,
                            R.string.nowbar_checklist_empty_studio,
                            "Add checklist items in DIY Now Bar Studio."));
            rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
            return;
        }
        rv.setViewVisibility(res.idCheckGroup, View.VISIBLE);
        for (int i = 0; i < DiyNowBarCard.MAX_CHECKLIST; i++) {
            if (i < card.checklist.size()) {
                DiyNowBarCard.CheckItem item = card.checklist.get(i);
                rv.setViewVisibility(res.checkRowIds[i], View.VISIBLE);
                rv.setImageViewBitmap(
                        res.checkIconIds[i],
                        DiyNowBarIcons.drawCheckbox(item.done, card.accentColor, 48));
                rv.setTextViewText(res.checkTextIds[i], item.text);
                rv.setTextColor(res.checkTextIds[i], item.done ? 0x80FFFFFF : Color.WHITE);
                rv.setOnClickPendingIntent(
                        res.checkRowIds[i],
                        internalBroadcastPi(
                                ctx, card.id, DiyNowBarCard.MUTATE_CHECK_TOGGLE, i, 600 + i));
            } else {
                rv.setViewVisibility(res.checkRowIds[i], View.GONE);
            }
        }
        if (card.checklistDoneCount() > 0) {
            bindButtons(
                    res,
                    rv,
                    Collections.singletonList(
                            new BtnSpec(
                                    ModuleStrings.getOrFallback(
                                            ctx, R.string.nowbar_uncheck_all, "Uncheck all"),
                                    internalBroadcastPi(
                                            ctx,
                                            card.id,
                                            DiyNowBarCard.MUTATE_CHECK_CLEAR,
                                            -1,
                                            650))));
        }
    }

    private static void bindControlsExpanded(
            Context ctx, DiyRes res, RemoteViews rv, DiyNowBarCard card) {
        rv.setTextViewText(res.idExpandBody, DiyNowBarLiveViews.controlsSummary(ctx));
        rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
        List<BtnSpec> btns = new ArrayList<>();
        btns.add(
                new BtnSpec(
                        ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_torch, "Torch"),
                        internalBroadcastPi(ctx, card.id, "flashlight", -1, 680)));
        btns.add(
                new BtnSpec(
                        ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_studio, "Studio"),
                        editCardPendingIntent(ctx, card.id)));
        bindButtons(res, rv, btns);
    }

    private static void bindNotificationsExpanded(
            Context ctx,
            DiyRes res,
            RemoteViews rv,
            DiyNowBarCard card,
            List<DiyNowBarNotifications.NotiItem> items,
            boolean lockedMasked) {
        if (items == null || items.isEmpty()) {
            rv.setTextViewText(
                    res.idExpandBody,
                    ModuleStrings.getOrFallback(
                            ctx, R.string.nowbar_noti_empty_title, "All caught up"));
            rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
            return;
        }
        StringBuilder body = new StringBuilder();
        int shown = Math.min(3, items.size());
        for (int i = 0; i < shown; i++) {
            DiyNowBarNotifications.NotiItem n = items.get(i);
            boolean masked = n.redacted || (lockedMasked && card.hideOnLock);
            if (i > 0) body.append('\n');
            body.append(n.appLabel);
            if (masked) {
                body.append(": ")
                        .append(
                                ModuleStrings.getOrFallback(
                                        ctx,
                                        R.string.nowbar_noti_contents_hidden,
                                        "Contents hidden"));
            } else {
                String t = !n.title.isEmpty() ? n.title : n.text;
                if (!t.isEmpty()) body.append(": ").append(t);
            }
        }
        rv.setTextViewText(res.idExpandBody, body.toString());
        rv.setViewVisibility(res.idExpandBody, View.VISIBLE);
        DiyNowBarNotifications.NotiItem top = items.get(0);
        boolean topMasked = top.redacted || (lockedMasked && card.hideOnLock);
        List<BtnSpec> btns = new ArrayList<>();
        if (top.contentIntent != null) {
            btns.add(
                    new BtnSpec(
                            ModuleStrings.getOrFallback(
                                    ctx, R.string.nowbar_short_open_app, "Open"),
                            top.contentIntent));
        }
        if (!topMasked && top.clearable) {
            btns.add(
                    new BtnSpec(
                            ModuleStrings.getOrFallback(
                                    ctx, R.string.nowbar_noti_clear_all, "Clear"),
                            internalBroadcastPi(
                                    ctx, card.id, "noti_clear_top", 0, 690, top.key)));
        }
        bindButtons(res, rv, btns);
    }

    private record BtnSpec(String label, PendingIntent intent) {}

    private static void bindButtons(DiyRes res, RemoteViews rv, List<BtnSpec> specs) {
        if (specs.isEmpty()) {
            rv.setViewVisibility(res.idActionRow, View.GONE);
            return;
        }
        rv.setViewVisibility(res.idActionRow, View.VISIBLE);
        for (int i = 0; i < res.btnIds.length; i++) {
            if (i < specs.size()) {
                BtnSpec spec = specs.get(i);
                rv.setViewVisibility(res.btnIds[i], View.VISIBLE);
                rv.setTextViewText(res.btnIds[i], spec.label());
                rv.setOnClickPendingIntent(res.btnIds[i], spec.intent());
            } else {
                rv.setViewVisibility(res.btnIds[i], View.GONE);
            }
        }
    }

    private static Notification.Action buildPillQuickAction(
            Context ctx,
            DiyNowBarCard card,
            DiyNowBarNotifications.NotiItem topNoti,
            boolean topMasked,
            long now) {
        if (card.quickAction == DiyNowBarCard.ACTION_NONE) return null;
        if (card.quickAction == DiyNowBarCard.ACTION_AUTO) {
            return switch (card.type) {
                case DiyNowBarCard.TYPE_NOTIFICATIONS -> null;
                case DiyNowBarCard.TYPE_GOAL ->
                        buildAction(
                                "plus",
                                ModuleStrings.getOrFallback(
                                        ctx,
                                        R.string.nowbar_goal_add_step,
                                        "Add %1$d",
                                        card.stepValue),
                                internalBroadcastPi(
                                        ctx, card.id, DiyNowBarCard.MUTATE_GOAL_INC, -1, 101),
                                false);
                case DiyNowBarCard.TYPE_TIMER -> {
                    if (card.timerMode == DiyNowBarCard.TIMER_STOPWATCH) {
                        yield buildAction(
                                card.timerRunning ? "pause" : "play",
                                ModuleStrings.getOrFallback(
                                        ctx,
                                        card.timerRunning
                                                ? R.string.common_pause
                                                : R.string.common_start,
                                        card.timerRunning ? "Pause" : "Start"),
                                internalBroadcastPi(
                                        ctx, card.id, DiyNowBarCard.MUTATE_TIMER_TOGGLE, -1, 102),
                                false);
                    }
                    yield null;
                }
                case DiyNowBarCard.TYPE_CHECKLIST -> {
                    if (card.checklistDoneCount() < card.checklist.size()) {
                        yield buildAction(
                                "check",
                                ModuleStrings.getOrFallback(
                                        ctx, R.string.nowbar_check_next, "Check next"),
                                internalBroadcastPi(
                                        ctx, card.id, DiyNowBarCard.MUTATE_CHECK_NEXT, -1, 103),
                                false);
                    }
                    yield null;
                }
                case DiyNowBarCard.TYPE_CONTROLS ->
                        buildAction(
                                "bolt",
                                ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_torch, "Torch"),
                                internalBroadcastPi(ctx, card.id, "flashlight", -1, 104),
                                false);
                default -> null;
            };
        }
        PendingIntent pi =
                buildActionPendingIntent(ctx, card, card.quickAction, card.quickActionTarget, 105);
        if (pi == null) return null;
        String glyph =
                switch (card.quickAction) {
                    case DiyNowBarCard.ACTION_FLASHLIGHT,
                            DiyNowBarCard.ACTION_TOGGLE_POWER_SAVER -> "bolt";
                    case DiyNowBarCard.ACTION_OPEN_EDITOR -> "edit";
                    case DiyNowBarCard.ACTION_ROOT_SHELL -> "terminal";
                    case DiyNowBarCard.ACTION_TOGGLE_WIFI,
                            DiyNowBarCard.ACTION_TOGGLE_DATA,
                            DiyNowBarCard.ACTION_TOGGLE_BT -> "wifi";
                    case DiyNowBarCard.ACTION_TOGGLE_REFRESH_RATE -> "sliders";
                    default -> "open";
                };
        boolean auth = !card.ignoreBouncer && card.quickAction != DiyNowBarCard.ACTION_FLASHLIGHT;
        return buildAction(glyph, actionLabel(ctx, card.quickAction, card.quickActionTarget), pi, auth);
    }

    private static Notification.Action buildAction(
            String glyph, String title, PendingIntent pi, boolean requireAuth) {
        Icon icon = Icon.createWithBitmap(DiyNowBarIcons.drawActionGlyph(glyph, 64, Color.WHITE));
        return new Notification.Action.Builder(icon, title, pi)
                .setAuthenticationRequired(requireAuth)
                .build();
    }

    private static PendingIntent internalBroadcastPi(
            Context ctx, String cardId, String op, int index, int slotCode) {
        return internalBroadcastPi(ctx, cardId, op, index, slotCode, null);
    }

    private static PendingIntent internalBroadcastPi(
            Context ctx, String cardId, String op, int index, int slotCode, String command) {
        Intent intent =
                new Intent(ACTION_INTERNAL)
                        .setPackage(ctx.getPackageName())
                        .putExtra(EXTRA_CARD_ID, cardId)
                        .putExtra(EXTRA_OP, op)
                        .putExtra(EXTRA_INDEX, index);
        if (command != null && !command.isEmpty()) {
            intent.putExtra("command", command);
        }
        int reqCode =
                Math.abs((cardId + ":" + op + ":" + index + ":" + slotCode + ":" + command).hashCode());
        return PendingIntent.getBroadcast(
                ctx, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent editCardPendingIntent(Context ctx, String cardId) {
        Intent intent =
                new Intent()
                        .setClassName(
                                DiyNowBarCard.PACKAGE_ID,
                                "dev.denver.dressroomadvanced.NowBarStudioActivity")
                        .putExtra("edit_card_id", cardId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int reqCode = Math.abs(("edit:" + cardId).hashCode());
        return PendingIntent.getActivity(
                ctx, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent fullscreenCardPendingIntent(
            Context ctx,
            DiyNowBarCard card,
            List<DiyNowBarNotifications.NotiItem> notiItems,
            boolean notiMasked) {
        Intent intent =
                new Intent()
                        .setClassName(
                                DiyNowBarCard.PACKAGE_ID,
                                "dev.denver.dressroomadvanced.DiyFullscreenCardActivity")
                        .putExtra(DiyFullscreenCardActivity.EXTRA_CARD_ID, card.id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS && notiItems != null) {
            Intent request = new Intent(ACTION_INTERNAL).setPackage(ctx.getPackageName())
                    .putExtra(EXTRA_CARD_ID, card.id).putExtra(EXTRA_OP, "noti_snapshot");
            PendingIntent requestPi = PendingIntent.getBroadcast(ctx,
                    ("snapshot:" + card.id).hashCode(), request,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            intent.putExtra(DiyFullscreenCardActivity.EXTRA_NOTI_REQUEST, requestPi);
            java.util.Map<String, PendingIntent> dismissMap = new java.util.LinkedHashMap<>();
            ArrayList<String> clearableKeys = new ArrayList<>();
            for (int i = 0; i < notiItems.size(); i++) {
                DiyNowBarNotifications.NotiItem item = notiItems.get(i);
                if (item == null || !item.clearable || item.key.isEmpty()) continue;
                dismissMap.put(
                        item.key,
                        internalBroadcastPi(ctx, card.id, "noti_clear_top", i, 600 + i, item.key));
            }
            ArrayList<Bundle> snapshot = DiyNowBarNotifications.toSnapshotBundles(
                    notiMasked ? DiyNowBarNotifications.redactSnapshotItems(notiItems) : notiItems, dismissMap);
            // Policy may change while this item is being built. The sanitized snapshot,
            // not the earlier raw list, owns every action exported to the activity.
            for (Bundle row : snapshot) {
                if (!row.getBoolean("rd", true) && row.getBoolean("cl", false)
                        && row.getParcelable("di", PendingIntent.class) != null) {
                    clearableKeys.add(row.getString("k", ""));
                }
            }
            intent.putParcelableArrayListExtra(
                    DiyFullscreenCardActivity.EXTRA_NOTI_SNAPSHOT,
                    snapshot);
            intent.putExtra(DiyFullscreenCardActivity.EXTRA_NOTI_MASKED, notiMasked);
            if (!clearableKeys.isEmpty()) {
                Intent clearAllIntent =
                        new Intent(ACTION_INTERNAL)
                                .setPackage(ctx.getPackageName())
                                .putExtra(EXTRA_CARD_ID, card.id)
                                .putExtra(EXTRA_OP, "noti_clear_all")
                                .putStringArrayListExtra("noti_keys", clearableKeys);
                int clearReq = Math.abs(("full_clear:" + card.id).hashCode());
                PendingIntent clearAllPi =
                        PendingIntent.getBroadcast(
                                ctx,
                                clearReq,
                                clearAllIntent,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                intent.putExtra(DiyFullscreenCardActivity.EXTRA_NOTI_CLEAR_ALL_PI, clearAllPi);
            }
        }
        int reqCode = Math.abs(("full:" + card.id).hashCode());
        return PendingIntent.getActivity(
                ctx, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent buildActionPendingIntent(
            Context ctx, DiyNowBarCard card, int action, String target, int slotCode) {
        return switch (action) {
            case DiyNowBarCard.ACTION_FLASHLIGHT ->
                    internalBroadcastPi(ctx, card.id, "flashlight", -1, slotCode);
            case DiyNowBarCard.ACTION_ROOT_SHELL -> {
                if (target == null || target.trim().isEmpty()) yield null;
                yield internalBroadcastPi(
                        ctx, card.id, "root_shell", slotCode, slotCode, target.trim());
            }
            case DiyNowBarCard.ACTION_TOGGLE_WIFI ->
                    internalBroadcastPi(ctx, card.id, "root_wifi", slotCode, slotCode);
            case DiyNowBarCard.ACTION_TOGGLE_DATA ->
                    internalBroadcastPi(ctx, card.id, "root_data", slotCode, slotCode);
            case DiyNowBarCard.ACTION_TOGGLE_BT ->
                    internalBroadcastPi(ctx, card.id, "root_bt", slotCode, slotCode);
            case DiyNowBarCard.ACTION_TOGGLE_POWER_SAVER ->
                    internalBroadcastPi(ctx, card.id, "root_power_saver", slotCode, slotCode);
            case DiyNowBarCard.ACTION_TOGGLE_REFRESH_RATE ->
                    internalBroadcastPi(ctx, card.id, "root_refresh_rate", slotCode, slotCode);
            case DiyNowBarCard.ACTION_OPEN_EDITOR -> editCardPendingIntent(ctx, card.id);
            case DiyNowBarCard.ACTION_OPEN_APP -> {
                if (target == null || target.isEmpty()) yield null;
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(target);
                if (launch == null) yield null;
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                int req = Math.abs(("app:" + card.id + ":" + target + ":" + slotCode).hashCode());
                yield PendingIntent.getActivity(
                        ctx, req, launch, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
            case DiyNowBarCard.ACTION_OPEN_URL -> {
                if (target == null || target.isEmpty()) yield null;
                String url = target.contains("://") ? target : "https://" + target;
                Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                int req = Math.abs(("url:" + card.id + ":" + url + ":" + slotCode).hashCode());
                yield PendingIntent.getActivity(
                        ctx, req, view, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
            default -> null;
        };
    }

    private static String actionLabel(Context ctx, int action, String target) {
        return switch (action) {
            case DiyNowBarCard.ACTION_FLASHLIGHT ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_torch, "Torch");
            case DiyNowBarCard.ACTION_ROOT_SHELL ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_shell, "Command");
            case DiyNowBarCard.ACTION_TOGGLE_WIFI ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_wifi, "Wi-Fi");
            case DiyNowBarCard.ACTION_TOGGLE_DATA ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_data, "Data");
            case DiyNowBarCard.ACTION_TOGGLE_BT ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_bluetooth, "Bluetooth");
            case DiyNowBarCard.ACTION_TOGGLE_POWER_SAVER ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_power_saver, "Saver");
            case DiyNowBarCard.ACTION_TOGGLE_REFRESH_RATE ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_refresh_rate, "Hz");
            case DiyNowBarCard.ACTION_OPEN_EDITOR ->
                    ModuleStrings.getOrFallback(ctx, R.string.common_edit, "Edit");
            case DiyNowBarCard.ACTION_OPEN_APP -> {
                String label = DiyNowBarIcons.loadAppLabel(ctx, target);
                yield label.isEmpty()
                        ? ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_open_app, "Open App")
                        : label;
            }
            case DiyNowBarCard.ACTION_OPEN_URL ->
                    ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_open_link, "Open Link");
            default -> ModuleStrings.getOrFallback(ctx, R.string.nowbar_short_action, "Action");
        };
    }

    private static String resolvePillTitle(DiyNowBarCard card, StatsSnapshot stats, long now) {
        return card.title;
    }

    private static String resolvePillSubtitle(
            Context ctx, DiyNowBarCard card, StatsSnapshot stats, long now) {
        return switch (card.type) {
            case DiyNowBarCard.TYPE_GOAL -> card.goalSummary();
            case DiyNowBarCard.TYPE_CHECKLIST -> card.checklistSummary(ctx);
            case DiyNowBarCard.TYPE_STATS -> {
                if (!card.statsFormat.isEmpty()) {
                    yield stats == null ? card.statsFormat : stats.format(card.statsFormat);
                }
                yield stats == null ? card.subtitle : stats.compact(ctx, card.statsPrimary);
            }
            case DiyNowBarCard.TYPE_LAUNCHER -> {
                if (!card.subtitle.isEmpty()) yield card.subtitle;
                int count = card.activeShortcutCount();
                yield ModuleStrings.quantity(
                        ctx,
                        R.plurals.nowbar_shortcuts_count,
                        count,
                        count == 1 ? "%1$d shortcut" : "%1$d shortcuts",
                        count);
            }
            case DiyNowBarCard.TYPE_TIMER -> {
                if (card.timerMode == DiyNowBarCard.TIMER_STOPWATCH) {
                    yield card.timerRunning
                            ? ModuleStrings.getOrFallback(ctx, R.string.nowbar_timer_running, "Running")
                            : DiyNowBarCard.formatDuration(card.stopwatchElapsedMs(now));
                }
                long rem = card.countdownRemainingMs(now);
                yield rem <= 0L
                        ? ModuleStrings.getOrFallback(ctx, R.string.common_done, "Done")
                        : DiyNowBarCard.formatCountdownBadge(rem);
            }
            case DiyNowBarCard.TYPE_CONTROLS ->
                    card.subtitle.isEmpty() ? DiyNowBarLiveViews.controlsSummary(ctx) : card.subtitle;
            default -> card.subtitle;
        };
    }

    private static String resolveNotiPillTitle(
            DiyNowBarCard card,
            List<DiyNowBarNotifications.NotiItem> items,
            DiyNowBarNotifications.NotiItem top,
            boolean masked) {
        if (masked) {
            boolean multiApp = false;
            if (items != null && items.size() > 1) {
                for (int i = 1; i < items.size(); i++) {
                    DiyNowBarNotifications.NotiItem other = items.get(i);
                    if (other != null && !other.packageName.equals(top.packageName)) {
                        multiApp = true;
                        break;
                    }
                }
            }
            if (multiApp) {
                return card != null && !card.title.isEmpty() ? card.title : "Notifications";
            }
            return !top.appLabel.isEmpty() ? top.appLabel : top.packageName;
        }
        if (!top.title.isEmpty()) return top.title;
        return !top.appLabel.isEmpty() ? top.appLabel : top.packageName;
    }

    private static String resolveNotiPillSubtitle(
            Context ctx,
            DiyNowBarCard card,
            List<DiyNowBarNotifications.NotiItem> items,
            DiyNowBarNotifications.NotiItem top,
            boolean topMasked,
            boolean useSummary) {
        if (items == null || items.isEmpty()) {
            return ModuleStrings.getOrFallback(
                    ctx, R.string.nowbar_noti_empty_title, "All caught up");
        }
        int total = items.size();
        if (useSummary || top == null) {
            int liveCount = 0;
            for (DiyNowBarNotifications.NotiItem ni : items) {
                if (ni != null && ni.isLive) liveCount++;
            }
            if (liveCount > 0) {
                return ModuleStrings.getOrFallback(
                        ctx,
                        R.string.nowbar_noti_summary_live,
                        "%1$d active \u00B7 %2$d live",
                        total,
                        liveCount);
            }
            if (total == 1) {
                return ModuleStrings.getOrFallback(
                        ctx, R.string.nowbar_noti_new_single, "New notification");
            }
            return ModuleStrings.getOrFallback(
                    ctx, R.string.nowbar_noti_summary_count, "%1$d notifications", total);
        }
        if (topMasked) {
            if (total == 1) {
                return ModuleStrings.getOrFallback(
                        ctx, R.string.nowbar_noti_new_single, "New notification");
            }
            return ModuleStrings.getOrFallback(
                    ctx, R.string.nowbar_noti_summary_count, "%1$d notifications", total);
        }
        StringBuilder sb = new StringBuilder();
        if (card != null
                && card.notiPillBadge == DiyNowBarCard.NOTI_PILL_BADGE_SUBTITLE
                && total > 1) {
            sb.append('+').append(total - 1).append(" \u00B7 ");
        }
        String snippet = !top.text.isEmpty() ? top.text : top.subText;
        if (snippet.equals(top.title)) snippet = "";
        if (top.hasProgress) {
            String pct =
                    DiyNowBarCard.formatProgressPercent(
                            top.progress, top.progressMax, top.progressIndeterminate);
            if (!pct.isEmpty()) sb.append(pct);
            if (!pct.isEmpty() && !snippet.isEmpty()) sb.append(" \u00B7 ");
        }
        if (!snippet.isEmpty()) {
            sb.append(snippet);
        } else if (!top.appLabel.isEmpty() && !top.appLabel.equals(top.title)) {
            sb.append(top.appLabel);
        }
        String out = sb.toString();
        return out.endsWith(" \u00B7 ") ? out.substring(0, out.length() - 3) : out;
    }

    private static String resolveExpandedSubtitle(
            DiyNowBarCard card,
            StatsSnapshot stats,
            List<DiyNowBarNotifications.NotiItem> notiItems,
            long now) {
        if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
            if (notiItems == null || notiItems.isEmpty()) {
                return ModuleStrings.getOrFallback(
                        appContext, R.string.nowbar_noti_empty_title, "All caught up");
            }
            return ModuleStrings.getOrFallback(
                    appContext,
                    R.string.nowbar_noti_summary_count,
                    "%1$d notifications",
                    notiItems.size());
        }
        if (card.type == DiyNowBarCard.TYPE_STATS) {
            if (!card.subtitle.isEmpty()) {
                return stats == null ? card.subtitle : stats.format(card.subtitle);
            }
            if (!card.statsFormat.isEmpty()) {
                return stats == null ? card.statsFormat : stats.format(card.statsFormat);
            }
            return stats == null
                    ? ModuleStrings.getOrFallback(
                            appContext,
                            R.string.nowbar_default_subtitle_live_telemetry,
                            "Live telemetry")
                    : stats.compact(appContext, card.statsPrimary);
        }
        if (!card.subtitle.isEmpty() && card.type != DiyNowBarCard.TYPE_GOAL) return card.subtitle;
        return switch (card.type) {
            case DiyNowBarCard.TYPE_GOAL -> card.goalSummary();
            case DiyNowBarCard.TYPE_CHECKLIST -> card.checklistSummary(appContext);
            case DiyNowBarCard.TYPE_TIMER ->
                    card.timerMode == DiyNowBarCard.TIMER_STOPWATCH
                            ? ModuleStrings.getOrFallback(
                                    appContext,
                                    card.timerRunning
                                            ? R.string.nowbar_timer_stopwatch_running
                                            : R.string.nowbar_timer_stopwatch_paused,
                                    card.timerRunning ? "Stopwatch running" : "Stopwatch paused")
                            : DiyNowBarCard.formatCountdownBadge(card.countdownRemainingMs(now));
            default -> card.subtitle;
        };
    }

    private static String resolveExpandedBadge(
            DiyNowBarCard card,
            StatsSnapshot stats,
            List<DiyNowBarNotifications.NotiItem> notiItems,
            long now) {
        if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
            return notiItems == null || notiItems.isEmpty()
                    ? ""
                    : String.valueOf(notiItems.size());
        }
        return switch (card.type) {
            case DiyNowBarCard.TYPE_GOAL -> card.goalPercent() + "%";
            case DiyNowBarCard.TYPE_CHECKLIST ->
                    card.checklistDoneCount() + "/" + card.checklist.size();
            case DiyNowBarCard.TYPE_TIMER ->
                    card.timerMode == DiyNowBarCard.TIMER_STOPWATCH
                            ? ModuleStrings.getOrFallback(
                                    appContext,
                                    card.timerRunning
                                            ? R.string.common_badge_live
                                            : R.string.nowbar_badge_paused,
                                    card.timerRunning ? "LIVE" : "PAUSED")
                            : ModuleStrings.getOrFallback(
                                    appContext,
                                    card.countdownRemainingMs(now) <= 0L
                                            ? R.string.nowbar_badge_done
                                            : R.string.nowbar_badge_timer,
                                    card.countdownRemainingMs(now) <= 0L ? "DONE" : "TIMER");
            case DiyNowBarCard.TYPE_STATS, DiyNowBarCard.TYPE_CONTROLS ->
                    ModuleStrings.getOrFallback(appContext, R.string.common_badge_live, "LIVE");
            default -> "";
        };
    }

    private static long chronometerBaseElapsed(DiyNowBarCard card, long nowEpochMs) {
        long elapsedNow = SystemClock.elapsedRealtime();
        if (card.timerMode == DiyNowBarCard.TIMER_STOPWATCH) {
            return elapsedNow - card.stopwatchElapsedMs(nowEpochMs);
        }
        return elapsedNow + card.countdownRemainingMs(nowEpochMs);
    }

    private static String buildSignature(
            DiyNowBarCard card,
            StatsSnapshot stats,
            List<DiyNowBarNotifications.NotiItem> notiItems,
            boolean notiMasked,
            long now,
            boolean rootEnabled) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(card.configSignature()).append("|r:").append(rootEnabled ? 1 : 0);
        if (card.type == DiyNowBarCard.TYPE_STATS && stats != null) {
            sb.append("|stats:").append(stats.signatureForCard(card, rootEnabled));
        } else if (card.type == DiyNowBarCard.TYPE_TIMER && !card.useLiveChronometer(now)) {
            sb.append("|t:").append(card.countdownRemainingMs(now) / 60_000L);
        } else if (card.type == DiyNowBarCard.TYPE_NOTIFICATIONS) {
            sb.append("|noti:").append(DiyNowBarNotifications.contentSignature(notiItems, notiMasked));
        }
        return sb.toString();
    }

    private static int withAlpha(int color, int alpha) {
        return ((alpha & 0xFF) << 24) | (color & 0xFFFFFF);
    }

    static final class StatsSnapshot {
        final int batteryPct;
        final float batteryTempC;
        final float batteryWatts;
        final boolean charging;
        final long ramUsedBytes;
        final long ramTotalBytes;
        final long storageFreeBytes;
        final long storageTotalBytes;
        final String networkLabel;
        final long uptimeMs;
        final long rxBytesPerSec;
        final long txBytesPerSec;
        final float refreshHz;
        final int cpuPct;
        final int cpuFreqMhz;
        final int gpuPct;
        final int gpuFreqMhz;
        final float socTempC;
        final int batHealthPct;
        final int batCycles;
        final boolean rootDataValid;

        StatsSnapshot(
                int batteryPct,
                float batteryTempC,
                float batteryWatts,
                boolean charging,
                long ramUsedBytes,
                long ramTotalBytes,
                long storageFreeBytes,
                long storageTotalBytes,
                String networkLabel,
                long uptimeMs) {
            this(
                    batteryPct,
                    batteryTempC,
                    batteryWatts,
                    charging,
                    ramUsedBytes,
                    ramTotalBytes,
                    storageFreeBytes,
                    storageTotalBytes,
                    networkLabel,
                    uptimeMs,
                    0L,
                    0L,
                    60f,
                    -1,
                    0,
                    -1,
                    0,
                    0f,
                    -1,
                    -1,
                    false);
        }

        StatsSnapshot(
                int batteryPct,
                float batteryTempC,
                float batteryWatts,
                boolean charging,
                long ramUsedBytes,
                long ramTotalBytes,
                long storageFreeBytes,
                long storageTotalBytes,
                String networkLabel,
                long uptimeMs,
                long rxBytesPerSec,
                long txBytesPerSec,
                float refreshHz,
                int cpuPct,
                int cpuFreqMhz,
                int gpuPct,
                int gpuFreqMhz,
                float socTempC,
                int batHealthPct,
                int batCycles,
                boolean rootDataValid) {
            this.batteryPct = batteryPct;
            this.batteryTempC = batteryTempC;
            this.batteryWatts = batteryWatts;
            this.charging = charging;
            this.ramUsedBytes = ramUsedBytes;
            this.ramTotalBytes = ramTotalBytes;
            this.storageFreeBytes = storageFreeBytes;
            this.storageTotalBytes = storageTotalBytes;
            this.networkLabel = networkLabel;
            this.uptimeMs = uptimeMs;
            this.rxBytesPerSec = rxBytesPerSec;
            this.txBytesPerSec = txBytesPerSec;
            this.refreshHz = refreshHz;
            this.cpuPct = cpuPct;
            this.cpuFreqMhz = cpuFreqMhz;
            this.gpuPct = gpuPct;
            this.gpuFreqMhz = gpuFreqMhz;
            this.socTempC = socTempC;
            this.batHealthPct = batHealthPct;
            this.batCycles = batCycles;
            this.rootDataValid = rootDataValid;
        }

        String format(String template) {
            return DiyNowBarCard.formatStatsTemplate(
                    template,
                    batteryPct,
                    batteryTempC,
                    batteryWatts,
                    ramUsedBytes,
                    ramTotalBytes,
                    storageFreeBytes,
                    storageTotalBytes,
                    networkLabel,
                    uptimeMs,
                    rxBytesPerSec,
                    txBytesPerSec,
                    refreshHz,
                    cpuPct,
                    cpuFreqMhz,
                    gpuPct,
                    gpuFreqMhz,
                    socTempC,
                    batHealthPct,
                    batCycles);
        }

        String compact(int bit) {
            return compact(appContext, bit);
        }

        String compact(Context ctx, int bit) {
            return switch (bit) {
                case DiyNowBarCard.STAT_BATTERY -> {
                    String s = batteryPct + "%";
                    if (batteryTempC > 0f) s += String.format(Locale.US, " \u00B7 %.1f\u00B0C", batteryTempC);
                    if (Math.abs(batteryWatts) >= 0.5f) {
                        s += String.format(Locale.US, " \u00B7 %.1fW", Math.abs(batteryWatts));
                    }
                    yield s;
                }
                case DiyNowBarCard.STAT_RAM -> {
                    int pct = ramTotalBytes > 0 ? (int) Math.round(ramUsedBytes * 100.0 / ramTotalBytes) : 0;
                    yield DiyNowBarCard.formatBytesGb(ramUsedBytes) + " (" + pct + "%)";
                }
                case DiyNowBarCard.STAT_STORAGE ->
                        ModuleStrings.getOrFallback(
                                ctx,
                                R.string.nowbar_stat_storage_free,
                                "%1$s free",
                                DiyNowBarCard.formatBytesGb(storageFreeBytes));
                case DiyNowBarCard.STAT_NETWORK -> networkLabel;
                case DiyNowBarCard.STAT_NET_SPEED ->
                        DiyNowBarCard.formatNetSpeed(
                                Math.max(0L, rxBytesPerSec) + Math.max(0L, txBytesPerSec));
                case DiyNowBarCard.STAT_REFRESH_RATE ->
                        refreshHz > 0f ? Math.round(refreshHz) + " Hz" : "-- Hz";
                case DiyNowBarCard.STAT_CPU -> {
                    String s = cpuPct >= 0 ? cpuPct + "%" : "--%";
                    if (cpuFreqMhz > 0) s += " \u00B7 " + DiyNowBarCard.formatFreqMhz(cpuFreqMhz);
                    yield s;
                }
                case DiyNowBarCard.STAT_GPU -> {
                    if (gpuPct >= 0 && gpuFreqMhz > 0) yield gpuPct + "% \u00B7 " + gpuFreqMhz + " MHz";
                    if (gpuPct >= 0) yield gpuPct + "%";
                    if (gpuFreqMhz > 0) yield gpuFreqMhz + " MHz";
                    yield "--";
                }
                case DiyNowBarCard.STAT_SOC_TEMP ->
                        socTempC > 0f ? String.format(Locale.US, "%.1f\u00B0C", socTempC) : "--\u00B0C";
                case DiyNowBarCard.STAT_BAT_HEALTH -> {
                    String h = batHealthPct > 0 ? batHealthPct + "%" : "--%";
                    if (batCycles >= 0) h += " \u00B7 " + batCycles + "c";
                    yield h;
                }
                case DiyNowBarCard.STAT_UPTIME ->
                        ModuleStrings.getOrFallback(
                                ctx,
                                R.string.nowbar_stat_uptime_compact,
                                "Up %1$s",
                                DiyNowBarCard.formatUptime(uptimeMs));
                default -> "";
            };
        }

        String detail(int bit) {
            return detail(appContext, bit);
        }

        String detail(Context ctx, int bit) {
            return switch (bit) {
                case DiyNowBarCard.STAT_BATTERY -> {
                    String s = batteryPct + "%";
                    if (batteryTempC > 0f) s += String.format(Locale.US, " \u00B7 %.1f\u00B0C", batteryTempC);
                    if (charging && Math.abs(batteryWatts) >= 0.5f) {
                        s += String.format(Locale.US, " \u00B7 +%.1fW", Math.abs(batteryWatts));
                    }
                    yield s;
                }
                case DiyNowBarCard.STAT_RAM ->
                        DiyNowBarCard.formatBytesGb(ramUsedBytes)
                                + " / "
                                + DiyNowBarCard.formatBytesGb(ramTotalBytes);
                case DiyNowBarCard.STAT_STORAGE ->
                        ModuleStrings.getOrFallback(
                                ctx,
                                R.string.nowbar_stat_storage_free,
                                "%1$s free",
                                DiyNowBarCard.formatBytesGb(storageFreeBytes));
                case DiyNowBarCard.STAT_NETWORK -> networkLabel;
                case DiyNowBarCard.STAT_NET_SPEED ->
                        "\u2193 "
                                + DiyNowBarCard.formatNetSpeed(rxBytesPerSec)
                                + " \u2191 "
                                + DiyNowBarCard.formatNetSpeed(txBytesPerSec);
                case DiyNowBarCard.STAT_REFRESH_RATE ->
                        refreshHz > 0f ? Math.round(refreshHz) + " Hz" : "-- Hz";
                case DiyNowBarCard.STAT_CPU -> {
                    String s = cpuPct >= 0 ? cpuPct + "%" : "--%";
                    if (cpuFreqMhz > 0) s += " \u00B7 " + DiyNowBarCard.formatFreqMhz(cpuFreqMhz);
                    yield s;
                }
                case DiyNowBarCard.STAT_GPU -> {
                    if (gpuPct >= 0 && gpuFreqMhz > 0) yield gpuPct + "% \u00B7 " + gpuFreqMhz + " MHz";
                    if (gpuPct >= 0) yield gpuPct + "%";
                    if (gpuFreqMhz > 0) yield gpuFreqMhz + " MHz";
                    yield "--";
                }
                case DiyNowBarCard.STAT_SOC_TEMP ->
                        socTempC > 0f ? String.format(Locale.US, "%.1f\u00B0C", socTempC) : "--\u00B0C";
                case DiyNowBarCard.STAT_BAT_HEALTH -> {
                    String h = batHealthPct > 0 ? batHealthPct + "%" : "--%";
                    if (batCycles >= 0) {
                        h +=
                                " \u00B7 "
                                        + ModuleStrings.getOrFallback(
                                                ctx,
                                                R.string.nowbar_stat_cycles_short,
                                                "%1$d cyc",
                                                batCycles);
                    }
                    yield h;
                }
                case DiyNowBarCard.STAT_UPTIME -> DiyNowBarCard.formatUptime(uptimeMs);
                default -> "-";
            };
        }

        String signature() {
            return batteryPct
                    + ":"
                    + Math.round(batteryTempC * 10f)
                    + ":"
                    + Math.round(batteryWatts)
                    + ":"
                    + (ramUsedBytes / (100 * 1024 * 1024L))
                    + ":"
                    + (storageFreeBytes / (256 * 1024 * 1024L))
                    + ":"
                    + networkLabel
                    + ":"
                    + (uptimeMs / 60_000L);
        }

        String signatureForCard(DiyNowBarCard card, boolean rootEnabled) {
            if (card == null) return signature();
            int mask = card.statsMask | card.statsPrimary;
            if (card.liveExpandedView) {
                return batteryPct
                        + ":" + Math.round(batteryTempC * 10f)
                        + ":" + Math.round(batteryWatts)
                        + ":" + (ramUsedBytes / (64 * 1024 * 1024L))
                        + ":" + (rxBytesPerSec / 1024L)
                        + ":" + Math.round(refreshHz)
                        + ":" + networkLabel
                        + ":" + (rootEnabled ? (cpuPct + ":" + gpuPct + ":" + Math.round(socTempC)) : "0");
            }
            StringBuilder sb = new StringBuilder();
            if ((mask & DiyNowBarCard.STAT_BATTERY) != 0) {
                sb.append("b:").append(batteryPct).append(':').append(Math.round(batteryTempC * 10f));
            }
            if ((mask & DiyNowBarCard.STAT_RAM) != 0) {
                sb.append("r:").append(ramUsedBytes / (64 * 1024 * 1024L));
            }
            if ((mask & DiyNowBarCard.STAT_STORAGE) != 0) {
                sb.append("s:").append(storageFreeBytes / (256 * 1024 * 1024L));
            }
            if ((mask & DiyNowBarCard.STAT_NETWORK) != 0) {
                sb.append("n:").append(networkLabel);
            }
            if ((mask & DiyNowBarCard.STAT_NET_SPEED) != 0) {
                sb.append("ns:").append(rxBytesPerSec / 4096L).append(':').append(txBytesPerSec / 4096L);
            }
            if ((mask & DiyNowBarCard.STAT_REFRESH_RATE) != 0) {
                sb.append("hz:").append(Math.round(refreshHz));
            }
            if ((mask & DiyNowBarCard.STAT_UPTIME) != 0) {
                sb.append("u:").append(uptimeMs / 60_000L);
            }
            if (rootEnabled && DiyNowBarCard.hasRootStats(mask)) {
                sb.append("root:")
                        .append(cpuPct)
                        .append(':')
                        .append(gpuPct)
                        .append(':')
                        .append(Math.round(socTempC))
                        .append(':')
                        .append(batHealthPct);
            }
            return sb.toString();
        }
    }

    static StatsSnapshot collectStats(Context ctx) {
        return DiyNowBarTelemetry.collect(ctx, DiyNowBarCard.STAT_NON_ROOT_ALL, false);
    }
}
