package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.Chronometer;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.function.IntConsumer;

/**
 * Interactive One UI glass Notification Hub embedded inside NowBarOngoingCardView's expanded
 * container, Studio live preview, and Fullscreen overlay.
 */
final class DiyNowBarNotificationPanel extends LinearLayout {
    private static final Typeface TYPEFACE_MEDIUM =
            Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface TYPEFACE_SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final PathInterpolator FAST_OUT_SLOW_IN =
            new PathInterpolator(0.4f, 0.0f, 0.2f, 1.0f);
    private static final PathInterpolator ROTATION_INTERP =
            new PathInterpolator(0.22f, 0.25f, 0.0f, 1.0f);
    private static final PathInterpolator ALPHA_IN =
            new PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f);
    private static final PathInterpolator ALPHA_OUT =
            new PathInterpolator(0.0f, 0.0f, 0.8f, 1.0f);
    private static final PathInterpolator FAST_OUT_LINEAR_IN =
            new PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f);
    private static final long EXPAND_HEIGHT_DURATION_MS = 340L;
    private static final long CHEVRON_ROTATE_DURATION_MS = 210L;
    private static final long CROSSFADE_DURATION_MS = 210L;
    private static final long DISMISS_SLIDE_DURATION_MS = 200L;
    private static final long DISMISS_COLLAPSE_DURATION_MS = 220L;
    private static final int TAG_ROW_HEIGHT_ANIM = 0x5A3D4101;
    private static final int HAPTIC_SEM_CLICK = 1;
    private static final int HAPTIC_SEM_EXPAND = 27;
    private static final int HAPTIC_SEM_TICK = 41;
    private static final float[] MAGNETIC_MULTIPLIERS = {0.04f, 0.12f, 0.50f, 0.12f, 0.04f};
    private static final float MAGNETIC_NON_DISMISSIBLE_SCALE = 0.65f;
    private static final float MAGNETIC_DETACH_DP = 72.0f;
    private static final float MAGNETIC_ATTACH_DP = 56.0f;
    private static final float MAGNETIC_DISMISS_VEL_DP = 500.0f;
    private static final float DETACH_SPRING_STIFFNESS = 800.0f;
    private static final float DETACH_SPRING_DAMPING = 0.95f;
    private static final float SNAP_SPRING_STIFFNESS = 550.0f;
    private static final float SNAP_SPRING_DAMPING = 0.60f;
    private static final int MAX_STD_ROWS_PER_APP = 2;

    private static volatile Method semVibrationIndexMethod;
    private static volatile boolean semVibrationIndexResolved;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final boolean previewOnly;
    private final boolean compactScroll;

    private final TextView titleTv;
    private final TextView metaTv;
    private final TextView clearAllBtn;

    private final HorizontalScrollView chipScroll;
    private final LinearLayout chipRow;
    private final DiyNowBarLiveViews.BoundedTileScrollView listScroll;
    private final LinearLayout listHost;

    private final List<Chronometer> activeChronos = new ArrayList<>();
    private final List<ValueAnimator> activeRowAnimators = new ArrayList<>();
    private final List<SwipeableRowLayout> magneticRows = new ArrayList<>();
    private final Map<String, Long> visibleClearable = new LinkedHashMap<>();
    private final List<View> clearableRowViews = new ArrayList<>();
    private final Map<String, CachedRow> rowCache = new LinkedHashMap<>();
    private final Map<String, LiveContent> liveContents = new LinkedHashMap<>();
    private String chipsSignature = "";
    private boolean listGeometryChanged;
    private long heightRevision;
    private final Map<String, View> foldFooters = new LinkedHashMap<>();

    private record CachedRow(SwipeableRowLayout view, DiyNowBarNotifications.NotiItem item,
            String options, List<Chronometer> chronos) {}

    private static final class LiveContent {
        DiyNowBarNotifications.NotiItem item;
        TextView headline, subtitle, percent;
        LiveProgressTrackView track;
        View remote;
    }

    // Native RemoteViews may replace the entire expanded root on an update.
    // Retain presentation only, never notification text, thumbnails or intents.
    private record Presentation(String app, ScrollAnchor scroll, Set<String> expanded, int chipX) {}
    private static final Map<String, Presentation> presentations = new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Presentation> entry) {
            return size() > 24;
        }
    };
    private ScrollAnchor restoredScrollAnchor;
    private int restoredChipX = -1;

    private final Set<String> expandedKeys = new LinkedHashSet<>();
    private final Set<String> dismissingKeys = new LinkedHashSet<>();
    private record Dismissal(long postTime, long until) {}
    private final Map<String, Dismissal> optimisticDismissals = new LinkedHashMap<>();
    private final Map<String, Boolean> renderedPrivacy = new LinkedHashMap<>();
    private long renderedPrivacyGeneration;
    private boolean renderedLockedMasked, outerResizeQueued, resizeAfterMotion, rebuildAfterMotion;
    private final Runnable outerResize = () -> {
        outerResizeQueued = false;
        requestOuterHostResize();
    };
    private final List<DiyNowBarNotifications.NotiItem> previewSamplePool = new ArrayList<>();
    private final List<DiyNowBarNotifications.NotiItem> externalSnapshot = new ArrayList<>();
    private final Map<String, android.app.PendingIntent> externalDismissIntents =
            new LinkedHashMap<>();

    private WeakReference<View> hostCardRef = new WeakReference<>(null);
    private boolean hasExternalSnapshot = false;
    private boolean externalMasked = false;
    private BroadcastReceiver externalPrivacyReceiver;
    private BroadcastReceiver externalPolicyReceiver;
    private android.app.PendingIntent externalSnapshotChannel;
    private boolean externalSnapshotFresh;
    private boolean externalScreenOff;
    private int externalRequestGeneration;
    private android.app.PendingIntent externalClearAllPi = null;

    private String cardId = "";
    private String rawTitle = "Notifications";
    private int accentColor = 0xFF3B82F6;
    private int filterMode = DiyNowBarCard.NOTI_FILTER_ALL;
    private List<String> packages = new ArrayList<>();
    private boolean includeOngoing = true;
    private boolean groupByApp = true;
    private int iconMode = DiyNowBarCard.NOTI_ICON_CURRENT;
    private boolean showRemoteViews = true;
    private boolean maskSensitive = true;
    private boolean hideOnLock = false;
    private boolean ignoreBouncer = false;
    private int maxItems = DiyNowBarCard.NOTI_MAX_ITEMS_DEFAULT;

    private String selectedPkgFilter = "";
    private String lastRenderedSig = "";
    private int currentItemCount = 0;
    private boolean pausedForAod = false;
    private boolean screenInteractive = true;
    private boolean listenerBound = false;
    private boolean animateNextCategoryTransition = false;
    private boolean resetScrollOnNextRebuild = false;
    private ViewTreeObserver.OnPreDrawListener scrollRestoreListener;
    private int scrollRestoreGeneration;
    private ScrollAnchor pendingScrollAnchor;

    private record RowPosition(String key, int topInViewport) {}
    private record ScrollAnchor(List<RowPosition> rows, int fallbackY) {}

    private final Runnable onNotificationsChanged = this::handleLiveNotificationsUpdate;
    private final Runnable expireDismissals = this::expirePendingDismissals;
    private long nextExpiry = Long.MAX_VALUE;

    private void expirePendingDismissals() {
        nextExpiry = Long.MAX_VALUE;
        long now = SystemClock.uptimeMillis();
        boolean expired = optimisticDismissals.values().removeIf(item -> item.until <= now);
        for (Dismissal pending : optimisticDismissals.values()) scheduleExpiry(pending.until);
        if (!expired) return;
        if (hasExternalSnapshot) requestExternalSnapshot();
        rebuildIfNeeded();
    }

    private void scheduleExpiry(long until) {
        if (until >= nextExpiry) return;
        nextExpiry = until;
        handler.removeCallbacks(expireDismissals);
        handler.postAtTime(expireDismissals, until);
    }

    private void resetDismissals() {
        if (pendingClear != null) {
            handler.removeCallbacks(pendingClear);
            pendingClear = null;
            for (CachedRow cached : rowCache.values()) {
                cached.view.animate().cancel();
                cached.view.animate().setStartDelay(0);
                cached.view.setAlpha(1f);
                cached.view.setTranslationX(0f);
            }
        }
        handler.removeCallbacks(expireDismissals);
        nextExpiry = Long.MAX_VALUE;
        optimisticDismissals.clear();
        dismissingKeys.clear();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (clearAllBtn != null && width > 0) {
            clearAllBtn.setMaxWidth(Math.max(dp(48), (width - getPaddingLeft() - getPaddingRight()) / 3));
        }
    }

    DiyNowBarNotificationPanel(Context context, boolean previewOnly) {
        this(context, previewOnly, true);
    }

    DiyNowBarNotificationPanel(Context context, boolean previewOnly, boolean compactScroll) {
        super(context);
        this.previewOnly = previewOnly;
        this.compactScroll = compactScroll;
        setOrientation(VERTICAL);
        ModuleStrings.applyLayoutDirection(this);
        setPadding(dp(12), dp(10), dp(12), dp(10));

        if (previewOnly) {
            previewSamplePool.addAll(DiyNowBarNotifications.samplePreviewItems(context));
        }

        // Single calm One UI header row
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(2), dp(4), dp(4));

        LinearLayout titleWrap = new LinearLayout(context);
        titleWrap.setOrientation(HORIZONTAL);
        titleWrap.setGravity(Gravity.START);
        titleWrap.setBaselineAligned(false);
        titleWrap.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        if (!previewOnly) {
            titleWrap.setOnLongClickListener(
                    v -> {
                        performOneUiHaptic(v, HAPTIC_SEM_EXPAND, HapticFeedbackConstants.LONG_PRESS);
                        DiyNowBarLiveViews.launchEditor(getContext(), cardId, ignoreBouncer);
                        return true;
                    });
        }

        titleTv = new TextView(context);
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        titleTv.setTypeface(TYPEFACE_MEDIUM);
        titleTv.setIncludeFontPadding(false);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleWrap.addView(
                titleTv,
                new LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        metaTv = new TextView(context);
        metaTv.setTextColor(0x8AFFFFFF);
        metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        metaTv.setTypeface(TYPEFACE_MEDIUM);
        metaTv.setIncludeFontPadding(false);
        metaTv.setSingleLine(true);
        LayoutParams mLp =
                new LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.setMarginStart(dp(6));
        titleWrap.addView(metaTv, mLp);

        LayoutParams twLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        twLp.setMarginEnd(dp(8));
        header.addView(titleWrap, twLp);

        clearAllBtn = new TextView(context);
        clearAllBtn.setText(
                ModuleStrings.getOrFallback(
                        context, R.string.nowbar_noti_clear_all_full, "Clear all"));
        clearAllBtn.setTextColor(0xEEFFFFFF);
        clearAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        clearAllBtn.setTypeface(TYPEFACE_MEDIUM);
        clearAllBtn.setMaxLines(2);
        clearAllBtn.setEllipsize(TextUtils.TruncateAt.END);
        clearAllBtn.setGravity(Gravity.CENTER);
        clearAllBtn.setMinHeight(dp(40));
        clearAllBtn.setIncludeFontPadding(false);
        clearAllBtn.setGravity(Gravity.CENTER);
        clearAllBtn.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable clearBg = new GradientDrawable();
        clearBg.setCornerRadius(dp(14));
        clearBg.setColor(0x20FFFFFF);
        clearAllBtn.setBackground(clearBg);
        clearAllBtn.setClickable(true);
        clearAllBtn.setOnClickListener(v -> onClearAllClicked());
        header.addView(clearAllBtn);
        addView(header);

        // Smart icon-led per-app filter strip
        chipScroll = new NonInterceptingHorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setVisibility(GONE);
        chipRow = new LinearLayout(context);
        chipRow.setOrientation(HORIZONTAL);
        chipRow.setPadding(dp(2), 0, dp(2), 0);
        chipScroll.addView(
                chipRow,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams csLp =
                new LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        csLp.topMargin = dp(6);
        addView(chipScroll, csLp);

        // Bounded scrollable stack with 280dp height cap on lockscreen
        listScroll =
                new DiyNowBarLiveViews.BoundedTileScrollView(
                        context, 0, 0, compactScroll, compactScroll ? 280 : 0);
        listHost = new LinearLayout(context);
        listHost.setOrientation(VERTICAL);
        listHost.setClipChildren(true);
        listScroll.addView(
                listHost,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams lsLp =
                new LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        lsLp.topMargin = dp(8);
        addView(listScroll, lsLp);
    }

    private void handleLiveNotificationsUpdate() {
        if (!previewOnly && isAttachedToWindow() && screenInteractive && isShown()
                && getWindowVisibility() == VISIBLE) {
            rebuildIfNeeded();
        }
    }

    void bind(
            View hostCardView,
            String cardId,
            String title,
            int accent,
            int filterMode,
            List<String> packages,
            boolean includeOngoing,
            boolean groupByApp,
            boolean showRemoteViews,
            boolean maskSensitive,
            boolean hideOnLock,
            int maxItems,
            DiyNowBarCard badgeCard,
            boolean ignoreBouncer) {
        this.hostCardRef = new WeakReference<>(hostCardView);
        String nextId = cardId == null ? "" : cardId;
        if (!this.cardId.equals(nextId)) {
            rememberPresentation();
            resetDismissals();
            selectedPkgFilter = "";
            expandedKeys.clear();
            cancelScrollRestore();
            restoredScrollAnchor = null;
            if (!previewOnly) {
                Presentation saved = presentations.get(nextId);
                if (saved != null) {
                    selectedPkgFilter = saved.app;
                    expandedKeys.addAll(saved.expanded);
                    restoredScrollAnchor = saved.scroll;
                    restoredChipX = saved.chipX;
                }
            }
            lastRenderedSig = chipsSignature = "";
        }
        this.cardId = nextId;
        this.rawTitle =
                title == null || title.isEmpty()
                        ? ModuleStrings.getOrFallback(
                                getContext(),
                                R.string.nowbar_default_title_notifications,
                                "Notifications")
                        : title;
        this.accentColor = accent == 0 ? 0xFF3B82F6 : accent;
        this.filterMode = filterMode;
        this.packages = packages == null ? new ArrayList<>() : new ArrayList<>(packages);
        this.includeOngoing = includeOngoing;
        this.groupByApp = groupByApp;
        this.iconMode = badgeCard == null ? DiyNowBarCard.NOTI_ICON_CURRENT : badgeCard.notiIconMode;
        this.showRemoteViews = showRemoteViews;
        this.maskSensitive = maskSensitive;
        this.hideOnLock = hideOnLock;
        this.ignoreBouncer = ignoreBouncer;
        this.maxItems = Math.max(3, Math.min(25, maxItems));
        if (!groupByApp) {
            selectedPkgFilter = "";
        }

        if (!this.rawTitle.equals(titleTv.getText().toString())) {
            titleTv.setText(this.rawTitle);
        }
        rebuildIfNeeded();
    }

    void setExternalSnapshot(
            List<DiyNowBarNotifications.NotiItem> items,
            Map<String, android.app.PendingIntent> dismissIntents,
            android.app.PendingIntent clearAllPi,
            boolean masked) {
        hasExternalSnapshot = true;
        externalSnapshotFresh = false;
        externalMasked = masked;
        externalClearAllPi = clearAllPi;
        externalSnapshot.clear();
        if (items != null) externalSnapshot.addAll(items);
        externalDismissIntents.clear();
        if (dismissIntents != null) externalDismissIntents.putAll(dismissIntents);
        lastRenderedSig = "";
        if (isAttachedToWindow()) registerExternalPrivacyReceiver();
    }

    void setExternalSnapshotChannel(android.app.PendingIntent channel) {
        externalSnapshotChannel = null;
        if (channel == null) return;
        try {
            int systemUiUid = getContext().getPackageManager()
                    .getApplicationInfo("com.android.systemui", 0).uid;
            if (channel.getCreatorUid() != systemUiUid) return;
            externalSnapshotChannel = channel;
            if (isAttachedToWindow()) {
                registerExternalPolicyReceiver();
                requestExternalSnapshot();
            }
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
    }

    private void registerExternalPolicyReceiver() {
        if (externalSnapshotChannel == null || externalPolicyReceiver != null) return;
        externalPolicyReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                requestExternalSnapshot();
            }
        };
        // Only a platform sender such as SystemUI can invalidate this channel.
        getContext().registerReceiver(externalPolicyReceiver,
                new IntentFilter(DiyNowBarNotifications.ACTION_SNAPSHOT_INVALIDATED),
                "android.permission.STATUS_BAR_SERVICE", handler, Context.RECEIVER_EXPORTED);
    }

    private void requestExternalSnapshot() {
        android.app.PendingIntent channel = externalSnapshotChannel;
        if (channel == null || externalScreenOff || !isAttachedToWindow() || !isShown()) return;
        int generation = ++externalRequestGeneration;
        ResultReceiver result = new ResultReceiver(handler) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                if (generation != externalRequestGeneration || channel != externalSnapshotChannel
                        || !isAttachedToWindow()) return;
                if (code != 0 || data == null) {
                    purgeExternalSnapshot();
                    rebuildIfNeeded();
                    return;
                }
                Map<String, android.app.PendingIntent> dismiss = new LinkedHashMap<>();
                List<DiyNowBarNotifications.NotiItem> items = DiyNowBarNotifications.fromFreshSnapshotBundles(
                        data.getParcelableArrayList(DiyFullscreenCardActivity.EXTRA_NOTI_SNAPSHOT, Bundle.class), dismiss);
                setExternalSnapshot(items, dismiss, null,
                        data.getBoolean(DiyFullscreenCardActivity.EXTRA_NOTI_MASKED, false));
                externalSnapshotFresh = true;
                rebuildIfNeeded();
            }
        };
        try {
            channel.send(getContext(), 0, new Intent().putExtra(DiyNowBarPublisher.SNAPSHOT_REPLY, result));
        } catch (android.app.PendingIntent.CanceledException | RuntimeException unavailable) {
            purgeExternalSnapshot();
            rebuildIfNeeded();
        }
    }

    private void purgeExternalSnapshot() {
        externalRequestGeneration++;
        externalSnapshotFresh = false;
        List<DiyNowBarNotifications.NotiItem> safe = DiyNowBarNotifications.redactSnapshotItems(externalSnapshot);
        externalSnapshot.clear();
        externalSnapshot.addAll(safe);
        externalDismissIntents.clear();
        externalClearAllPi = null;
        lastRenderedSig = "";
    }

    private void registerExternalPrivacyReceiver() {
        if (!hasExternalSnapshot || externalPrivacyReceiver != null) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE);
        filter.addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) externalScreenOff = true;
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) externalScreenOff = false;
                boolean purge = Intent.ACTION_SCREEN_OFF.equals(intent.getAction())
                        || Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE.equals(intent.getAction());
                if (purge) {
                    // This activity may stay visible over keyguard. Never retain a previously
                    // authenticated snapshot to redisplay after another lock/profile change.
                    purgeExternalSnapshot();
                }
                lastRenderedSig = "";
                rebuildIfNeeded();
                requestExternalSnapshot();
            }
        };
        getContext().registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        externalPrivacyReceiver = receiver;
    }

    int currentRowBucket() {
        if (currentItemCount <= 0) return 0;
        return Math.min(4, currentItemCount);
    }

    void setDarkAmount(float darkAmount) {
        boolean nowAod = darkAmount >= 0.8f;
        if (nowAod == pausedForAod) return;
        pausedForAod = nowAod;
        syncChronometers();
    }

    void setScreenInteractive(boolean interactive) {
        if (screenInteractive == interactive) return;
        screenInteractive = interactive;
        syncChronometers();
        if (interactive && !previewOnly && isAttachedToWindow() && isShown()) {
            handler.post(this::rebuildIfNeeded);
        }
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (activeChronos == null) return;
        syncChronometers();
        if (visibility == VISIBLE && isAttachedToWindow() && !previewOnly && screenInteractive)
            post(onNotificationsChanged);
    }

    private void syncChronometers() {
        boolean run = !pausedForAod && screenInteractive && isAttachedToWindow() && isShown()
                && getWindowVisibility() == VISIBLE;
        for (Chronometer c : activeChronos) {
            if (c == null) continue;
            if (run) c.start();
            else c.stop();
        }
    }

    private List<DiyNowBarNotifications.NotiItem> resolveSourceItems() {
        List<DiyNowBarNotifications.NotiItem> items = resolveRawItems();
        if (optimisticDismissals.isEmpty()) return items;
        items = new ArrayList<>(items);
        long now = SystemClock.uptimeMillis();
        items.removeIf(item -> {
            Dismissal pending = optimisticDismissals.get(item.key);
            if (pending == null) return false;
            if (pending.until <= now || pending.postTime != item.postTime) {
                optimisticDismissals.remove(item.key);
                return false;
            }
            return true;
        });
        if (!previewOnly && !hasExternalSnapshot && items.size() > maxItems)
            items.subList(maxItems, items.size()).clear();
        return items;
    }

    private List<DiyNowBarNotifications.NotiItem> resolveRawItems() {
        if (hasExternalSnapshot) {
            return externalSnapshotFresh ? new ArrayList<>(externalSnapshot)
                    : DiyNowBarNotifications.privacyFilteredItems(getContext(), externalSnapshot);
        }
        if (previewOnly) {
            List<DiyNowBarNotifications.NotiItem> filtered = new ArrayList<>();
            for (DiyNowBarNotifications.NotiItem item : previewSamplePool) {
                if (DiyNowBarCard.matchesNotificationFilter(
                        item.packageName,
                        item.ongoing,
                        item.hasProgress,
                        item.usesChronometer,
                        filterMode,
                        packages,
                        includeOngoing)) {
                    filtered.add(item);
                }
            }
            return filtered;
        }
        // Reserve replacements before filtering pending dismissals to avoid a resize gap.
        return DiyNowBarNotifications.queryForCard(filterMode, packages, includeOngoing,
                maxItems + optimisticDismissals.size());
    }

    private void rebuildIfNeeded() {
        ModuleStrings.applyLayoutDirection(this);
        List<DiyNowBarNotifications.NotiItem> allItems = resolveSourceItems();
        boolean lockedMasked =
                !previewOnly
                        && (externalMasked
                                || DiyNowBarNotifications.shouldMaskSensitive(
                                        getContext(), hideOnLock, maskSensitive));

        if (lockedMasked && hideOnLock) allItems = DiyNowBarNotifications.redactSnapshotItems(allItems);

        long privacyGeneration = DiyNowBarNotifications.privacyGeneration();
        boolean privacyChanged = privacyGeneration != renderedPrivacyGeneration
                || lockedMasked != renderedLockedMasked;
        for (var item : allItems)
            if (isMasked(item, lockedMasked) && Boolean.FALSE.equals(renderedPrivacy.get(item.key)))
                privacyChanged = true;
        // A collection/publisher update must not replace a half-collapsed row.
        // Privacy changes take precedence and clear sensitive pixels immediately.
        if ((!dismissingKeys.isEmpty() || !activeRowAnimators.isEmpty()) && !privacyChanged) {
            rebuildAfterMotion = true;
            return;
        }
        rebuildAfterMotion = false;
        if (privacyChanged && (!dismissingKeys.isEmpty() || !activeRowAnimators.isEmpty())) {
            cancelActiveRowAnimators();
            dismissingKeys.clear();
            for (View row : magneticRows) row.animate().cancel();
            rowCache.clear();
            liveContents.clear();
            lastRenderedSig = "";
        }

        if (!groupByApp) selectedPkgFilter = "";
        // Keep the user's app filter even if its final notification disappears.
        // An empty filtered list is preferable to silently switching back to All.

        // Prune stale expanded keys when notifications leave
        if (!expandedKeys.isEmpty()) {
            Set<String> presentKeys = new LinkedHashSet<>();
            for (DiyNowBarNotifications.NotiItem item : allItems) {
                presentKeys.add(item.key);
            }
            expandedKeys.retainAll(presentKeys);
        }

        String nextSig =
                DiyNowBarNotifications.contentSignature(allItems, lockedMasked)
                        + "|f:" + selectedPkgFilter
                        + "|g:" + (groupByApp ? 1 : 0)
                        + "|icons:" + iconMode
                        + "|rv:" + (showRemoteViews ? 1 : 0)
                        + "|acc:" + accentColor
                        + "|m:" + filterMode;
        renderedPrivacyGeneration = privacyGeneration;
        renderedLockedMasked = lockedMasked;
        if (nextSig.equals(lastRenderedSig)) return;
        lastRenderedSig = nextSig;
        renderedPrivacy.clear();
        for (var item : allItems) renderedPrivacy.put(item.key, isMasked(item, lockedMasked));

        int liveCount = 0;
        Map<String, String> appLabels = new LinkedHashMap<>();
        Map<String, Integer> appCounts = new LinkedHashMap<>();
        for (DiyNowBarNotifications.NotiItem item : allItems) {
            if (item.isLive) liveCount++;
            String label = !item.appLabel.isEmpty() ? item.appLabel : item.packageName;
            appLabels.putIfAbsent(item.packageName, label);
            appCounts.put(item.packageName, appCounts.getOrDefault(item.packageName, 0) + 1);
        }

        List<DiyNowBarNotifications.NotiItem> visibleItems = new ArrayList<>(allItems.size());
        visibleClearable.clear();
        for (DiyNowBarNotifications.NotiItem item : allItems) {
            if (selectedPkgFilter.isEmpty() || selectedPkgFilter.equals(item.packageName)) {
                visibleItems.add(item);
                if (canDismiss(item)) visibleClearable.put(item.key, item.postTime);
            }
        }
        currentItemCount = visibleItems.size();

        // Update slim header metrics
        if (allItems.isEmpty()) {
            metaTv.setVisibility(GONE);
        } else if (liveCount > 0) {
            metaTv.setText(
                    "\u00B7 "
                            + allItems.size()
                            + " \u00B7 "
                            + ModuleStrings.getOrFallback(
                                    getContext(),
                                    R.string.nowbar_noti_header_live,
                                    "%1$d live",
                                    liveCount));
            metaTv.setTextColor(DiyNowBarCard.normalizeNotificationAccent(accentColor, 0xFF60A5FA));
            metaTv.setVisibility(VISIBLE);
        } else {
            metaTv.setText("\u00B7 " + allItems.size());
            metaTv.setTextColor(0x8AFFFFFF);
            metaTv.setVisibility(VISIBLE);
        }

        clearAllBtn.setText(
                selectedPkgFilter.isEmpty()
                        ? ModuleStrings.getOrFallback(
                                getContext(), R.string.nowbar_noti_clear_all_full, "Clear all")
                        : ModuleStrings.getOrFallback(
                                getContext(), R.string.nowbar_noti_clear_all, "Clear"));
        clearAllBtn.setVisibility(!visibleClearable.isEmpty() ? VISIBLE : GONE);

        String chipSig = appCounts + "|" + appLabels + "|" + selectedPkgFilter + "|"
                + groupByApp + "|" + lockedMasked + "|" + iconMode + "|" + accentColor;
        boolean chipsChanged = !chipSig.equals(chipsSignature);
        int oldChipsVisibility = chipScroll.getVisibility();
        if (chipsChanged) {
            chipsSignature = chipSig;
            rebuildFilterChips(allItems, appLabels, appCounts, lockedMasked);
            if (restoredChipX >= 0) {
                int scrollX = restoredChipX;
                restoredChipX = -1;
                chipScroll.post(() -> chipScroll.scrollTo(scrollX, 0));
            }
        }
        rebuildNotificationList(visibleItems, appLabels, appCounts, lockedMasked);

        if (animateNextCategoryTransition) {
            animateNextCategoryTransition = false;
            listHost.animate().cancel();
            listHost.setAlpha(0f);
            listHost.setTranslationY(dp(8));
            ObjectAnimator alphaAnim = ObjectAnimator.ofFloat(listHost, View.ALPHA, 0f, 1f);
            alphaAnim.setDuration(CROSSFADE_DURATION_MS);
            alphaAnim.setInterpolator(ALPHA_IN);
            ObjectAnimator transAnim =
                    ObjectAnimator.ofFloat(listHost, View.TRANSLATION_Y, dp(8), 0f);
            transAnim.setDuration(240L);
            transAnim.setInterpolator(ROTATION_INTERP);
            alphaAnim.start();
            transAnim.start();
        }

        if (oldChipsVisibility != chipScroll.getVisibility()
                || listGeometryChanged && !keepsFullViewport()) {
            heightRevision++;
            queueOuterHostResize();
        }
    }

    String measurementSignature() {
        return heightRevision + ":" + getPaddingLeft() + ":" + getPaddingTop() + ":"
                + getPaddingRight() + ":" + getPaddingBottom() + ":" + getLayoutDirection()
                + ":" + getResources().getConfiguration().fontScale;
    }

    private boolean keepsFullViewport() {
        if (!compactScroll || listScroll.getMeasuredHeight() != dp(280)) return false;
        int knownHeight = listHost.getPaddingTop() + listHost.getPaddingBottom();
        for (int i = 0; i < listHost.getChildCount(); i++) {
            View row = listHost.getChildAt(i);
            if (row.isLayoutRequested() || row.getMeasuredWidth() <= 0) continue;
            knownHeight += row.getMeasuredHeight();
            if (row.getLayoutParams() instanceof MarginLayoutParams lp)
                knownHeight += lp.topMargin + lp.bottomMargin;
        }
        // Unmeasured rows can only add to this lower bound. Keeping the viewport
        // avoids a second outer resize while the next row fills a dismissed slot.
        return knownHeight >= dp(280);
    }

    private void rebuildFilterChips(
            List<DiyNowBarNotifications.NotiItem> items,
            Map<String, String> appLabels, Map<String, Integer> appCounts, boolean masked) {
        chipRow.removeAllViews();
        boolean show =
                groupByApp
                        && DiyNowBarCard.shouldShowNotificationFilterChips(
                                items.size(), appCounts.size(), !selectedPkgFilter.isEmpty());
        if (!show) {
            chipScroll.setVisibility(GONE);
            return;
        }
        chipScroll.setVisibility(VISIBLE);
        String allLabel =
                ModuleStrings.getOrFallback(
                        getContext(), R.string.nowbar_noti_chip_all_plain, "All");
        chipRow.addView(
                buildFilterChip(allLabel, null, "", selectedPkgFilter.isEmpty(), false));
        for (Map.Entry<String, Integer> entry : appCounts.entrySet()) {
            String pkg = entry.getKey();
            int count = entry.getValue();
            String baseName = appLabels.getOrDefault(pkg, pkg);
            String label = count > 1 ? (baseName + " " + count) : baseName;
            DiyNowBarNotifications.NotiItem representative = null;
            for (DiyNowBarNotifications.NotiItem item : items) {
                if (pkg.equals(item.packageName)) { representative = item; break; }
            }
            Bitmap chipIcon = NotificationCardIcons.preferred(getContext(), representative, iconMode, dp(14), masked);
            if (chipIcon == null) chipIcon =
                    DiyNowBarNotifications.resolveAppChipIconBitmap(getContext(), pkg, dp(14));
            chipRow.addView(
                    buildFilterChip(label, chipIcon, pkg, pkg.equals(selectedPkgFilter), true));
        }
    }

    private LinearLayout buildFilterChip(
            String label,
            Bitmap iconBmp,
            String pkgFilter,
            boolean active,
            boolean addStartMargin) {
        LinearLayout chip = new LinearLayout(getContext());
        chip.setOrientation(HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(10), dp(5), dp(10), dp(5));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(active ? DiyNowBarLiveViews.withAlpha(accentColor, 0xD8) : 0x1FFFFFFF);
        chip.setBackground(bg);
        chip.setClickable(true);
        chip.setOnClickListener(
                v -> {
                    performOneUiHaptic(v, HAPTIC_SEM_TICK, HapticFeedbackConstants.CLOCK_TICK);
                    String nextPkg =
                            (!pkgFilter.isEmpty() && pkgFilter.equals(selectedPkgFilter))
                                    ? ""
                                    : pkgFilter;
                    if (nextPkg.equals(selectedPkgFilter)) return;
                    selectedPkgFilter = nextPkg;
                    animateNextCategoryTransition = true;
                    resetScrollOnNextRebuild = true;
                    rebuildIfNeeded();
                });

        if (iconBmp != null) {
            ImageView iv = new ImageView(getContext());
            iv.setImageBitmap(iconBmp);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LayoutParams iLp = new LayoutParams(dp(14), dp(14));
            iLp.setMarginEnd(dp(5));
            chip.addView(iv, iLp);
        }

        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(active ? TYPEFACE_MEDIUM : TYPEFACE_SANS);
        tv.setTextColor(active ? Color.WHITE : 0xDCFFFFFF);
        tv.setSingleLine(true);
        chip.addView(tv);

        LayoutParams lp =
                new LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (addStartMargin) lp.setMarginStart(dp(6));
        chip.setLayoutParams(lp);
        return chip;
    }

    private void rebuildNotificationList(
            List<DiyNowBarNotifications.NotiItem> items,
            Map<String, String> appLabels,
            Map<String, Integer> appCounts,
            boolean lockedMasked) {
        final boolean resetScroll = resetScrollOnNextRebuild;
        resetScrollOnNextRebuild = false;
        // Multiple collection callbacks may arrive before layout. Keep the last
        // visible geometry rather than reading the newly built, unlaid-out rows.
        ScrollAnchor anchor = resetScroll ? null
                : restoredScrollAnchor != null ? restoredScrollAnchor
                : pendingScrollAnchor != null ? pendingScrollAnchor : captureScrollAnchor();
        if (resetScroll || !items.isEmpty()) restoredScrollAnchor = null;
        cancelScrollRestore();

        Map<String, CachedRow> previous = new LinkedHashMap<>(rowCache);
        List<Chronometer> oldChronos = new ArrayList<>(activeChronos);
        activeChronos.clear();
        magneticRows.clear();
        clearableRowViews.clear();
        rowCache.clear();
        List<View> desired = new ArrayList<>();
        listGeometryChanged = false;

        if (items.isEmpty()) {
            for (Chronometer chrono : oldChronos) chrono.stop();
            previous.values().forEach(row -> row.view.cancelMagneticSpring());
            liveContents.clear();
            foldFooters.clear();
            listHost.removeAllViews();
            listHost.addView(buildEmptyState());
            listScroll.scrollTo(0, 0);
            listGeometryChanged = !previous.isEmpty();
            return;
        }

        List<DiyNowBarNotifications.NotiItem> liveItems = new ArrayList<>();
        List<DiyNowBarNotifications.NotiItem> standardItems = new ArrayList<>();
        for (DiyNowBarNotifications.NotiItem item : items) {
            boolean masked = isMasked(item, lockedMasked);
            boolean hasCustomRv = showRemoteViews && !masked && item.customRemoteViews != null;
            if (item.isLive || hasCustomRv) {
                liveItems.add(item);
            } else {
                standardItems.add(item);
            }
        }

        long now = System.currentTimeMillis();
        // Zone 1: Live activity / RemoteView cards
        for (int i = 0; i < liveItems.size(); i++) {
            DiyNowBarNotifications.NotiItem item = liveItems.get(i);
            SwipeableRowLayout liveCard = obtainRow(previous, item, lockedMasked, now, true);
            liveCard.notificationKey = item.key;
            magneticRows.add(liveCard);
            if (canDismiss(item)) clearableRowViews.add(liveCard);
            LayoutParams lp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = dp(8);
            setRowLayout(liveCard, lp);
            desired.add(liveCard);
        }

        // Zone 2: Individual One UI glass notification cards with magnetic swipe physics
        if (!standardItems.isEmpty()) {
            boolean foldApps = groupByApp && selectedPkgFilter.isEmpty() && appCounts.size() >= 2;
            Map<String, Integer> totalStdByApp = new LinkedHashMap<>();
            for (DiyNowBarNotifications.NotiItem item : standardItems) {
                totalStdByApp.put(
                        item.packageName, totalStdByApp.getOrDefault(item.packageName, 0) + 1);
            }
            Map<String, Integer> renderedByApp = new LinkedHashMap<>();

            for (DiyNowBarNotifications.NotiItem item : standardItems) {
                int seen = renderedByApp.getOrDefault(item.packageName, 0);
                if (foldApps && seen >= MAX_STD_ROWS_PER_APP) {
                    continue;
                }
                renderedByApp.put(item.packageName, seen + 1);
                SwipeableRowLayout row = obtainRow(previous, item, lockedMasked, now, false);
                row.notificationKey = item.key;
                magneticRows.add(row);
                if (canDismiss(item)) clearableRowViews.add(row);
                LayoutParams rLp =
                        new LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                if (!desired.isEmpty()) {
                    rLp.topMargin = seen == 0 && !liveItems.isEmpty() && desired.size() == liveItems.size() ? dp(8) : dp(6);
                }
                setRowLayout(row, rLp);
                desired.add(row);

                if (foldApps && seen + 1 == MAX_STD_ROWS_PER_APP) {
                    int remaining =
                            totalStdByApp.getOrDefault(item.packageName, 0) - MAX_STD_ROWS_PER_APP;
                    if (remaining > 0) {
                        String appName =
                                appLabels.getOrDefault(item.packageName, item.packageName);
                        String footerKey = item.packageName + "|" + appName + "|" + remaining;
                        View footer = foldFooters.computeIfAbsent(footerKey,
                                ignored -> buildFoldFooterRow(item.packageName, appName, remaining));
                        LayoutParams fLp =
                                new LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT);
                        fLp.topMargin = dp(6);
                        footer.setLayoutParams(fLp);
                        desired.add(footer);
                    }
                }
            }
        }

        // Reconcile by key: progress updates never detach unrelated rows or restart
        // their RemoteViews, chronometers, swipe state or accessibility focus.
        for (int i = listHost.getChildCount() - 1; i >= 0; i--) {
            View child = listHost.getChildAt(i);
            if (!desired.contains(child)) {
                listHost.removeViewAt(i);
                listGeometryChanged = true;
            }
        }
        for (int i = 0; i < desired.size(); i++) {
            View child = desired.get(i);
            if (listHost.indexOfChild(child) == i) continue;
            if (child.getParent() == listHost) listHost.removeView(child);
            listHost.addView(child, i);
            listGeometryChanged = true;
        }
        for (Chronometer chrono : oldChronos) if (!activeChronos.contains(chrono)) chrono.stop();
        for (CachedRow row : previous.values())
            if (!desired.contains(row.view)) row.view.cancelMagneticSpring();
        liveContents.keySet().retainAll(rowCache.keySet());
        foldFooters.values().retainAll(desired);

        if (resetScroll) {
            listScroll.scrollTo(0, 0);
        } else if (anchor != null) {
            pendingScrollAnchor = anchor;
            final int generation = scrollRestoreGeneration;
            ViewTreeObserver vto = listScroll.getViewTreeObserver();
            if (vto.isAlive()) {
                scrollRestoreListener =
                        new ViewTreeObserver.OnPreDrawListener() {
                            @Override
                            public boolean onPreDraw() {
                                ViewTreeObserver current = listScroll.getViewTreeObserver();
                                if (current.isAlive()) current.removeOnPreDrawListener(this);
                                if (scrollRestoreListener == this) scrollRestoreListener = null;
                                if (generation == scrollRestoreGeneration) {
                                    pendingScrollAnchor = null;
                                    restoreScrollAnchor(anchor);
                                }
                                return true;
                            }
                        };
                vto.addOnPreDrawListener(scrollRestoreListener);
            } else {
                listScroll.post(() -> {
                    if (generation == scrollRestoreGeneration) {
                        pendingScrollAnchor = null;
                        restoreScrollAnchor(anchor);
                    }
                });
            }
        }

        syncChronometers();
    }

    private void setRowLayout(View row, LayoutParams params) {
        if (row.getLayoutParams() instanceof LayoutParams old && old.height == params.height
                && old.topMargin == params.topMargin && old.width == params.width) return;
        row.setLayoutParams(params);
        listGeometryChanged = true;
    }

    private SwipeableRowLayout obtainRow(Map<String, CachedRow> previous,
            DiyNowBarNotifications.NotiItem item, boolean lockedMasked, long now, boolean live) {
        String options = live + "|" + isMasked(item, lockedMasked) + "|" + iconMode + "|"
                + showRemoteViews + "|" + accentColor + "|" + ignoreBouncer + "|" + expandedKeys.contains(item.key);
        CachedRow old = previous.get(item.key);
        if (old != null && old.options.equals(options)) {
            LiveContent content = liveContents.get(item.key);
            if (old.item == item || (old.item.contentHash.equals(item.contentHash)
                    && old.item.customRemoteViews == item.customRemoteViews)
                    || (live && !isMasked(item, lockedMasked) && content != null && updateLiveContent(content, item))) {
                activeChronos.addAll(old.chronos);
                rowCache.put(item.key, new CachedRow(old.view, item, options, old.chronos));
                return old.view;
            }
        }
        int chronoStart = activeChronos.size();
        SwipeableRowLayout view = live ? buildLiveCard(item, lockedMasked, now)
                : buildStandardRow(item, lockedMasked, now);
        rowCache.put(item.key, new CachedRow(view, item, options,
                new ArrayList<>(activeChronos.subList(chronoStart, activeChronos.size()))));
        listGeometryChanged = true;
        return view;
    }

    private static boolean sameIcon(Icon a, Icon b) {
        return a == b || a != null && b != null && a.getType() == Icon.TYPE_RESOURCE
                && b.getType() == Icon.TYPE_RESOURCE && a.getResId() == b.getResId()
                && Objects.equals(a.getResPackage(), b.getResPackage());
    }

    private boolean updateLiveContent(LiveContent content, DiyNowBarNotifications.NotiItem item) {
        var old = content.item;
        if (old.redacted || item.redacted || old.clearable != item.clearable
                || old.hasProgress != item.hasProgress || old.usesChronometer != item.usesChronometer
                || old.whenMs != item.whenMs || old.chronometerCountDown != item.chronometerCountDown
                || old.accentColor != item.accentColor || !old.appLabel.equals(item.appLabel)
                || !sameIcon(old.smallIcon, item.smallIcon) || !sameIcon(old.largeIcon, item.largeIcon)
                || !Objects.equals(old.contentIntent, item.contentIntent)
                || old.actions.size() != item.actions.size()) return false;
        for (int i = 0; i < old.actions.size(); i++) {
            var a = old.actions.get(i); var b = item.actions.get(i);
            if (!a.title.equals(b.title) || !Objects.equals(a.intent, b.intent)
                    || !sameIcon(a.icon, b.icon) || a.isReply != b.isReply
                    || a.authenticationRequired != b.authenticationRequired) return false;
        }
        if (showRemoteViews && (old.customRemoteViews != null || item.customRemoteViews != null)) {
            if (old.customRemoteViews == null || item.customRemoteViews == null || content.remote == null
                    || old.customRemoteViews.getLayoutId() != item.customRemoteViews.getLayoutId()
                    || !Objects.equals(old.customRemoteViews.getPackage(), item.customRemoteViews.getPackage())) return false;
            try {
                item.customRemoteViews.reapply(createNightRemoteViewsContext(getContext()), content.remote);
                listGeometryChanged = true; // Custom app layouts may change height.
            } catch (RuntimeException error) { return false; }
        }
        String headline = !item.title.isEmpty() ? item.title : item.appLabel;
        if (item.messageCount > 1) headline += " \u00B7 " + item.messageCount;
        String subtitle = !item.text.isEmpty() ? item.text : item.subText;
        if (!TextUtils.equals(content.headline.getText(), headline)) content.headline.setText(headline);
        if (!TextUtils.equals(content.subtitle.getText(), subtitle)) {
            content.subtitle.setText(subtitle);
            content.subtitle.setVisibility(subtitle.isEmpty() ? GONE : VISIBLE);
            listGeometryChanged = true;
        }
        if (content.percent != null) {
            String percent = DiyNowBarCard.formatProgressPercent(item.progress, item.progressMax, item.progressIndeterminate);
            if (!TextUtils.equals(content.percent.getText(), percent)) content.percent.setText(percent);
        }
        if (content.track != null) content.track.configure(
                DiyNowBarCard.normalizeNotificationAccent(item.accentColor, accentColor),
                item.progressIndeterminate ? .45f : item.progressMax > 0 ? item.progress / (float) item.progressMax : 0f,
                item.progressIndeterminate);
        content.item = item;
        return true;
    }

    private ScrollAnchor captureScrollAnchor() {
        int scrollY = listScroll.getScrollY();
        List<RowPosition> positions = new ArrayList<>();
        List<RowPosition> preceding = new ArrayList<>();
        for (SwipeableRowLayout row : magneticRows) {
            RowPosition position = new RowPosition(row.notificationKey, row.getTop() - scrollY);
            if (row.getBottom() > scrollY) positions.add(position);
            else preceding.add(position);
        }
        for (int i = preceding.size() - 1; i >= 0; i--) positions.add(preceding.get(i));
        return new ScrollAnchor(positions, scrollY);
    }

    private void restoreScrollAnchor(ScrollAnchor anchor) {
        int wantedY = anchor.fallbackY;
        search:
        for (RowPosition position : anchor.rows) {
            for (SwipeableRowLayout row : magneticRows) {
                if (position.key.equals(row.notificationKey)) {
                    wantedY = row.getTop() - position.topInViewport;
                    break search;
                }
            }
        }
        restoreClampedScroll(Math.max(0, wantedY));
    }

    private void cancelScrollRestore() {
        scrollRestoreGeneration++;
        pendingScrollAnchor = null;
        if (scrollRestoreListener == null) return;
        ViewTreeObserver observer = listScroll.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(scrollRestoreListener);
        scrollRestoreListener = null;
    }

    private boolean canDismiss(DiyNowBarNotifications.NotiItem item) {
        return item.clearable && (!hasExternalSnapshot || externalDismissIntents.containsKey(item.key));
    }

    private boolean isMasked(DiyNowBarNotifications.NotiItem item, boolean lockedMasked) {
        return item.redacted || (lockedMasked && hideOnLock);
    }

    private void restoreClampedScroll(int savedScrollY) {
        int maxScroll =
                Math.max(
                        0,
                        listHost.getHeight()
                                - listScroll.getHeight()
                                + listScroll.getPaddingTop()
                                + listScroll.getPaddingBottom());
        listScroll.scrollTo(0, Math.min(savedScrollY, maxScroll));
    }

    private SwipeableRowLayout buildLiveCard(
            DiyNowBarNotifications.NotiItem item, boolean lockedMasked, long now) {
        boolean masked = isMasked(item, lockedMasked);
        LiveContent content = new LiveContent();
        content.item = item;
        liveContents.put(item.key, content);
        int tileAccent = DiyNowBarCard.normalizeNotificationAccent(item.accentColor, accentColor);

        SwipeableRowLayout card = new SwipeableRowLayout(getContext(), canDismiss(item));
        card.setOrientation(VERTICAL);
        card.setPadding(dp(13), dp(11), dp(13), dp(11));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(DiyNowBarLiveViews.withAlpha(tileAccent, 0x24));
        bg.setStroke(Math.max(1, dp(1)), DiyNowBarLiveViews.withAlpha(tileAccent, 0x4E));
        card.setBackground(bg);
        card.setMagneticHost(magneticSwipeHost);
        card.setOnSwipeDismiss(dir -> dismissRowAnimated(card, content.item, dir, true));

        if (!previewOnly && item.contentIntent != null) {
            card.setClickable(true);
            card.setOnClickListener(
                    v ->
                            DiyNowBarNotifications.firePendingIntent(
                                    getContext(), content.item.contentIntent, ignoreBouncer));
        }

        // Header row: 36dp avatar + title + live dot/chrono or progress + X
        LinearLayout topRow = new LinearLayout(getContext());
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        topRow.addView(buildAvatarView(item, tileAccent, masked), new LayoutParams(dp(36), dp(36)));

        LinearLayout textsCol = new LinearLayout(getContext());
        textsCol.setOrientation(VERTICAL);
        LayoutParams tcLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.setMarginStart(dp(10));
        tcLp.setMarginEnd(dp(6));

        TextView headline = content.headline = new TextView(getContext());
        if (masked) {
            headline.setText(!item.appLabel.isEmpty() ? item.appLabel : item.packageName);
        } else {
            String displayTitle = !item.title.isEmpty() ? item.title : item.appLabel;
            if (item.messageCount > 1) {
                displayTitle = displayTitle + " \u00B7 " + item.messageCount;
            }
            headline.setText(displayTitle);
        }
        headline.setTextColor(Color.WHITE);
        headline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        headline.setTypeface(TYPEFACE_MEDIUM);
        headline.setIncludeFontPadding(false);
        headline.setSingleLine(true);
        headline.setEllipsize(TextUtils.TruncateAt.END);
        textsCol.addView(headline);

        String sub =
                masked
                        ? ModuleStrings.getOrFallback(
                                getContext(),
                                R.string.nowbar_noti_contents_hidden,
                                "Contents hidden")
                        : (!item.text.isEmpty() ? item.text : item.subText);
        {
            TextView subLine = content.subtitle = new TextView(getContext());
            subLine.setVisibility(sub.isEmpty() ? GONE : VISIBLE);
            subLine.setText(sub);
            subLine.setTextColor(masked ? 0x88FFFFFF : 0xD0FFFFFF);
            subLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            subLine.setMaxLines(2);
            subLine.setLineSpacing(0f, 1.1f);
            subLine.setEllipsize(TextUtils.TruncateAt.END);
            LayoutParams sbLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            sbLp.topMargin = dp(2);
            textsCol.addView(subLine, sbLp);
        }
        topRow.addView(textsCol, tcLp);

        if (!masked && ((item.usesChronometer && item.whenMs > 0L) || item.hasProgress)) {
            LinearLayout statusWrap = new LinearLayout(getContext());
            statusWrap.setOrientation(HORIZONTAL);
            statusWrap.setGravity(Gravity.CENTER_VERTICAL);

            View dot = new View(getContext());
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(tileAccent);
            dot.setBackground(dotBg);
            LayoutParams dLp = new LayoutParams(dp(6), dp(6));
            dLp.setMarginEnd(dp(5));
            statusWrap.addView(dot, dLp);

            if (item.usesChronometer && item.whenMs > 0L) {
                Chronometer chrono = new Chronometer(getContext());
                long base = SystemClock.elapsedRealtime() - (now - item.whenMs);
                chrono.setBase(base);
                chrono.setCountDown(item.chronometerCountDown);
                chrono.setTextColor(0xEEFFFFFF);
                chrono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                chrono.setTypeface(TYPEFACE_MEDIUM);
                chrono.setIncludeFontPadding(false);
                statusWrap.addView(chrono);
                activeChronos.add(chrono);
            } else {
                String pct =
                        DiyNowBarCard.formatProgressPercent(
                                item.progress, item.progressMax, item.progressIndeterminate);
                {
                    TextView pctTv = content.percent = new TextView(getContext());
                    pctTv.setText(pct);
                    pctTv.setTextColor(0xEEFFFFFF);
                    pctTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    pctTv.setTypeface(TYPEFACE_MEDIUM);
                    pctTv.setIncludeFontPadding(false);
                    statusWrap.addView(pctTv);
                }
            }
            topRow.addView(statusWrap);
        }

        if (canDismiss(item)) {
            topRow.addView(
                    buildDismissX(() -> dismissRowAnimated(card, content.item)),
                    topActionLayoutParams(dp(4)));
        }
        card.addView(topRow);

        boolean appliedCustomRv = false;
        if (showRemoteViews && !masked && item.customRemoteViews != null) {
            try {
                Context nightCtx = createNightRemoteViewsContext(getContext());
                MaxHeightClipFrameLayout rvHost =
                        new MaxHeightClipFrameLayout(getContext(), dp(148), dp(14));
                rvHost.setPadding(dp(6), dp(6), dp(6), dp(6));
                GradientDrawable rvBg = new GradientDrawable();
                rvBg.setCornerRadius(dp(14));
                rvBg.setColor(0x34000000);
                rvHost.setBackground(rvBg);

                View applied = item.customRemoteViews.apply(nightCtx, rvHost);
                if (applied != null) {
                    content.remote = applied;
                    rvHost.addView(
                            applied,
                            new FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT));
                    LayoutParams rvLp =
                            new LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    rvLp.topMargin = dp(8);
                    card.addView(rvHost, rvLp);
                    appliedCustomRv = true;
                }
            } catch (Throwable ignored) {
            }
        }

        if (!appliedCustomRv && !masked && item.hasProgress) {
            LiveProgressTrackView track = content.track = new LiveProgressTrackView(getContext());
            float frac =
                    item.progressIndeterminate
                            ? 0.45f
                            : (item.progressMax > 0
                                    ? Math.max(
                                            0f,
                                            Math.min(
                                                    1f,
                                                    item.progress / (float) item.progressMax))
                                    : 0f);
            track.configure(tileAccent, frac, item.progressIndeterminate);
            LayoutParams trLp =
                    new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
            trLp.topMargin = dp(9);
            card.addView(track, trLp);
        }

        if (!masked && !item.actions.isEmpty()) {
            View actionsBar = buildCompactActionRow(item);
            LayoutParams arLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            arLp.topMargin = dp(9);
            card.addView(actionsBar, arLp);
        }
        return card;
    }

    private SwipeableRowLayout buildStandardRow(
            DiyNowBarNotifications.NotiItem item,
            boolean lockedMasked,
            long now) {
        boolean masked = isMasked(item, lockedMasked);
        int tileAccent = DiyNowBarCard.normalizeNotificationAccent(item.accentColor, accentColor);

        SwipeableRowLayout row = new SwipeableRowLayout(getContext(), canDismiss(item));
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(dp(12), dp(10), dp(10), dp(10));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(18));
        cardBg.setColor(0x2A000000);
        cardBg.setStroke(Math.max(1, dp(1)), 0x18FFFFFF);
        row.setBackground(cardBg);
        row.setMagneticHost(magneticSwipeHost);
        row.setOnSwipeDismiss(dir -> dismissRowAnimated(row, item, dir, true));
        if (!previewOnly && item.contentIntent != null) {
            row.setClickable(true);
            row.setOnClickListener(
                    v ->
                            DiyNowBarNotifications.firePendingIntent(
                                    getContext(), item.contentIntent, ignoreBouncer));
        }

        row.addView(buildAvatarView(item, tileAccent, masked), new LayoutParams(dp(36), dp(36)));

        LinearLayout center = new LinearLayout(getContext());
        center.setOrientation(VERTICAL);
        LayoutParams cLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cLp.setMarginStart(dp(11));

        // Line 1: title (+ subtle inline app suffix) + age + optional expand chevron + X
        LinearLayout topLine = new LinearLayout(getContext());
        topLine.setOrientation(HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);
        topLine.setMinimumHeight(dp(24));

        String appName = !item.appLabel.isEmpty() ? item.appLabel : item.packageName;
        TextView titleView = new TextView(getContext());
        if (masked) {
            titleView.setText(appName);
        } else {
            String baseTitle = !item.title.isEmpty() ? item.title : appName;
            if (item.messageCount > 1) {
                baseTitle = baseTitle + " (" + item.messageCount + ")";
            }
            if (selectedPkgFilter.isEmpty()
                    && !appName.isEmpty()
                    && !baseTitle.equalsIgnoreCase(appName)) {
                SpannableStringBuilder ssb = new SpannableStringBuilder(baseTitle);
                int start = ssb.length();
                ssb.append(" \u00B7 ").append(appName);
                ssb.setSpan(
                        new ForegroundColorSpan(0x78FFFFFF),
                        start,
                        ssb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(
                        new RelativeSizeSpan(0.86f),
                        start,
                        ssb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                titleView.setText(ssb);
            } else {
                titleView.setText(baseTitle);
            }
        }
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        titleView.setTypeface(TYPEFACE_MEDIUM);
        titleView.setIncludeFontPadding(false);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams tvLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tvLp.gravity = Gravity.CENTER_VERTICAL;
        tvLp.setMarginEnd(dp(8));
        topLine.addView(titleView, tvLp);

        if (item.postTime > 0L) {
            TextView ageTv = new TextView(getContext());
            ageTv.setText(DiyNowBarCard.formatRelativeAge(item.postTime, now));
            ageTv.setTextColor(0x78FFFFFF);
            ageTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            ageTv.setIncludeFontPadding(false);
            ageTv.setSingleLine(true);
            LayoutParams ageLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            ageLp.gravity = Gravity.CENTER_VERTICAL;
            topLine.addView(ageTv, ageLp);
        }

        boolean expandableText =
                !masked && (item.messageLines.size() > 1 || item.text.length() > 75);
        boolean isExpanded = expandableText && expandedKeys.contains(item.key);
        ImageView chev = null;
        if (expandableText) {
            chev = buildTopActionIcon("chevron_down", 0x99FFFFFF, () -> {});
            chev.setRotation(isExpanded ? 180f : 0f);
            topLine.addView(chev, topActionLayoutParams(dp(4)));
        }

        if (canDismiss(item)) {
            topLine.addView(
                    buildDismissX(() -> dismissRowAnimated(row, item)),
                    dismissXLayoutParams());
        }
        center.addView(topLine);

        // Body row: message/text lines + optional BigPicture thumbnail
        String body =
                masked
                        ? ModuleStrings.getOrFallback(
                                getContext(),
                                R.string.nowbar_noti_contents_hidden,
                                "Contents hidden")
                        : (!item.text.isEmpty() ? item.text : item.subText);
        Bitmap picBmp =
                masked
                        ? null
                        : DiyNowBarNotifications.resolvePictureThumbBitmap(
                                getContext(), item, dp(40));
        LinearLayout bodyColRef = null;
        if (!body.isEmpty() || picBmp != null || item.messageLines.size() > 1) {
            LinearLayout bodyWrap = new LinearLayout(getContext());
            bodyWrap.setOrientation(HORIZONTAL);
            bodyWrap.setGravity(Gravity.TOP);
            LayoutParams bwLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            bwLp.topMargin = dp(2);

            LinearLayout bodyCol = new LinearLayout(getContext());
            bodyCol.setOrientation(VERTICAL);
            bodyCol.setClipChildren(true);
            bodyCol.setClipToPadding(true);
            populateBodyColumn(bodyCol, item, masked, body, isExpanded, false);
            bodyColRef = bodyCol;
            LayoutParams bcLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            bodyWrap.addView(bodyCol, bcLp);

            if (picBmp != null) {
                ImageView picIv = new ImageView(getContext());
                picIv.setImageBitmap(picBmp);
                picIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LayoutParams pLp = new LayoutParams(dp(40), dp(40));
                pLp.setMarginStart(dp(8));
                bodyWrap.addView(picIv, pLp);
            }
            center.addView(bodyWrap, bwLp);
        }

        if (chev != null) {
            final ImageView chevronView = chev;
            final LinearLayout expandBodyCol = bodyColRef;
            chevronView.setOnClickListener(
                    v -> toggleRowExpansion(item, masked, body, expandBodyCol, chevronView));
        }

        if (!masked && !item.actions.isEmpty()) {
            View actionsBar = buildCompactActionRow(item);
            LayoutParams arLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            arLp.topMargin = dp(7);
            center.addView(actionsBar, arLp);
        }

        row.addView(center, cLp);
        return row;
    }

    private View buildFoldFooterRow(String pkg, String appName, int remaining) {
        int accentTint = DiyNowBarCard.normalizeNotificationAccent(accentColor, 0xFF60A5FA);
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(14));
        pillBg.setColor(0x1EFFFFFF);
        row.setBackground(pillBg);
        row.setClickable(true);
        row.setOnClickListener(
                v -> {
                    performOneUiHaptic(v, HAPTIC_SEM_TICK, HapticFeedbackConstants.CLOCK_TICK);
                    selectedPkgFilter = pkg;
                    animateNextCategoryTransition = true;
                    resetScrollOnNextRebuild = true;
                    rebuildIfNeeded();
                });

        TextView footer = new TextView(getContext());
        footer.setText(
                ModuleStrings.getOrFallback(
                        getContext(),
                        R.string.nowbar_noti_more_from_app,
                        "+%1$d more from %2$s",
                        remaining,
                        appName));
        footer.setTextColor(accentTint);
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        footer.setTypeface(TYPEFACE_MEDIUM);
        footer.setIncludeFontPadding(false);
        footer.setSingleLine(true);
        footer.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams fLp =
                new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(footer, fLp);

        ImageView chev = new ImageView(getContext());
        chev.setImageBitmap(DiyNowBarIcons.drawSymbolGlyph("chevron", dp(12), accentTint));
        chev.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LayoutParams cLp = new LayoutParams(dp(12), dp(12));
        cLp.gravity = Gravity.CENTER_VERTICAL;
        cLp.setMarginStart(dp(6));
        row.addView(chev, cLp);
        return row;
    }

    private ImageView buildAvatarView(DiyNowBarNotifications.NotiItem item, int tileAccent, boolean masked) {
        ImageView avatar = new ImageView(getContext());
        // Contact pictures remain notification content; only app-icon slots use this preference.
        Bitmap preferred = masked || item.redacted || item.largeIcon == null
                ? NotificationCardIcons.preferred(getContext(), item, iconMode, dp(36), masked)
                : null;
        Bitmap bmp = preferred != null ? preferred : masked
                ? DiyNowBarNotifications.resolveAppChipIconBitmap(getContext(), item.packageName, dp(36))
                : DiyNowBarNotifications.resolveTileAvatarBitmap(getContext(), item, dp(36));
        if (bmp != null) {
            avatar.setImageBitmap(bmp);
            avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        } else {
            GradientDrawable fallbackBg = new GradientDrawable();
            fallbackBg.setCornerRadius(dp(11));
            fallbackBg.setColor(tileAccent);
            avatar.setBackground(fallbackBg);
            avatar.setScaleType(ImageView.ScaleType.CENTER);
            avatar.setImageBitmap(DiyNowBarIcons.drawSymbolGlyph("bell", dp(18), Color.WHITE));
        }
        return avatar;
    }

    private ImageView buildTopActionIcon(String glyphKey, int tint, Runnable onClick) {
        ImageView iv = new ImageView(getContext());
        iv.setImageBitmap(DiyNowBarIcons.drawSymbolGlyph(glyphKey, dp(16), tint));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = dp(4);
        iv.setPadding(pad, pad, pad, pad);
        iv.setClickable(true);
        iv.setOnClickListener(v -> onClick.run());
        return iv;
    }

    private LayoutParams topActionLayoutParams(int marginStartPx) {
        LayoutParams lp = new LayoutParams(dp(24), dp(24));
        lp.gravity = Gravity.CENTER_VERTICAL;
        lp.setMarginStart(marginStartPx);
        return lp;
    }

    private ImageView buildDismissX(Runnable onClick) {
        return buildTopActionIcon("close", 0x7AFFFFFF, onClick);
    }

    private LayoutParams dismissXLayoutParams() {
        return topActionLayoutParams(dp(2));
    }

    private View buildCompactActionRow(DiyNowBarNotifications.NotiItem item) {
        HorizontalScrollView scroll = new NonInterceptingHorizontalScrollView(getContext());
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        int limit = Math.min(3, item.actions.size());
        for (int a = 0; a < limit; a++) {
            DiyNowBarNotifications.NotiAction action = item.actions.get(a);
            TextView btn = new TextView(getContext());
            btn.setText(action.title);
            btn.setTextColor(Color.WHITE);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            btn.setTypeface(TYPEFACE_MEDIUM);
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            btn.setPadding(dp(12), 0, dp(12), 0);
            btn.setMinHeight(dp(26));
            GradientDrawable btnBg = new GradientDrawable();
            btnBg.setCornerRadius(dp(13));
            btnBg.setColor(0x22FFFFFF);
            btn.setBackground(btnBg);
            btn.setClickable(true);
            btn.setOnClickListener(
                    v -> {
                        performOneUiHaptic(btn, HAPTIC_SEM_CLICK, HapticFeedbackConstants.CONTEXT_CLICK);
                        if (previewOnly) {
                            btn.animate()
                                    .scaleX(0.95f)
                                    .scaleY(0.95f)
                                    .setDuration(70L)
                                    .withEndAction(
                                            () ->
                                                    btn.animate()
                                                            .scaleX(1f)
                                                            .scaleY(1f)
                                                            .setDuration(110L)
                                                            .start())
                                    .start();
                            return;
                        }
                        android.app.PendingIntent targetPi =
                                action.isReply && item.contentIntent != null
                                        ? item.contentIntent
                                        : action.intent;
                        btn.setEnabled(false);
                        DiyNowBarNotifications.fireNotificationAction(getContext(), action, targetPi, accepted -> {
                            btn.setEnabled(true);
                            if (!accepted || targetPi == null || targetPi.isActivity()) return;
                            GradientDrawable doneBg = new GradientDrawable();
                            doneBg.setCornerRadius(dp(13));
                            doneBg.setColor(
                                    DiyNowBarLiveViews.withAlpha(accentColor, 0x66));
                            btn.setBackground(doneBg);
                            btn.animate()
                                    .scaleX(0.95f)
                                    .scaleY(0.95f)
                                    .setDuration(70L)
                                    .withEndAction(
                                            () ->
                                                    btn.animate()
                                                            .scaleX(1f)
                                                            .scaleY(1f)
                                                            .setDuration(110L)
                                                            .start())
                                    .start();
                        });
                    });
            LayoutParams bLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            if (a > 0) bLp.setMarginStart(dp(6));
            row.addView(btn, bLp);
        }
        scroll.addView(
                row,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private static Context createNightRemoteViewsContext(Context base) {
        if (base == null) return null;
        try {
            Configuration cfg = new Configuration(base.getResources().getConfiguration());
            cfg.uiMode =
                    (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                            | Configuration.UI_MODE_NIGHT_YES;
            return base.createConfigurationContext(cfg);
        } catch (Throwable ignored) {
            return base;
        }
    }

    private View buildEmptyState() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(16), dp(18), dp(16), dp(18));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        bg.setColor(0x22000000);
        bg.setStroke(Math.max(1, dp(1)), 0x16FFFFFF);
        box.setBackground(bg);

        ImageView iv = new ImageView(getContext());
        iv.setImageBitmap(DiyNowBarIcons.drawSymbolGlyph("bell", dp(24), 0xCCFFFFFF));
        box.addView(iv, new LayoutParams(dp(24), dp(24)));

        TextView headline = new TextView(getContext());
        headline.setText(
                ModuleStrings.getOrFallback(
                        getContext(), R.string.nowbar_noti_empty_title, "All caught up"));
        headline.setTextColor(Color.WHITE);
        headline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        headline.setTypeface(TYPEFACE_MEDIUM);
        LayoutParams hLp =
                new LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(8);
        box.addView(headline, hLp);

        TextView note = new TextView(getContext());
        note.setText(
                ModuleStrings.getOrFallback(
                        getContext(),
                        R.string.nowbar_noti_empty_summary,
                        "New notifications will appear live right here."));
        note.setTextColor(0x9EFFFFFF);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        note.setGravity(Gravity.CENTER);
        LayoutParams nLp =
                new LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = dp(3);
        box.addView(note, nLp);

        if (previewOnly) {
            TextView reset = new TextView(getContext());
            reset.setText(
                    ModuleStrings.getOrFallback(
                            getContext(), R.string.nowbar_noti_reset_preview, "Reset preview"));
            reset.setTextColor(Color.WHITE);
            reset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            reset.setTypeface(TYPEFACE_MEDIUM);
            reset.setPadding(dp(14), dp(6), dp(14), dp(6));
            GradientDrawable rBg = new GradientDrawable();
            rBg.setCornerRadius(dp(14));
            rBg.setColor(DiyNowBarLiveViews.withAlpha(accentColor, 0xD8));
            reset.setBackground(rBg);
            reset.setClickable(true);
            reset.setOnClickListener(
                    v -> {
                        performOneUiHaptic(
                                v, HAPTIC_SEM_CLICK, HapticFeedbackConstants.CONTEXT_CLICK);
                        previewSamplePool.clear();
                        previewSamplePool.addAll(
                                DiyNowBarNotifications.samplePreviewItems(getContext()));
                        resetScrollOnNextRebuild = true;
                        lastRenderedSig = "";
                        rebuildIfNeeded();
                    });
            LayoutParams rLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.topMargin = dp(10);
            box.addView(reset, rLp);
        }
        return box;
    }

    private void toggleRowExpansion(
            DiyNowBarNotifications.NotiItem item,
            boolean masked,
            String body,
            LinearLayout bodyCol,
            ImageView chev) {
        if (item == null || chev == null) return;
        boolean nextExpanded = !expandedKeys.remove(item.key);
        if (nextExpanded) {
            expandedKeys.add(item.key);
        }
        performOneUiHaptic(chev, HAPTIC_SEM_EXPAND, HapticFeedbackConstants.CLOCK_TICK);

        chev.animate().cancel();
        chev.animate()
                .rotation(nextExpanded ? 180f : 0f)
                .setDuration(CHEVRON_ROTATE_DURATION_MS)
                .setInterpolator(ROTATION_INTERP)
                .start();

        heightRevision++;
        if (bodyCol == null) {
            lastRenderedSig = "";
            rebuildIfNeeded();
            return;
        }

        Object prevTag = bodyCol.getTag(TAG_ROW_HEIGHT_ANIM);
        if (prevTag instanceof ValueAnimator prevAnim) {
            bodyCol.setTag(TAG_ROW_HEIGHT_ANIM, null);
            activeRowAnimators.remove(prevAnim);
            prevAnim.cancel();
        }

        int startH = bodyCol.getHeight();
        int colWidth = bodyCol.getWidth();
        if (startH <= 0 || colWidth <= 0 || !isAttachedToWindow()) {
            populateBodyColumn(bodyCol, item, masked, body, nextExpanded, false);
            requestOuterHostResize();
            return;
        }

        ViewGroup.LayoutParams lp = bodyCol.getLayoutParams();
        if (lp == null) return;
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        bodyCol.setLayoutParams(lp);
        populateBodyColumn(bodyCol, item, masked, body, nextExpanded, true);

        bodyCol.measure(
                MeasureSpec.makeMeasureSpec(colWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int targetH = bodyCol.getMeasuredHeight();

        // Measure outer host while bodyCol is still WRAP_CONTENT so panel.measure() reads targetH
        requestOuterHostResize();

        if (Math.abs(targetH - startH) < 2) {
            return;
        }

        lp.height = startH;
        bodyCol.setLayoutParams(lp);

        ValueAnimator heightAnim = ValueAnimator.ofInt(startH, targetH);
        heightAnim.setDuration(EXPAND_HEIGHT_DURATION_MS);
        heightAnim.setInterpolator(FAST_OUT_SLOW_IN);
        heightAnim.addUpdateListener(
                anim -> {
                    ViewGroup.LayoutParams curLp = bodyCol.getLayoutParams();
                    if (curLp == null) return;
                    curLp.height = (Integer) anim.getAnimatedValue();
                    bodyCol.setLayoutParams(curLp);
                });
        heightAnim.addListener(
                new AnimatorListenerAdapter() {
                    private boolean cancelled;

                    @Override
                    public void onAnimationCancel(Animator animation) {
                        cancelled = true;
                        bodyCol.setTag(TAG_ROW_HEIGHT_ANIM, null);
                        activeRowAnimators.remove(heightAnim);
                    }

                    @Override
                    public void onAnimationEnd(Animator animation) {
                        bodyCol.setTag(TAG_ROW_HEIGHT_ANIM, null);
                        activeRowAnimators.remove(heightAnim);
                        if (cancelled) return;
                        ViewGroup.LayoutParams endLp = bodyCol.getLayoutParams();
                        if (endLp != null) {
                            endLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                            bodyCol.setLayoutParams(endLp);
                        }
                        if (rebuildAfterMotion) handler.post(DiyNowBarNotificationPanel.this::rebuildIfNeeded);
                        if (resizeAfterMotion) queueOuterHostResize();
                    }
                });
        bodyCol.setTag(TAG_ROW_HEIGHT_ANIM, heightAnim);
        activeRowAnimators.add(heightAnim);
        heightAnim.start();
    }

    private void populateBodyColumn(
            LinearLayout bodyCol,
            DiyNowBarNotifications.NotiItem item,
            boolean masked,
            String body,
            boolean expanded,
            boolean animateReveal) {
        if (bodyCol == null || item == null) return;
        bodyCol.removeAllViews();
        if (expanded && item.messageLines.size() > 1) {
            int lineCount = Math.min(3, item.messageLines.size());
            int start = item.messageLines.size() - lineCount;
            for (int m = start; m < item.messageLines.size(); m++) {
                TextView mTv = new TextView(getContext());
                mTv.setText(item.messageLines.get(m));
                mTv.setTextColor(m == item.messageLines.size() - 1 ? 0xE6FFFFFF : 0xB8FFFFFF);
                mTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                mTv.setMaxLines(2);
                mTv.setEllipsize(TextUtils.TruncateAt.END);
                LayoutParams mlLp =
                        new LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                if (m > start) mlLp.topMargin = dp(2);
                bodyCol.addView(mTv, mlLp);
                if (animateReveal) {
                    int idx = m - start;
                    mTv.setAlpha(0f);
                    mTv.setTranslationY(dp(4));
                    mTv.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setStartDelay(idx * 20L)
                            .setDuration(CROSSFADE_DURATION_MS)
                            .setInterpolator(ALPHA_IN)
                            .start();
                }
            }
        } else if (!body.isEmpty()) {
            TextView bodyTv = new TextView(getContext());
            bodyTv.setText(body);
            bodyTv.setTextColor(masked ? 0x88FFFFFF : 0xCCFFFFFF);
            bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            bodyTv.setMaxLines(expanded ? 6 : 2);
            bodyTv.setLineSpacing(0f, 1.12f);
            bodyTv.setEllipsize(TextUtils.TruncateAt.END);
            bodyCol.addView(bodyTv);
            if (animateReveal) {
                bodyTv.setAlpha(0.62f);
                bodyTv.animate()
                        .alpha(1f)
                        .setDuration(CROSSFADE_DURATION_MS)
                        .setInterpolator(ALPHA_IN)
                        .start();
            }
        }
    }

    private void requestOuterHostResize() {
        if (deferHostResize()) return;
        resizeAfterMotion = false;
        if (!previewOnly && !hasExternalSnapshot && isAttachedToWindow()) {
            View hostCard = hostCardRef.get();
            if (hostCard != null) {
                DiyNowBarLiveViews.requestResizeExpandedHost(
                        hostCard, this, EXPAND_HEIGHT_DURATION_MS, FAST_OUT_SLOW_IN);
            }
        }
    }

    boolean deferHostResize() {
        if (dismissingKeys.isEmpty() && activeRowAnimators.isEmpty()) return false;
        resizeAfterMotion = true;
        return true;
    }

    private void queueOuterHostResize() {
        if (outerResizeQueued || !isAttachedToWindow()) return;
        outerResizeQueued = true;
        postOnAnimation(outerResize);
    }

    private void dismissRowAnimated(View row, DiyNowBarNotifications.NotiItem item) {
        dismissRowAnimated(row, item, 1, false);
    }

    private void dismissRowAnimated(
            View row,
            DiyNowBarNotifications.NotiItem item,
            int direction,
            boolean fromSwipe) {
        if (row == null || item == null || !dismissingKeys.add(item.key)) return;
        row.setClickable(false);
        if (row instanceof SwipeableRowLayout sr) {
            sr.cancelMagneticSpring();
        }
        performOneUiHaptic(row, HAPTIC_SEM_CLICK, HapticFeedbackConstants.CONTEXT_CLICK);

        int dir = direction < 0 ? -1 : 1;
        float slideTarget =
                fromSwipe
                        ? dir * Math.max(dp(120), Math.round(row.getWidth() * 0.72f))
                        : dir * dp(72);
        long slideMs = DISMISS_SLIDE_DURATION_MS;
        if (fromSwipe) {
            float doneFrac =
                    Math.min(
                            0.55f,
                            Math.abs(row.getTranslationX()) / Math.max(1f, Math.abs(slideTarget)));
            slideMs = Math.max(110L, Math.round(DISMISS_SLIDE_DURATION_MS * (1f - doneFrac)));
        }

        row.animate()
                .alpha(0f)
                .translationX(slideTarget)
                .setDuration(slideMs)
                .setInterpolator(FAST_OUT_LINEAR_IN)
                .withEndAction(
                        () -> {
                            if (!dismissingKeys.contains(item.key)) return;
                            int startH = row.getHeight();
                            if (startH <= 0 || !isAttachedToWindow()) {
                                completeSingleDismiss(item);
                                return;
                            }
                            ViewGroup.MarginLayoutParams rawMlp =
                                    row.getLayoutParams() instanceof ViewGroup.MarginLayoutParams m
                                            ? m
                                            : null;
                            int origTopMargin = rawMlp != null ? rawMlp.topMargin : 0;
                            int rowIdx = listHost.indexOfChild(row);
                            View nextSibling =
                                    (rowIdx == 0 && listHost.getChildCount() > 1)
                                            ? listHost.getChildAt(1)
                                            : null;
                            ViewGroup.MarginLayoutParams nextMlp =
                                    nextSibling != null
                                                    && nextSibling.getLayoutParams()
                                                            instanceof ViewGroup.MarginLayoutParams nm
                                            ? nm
                                            : null;
                            int nextOrigTop = nextMlp != null ? nextMlp.topMargin : 0;

                            ValueAnimator collapse = ValueAnimator.ofFloat(1f, 0f);
                            collapse.setDuration(DISMISS_COLLAPSE_DURATION_MS);
                            collapse.setInterpolator(FAST_OUT_SLOW_IN);
                            collapse.addUpdateListener(
                                    anim -> {
                                        float frac = (Float) anim.getAnimatedValue();
                                        ViewGroup.LayoutParams lp = row.getLayoutParams();
                                        if (lp == null) return;
                                        lp.height = Math.round(startH * frac);
                                        if (rawMlp != null && origTopMargin != 0) {
                                            rawMlp.topMargin = Math.round(origTopMargin * frac);
                                        }
                                        row.setLayoutParams(lp);
                                        if (nextMlp != null && nextOrigTop > 0) {
                                            nextMlp.topMargin = Math.round(nextOrigTop * frac);
                                            nextSibling.setLayoutParams(nextMlp);
                                        }
                                    });
                            collapse.addListener(
                                    new AnimatorListenerAdapter() {
                                        private boolean cancelled;

                                        @Override
                                        public void onAnimationCancel(Animator animation) {
                                            cancelled = true;
                                            dismissingKeys.remove(item.key);
                                            activeRowAnimators.remove(collapse);
                                        }

                                        @Override
                                        public void onAnimationEnd(Animator animation) {
                                            activeRowAnimators.remove(collapse);
                                            if (!cancelled && dismissingKeys.contains(item.key)) completeSingleDismiss(item);
                                        }
                                    });
                            activeRowAnimators.add(collapse);
                            collapse.start();
                        })
                .start();
    }

    private void completeSingleDismiss(DiyNowBarNotifications.NotiItem item) {
        dismissingKeys.remove(item.key);
        // A collapsed swipe row is no longer reusable, including on rejected dismissals.
        rowCache.remove(item.key);
        liveContents.remove(item.key);
        if (previewOnly) {
            previewSamplePool.remove(item);
            lastRenderedSig = "";
            rebuildIfNeeded();
            return;
        }
        if (hasExternalSnapshot) {
            android.app.PendingIntent pi = externalDismissIntents.get(item.key);
            holdDismissedItem(item);
            DiyNowBarNotifications.fireDismissCapability(getContext(), pi, accepted -> {
                if (!accepted) restoreDismissedItem(item);
            });
            lastRenderedSig = "";
            rebuildIfNeeded();
            return;
        }
        holdDismissedItem(item);
        DiyNowBarNotifications.dismiss(item.key, accepted -> {
            if (!accepted) restoreDismissedItem(item);
        });
        lastRenderedSig = "";
        rebuildIfNeeded();
    }

    private void holdDismissedItem(DiyNowBarNotifications.NotiItem item) {
        long until = SystemClock.uptimeMillis() + 1200L;
        optimisticDismissals.put(item.key, new Dismissal(item.postTime, until));
        scheduleExpiry(until);
    }

    private void restoreDismissedItem(DiyNowBarNotifications.NotiItem item) {
        Dismissal pending = optimisticDismissals.get(item.key);
        if (pending != null && pending.postTime == item.postTime) optimisticDismissals.remove(item.key);
        if (hasExternalSnapshot) requestExternalSnapshot();
        lastRenderedSig = "";
        rebuildIfNeeded();
    }

    private Runnable pendingClear;

    private void onClearAllClicked() {
        if (pendingClear != null || !dismissingKeys.isEmpty()) return;
        // Freeze the rows the user actually saw. The chip, ranking and even a
        // notification's post time may change during the staggered exit.
        boolean allApps = selectedPkgFilter.isEmpty();
        Map<String, Long> targets = new LinkedHashMap<>(visibleClearable);
        if (targets.isEmpty()) return;
        performOneUiHaptic(clearAllBtn, HAPTIC_SEM_EXPAND, HapticFeedbackConstants.CONFIRM);
        List<View> animateTargets = new ArrayList<>(clearableRowViews);
        int step = 50;
        long accumDelay = 0L;
        for (int i = animateTargets.size() - 1; i >= 0; i--) {
            View v = animateTargets.get(i);
            if (v == null) continue;
            v.animate()
                    .alpha(0f)
                    .translationX(dp(72))
                    .setStartDelay(accumDelay)
                    .setDuration(DISMISS_SLIDE_DURATION_MS)
                    .setInterpolator(FAST_OUT_LINEAR_IN)
                    .start();
            step = Math.max(25, step - 5);
            accumDelay = Math.min(200L, accumDelay + step);
        }
        long delayMs =
                animateTargets.isEmpty()
                        ? 0L
                        : Math.min(360L, accumDelay + DISMISS_SLIDE_DURATION_MS - 20L);

        pendingClear = () -> {
            pendingClear = null;
            // A rejected dismissal or a repost must not inherit an invisible row.
            for (View row : animateTargets) {
                row.animate().cancel();
                row.animate().setStartDelay(0);
                row.setAlpha(1f);
                row.setTranslationX(0f);
            }
            if (previewOnly) {
                previewSamplePool.removeIf(item -> Objects.equals(targets.get(item.key), item.postTime));
            } else {
                List<String> keys = new ArrayList<>();
                for (var item : resolveSourceItems()) {
                    if (!canDismiss(item) || !Objects.equals(targets.get(item.key), item.postTime))
                        continue;
                    keys.add(item.key);
                    holdDismissedItem(item);
                }
                if (hasExternalSnapshot) {
                    if (allApps && externalClearAllPi != null && keys.size() == targets.size()
                            && targets.keySet().equals(externalDismissIntents.keySet())) {
                        DiyNowBarNotifications.fireDismissCapability(getContext(), externalClearAllPi,
                                accepted -> {
                                    if (!accepted) optimisticDismissals.keySet().removeAll(keys);
                                });
                    } else {
                        for (String key : keys) {
                            DiyNowBarNotifications.fireDismissCapability(getContext(),
                                    externalDismissIntents.get(key), accepted -> {
                                        if (!accepted) optimisticDismissals.remove(key);
                                    });
                        }
                    }
                    requestExternalSnapshot();
                } else {
                    DiyNowBarNotifications.dismissAll(keys);
                }
            }
            lastRenderedSig = "";
            rebuildIfNeeded();
        };
        if (delayMs > 0L) handler.postDelayed(pendingClear, delayMs);
        else pendingClear.run();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        registerExternalPrivacyReceiver();
        registerExternalPolicyReceiver();
        post(this::requestExternalSnapshot);
        if (!previewOnly && !hasExternalSnapshot && !listenerBound) {
            listenerBound = true;
            DiyNowBarNotifications.addListener(onNotificationsChanged);
        }
        syncChronometers();
        if (!previewOnly && screenInteractive && isShown()) {
            rebuildIfNeeded();
        }
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncChronometers();
        if (!previewOnly && visibility == VISIBLE && isAttachedToWindow() && screenInteractive) {
            rebuildIfNeeded();
            requestExternalSnapshot();
            if (!hasExternalSnapshot) DiyNowBarNotifications.syncFromSystem();
        }
    }

    private void rememberPresentation() {
        if (previewOnly || cardId.isEmpty()) return;
        ScrollAnchor anchor = restoredScrollAnchor != null ? restoredScrollAnchor
                : pendingScrollAnchor != null ? pendingScrollAnchor : captureScrollAnchor();
        presentations.put(cardId, new Presentation(selectedPkgFilter, anchor,
                Set.copyOf(expandedKeys), chipScroll.getScrollX()));
    }

    @Override
    protected void onDetachedFromWindow() {
        rememberPresentation();
        resetDismissals();
        externalRequestGeneration++;
        if (externalPolicyReceiver != null) {
            getContext().unregisterReceiver(externalPolicyReceiver);
            externalPolicyReceiver = null;
        }
        if (externalPrivacyReceiver != null) {
            getContext().unregisterReceiver(externalPrivacyReceiver);
            externalPrivacyReceiver = null;
        }
        if (listenerBound) {
            listenerBound = false;
            DiyNowBarNotifications.removeListener(onNotificationsChanged);
        }
        for (Chronometer c : activeChronos) {
            if (c != null) c.stop();
        }
        activeChronos.clear();
        rowCache.clear();
        liveContents.clear();
        foldFooters.clear();
        lastRenderedSig = "";
        chipsSignature = "";
        cancelActiveRowAnimators();
        cancelMagneticSprings();
        magneticRows.clear();
        clearableRowViews.clear();
        visibleClearable.clear();
        removeCallbacks(outerResize);
        outerResizeQueued = resizeAfterMotion = rebuildAfterMotion = false;
        cancelScrollRestore();
        super.onDetachedFromWindow();
    }

    private void cancelActiveRowAnimators() {
        if (activeRowAnimators.isEmpty()) return;
        List<ValueAnimator> copy = new ArrayList<>(activeRowAnimators);
        activeRowAnimators.clear();
        for (ValueAnimator va : copy) {
            if (va != null) va.cancel();
        }
    }

    private void cancelMagneticSprings() {
        for (SwipeableRowLayout row : magneticRows) {
            if (row != null) row.cancelMagneticSpring();
        }
    }

    private final MagneticSwipeHost magneticSwipeHost =
            new MagneticSwipeHost() {
                @Override
                public void onMagneticPull(
                        SwipeableRowLayout swiped, float rawDx, boolean dismissible) {
                    int centerIdx = magneticRows.indexOf(swiped);
                    if (centerIdx < 0) return;
                    float scale = dismissible ? 1f : MAGNETIC_NON_DISMISSIBLE_SCALE;
                    int mid = MAGNETIC_MULTIPLIERS.length / 2;
                    for (int offset = -mid; offset <= mid; offset++) {
                        int idx = centerIdx + offset;
                        if (idx < 0 || idx >= magneticRows.size()) continue;
                        SwipeableRowLayout target = magneticRows.get(idx);
                        if (target == null) continue;
                        float mult = MAGNETIC_MULTIPLIERS[offset + mid];
                        target.setMagneticTranslationX(rawDx * mult * scale);
                    }
                }

                @Override
                public void onMagneticDetach(
                        SwipeableRowLayout swiped, float rawDx, float xVelocity) {
                    playMagneticThresholdHaptic(swiped);
                    int centerIdx = magneticRows.indexOf(swiped);
                    float dir = rawDx >= 0f ? 1f : -1f;
                    int mid = MAGNETIC_MULTIPLIERS.length / 2;
                    for (int offset = -mid; offset <= mid; offset++) {
                        int idx = centerIdx + offset;
                        if (idx < 0 || idx >= magneticRows.size()) continue;
                        SwipeableRowLayout target = magneticRows.get(idx);
                        if (target == null || target == swiped) continue;
                        target.springMagneticTo(0f, 0f, SNAP_SPRING_STIFFNESS, SNAP_SPRING_DAMPING);
                    }
                    swiped.springMagneticTo(
                            rawDx,
                            Math.abs(xVelocity) * dir,
                            DETACH_SPRING_STIFFNESS,
                            DETACH_SPRING_DAMPING);
                }

                @Override
                public void onMagneticReattach(
                        SwipeableRowLayout swiped, float rawDx, float xVelocity) {
                    playMagneticThresholdHaptic(swiped);
                    int centerIdx = magneticRows.indexOf(swiped);
                    if (centerIdx < 0) return;
                    int mid = MAGNETIC_MULTIPLIERS.length / 2;
                    for (int offset = -mid; offset <= mid; offset++) {
                        int idx = centerIdx + offset;
                        if (idx < 0 || idx >= magneticRows.size()) continue;
                        SwipeableRowLayout target = magneticRows.get(idx);
                        if (target == null) continue;
                        float mult = MAGNETIC_MULTIPLIERS[offset + mid];
                        float vel = target == swiped ? xVelocity * mult : 0f;
                        target.springMagneticTo(
                                rawDx * mult,
                                vel,
                                DETACH_SPRING_STIFFNESS,
                                DETACH_SPRING_DAMPING);
                    }
                }

                @Override
                public void onMagneticSnapAllBack(SwipeableRowLayout swiped, float xVelocity) {
                    int centerIdx = magneticRows.indexOf(swiped);
                    int mid = MAGNETIC_MULTIPLIERS.length / 2;
                    if (centerIdx >= 0) {
                        for (int offset = -mid; offset <= mid; offset++) {
                            int idx = centerIdx + offset;
                            if (idx < 0 || idx >= magneticRows.size()) continue;
                            SwipeableRowLayout target = magneticRows.get(idx);
                            if (target == null) continue;
                            float mult = MAGNETIC_MULTIPLIERS[offset + mid];
                            target.springMagneticTo(
                                    0f,
                                    xVelocity * mult,
                                    SNAP_SPRING_STIFFNESS,
                                    SNAP_SPRING_DAMPING);
                        }
                    } else if (swiped != null) {
                        swiped.springMagneticTo(
                                0f, xVelocity, SNAP_SPRING_STIFFNESS, SNAP_SPRING_DAMPING);
                    }
                    if (swiped != null && swiped.getAlpha() < 0.999f) {
                        swiped.animate()
                                .alpha(1f)
                                .setDuration(180L)
                                .setInterpolator(ROTATION_INTERP)
                                .start();
                    }
                }

                @Override
                public void onMagneticNeighborsReset(SwipeableRowLayout swiped) {
                    int centerIdx = magneticRows.indexOf(swiped);
                    if (centerIdx < 0) return;
                    int mid = MAGNETIC_MULTIPLIERS.length / 2;
                    for (int offset = -mid; offset <= mid; offset++) {
                        int idx = centerIdx + offset;
                        if (idx < 0 || idx >= magneticRows.size()) continue;
                        SwipeableRowLayout target = magneticRows.get(idx);
                        if (target == null || target == swiped) continue;
                        if (Math.abs(target.getTranslationX()) > 0.5f) {
                            target.springMagneticTo(
                                    0f, 0f, SNAP_SPRING_STIFFNESS, SNAP_SPRING_DAMPING);
                        }
                    }
                }
            };

    private static void playMagneticThresholdHaptic(View target) {
        if (target == null) return;
        Context ctx = target.getContext();
        if (ctx != null) {
            try {
                boolean enabled =
                        Settings.System.getInt(
                                        ctx.getContentResolver(), "haptic_feedback_enabled", 1)
                                != 0;
                if (!enabled) return;
                VibratorManager vm = ctx.getSystemService(VibratorManager.class);
                Vibrator vib = vm != null ? vm.getDefaultVibrator() : null;
                if (vib != null
                        && vib.hasVibrator()
                        && vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_TICK)) {
                    VibrationEffect effect =
                            VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 1.0f)
                                    .compose();
                    VibrationAttributes attrs =
                            new VibrationAttributes.Builder()
                                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                                    .build();
                    vib.vibrate(effect, attrs);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        performOneUiHaptic(target, HAPTIC_SEM_EXPAND, HapticFeedbackConstants.CLOCK_TICK);
    }

    private static void performOneUiHaptic(View target, int semIndex, int fallbackConstant) {
        if (target == null) return;
        int code = resolveSemHapticCode(semIndex, fallbackConstant);
        try {
            target.performHapticFeedback(code);
        } catch (Throwable ignored) {
        }
    }

    private static int resolveSemHapticCode(int semIndex, int fallbackConstant) {
        if (!semVibrationIndexResolved) {
            semVibrationIndexResolved = true;
            try {
                Method m = HapticFeedbackConstants.class.getMethod("semGetVibrationIndex", int.class);
                m.setAccessible(true);
                semVibrationIndexMethod = m;
            } catch (Throwable ignored) {
                try {
                    Method m =
                            HapticFeedbackConstants.class.getDeclaredMethod(
                                    "hidden_semGetVibrationIndex", int.class);
                    m.setAccessible(true);
                    semVibrationIndexMethod = m;
                } catch (Throwable ignored2) {
                }
            }
        }
        Method m = semVibrationIndexMethod;
        if (m != null) {
            try {
                Object res = m.invoke(null, semIndex);
                if (res instanceof Integer idx && idx >= 0) {
                    return idx;
                }
            } catch (Throwable ignored) {
            }
        }
        return fallbackConstant;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** HorizontalScrollView that blocks NowBarCardStackView horizontal card swipes on drag. */
    private static final class NonInterceptingHorizontalScrollView extends HorizontalScrollView {
        NonInterceptingHorizontalScrollView(Context context) {
            super(context);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
                    && (canScrollHorizontally(1) || canScrollHorizontally(-1))) {
                ViewParent p = getParent();
                while (p != null) {
                    p.requestDisallowInterceptTouchEvent(true);
                    p = p.getParent();
                }
            }
            return super.dispatchTouchEvent(ev);
        }
    }

    private interface MagneticSwipeHost {
        void onMagneticPull(SwipeableRowLayout swiped, float rawDx, boolean dismissible);

        void onMagneticDetach(SwipeableRowLayout swiped, float rawDx, float xVelocity);

        void onMagneticReattach(SwipeableRowLayout swiped, float rawDx, float xVelocity);

        void onMagneticSnapAllBack(SwipeableRowLayout swiped, float xVelocity);

        void onMagneticNeighborsReset(SwipeableRowLayout swiped);
    }

    /**
     * Exact analytical damped harmonic oscillator for C1-continuous SystemUI magnetic row springs
     * (detach: stiffness 800, damping 0.95; snap-back: stiffness 550, damping 0.60).
     */
    private static final class SpringXAnimator implements Choreographer.FrameCallback {
        private final View target;
        private double startPos;
        private double targetPos;
        private double startVel;
        private double omega0;
        private double zeta;
        private double omegaD;
        private long startNs;
        private boolean running;

        SpringXAnimator(View target) {
            this.target = target;
        }

        boolean isRunning() {
            return running;
        }

        void start(float targetX, float velocityPxPerSec, float stiffness, float dampingRatio) {
            stopCallback();
            startPos = target.getTranslationX();
            targetPos = targetX;
            startVel = velocityPxPerSec;
            zeta = Math.max(0.1, Math.min(0.99, dampingRatio));
            omega0 = Math.sqrt(Math.max(1f, stiffness));
            omegaD = omega0 * Math.sqrt(1.0 - zeta * zeta);
            startNs = System.nanoTime();
            running = true;
            Choreographer.getInstance().postFrameCallback(this);
        }

        void retarget(float newTargetX) {
            if (!running) {
                target.setTranslationX(newTargetX);
                return;
            }
            long now = System.nanoTime();
            double t = Math.max(0.0, (now - startNs) / 1_000_000_000.0);
            double[] state = evaluate(t);
            startPos = state[0];
            startVel = state[1];
            targetPos = newTargetX;
            startNs = now;
        }

        void cancel() {
            running = false;
            stopCallback();
        }

        private void stopCallback() {
            try {
                Choreographer.getInstance().removeFrameCallback(this);
            } catch (Throwable ignored) {
            }
        }

        private double[] evaluate(double t) {
            double x0 = startPos - targetPos;
            double v0 = startVel;
            double decay = Math.exp(-zeta * omega0 * t);
            double coeffA = x0;
            double coeffB = (v0 + zeta * omega0 * x0) / omegaD;
            double cos = Math.cos(omegaD * t);
            double sin = Math.sin(omegaD * t);
            double pos = targetPos + decay * (coeffA * cos + coeffB * sin);
            double vel =
                    decay
                            * ((-zeta * omega0 * coeffA + omegaD * coeffB) * cos
                                    + (-zeta * omega0 * coeffB - omegaD * coeffA) * sin);
            return new double[] {pos, vel};
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) return;
            double t = Math.max(0.0, (frameTimeNanos - startNs) / 1_000_000_000.0);
            double[] state = evaluate(t);
            double pos = state[0];
            double vel = state[1];
            if (t >= 1.5 || (Math.abs(pos - targetPos) < 0.4 && Math.abs(vel) < 12.0)) {
                running = false;
                target.setTranslationX((float) targetPos);
                return;
            }
            target.setTranslationX((float) pos);
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    /**
     * Enables SystemUI MagneticNotificationRowManager swipe-to-dismiss with coupled neighbor
     * pull ({0.04, 0.12, 0.50, 0.12, 0.04}), 72dp/56dp detach hysteresis, and 800/0.95 + 550/0.60
     * spring physics.
     */
    private static final class SwipeableRowLayout extends LinearLayout {
        private String notificationKey = "";
        private final boolean dismissible;
        private final int touchSlop;
        private final float density;
        private final float detachThreshold;
        private final float attachThreshold;
        private final float dismissVelThreshold;
        private final SpringXAnimator springX;
        private MagneticSwipeHost magneticHost;
        private IntConsumer onSwipeDismiss;

        private float downRawX;
        private float downRawY;
        private boolean dragging;
        private boolean gestureLockedOut;
        private boolean detached;
        private boolean committed;
        private VelocityTracker velocityTracker;

        SwipeableRowLayout(Context context, boolean dismissible) {
            super(context);
            this.dismissible = dismissible;
            this.density = context.getResources().getDisplayMetrics().density;
            this.springX = new SpringXAnimator(this);
            ViewConfiguration vc = ViewConfiguration.get(context);
            this.touchSlop = vc.getScaledTouchSlop();
            this.detachThreshold = MAGNETIC_DETACH_DP * density;
            this.attachThreshold = MAGNETIC_ATTACH_DP * density;
            this.dismissVelThreshold =
                    Math.max(vc.getScaledMinimumFlingVelocity() * 4f, MAGNETIC_DISMISS_VEL_DP * density);
        }

        void setMagneticHost(MagneticSwipeHost host) {
            this.magneticHost = host;
        }

        void setOnSwipeDismiss(IntConsumer onSwipeDismiss) {
            this.onSwipeDismiss = onSwipeDismiss;
        }

        void setMagneticTranslationX(float x) {
            if (springX.isRunning()) {
                springX.retarget(x);
            } else {
                setTranslationX(x);
            }
        }

        void springMagneticTo(
                float targetX, float velocityPxPerSec, float stiffness, float damping) {
            animate().cancel();
            springX.start(targetX, velocityPxPerSec, stiffness, damping);
        }

        void cancelMagneticSpring() {
            springX.cancel();
            animate().cancel();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (committed) return true;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                dragging = false;
                gestureLockedOut = false;
                detached = false;
                resetVelocityTracker();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (gestureLockedOut) return false;
                if (dragging) return true;
                float dx = ev.getRawX() - downRawX;
                float dy = ev.getRawY() - downRawY;
                float absDx = Math.abs(dx);
                float absDy = Math.abs(dy);
                if (absDy > touchSlop && absDy > absDx) {
                    gestureLockedOut = true;
                    return false;
                }
                if (absDx > touchSlop && absDx > absDy * 1.2f) {
                    dragging = true;
                    animate().cancel();
                    setAncestorsDisallowIntercept(true);
                    if (velocityTracker != null) velocityTracker.addMovement(ev);
                    return true;
                }
                return false;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                gestureLockedOut = false;
                recycleVelocityTracker();
                return false;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (committed) return true;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                dragging = false;
                gestureLockedOut = false;
                detached = false;
                resetVelocityTracker();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
                super.onTouchEvent(ev);
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - downRawX;
                float dy = ev.getRawY() - downRawY;
                float absDx = Math.abs(dx);
                float absDy = Math.abs(dy);
                if (!dragging) {
                    if (gestureLockedOut) return super.onTouchEvent(ev);
                    if (absDy > touchSlop && absDy > absDx) {
                        gestureLockedOut = true;
                        return super.onTouchEvent(ev);
                    }
                    if (absDx > touchSlop && absDx > absDy * 1.2f) {
                        dragging = true;
                        setPressed(false);
                        animate().cancel();
                        setAncestorsDisallowIntercept(true);
                    } else {
                        return super.onTouchEvent(ev);
                    }
                }
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                if (!dismissible) {
                    if (magneticHost != null) {
                        magneticHost.onMagneticPull(this, dx, false);
                    } else {
                        setMagneticTranslationX(dx * 0.325f);
                    }
                    return true;
                }
                if (!detached) {
                    if (absDx < detachThreshold) {
                        if (magneticHost != null) {
                            magneticHost.onMagneticPull(this, dx, true);
                        } else {
                            setMagneticTranslationX(dx * 0.50f);
                        }
                    } else {
                        detached = true;
                        float vx = computeCurrentXVelocity();
                        if (magneticHost != null) {
                            magneticHost.onMagneticDetach(this, dx, vx);
                        } else {
                            springMagneticTo(
                                    dx,
                                    Math.abs(vx) * (dx >= 0f ? 1f : -1f),
                                    DETACH_SPRING_STIFFNESS,
                                    DETACH_SPRING_DAMPING);
                        }
                    }
                } else if (absDx <= attachThreshold) {
                    detached = false;
                    float vx = computeCurrentXVelocity();
                    if (getAlpha() < 0.999f) {
                        animate()
                                .alpha(1f)
                                .setDuration(140L)
                                .setInterpolator(ALPHA_IN)
                                .start();
                    }
                    if (magneticHost != null) {
                        magneticHost.onMagneticReattach(this, dx, vx);
                    } else {
                        springMagneticTo(
                                dx * 0.50f,
                                vx * 0.50f,
                                DETACH_SPRING_STIFFNESS,
                                DETACH_SPRING_DAMPING);
                    }
                } else {
                    setMagneticTranslationX(dx);
                    int w = Math.max(1, getWidth());
                    float progress =
                            Math.min(1f, (absDx - detachThreshold) / Math.max(1f, w * 0.55f));
                    setAlpha(Math.max(0.22f, 1f - progress * 0.78f));
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                setAncestorsDisallowIntercept(false);
                float vx = 0f;
                if (velocityTracker != null) {
                    velocityTracker.addMovement(ev);
                    vx = computeCurrentXVelocity();
                    recycleVelocityTracker();
                }
                if (dragging) {
                    dragging = false;
                    float dx = ev.getRawX() - downRawX;
                    float absDx = Math.abs(dx);
                    boolean fling =
                            Math.abs(vx) >= dismissVelThreshold
                                    && Math.signum(vx) == Math.signum(dx)
                                    && absDx > Math.round(24f * density);
                    boolean returningFling =
                            Math.abs(vx) >= dismissVelThreshold && Math.signum(vx) != Math.signum(dx);
                    boolean shouldDismiss =
                            dismissible
                                    && action == MotionEvent.ACTION_UP
                                    && ((detached && !returningFling) || fling);
                    if (shouldDismiss) {
                        if (!detached) {
                            playMagneticThresholdHaptic(this);
                            if (magneticHost != null) magneticHost.onMagneticNeighborsReset(this);
                        }
                        committed = true;
                        springX.cancel();
                        if (onSwipeDismiss != null) {
                            onSwipeDismiss.accept(dx >= 0f ? 1 : -1);
                        }
                    } else if (magneticHost != null) {
                        magneticHost.onMagneticSnapAllBack(this, vx);
                    } else {
                        springMagneticTo(0f, vx, SNAP_SPRING_STIFFNESS, SNAP_SPRING_DAMPING);
                        if (getAlpha() < 0.999f) {
                            animate()
                                    .alpha(1f)
                                    .setDuration(180L)
                                    .setInterpolator(ROTATION_INTERP)
                                    .start();
                        }
                    }
                    return true;
                }
                return super.onTouchEvent(ev);
            }
            return super.onTouchEvent(ev);
        }

        private float computeCurrentXVelocity() {
            if (velocityTracker == null) return 0f;
            velocityTracker.computeCurrentVelocity(1000, 4000f * density);
            return velocityTracker.getXVelocity();
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelMagneticSpring();
            recycleVelocityTracker();
            super.onDetachedFromWindow();
        }

        private void resetVelocityTracker() {
            if (velocityTracker != null) {
                velocityTracker.clear();
            }
        }

        private void recycleVelocityTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }

        private void setAncestorsDisallowIntercept(boolean disallow) {
            ViewParent p = getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(disallow);
                p = p.getParent();
            }
        }
    }

    /** Clips inflated custom RemoteViews cleanly to One UI rounded corners and max height. */
    private static final class MaxHeightClipFrameLayout extends FrameLayout {
        private final int maxHeightPx;

        MaxHeightClipFrameLayout(Context context, int maxHeightPx, int cornerRadiusPx) {
            super(context);
            this.maxHeightPx = maxHeightPx;
            setClipToOutline(true);
            setOutlineProvider(
                    new android.view.ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, android.graphics.Outline outline) {
                            outline.setRoundRect(
                                    0, 0, view.getWidth(), view.getHeight(), cornerRadiusPx);
                        }
                    });
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            int nextSize =
                    (mode == MeasureSpec.AT_MOST || mode == MeasureSpec.EXACTLY)
                            ? Math.min(size, maxHeightPx)
                            : maxHeightPx;
            super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(nextSize, MeasureSpec.AT_MOST));
        }
    }

    /** Zero-allocation rounded Canvas One UI progress bar for live notifications. */
    private static final class LiveProgressTrackView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float fraction;
        private boolean indeterminate;

        LiveProgressTrackView(Context context) {
            super(context);
            trackPaint.setColor(0x36FFFFFF);
            fillPaint.setColor(0xFF3B82F6);
        }

        void configure(int accent, float fraction, boolean indeterminate) {
            this.fraction = Math.max(0f, Math.min(1f, fraction));
            this.indeterminate = indeterminate;
            fillPaint.setColor(DiyNowBarLiveViews.withAlpha(accent, 0xEC));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h * 0.5f;
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, trackPaint);
            if (indeterminate) {
                float seg = Math.max(h, w * 0.42f);
                rect.set(0f, 0f, seg, h);
                canvas.drawRoundRect(rect, r, r, fillPaint);
            } else if (fraction > 0f) {
                float fillW = Math.max(h, w * fraction);
                rect.set(0f, 0f, Math.min(w, fillW), h);
                canvas.drawRoundRect(rect, r, r, fillPaint);
            }
        }
    }
}
