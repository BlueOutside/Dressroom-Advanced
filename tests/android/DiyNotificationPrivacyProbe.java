package dev.denver.dressroomadvanced;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Looper;
import android.os.Process;
import android.service.notification.StatusBarNotification;
import android.util.LruCache;
import android.widget.RemoteViews;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** Native notification payloads and private policy fixtures stay inside this probe process. */
public final class DiyNotificationPrivacyProbe {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message); checks++;
    }
    private static Field field(String name) throws Exception {
        Field f = DiyNowBarNotifications.class.getDeclaredField(name); f.setAccessible(true); return f;
    }
    public static final class Entry {
        public StatusBarNotification mSbn; public Object mSensitive = Boolean.TRUE;
        public int redactionType = 1;
    }
    public static final class SensitivityFlow {
        final boolean value;
        SensitivityFlow(boolean value) { this.value = value; }
        public Boolean getValue() { return value; }
    }
    public static final class Collection {
        Map<String, Entry> entries = new LinkedHashMap<>();
        public Entry getEntry(String key) { return entries.get(key); }
    }
    public static final class Pipeline { public Collection mNotifCollection = new Collection(); }
    public static final class Lazy {
        Pipeline pipeline = new Pipeline(); public Pipeline get() { return pipeline; }
    }
    public static final class Manager {
        public int mCurrentUserId; public Lazy mCommonNotifCollectionLazy = new Lazy();
        volatile int nativeCalls, offMainCalls;
        public boolean isCurrentProfile(int user) { return user == mCurrentUserId; }
        public int getRedactionType(Entry entry) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                offMainCalls++;
                throw new IllegalStateException("Native fixture policy requires the main thread");
            }
            nativeCalls++;
            return entry.redactionType;
        }
        public boolean needsRedaction(Entry entry) { return true; }
        public boolean isLockscreenPublicMode(int user) { return true; }
    }
    public static final class Provider {
        public Manager lockscreenUserManager = new Manager(); boolean hidden;
        public boolean shouldHideNotification(Entry entry) { return hidden; }
    }
    public static final class PrivacySettings {
        public boolean isAllowPrivateNotificationsWhenUnsecure(int user) { return true; }
    }
    public static final class DynamicPrivacy {
        public boolean isDynamicallyUnlocked() { return false; }
    }
    public static final class Protection {
        public boolean shouldProtectNotification(Entry entry) { return false; }
    }
    public static final class ScreenshareFilter {
        public boolean shouldFilterOut(Entry entry, long now) { return false; }
    }
    public static final class Coordinator {
        public Manager lockscreenUserManager;
        public PrivacySettings settingsHelper = new PrivacySettings();
        public DynamicPrivacy dynamicPrivacyController = new DynamicPrivacy();
        public Protection sensitiveNotificationProtectionController = new Protection();
        public ScreenshareFilter screenshareSecretFilter = new ScreenshareFilter();
    }

    private static void refreshPrivacySnapshot() throws Exception {
        var refresh = DiyNowBarNotifications.class.getDeclaredMethod("refreshPrivacySnapshot");
        refresh.setAccessible(true); refresh.invoke(null);
    }

    private static final class BrokenNotificationText implements CharSequence {
        final boolean missingApi;
        int reads;
        BrokenNotificationText(boolean missingApi) { this.missingApi = missingApi; }
        public int length() { return 1; }
        public char charAt(int index) { return 'x'; }
        public CharSequence subSequence(int start, int end) { return this; }
        @Override public String toString() {
            reads++;
            if (missingApi) throw new NoSuchMethodError("Fixture notification payload API unavailable");
            throw new IllegalStateException("Fixture notification payload unreadable");
        }
    }

    private static void malformedPayloadChecks(Context context, StatusBarNotification sbn,
            DiyNowBarNotifications.NotiItem raw, Map<String, DiyNowBarNotifications.NotiItem> active)
            throws Exception {
        var posted = DiyNowBarNotifications.class.getDeclaredMethod("handlePosted", Object.class, StatusBarNotification.class);
        posted.setAccessible(true);
        var safeBuild = DiyNowBarNotifications.class.getDeclaredMethod("buildItemSafely", Context.class, StatusBarNotification.class);
        safeBuild.setAccessible(true);
        Bundle extras = sbn.getNotification().extras;
        CharSequence previousTitle = extras.getCharSequence(Notification.EXTRA_TITLE);
        try {
            for (boolean missingApi : new boolean[] {false, true}) {
                BrokenNotificationText broken = new BrokenNotificationText(missingApi);
                extras.putCharSequence(Notification.EXTRA_TITLE, broken);
                active.put(raw.key, raw);
                posted.invoke(null, null, sbn);
                check(broken.reads > 0, "Malformed native Bundle reaches actual notification text extraction");
                check(!active.containsKey(raw.key), "Unreadable live update cannot retain stale private notification content");
                check(safeBuild.invoke(null, context, sbn) == null, "Unreadable seed entry returns null without aborting listener processing");
            }
        } finally {
            extras.putCharSequence(Notification.EXTRA_TITLE, previousTitle);
        }
        posted.invoke(null, null, sbn);
        check(active.get(raw.key) != null && active.get(raw.key).title.contains("PRIVATE_FIXTURE"),
                "A valid post still populates the hub after malformed payloads");
    }

    private static final class WorkerResult {
        List<DiyNowBarNotifications.NotiItem> items;
        List<Bundle> bundles;
        Throwable failure;
    }

    private static WorkerResult workerSnapshot(List<DiyNowBarNotifications.NotiItem> source) throws Exception {
        WorkerResult result = new WorkerResult();
        Thread worker = new Thread(() -> {
            try {
                result.items = DiyNowBarNotifications.queryForCard(0, List.of(), true, 10);
                result.bundles = DiyNowBarNotifications.toSnapshotBundles(source, Map.of());
            } catch (Throwable failure) { result.failure = failure; }
        }, "privacy-fixture-worker");
        worker.setDaemon(true); worker.start(); worker.join(2000L);
        if (worker.isAlive()) worker.interrupt();
        check(!worker.isAlive(), "Worker privacy query returns without waiting for the blocked main thread");
        check(result.failure == null, "Worker privacy query and serialization finish without native-thread errors");
        return result;
    }

    private static void workerSnapshotChecks(DiyNowBarNotifications.NotiItem raw,
            DiyNowBarNotifications.NotiItem allowed, Manager manager) throws Exception {
        check(Looper.myLooper() == Looper.getMainLooper(), "Privacy snapshots are primed on the actual main thread");
        refreshPrivacySnapshot();
        int calls = manager.nativeCalls;
        check(calls > 0, "Main-thread snapshot refresh actually reads native redaction policy");
        WorkerResult current = workerSnapshot(List.of(raw, allowed));
        check(current.items.stream().anyMatch(i -> i.key.equals(allowed.key) && !i.redacted
                && i.title.contains("PRIVATE_FIXTURE")), "Worker query preserves current native-authorized content");
        sanitized(current.items.stream().filter(i -> i.key.equals(raw.key)).findFirst().orElseThrow());
        check(current.bundles.stream().anyMatch(b -> allowed.key.equals(b.getString("k"))
                && !b.getBoolean("rd") && b.getString("ti", "").contains("PRIVATE_FIXTURE")),
                "Worker serialization preserves the authorized row");
        check(current.bundles.stream().anyMatch(b -> raw.key.equals(b.getString("k")) && b.getBoolean("rd")
                && b.getString("ti", "").isEmpty() && !b.containsKey("ci") && !b.containsKey("ap")),
                "Worker serialization strips protected text and capabilities");
        check(manager.nativeCalls == calls && manager.offMainCalls == 0, "Workers never invoke main-thread native privacy services");
        ((java.util.concurrent.atomic.AtomicLong) field("privacyEpoch").get(null)).incrementAndGet();
        WorkerResult stale = workerSnapshot(List.of(raw, allowed));
        check(stale.items.stream().noneMatch(i -> !i.redacted), "Epoch invalidation rejects previously authorized worker models");
        check(stale.bundles.stream().noneMatch(b -> !b.getBoolean("rd") || !b.getString("ti", "").isEmpty()
                || b.containsKey("ci") || b.containsKey("ap")), "Epoch invalidation strips stale worker IPC payloads");
        check(manager.nativeCalls == calls && manager.offMainCalls == 0, "Stale workers fail closed without calling native services");
        refreshPrivacySnapshot();
        WorkerResult refreshed = workerSnapshot(List.of(raw, allowed));
        check(refreshed.items.stream().anyMatch(i -> i.key.equals(allowed.key) && !i.redacted),
                "A main-thread refresh restores native-authorized worker content after invalidation");
        check(manager.nativeCalls > calls && manager.offMainCalls == 0, "Only main-thread refresh recomputes policy");
    }
    private static void snapshotServerChecks(Context context, String allowedKey, String privateKey) throws Exception {
        var cardsField = DiyNowBarPublisher.class.getDeclaredField("cachedCards"); cardsField.setAccessible(true);
        Object oldCards = cardsField.get(null);
        Field enabledField = field("externalSnapshotUpdatesEnabled"); Object oldEnabled = enabledField.get(null);
        var action = DiyNowBarPublisher.class.getDeclaredMethod("handleActionIntent", Context.class, Intent.class);
        action.setAccessible(true);
        try {
            DiyNowBarCard definition = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_NOTIFICATIONS, 1000);
            cardsField.set(null, List.of(definition));
            int[] code = {-99}; Bundle[] payload = {null};
            android.os.ResultReceiver receiver = new android.os.ResultReceiver(null) {
                @Override protected void onReceiveResult(int value, Bundle data) { code[0] = value; payload[0] = data; }
            };
            Intent request = new Intent().putExtra("op", "noti_snapshot").putExtra("card_id", definition.id)
                    .putExtra(DiyNowBarPublisher.SNAPSHOT_REPLY, receiver);
            action.invoke(null, context, request);
            check(code[0] == 0 && payload[0] != null, "Snapshot capability receives a current policy response");
            List<DiyNowBarNotifications.NotiItem> response = DiyNowBarNotifications.fromFreshSnapshotBundles(
                    payload[0].getParcelableArrayList(DiyFullscreenCardActivity.EXTRA_NOTI_SNAPSHOT, Bundle.class), new LinkedHashMap<>());
            check(response.stream().anyMatch(i -> i.key.equals(allowedKey) && !i.redacted), "Fresh server response preserves allowed entry");
            check(response.stream().anyMatch(i -> i.key.equals(privateKey) && i.redacted), "Fresh server response sanitizes protected entry");
            request.putExtra("card_id", "deleted-card"); action.invoke(null, context, request);
            check(code[0] == -1, "Deleted card cannot authorize a snapshot");
        } finally {
            cardsField.set(null, oldCards); enabledField.set(null, oldEnabled);
        }
    }
    private static String renderedText(android.view.View view) {
        StringBuilder text = new StringBuilder();
        if (view instanceof TextView tv) text.append(tv.getText());
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) text.append(renderedText(group.getChildAt(i)));
        }
        return text.toString();
    }
    private static void sanitized(DiyNowBarNotifications.NotiItem item) {
        check(item.redacted && item.title.isEmpty() && item.text.isEmpty() && item.subText.isEmpty(), "Private text removed");
        check(item.messageLines.isEmpty() && item.messageCount == 0, "Conversation history removed");
        check(item.actions.isEmpty() && item.contentIntent == null && item.customRemoteViews == null, "Executable capabilities removed");
        check(item.largeIcon == null && item.smallIcon == null && item.pictureIcon == null && item.pictureBitmap == null, "Notification visuals removed");
        check(!item.hasProgress && item.progress == 0 && item.progressMax == 0 && !item.usesChronometer && item.whenMs == 0, "Private live metadata removed");
        check(!item.appLabel.contains("PRIVATE_FIXTURE"), "App-supplied label removed");
    }

    private static void actionDispatchChecks(Context context, PendingIntent pi) {
        int[] keyguardReads = {0};
        Context guarded = new android.content.ContextWrapper(context) {
            @Override public Object getSystemService(String name) {
                if (Context.KEYGUARD_SERVICE.equals(name)) { keyguardReads[0]++; return null; }
                return super.getSystemService(name);
            }
        };
        Boolean[] accepted = {null};
        var ordinary = new DiyNowBarNotifications.NotiAction("Mark as read",null,pi,false,false);
        DiyNowBarNotifications.fireNotificationAction(guarded,ordinary,pi,value -> accepted[0]=value);
        check(Boolean.TRUE.equals(accepted[0]) && keyguardReads[0]==0,
                "Permitted broadcast action incorrectly depended on keyguard dismissal");
        var protectedAction = new DiyNowBarNotifications.NotiAction("Protected",null,pi,false,true);
        DiyNowBarNotifications.fireNotificationAction(guarded,protectedAction,pi,value -> accepted[0]=value);
        check(Boolean.FALSE.equals(accepted[0]) && keyguardReads[0]>0,
                "Authentication-required action bypassed unavailable keyguard");
        PendingIntent cancelled = PendingIntent.getBroadcast(context,Process.myPid()+1,
                new Intent("probe.CANCELLED_ACTION").setPackage(context.getPackageName()),PendingIntent.FLAG_IMMUTABLE);
        cancelled.cancel();
        DiyNowBarNotifications.fireNotificationAction(guarded,ordinary,cancelled,value -> accepted[0]=value);
        check(Boolean.FALSE.equals(accepted[0]),"Cancelled action was reported as delivered");
        DiyNowBarNotifications.fireDismissCapability(context,pi,value -> accepted[0]=value);
        check(Boolean.FALSE.equals(accepted[0]),"Unprivileged PendingIntent gained a SystemUI dismissal capability");
    }
    @SuppressWarnings("unchecked")
    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks = 0;
        String[] names = {"hostAppContext", "visibilityProvider", "sensitivityCoordinator", "visibilityMethod",
                "screenOff", "privacyReceiverRegistered", "entrySbnField", "entrySbnMethod", "entrySbnResolved", "sensitivityBinding", "privacySnapshots"};
        Map<Field, Object> saved = new LinkedHashMap<>();
        for (String name : names) { Field f = field(name); saved.put(f, f.get(null)); }
        var epoch = (java.util.concurrent.atomic.AtomicLong) field("privacyEpoch").get(null);
        long oldEpoch = epoch.get();
        Map<String, DiyNowBarNotifications.NotiItem> active = (Map<String, DiyNowBarNotifications.NotiItem>) field("activeMap").get(null);
        Map<String, DiyNowBarNotifications.NotiItem> oldActive = new LinkedHashMap<>(active);
        LruCache<String, String> labels = (LruCache<String, String>) field("APP_LABEL_CACHE").get(null);
        Map<String, String> oldLabels = labels.snapshot();
        PendingIntent pi = PendingIntent.getBroadcast(context, Process.myPid(), new Intent("probe.PRIVATE_FIXTURE")
                .setPackage(context.getPackageName()), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        Bitmap picture = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        try {
            field("privacyReceiverRegistered").set(null, true); field("hostAppContext").set(null, context);
            field("screenOff").set(null, false);
            field("entrySbnResolved").set(null, false); field("entrySbnField").set(null, null); field("entrySbnMethod").set(null, null);
            RemoteViews remote = new RemoteViews("android", android.R.layout.simple_list_item_1);
            Notification n = new Notification.Builder(context, "probe-only-unregistered")
                    .setSmallIcon(android.R.drawable.ic_dialog_email).setLargeIcon(picture)
                    .setContentTitle("PRIVATE_FIXTURE title").setContentText("PRIVATE_FIXTURE body")
                    .setSubText("PRIVATE_FIXTURE subtext").setContentIntent(pi).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setWhen(123456L).setUsesChronometer(true).setProgress(100, 77, false).setCustomContentView(remote)
                    .addAction(new Notification.Action.Builder(Icon.createWithBitmap(picture), "PRIVATE_FIXTURE action", pi).build()).build();
            Bundle message = new Bundle(); message.putCharSequence("text", "PRIVATE_FIXTURE message");
            message.putCharSequence("sender", "PRIVATE_FIXTURE sender");
            n.extras.putParcelableArray(Notification.EXTRA_MESSAGES, new Bundle[] {message, message});
            n.extras.putParcelable(Notification.EXTRA_PICTURE_ICON, Icon.createWithBitmap(picture));
            n.extras.putCharSequence("android.substName", "PRIVATE_FIXTURE app");
            StatusBarNotification sbn = new StatusBarNotification(context.getPackageName(), context.getPackageName(),
                    7001, "probe", Process.myUid(), Process.myPid(), 0, n, Process.myUserHandle(), 123456L);
            var build = DiyNowBarNotifications.class.getDeclaredMethod("buildItem", Context.class, StatusBarNotification.class);
            build.setAccessible(true);
            var raw = (DiyNowBarNotifications.NotiItem) build.invoke(null, context, sbn);
            check(raw != null && raw.title.contains("PRIVATE_FIXTURE") && !raw.messageLines.isEmpty(), "Native private conversation built");
            check(raw.contentIntent == pi && !raw.actions.isEmpty() && raw.pictureIcon != null && raw.hasProgress && raw.customRemoteViews != null, "Native fixture exercises all payload paths");
            check(!raw.actions.get(0).authenticationRequired,"Native action's unlocked execution policy was lost");
            Notification.Action original = n.actions[0];
            n.actions[0] = new Notification.Action.Builder(Icon.createWithBitmap(picture),"PRIVATE_FIXTURE action",pi)
                    .setAuthenticationRequired(true).build();
            var protectedActionItem = (DiyNowBarNotifications.NotiItem) build.invoke(null,context,sbn);
            check(protectedActionItem.actions.get(0).authenticationRequired && !protectedActionItem.contentHash.equals(raw.contentHash),
                    "Authentication policy change did not invalidate the notification content signature");
            n.actions[0] = original;
            actionDispatchChecks(context,pi);
            malformedPayloadChecks(context, sbn, raw, active);
            Provider provider = new Provider(); provider.lockscreenUserManager.mCurrentUserId = sbn.getUserId();
            Entry entry = new Entry(); entry.mSbn = sbn;
            StatusBarNotification allowedSbn = new StatusBarNotification(context.getPackageName(), context.getPackageName(),
                    7002, "probe", Process.myUid(), Process.myPid(), 0, n, Process.myUserHandle(), 123457L);
            var allowedRaw = (DiyNowBarNotifications.NotiItem) build.invoke(null, context, allowedSbn);
            Entry allowedEntry = new Entry(); allowedEntry.mSbn = allowedSbn; allowedEntry.redactionType = 0;
            var entries = provider.lockscreenUserManager.mCommonNotifCollectionLazy.pipeline.mNotifCollection.entries;
            entries.put(raw.key, entry); entries.put(allowedRaw.key, allowedEntry);
            field("visibilityProvider").set(null, provider); field("sensitivityCoordinator").set(null, null);
            Coordinator coordinator = new Coordinator(); coordinator.lockscreenUserManager = provider.lockscreenUserManager;
            field("sensitivityBinding").set(null, new DiyNotificationPrivacyBinding(coordinator, true, false, false));
            field("visibilityMethod").set(null, Provider.class.getDeclaredMethod("shouldHideNotification", Entry.class));
            active.clear(); active.put(raw.key, raw); active.put(allowedRaw.key, allowedRaw);
            workerSnapshotChecks(raw, allowedRaw, provider.lockscreenUserManager);
            var safe = DiyNowBarNotifications.queryForCard(0, List.of(), true, 10);
            check(safe.size() == 2, "Mixed native protected and allowed PRIVATE entries remain present");
            var protectedItem = safe.stream().filter(i -> i.key.equals(raw.key)).findFirst().orElseThrow(); sanitized(protectedItem);
            check(safe.contains(allowedRaw) && !allowedRaw.redacted && allowedRaw.title.contains("PRIVATE_FIXTURE")
                    && allowedRaw.pictureIcon != null, "Native app/channel allow preserves PRIVATE text and picture with cached sensitivity still true");
            field("screenOff").set(null, true);
            check(DiyNowBarNotifications.queryForCard(0, List.of(), true, 10).contains(allowedRaw), "Screen-off does not overrule native allow");
            check(!DiyNowBarNotifications.shouldMaskSensitive(context, false, true) && !DiyNowBarNotifications.shouldMaskSensitive(context, false, false), "Legacy sensitivity toggle cannot overrule final native allow");
            field("screenOff").set(null, false);
            check(protectedItem.clearable == sbn.isClearable(), "Content privacy preserves native dismissability");
            var copies = DiyNowBarNotifications.redactSnapshotItems(List.of(raw));
            check(copies.get(0) != raw, "Snapshot purge copies models"); sanitized(copies.get(0));
            var snapshots = DiyNowBarNotifications.toSnapshotBundles(List.of(raw), Map.of(raw.key, pi));
            check(snapshots.size() == 1 && snapshots.get(0).getBoolean("rd"), "Serialization reapplies policy");
            Bundle snapshot = snapshots.get(0);
            check(!snapshot.containsKey("ci") && !snapshot.containsKey("di") && !snapshot.containsKey("ap")
                    && !snapshot.containsKey("at") && !snapshot.containsKey("ml"), "Serialized snapshot omits capabilities and history");
            snapshot.putParcelable("di", pi); snapshot.putParcelable("ci", pi); snapshot.putString("ti", "PRIVATE_FIXTURE forged"); Map<String, PendingIntent> dismiss = new LinkedHashMap<>();
            var restored = DiyNowBarNotifications.fromFreshSnapshotBundles(snapshots, dismiss);
            check(restored.size() == 1 && dismiss.isEmpty(), "Recipient removes redacted dismissal capabilities"); sanitized(restored.get(0));
            Bundle old = new Bundle(snapshot); old.remove("pv"); Bundle unknown = new Bundle(snapshot); unknown.putInt("pv", 99);
            check(DiyNowBarNotifications.fromSnapshotBundles(List.of(old, unknown), dismiss).isEmpty(), "Versionless and stale protocol bundles rejected");
            var allowedSnapshot = DiyNowBarNotifications.toSnapshotBundles(List.of(allowedRaw), Map.of());
            check(!DiyNowBarNotifications.fromFreshSnapshotBundles(allowedSnapshot,dismiss).get(0)
                    .actions.get(0).authenticationRequired,"Snapshot lost action authentication policy");
            Bundle legacyActions = new Bundle(allowedSnapshot.get(0)); legacyActions.remove("aa");
            check(DiyNowBarNotifications.fromFreshSnapshotBundles(List.of(legacyActions),dismiss).get(0)
                    .actions.get(0).authenticationRequired,"Legacy snapshot without action policy failed to require authentication");
            check(allowedSnapshot.size() == 1 && !allowedSnapshot.get(0).getBoolean("rd")
                    && allowedSnapshot.get(0).getString("ti", "").contains("PRIVATE_FIXTURE"), "IPC preserves native-authorized text");
            check(allowedSnapshot.get(0).getParcelable("si", Icon.class) != null,
                    "Authorized small resource icon reaches the fullscreen snapshot");
            check(!snapshot.containsKey("si"), "Protected snapshot excludes its small icon");
            check(DiyNowBarNotifications.fromFreshSnapshotBundles(allowedSnapshot, dismiss).get(0).smallIcon != null,
                    "Fresh fullscreen model retains the authorized notification icon");
            Bitmap preferred = NotificationCardIcons.preferred(context, allowedRaw,
                    DiyNowBarCard.NOTI_ICON_NOTIFICATION, 48, false);
            check(preferred != null && preferred.getWidth() == 48 && preferred.getHeight() == 48,
                    "Notification glyph renders at the requested icon size");
            check(NotificationCardIcons.preferred(context, allowedRaw,
                    DiyNowBarCard.NOTI_ICON_NOTIFICATION, 48, true) == null,
                    "Manual lockscreen masking cannot reuse a cached notification glyph");
            check(NotificationCardIcons.preferred(context, copies.get(0),
                    DiyNowBarCard.NOTI_ICON_NOTIFICATION, 48, false) == null,
                    "A redacted model cannot reuse a cached notification glyph");
            check(NotificationCardIcons.preferred(context, allowedRaw,
                    DiyNowBarCard.NOTI_ICON_CURRENT, 48, false) == null,
                    "Current icon style leaves the existing icon path untouched");
            field("screenOff").set(null, true);
            check(!DiyNowBarNotifications.fromFreshSnapshotBundles(allowedSnapshot, dismiss).get(0).redacted, "Fresh native-authorized response remains visible despite local lock");
            check(DiyNowBarNotifications.fromSnapshotBundles(allowedSnapshot, dismiss).get(0).redacted, "Legacy snapshot remains fail closed while locally locked");
            field("screenOff").set(null, false);
            check(DiyNowBarNotifications.resolvePictureThumbBitmap(context, allowedRaw, 40) != null,
                    "Native-authorized image remains available");
            check(DiyNowBarNotifications.resolvePictureThumbBitmap(context, copies.get(0), 40) == null,
                    "Protected attachment cannot reappear through the thumbnail cache");
            field("screenOff").set(null, true);
            DiyNowBarNotificationPanel panel = new DiyNowBarNotificationPanel(context, false, true);
            scene.attach(panel, Math.min(700, scene.root.getWidth()), Math.min(1200, scene.root.getHeight()));
            panel.bind(null, "privacy-fixture", "Notifications", android.graphics.Color.BLUE,
                    DiyNowBarCard.NOTI_FILTER_ALL, List.of(), true, false, false, true, false,
                    20, new DiyNowBarCard(), false);
            var rowsField = DiyNowBarNotificationPanel.class.getDeclaredField("magneticRows");
            rowsField.setAccessible(true);
            for (Object row : (List<?>) rowsField.get(panel)) {
                var keyField = row.getClass().getDeclaredField("notificationKey"); keyField.setAccessible(true);
                String key = (String) keyField.get(row);
                if (key.equals(allowedRaw.key)) check(renderedText((android.view.View) row).contains("PRIVATE_FIXTURE"),
                        "Default sensitivity option must not hide native-approved PRIVATE notification text");
                if (key.equals(raw.key)) check(!renderedText((android.view.View) row).contains("PRIVATE_FIXTURE"),
                        "Protected row must render no private text beside its generic app icon");
            }
            scene.root.removeView(panel);
            panel.setExternalSnapshotChannel(pi);
            var channelField = DiyNowBarNotificationPanel.class.getDeclaredField("externalSnapshotChannel");
            channelField.setAccessible(true);
            check(channelField.get(panel) == null, "Unprivileged PendingIntent cannot authorize fresh snapshots");
            allowedEntry.mSensitive = new SensitivityFlow(false);
            check(DiyNowBarNotifications.queryForCard(0, List.of(), true, 10).stream()
                    .anyMatch(i -> i.key.equals(allowedRaw.key) && !i.redacted), "Cached StateFlow sensitivity does not override native app/channel policy");
            snapshotServerChecks(context, allowedRaw.key, raw.key);
            field("screenOff").set(null, false);
            entry.mSensitive = false;
            entry.mSbn = new StatusBarNotification(context.getPackageName(), context.getPackageName(),
                    7001, "probe", Process.myUid(), Process.myPid(), 0, n, Process.myUserHandle(), sbn.getPostTime() + 1);
            check(DiyNowBarNotifications.queryForCard(0, List.of(), true, 10).stream().anyMatch(i -> i.key.equals(raw.key) && i.redacted), "Different post cannot authorize cached private content");
            entry.mSbn = sbn; entry.mSensitive = true;
            provider.hidden = true;
            check(DiyNowBarNotifications.queryForCard(0, List.of(), true, 10).isEmpty(), "Authoritative hide omits notification");
            check(DiyNowBarNotifications.toSnapshotBundles(List.of(raw), Map.of(raw.key, pi)).isEmpty(), "Hidden notification omitted from IPC");
            TextView rendered = new TextView(context); rendered.setText(copies.get(0).appLabel + copies.get(0).title + copies.get(0).text);
            scene.attach(rendered, 320, 80); check(!rendered.getText().toString().contains("PRIVATE_FIXTURE"), "Attached window receives sanitized text");
            System.out.println("DiyNotificationPrivacyProbe: " + checks + " checks passed");
        } finally {
            active.clear(); active.putAll(oldActive); for (var value : saved.entrySet()) value.getKey().set(null, value.getValue());
            epoch.set(oldEpoch);
            labels.evictAll(); for (var value : oldLabels.entrySet()) labels.put(value.getKey(), value.getValue());
            pi.cancel(); picture.recycle();
        }
    }
}
