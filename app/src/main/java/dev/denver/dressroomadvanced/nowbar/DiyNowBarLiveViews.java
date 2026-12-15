package dev.denver.dressroomadvanced;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Genuine live interactive Android Views rendered directly inside NowBarOngoingCardView's
 * expandContentRootView (and reused inside DiyFullscreenCardActivity and Studio preview).
 * Zero RemoteViews limitations: smooth draggable One UI sliders, live hardware toggle pills,
 * and a real-time zero-allocation Canvas Bezier telemetry sparkline chart.
 */
final class DiyNowBarLiveViews {
    private static final String LIVE_VIEW_TAG = "dressroom_diy_live_panel";
    private static final int TAG_LAST_LAYOUT_SIG = 0x5A3D2201;
    private static final int TAG_LAST_PANEL_CONTENT_SIG = 0x5A3D2202;
    private static final Typeface TYPEFACE_MEDIUM =
            Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface TYPEFACE_SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Map<Resources, ConcurrentHashMap<String, Integer>> resIdCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Resources, Integer> minExpandHeightCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, ValueAnimator> heightAnimators =
            Collections.synchronizedMap(new WeakHashMap<>());
    private record HeightTarget(int width, int height) {}
    private static final Map<View, HeightTarget> heightTargets = new WeakHashMap<>();
    private static volatile Method gradientSizeMethod;
    private static volatile boolean gradientSizeResolved;
    private static final ExecutorService CTRL_IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "Dressroom-nowbar-ctrl");
                        t.setDaemon(true);
                        return t;
                    });

    private static final Map<String, Integer> selectedMetrics =
            Collections.synchronizedMap(new HashMap<>());

    private DiyNowBarLiveViews() {}

    static boolean wantsLiveExpandedView(Bundle extra) {
        if (extra == null) return false;
        int cardType = extra.getInt(DiyNowBarCard.EXTRA_CARD_TYPE, DiyNowBarCard.TYPE_CUSTOM);
        boolean liveEnabled = extra.getBoolean(DiyNowBarCard.EXTRA_LIVE_VIEW, true);
        return cardType == DiyNowBarCard.TYPE_CONTROLS
                || (cardType == DiyNowBarCard.TYPE_STATS && liveEnabled)
                || (cardType == DiyNowBarCard.TYPE_NOTIFICATIONS && liveEnabled);
    }

    static boolean isHiddenExpandedPlaceholder(View cardView) {
        ViewGroup expandRoot = resolveExpandRoot(cardView);
        return isHiddenExpandedPlaceholder(cardView, expandRoot);
    }

    static void setScreenInteractive(View liveView, boolean interactive) {
        if (liveView instanceof LiveTelemetryPanel telemetryPanel) {
            telemetryPanel.setScreenInteractive(interactive);
        } else if (liveView instanceof DiyNowBarNotificationPanel notiPanel) {
            notiPanel.setScreenInteractive(interactive);
        }
    }

    /**
     * Attaches or updates a live Android View inside {@code cardView}'s expanded root when the card
     * uses Live View mode (TYPE_CONTROLS or TYPE_STATS with liveExpandedView).
     */
    static View syncLiveExpandedView(View cardView, Bundle extra) {
        if (cardView == null || extra == null) return null;
        int cardType = extra.getInt(DiyNowBarCard.EXTRA_CARD_TYPE, DiyNowBarCard.TYPE_CUSTOM);
        boolean wantsLive = wantsLiveExpandedView(extra);

        ViewGroup expandRoot = resolveExpandRoot(cardView);
        if (expandRoot == null) return null;

        View existing = expandRoot.findViewWithTag(LIVE_VIEW_TAG);
        if (!wantsLive || isHiddenExpandedPlaceholder(cardView, expandRoot)) {
            removeLiveView(expandRoot, existing);
            return null;
        }

        String cardId = extra.getString(DiyNowBarCard.EXTRA_CARD_ID, "");
        String title = extra.getString(DiyNowBarCard.EXTRA_CARD_TITLE, "");
        String subtitle = extra.getString(DiyNowBarCard.EXTRA_CARD_SUBTITLE, "");
        int accent = extra.getInt(DiyNowBarCard.EXTRA_ACCENT, 0xFF3B82F6);
        int statsMask =
                extra.getInt(
                        DiyNowBarCard.EXTRA_STATS_MASK,
                        DiyNowBarCard.STAT_BATTERY | DiyNowBarCard.STAT_RAM);
        int statsRefreshSec = extra.getInt(DiyNowBarCard.EXTRA_STATS_REFRESH_SEC, 3);
        int controlsMask =
                extra.getInt(DiyNowBarCard.EXTRA_CONTROLS_MASK, DiyNowBarCard.CONTROL_DEFAULT);
        boolean rootEnabled = extra.getBoolean(DiyNowBarCard.EXTRA_ROOT_ENABLED, false);
        boolean ignoreBouncer = extra.getBoolean(DiyNowBarCard.EXTRA_IGNORE_BOUNCER, false);
        DiyNowBarCard badgeCard = new DiyNowBarCard();
        badgeCard.iconType = extra.getInt(DiyNowBarCard.EXTRA_ICON_TYPE, DiyNowBarCard.ICON_SYMBOL);
        badgeCard.iconValue =
                extra.getString(
                        DiyNowBarCard.EXTRA_ICON_VALUE,
                        cardType == DiyNowBarCard.TYPE_CONTROLS
                                ? "sliders"
                                : (cardType == DiyNowBarCard.TYPE_NOTIFICATIONS ? "bell" : "cpu"));
        badgeCard.iconShape =
                extra.getInt(DiyNowBarCard.EXTRA_ICON_SHAPE, DiyNowBarCard.SHAPE_SQUIRCLE);
        badgeCard.accentColor = accent;
        badgeCard.notiIconMode = extra.getInt(DiyNowBarCard.EXTRA_NOTI_ICON_MODE, DiyNowBarCard.NOTI_ICON_CURRENT);

        // Hide the fallback RemoteViews children cleanly while our live View owns the container
        for (int i = 0; i < expandRoot.getChildCount(); i++) {
            View child = expandRoot.getChildAt(i);
            if (child != existing && child.getVisibility() != View.GONE) {
                child.setVisibility(View.GONE);
            }
        }

        Context ctx = cardView.getContext();
        View livePanel;
        String contentLayoutSig;
        if (cardType == DiyNowBarCard.TYPE_CONTROLS) {
            LiveControlsPanel panel;
            if (existing instanceof LiveControlsPanel p) {
                panel = p;
            } else {
                if (existing != null) expandRoot.removeView(existing);
                panel = new LiveControlsPanel(ctx, false, true);
                panel.setTag(LIVE_VIEW_TAG);
                expandRoot.addView(
                        panel,
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            panel.bind(
                    cardId,
                    title,
                    subtitle,
                    accent,
                    controlsMask,
                    rootEnabled,
                    badgeCard,
                    ignoreBouncer);
            livePanel = panel;
            contentLayoutSig = "ctrl:" + controlsMask + ":" + rootEnabled;
        } else if (cardType == DiyNowBarCard.TYPE_NOTIFICATIONS) {
            DiyNowBarNotificationPanel panel;
            if (existing instanceof DiyNowBarNotificationPanel p) {
                panel = p;
            } else {
                if (existing != null) expandRoot.removeView(existing);
                panel = new DiyNowBarNotificationPanel(ctx, false, true);
                panel.setTag(LIVE_VIEW_TAG);
                expandRoot.addView(
                        panel,
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            int notiFilterMode =
                    extra.getInt(
                            DiyNowBarCard.EXTRA_NOTI_FILTER_MODE, DiyNowBarCard.NOTI_FILTER_ALL);
            List<String> notiPackages =
                    extra.getStringArrayList(DiyNowBarCard.EXTRA_NOTI_PACKAGES);
            boolean notiIncludeOngoing =
                    extra.getBoolean(DiyNowBarCard.EXTRA_NOTI_INCLUDE_ONGOING, true);
            boolean notiShowRemoteViews =
                    extra.getBoolean(DiyNowBarCard.EXTRA_NOTI_SHOW_REMOTE_VIEWS, true);
            boolean notiMaskSensitive =
                    extra.getBoolean(DiyNowBarCard.EXTRA_NOTI_MASK_SENSITIVE, true);
            boolean hideOnLock = extra.getBoolean("nowbar_key_need_to_hide_content", false);
            int notiMaxItems =
                    extra.getInt(
                            DiyNowBarCard.EXTRA_NOTI_MAX_ITEMS,
                            DiyNowBarCard.NOTI_MAX_ITEMS_DEFAULT);
            boolean notiGroupByApp =
                    extra.getBoolean(DiyNowBarCard.EXTRA_NOTI_GROUP_BY_APP, true);
            panel.bind(
                    cardView,
                    cardId,
                    title,
                    accent,
                    notiFilterMode,
                    notiPackages,
                    notiIncludeOngoing,
                    notiGroupByApp,
                    notiShowRemoteViews,
                    notiMaskSensitive,
                    hideOnLock,
                    notiMaxItems,
                    badgeCard,
                    ignoreBouncer);
            livePanel = panel;
            contentLayoutSig =
                    "noti:"
                            + notiFilterMode
                            + ":"
                            + (notiPackages == null ? 0 : notiPackages.hashCode())
                            + ":"
                            + notiGroupByApp
                            + ":"
                            + notiShowRemoteViews
                            + ":"
                            + panel.currentRowBucket();
        } else {
            LiveTelemetryPanel panel;
            if (existing instanceof LiveTelemetryPanel p) {
                panel = p;
            } else {
                if (existing != null) expandRoot.removeView(existing);
                panel = new LiveTelemetryPanel(ctx, false, true);
                panel.setTag(LIVE_VIEW_TAG);
                expandRoot.addView(
                        panel,
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            panel.bind(
                    cardView,
                    cardId,
                    title,
                    subtitle,
                    accent,
                    statsMask,
                    statsRefreshSec,
                    rootEnabled,
                    badgeCard,
                    ignoreBouncer);
            livePanel = panel;
            contentLayoutSig = "stats:" + statsMask + ":" + rootEnabled;
        }
        resizeExpandedHostToFit(cardView, expandRoot, livePanel, contentLayoutSig, false);
        return livePanel;
    }

    /**
     * Samsung's NowBarOngoingCardView measures the fallback RemoteViews to set expandCardHeight.
     * Re-measure our live interactive View and update BaseNowBarCardView's expandCardHeight (and
     * smoothly animate currentHeight + cardViewContainer + borderStrokeView + effects when already
     * expanded).
     */
    private static void resizeExpandedHostToFit(
            View cardView,
            ViewGroup expandRoot,
            View panel,
            String contentLayoutSig,
            boolean animate) {
        resizeExpandedHostToFit(
                cardView,
                expandRoot,
                panel,
                contentLayoutSig,
                animate,
                260L,
                new PathInterpolator(0.22f, 1f, 0.36f, 1f));
    }

    private static void resizeExpandedHostToFit(
            View cardView,
            ViewGroup expandRoot,
            View panel,
            String contentLayoutSig,
            boolean animate,
            long durationMs,
            android.animation.TimeInterpolator interpolator) {
        if (cardView == null || expandRoot == null || panel == null) return;
        if (panel instanceof DiyNowBarNotificationPanel notifications && notifications.deferHostResize()) {
            restoreOwnedHeight(cardView,expandRoot);
            return;
        }
        try {
            android.util.DisplayMetrics dm = cardView.getResources().getDisplayMetrics();
            int expandW = 0;
            try {
                Object wObj = Reflect.call(cardView, "getExpandCardWidth");
                if (wObj instanceof Number n) expandW = Math.round(n.floatValue());
            } catch (Throwable ignored) {
            }
            if (expandW <= 0) expandW = expandRoot.getWidth();
            if (expandW <= 0) expandW = Math.max(1, dm.widthPixels - Math.round(32f * dm.density));

            String measureKey = (panel instanceof DiyNowBarNotificationPanel notifications
                    ? "noti:" + notifications.measurementSignature() : contentLayoutSig) + ":" + expandW;
            boolean expanded = isCardCurrentlyExpanded(cardView);
            if (panel instanceof DiyNowBarNotificationPanel
                    && measureKey.equals(panel.getTag(TAG_LAST_PANEL_CONTENT_SIG))) {
                HeightTarget cached = heightTargets.get(cardView);
                if (cached != null && cached.width == expandW) {
                    Reflect.call(cardView, "setExpandCardHeight", (float) cached.height);
                    // A native RemoteViews rebind can stamp its fallback height onto
                    // the card. Restore our owned geometry in this same traversal;
                    // that is not a content-driven resize animation.
                    if (expanded && (heightAnimators.containsKey(cardView)
                            || Math.abs(readCurrentHeight(cardView) - cached.height) >= 2f))
                        restoreOwnedHeight(cardView, expandRoot);
                    if (!expanded) setViewHeight(expandRoot, cached.height, false);
                    return;
                }
            }
            if (!expanded
                    && measureKey.equals(panel.getTag(TAG_LAST_PANEL_CONTENT_SIG))
                    && panel.getTag(TAG_LAST_LAYOUT_SIG) != null) {
                return;
            }

            ViewGroup.LayoutParams plp = panel.getLayoutParams();
            if (plp != null && plp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                plp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                panel.setLayoutParams(plp);
            }

            int wSpec = View.MeasureSpec.makeMeasureSpec(expandW, View.MeasureSpec.EXACTLY);
            int hSpec = View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST);
            panel.measure(wSpec, hSpec);
            panel.setTag(TAG_LAST_PANEL_CONTENT_SIG, measureKey);
            int measuredH = panel.getMeasuredHeight();
            int minH = resolveMinExpandHeight(cardView, dm.density);
            int targetH = Math.max(measuredH, minH);
            if (targetH <= 0) return;
            heightTargets.put(cardView,new HeightTarget(expandW,targetH));

            String layoutSig = expandW + ":" + targetH;
            Object prevSig = panel.getTag(TAG_LAST_LAYOUT_SIG);
            // A publisher rebind can arrive during our resize. The same geometry must
            // not cancel its animator or force the card to its final height early.
            if (layoutSig.equals(prevSig) && (!expanded || heightAnimators.containsKey(cardView)
                    || Math.abs(readCurrentHeight(cardView) - targetH) < 2f)) {
                Reflect.call(cardView, "setExpandCardHeight", (float) targetH);
                if (expanded && heightAnimators.containsKey(cardView)) restoreOwnedHeight(cardView,expandRoot);
                return;
            }
            panel.setTag(TAG_LAST_LAYOUT_SIG, layoutSig);

            float startH = expanded ? readCurrentHeight(cardView) : 0f;
            ValueAnimator prevAnim = heightAnimators.remove(cardView);
            if (prevAnim != null) prevAnim.cancel();

            Reflect.call(cardView, "setExpandCardHeight", (float) targetH);
            if (expanded) {
                final int finalExpandW = expandW;
                boolean animateResize = animate || prevAnim != null
                        || (prevSig != null && panel instanceof DiyNowBarNotificationPanel);
                if (animateResize && startH > 0f && Math.abs(startH - targetH) >= 2f) {
                    ValueAnimator va = ValueAnimator.ofFloat(startH, (float) targetH);
                    va.setDuration(Math.max(120L, durationMs));
                    va.setInterpolator(
                            interpolator != null
                                    ? interpolator
                                    : new PathInterpolator(0.4f, 0.0f, 0.2f, 1.0f));
                    va.addUpdateListener(
                            anim -> {
                                Object val = anim.getAnimatedValue();
                                if (val instanceof Float h) {
                                    applyExpandedCardHeight(
                                            cardView, expandRoot, finalExpandW, h, (float) targetH);
                                }
                            });
                    va.addListener(
                            new AnimatorListenerAdapter() {
                                private boolean cancelled;

                                @Override
                                public void onAnimationEnd(Animator animation) {
                                    if (cancelled || heightAnimators.get(cardView) != va) return;
                                    heightAnimators.remove(cardView, va);
                                    applyExpandedCardHeight(
                                            cardView,
                                            expandRoot,
                                            finalExpandW,
                                            (float) targetH,
                                            (float) targetH);
                                }

                                @Override
                                public void onAnimationCancel(Animator animation) {
                                    cancelled = true;
                                    heightAnimators.remove(cardView, va);
                                }
                            });
                    heightAnimators.put(cardView, va);
                    va.start();
                } else {
                    applyExpandedCardHeight(
                            cardView, expandRoot, finalExpandW, (float) targetH, (float) targetH);
                }
            } else {
                setViewHeight(expandRoot, targetH, false);
                expandRoot.requestLayout();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyExpandedCardHeight(
            View cardView, ViewGroup expandRoot, int width, float h, float finalTargetH) {
        try {
            int intH = Math.max(1, Math.round(h));
            Reflect.call(cardView, "setExpandCardHeight", finalTargetH);
            Reflect.call(cardView, "setCurrentHeight", h);

            Object containerObj = Reflect.call(cardView, "getCardViewContainer");
            if (containerObj instanceof View container) {
                setViewHeight(container, intH, true);
            }

            View borderView = null;
            try {
                Object bv = Reflect.call(cardView, "getBorderStrokeView");
                if (bv instanceof View v) borderView = v;
            } catch (Throwable ignored) {
            }
            if (borderView == null) {
                borderView =
                        DiyNowBarEffects.findAodViewPublic(
                                cardView, "nowbar_card_border_stroke_view");
            }
            if (borderView != null) {
                setViewHeight(borderView, intH, true);
            }

            View mpsmBg =
                    DiyNowBarEffects.findAodViewPublic(cardView, "nowbar_cardview_mpsm_background");
            if (mpsmBg != null && mpsmBg.getVisibility() == View.VISIBLE) {
                setViewHeight(mpsmBg, intH, true);
            }

            try {
                Object nudgeObj = Reflect.call(cardView, "getNudgeContianer");
                if (nudgeObj instanceof View nudge) {
                    setViewHeight(nudge, intH, true);
                }
            } catch (Throwable ignored) {
            }

            setViewHeight(expandRoot, intH, false);
            expandRoot.setScaleX(1f);
            expandRoot.setScaleY(1f);

            float radius = 0f;
            try {
                Object rObj = Reflect.call(cardView, "getCurrentRadius");
                if (rObj instanceof Number n) radius = n.floatValue();
            } catch (Throwable ignored) {
            }
            try {
                Object gradObj = Reflect.call(cardView, "getGradientBgView");
                if (gradObj instanceof View grad) {
                    updateGradientBgSize(grad, (float) width, h, radius);
                }
            } catch (Throwable ignored) {
            }

            DiyNowBarEffects.syncCardGeometry(cardView);
            expandRoot.requestLayout();
        } catch (Throwable ignored) {
        }
    }

    private static void restoreOwnedHeight(View cardView, ViewGroup expandRoot) {
        HeightTarget target = heightTargets.get(cardView);
        if (target == null || !isCardCurrentlyExpanded(cardView)) return;
        ValueAnimator running = heightAnimators.get(cardView);
        float current = running != null && running.getAnimatedValue() instanceof Number value
                ? value.floatValue() : target.height;
        applyExpandedCardHeight(cardView,expandRoot,target.width,current,target.height);
    }

    private static void setViewHeight(View view, int targetH, boolean bottomGravity) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) return;
        boolean changed = lp.height != targetH;
        if (bottomGravity && lp instanceof FrameLayout.LayoutParams flp) {
            int wantedGravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            if (flp.gravity != wantedGravity) {
                flp.gravity = wantedGravity;
                changed = true;
            }
        }
        if (changed) {
            lp.height = targetH;
            view.setLayoutParams(lp);
        }
    }

    private static float readCurrentHeight(View cardView) {
        try {
            Object hObj = Reflect.call(cardView, "getCurrentHeight");
            if (hObj instanceof Number n && n.floatValue() > 0f) return n.floatValue();
        } catch (Throwable ignored) {
        }
        try {
            Object cObj = Reflect.call(cardView, "getCardViewContainer");
            if (cObj instanceof View c && c.getHeight() > 0) return c.getHeight();
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private static void updateGradientBgSize(
            View gradientView, float width, float height, float radius) {
        if (gradientView == null) return;
        if (!gradientSizeResolved) {
            gradientSizeResolved = true;
            for (Method m : gradientView.getClass().getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (m.getReturnType() == void.class
                        && pt.length == 4
                        && pt[0] == float.class
                        && pt[1] == float.class
                        && pt[2] == float.class
                        && pt[3] == boolean.class) {
                    m.setAccessible(true);
                    gradientSizeMethod = m;
                    break;
                }
            }
        }
        if (gradientSizeMethod != null) {
            try {
                gradientSizeMethod.invoke(gradientView, width, height, radius, true);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isCardCurrentlyExpanded(View cardView) {
        try {
            Object st = Reflect.call(cardView, "getCardState");
            if (st instanceof Number n && n.intValue() == 1) return true;
        } catch (Throwable ignored) {
        }
        try {
            Object exp = Reflect.call(cardView, "isExpanded");
            if (Boolean.TRUE.equals(exp)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int resolveMinExpandHeight(View cardView, float density) {
        Resources res = cardView.getResources();
        synchronized (minExpandHeightCache) {
            Integer cached = minExpandHeightCache.get(res);
            if (cached != null) return cached;
        }
        int minH = Math.round(160f * density);
        try {
            int minId =
                    res.getIdentifier(
                            "now_bar_cardview_min_expand_height",
                            "dimen",
                            "com.samsung.android.app.aodservice");
            if (minId != 0) minH = res.getDimensionPixelSize(minId);
        } catch (Throwable ignored) {
        }
        synchronized (minExpandHeightCache) {
            minExpandHeightCache.put(res, minH);
        }
        return minH;
    }

    static void requestResizeExpandedHost(View cardView, View panel) {
        requestResizeExpandedHost(
                cardView, panel, 340L, new PathInterpolator(0.4f, 0.0f, 0.2f, 1.0f));
    }

    static void requestResizeExpandedHost(
            View cardView,
            View panel,
            long durationMs,
            android.animation.TimeInterpolator interpolator) {
        if (cardView == null || panel == null) return;
        ViewGroup expandRoot = resolveExpandRoot(cardView);
        if (expandRoot == null) return;
        resizeExpandedHostToFit(
                cardView,
                expandRoot,
                panel,
                "dyn:" + System.nanoTime(),
                true,
                durationMs,
                interpolator);
    }

    static void clearLiveExpandedView(View cardView) {
        heightTargets.remove(cardView);
        ValueAnimator prev = heightAnimators.remove(cardView);
        if (prev != null) prev.cancel();
        ViewGroup expandRoot = resolveExpandRoot(cardView);
        if (expandRoot == null) return;
        View existing = expandRoot.findViewWithTag(LIVE_VIEW_TAG);
        removeLiveView(expandRoot, existing);
    }

    static void applyDarkAmount(View liveView, float darkAmount) {
        if (liveView == null) return;
        float alpha = Math.max(0.25f, 1f - darkAmount * 0.7f);
        if (Math.abs(liveView.getAlpha() - alpha) >= 0.005f) {
            liveView.setAlpha(alpha);
        }
        if (liveView instanceof LiveTelemetryPanel telemetryPanel) {
            telemetryPanel.setDarkAmount(darkAmount);
        } else if (liveView instanceof DiyNowBarNotificationPanel notiPanel) {
            notiPanel.setDarkAmount(darkAmount);
        }
    }

    private static void removeLiveView(ViewGroup expandRoot, View existing) {
        if (existing != null) {
            expandRoot.removeView(existing);
        }
        for (int i = 0; i < expandRoot.getChildCount(); i++) {
            expandRoot.getChildAt(i).setVisibility(View.VISIBLE);
        }
    }

    private static boolean isHiddenExpandedPlaceholder(View cardView, ViewGroup expandRoot) {
        if (expandRoot == null) return false;
        Resources res = expandRoot.getResources();
        if (res == null && cardView != null) res = cardView.getResources();
        if (res == null) return false;

        int id = resolveHiddenTextViewId(cardView, expandRoot, res);
        if (id == 0) return false;
        View hiddenText = expandRoot.findViewById(id);
        return hiddenText != null && hiddenText.getVisibility() != View.GONE;
    }

    private static int resolveHiddenTextViewId(View cardView, ViewGroup expandRoot, Resources res) {
        ConcurrentHashMap<String, Integer> cache;
        synchronized (resIdCache) {
            cache = resIdCache.computeIfAbsent(res, ignored -> new ConcurrentHashMap<>());
        }
        String rootPkg = null;
        int rootId = expandRoot.getId();
        if (rootId != View.NO_ID) {
            try {
                rootPkg = res.getResourcePackageName(rootId);
            } catch (Resources.NotFoundException ignored) {
            }
        }
        String cacheKey = "nowbar_main_text_on_expanded_card|" + (rootPkg == null ? "" : rootPkg);
        Integer cached = cache.get(cacheKey);
        if (cached != null) return cached;

        int id = 0;
        if (rootPkg != null && !rootPkg.isEmpty()) {
            id = res.getIdentifier("nowbar_main_text_on_expanded_card", "id", rootPkg);
        }
        if (id == 0) {
            id =
                    res.getIdentifier(
                            "nowbar_main_text_on_expanded_card",
                            "id",
                            "com.samsung.android.app.aodservice");
        }
        if (id == 0 && cardView != null && cardView.getContext() != null) {
            id =
                    res.getIdentifier(
                            "nowbar_main_text_on_expanded_card",
                            "id",
                            cardView.getContext().getPackageName());
        }
        cache.putIfAbsent(cacheKey, id);
        return id;
    }

    private static ViewGroup resolveExpandRoot(View cardView) {
        try {
            Object root = Reflect.call(cardView, "getExpandContentRootView");
            if (root instanceof ViewGroup vg) return vg;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Bounded vertical ScrollView for overflow metric tiles and quick-control rows inside Now Bar.
     * Caps height to {@code maxVisibleRows} plus a subtle peek of the next row with a bottom fade,
     * and disallows parent interception only while scrolling vertically inside bounds.
     */
    static final class BoundedTileScrollView extends ScrollView {
        private final int maxVisibleRows;
        private final int peekPx;
        private final int maxHeightPx;
        private final boolean bounded;
        private final int touchSlop;
        private float downX;
        private float downY;
        private boolean draggingVertical;
        private boolean childDisallowingIntercept;

        BoundedTileScrollView(
                Context context, int maxVisibleRows, int peekDp, boolean bounded) {
            this(context, maxVisibleRows, peekDp, bounded, 0);
        }

        BoundedTileScrollView(
                Context context,
                int maxVisibleRows,
                int peekDp,
                boolean bounded,
                int maxHeightDp) {
            super(context);
            this.maxVisibleRows = maxVisibleRows;
            float d = context.getResources().getDisplayMetrics().density;
            this.peekPx = Math.round(peekDp * d);
            this.maxHeightPx = maxHeightDp > 0 ? Math.round(maxHeightDp * d) : 0;
            this.bounded = bounded;
            this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            setVerticalFadingEdgeEnabled(bounded);
            setFadingEdgeLength(Math.round(18f * d));
            setFillViewport(false);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (!bounded || getChildCount() == 0) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                return;
            }
            View child = getChildAt(0);
            if (!(child instanceof LinearLayout grid)
                    || maxVisibleRows <= 0
                    || grid.getChildCount() <= maxVisibleRows) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                if (maxHeightPx > 0 && getMeasuredHeight() > maxHeightPx) {
                    super.onMeasure(
                            widthMeasureSpec,
                            MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST));
                }
                return;
            }
            int horizPad = getPaddingLeft() + getPaddingRight();
            int vertPad = getPaddingTop() + getPaddingBottom();
            int availW = Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - horizPad);
            int childWSpec =
                    MeasureSpec.makeMeasureSpec(availW, MeasureSpec.getMode(widthMeasureSpec));
            int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            grid.measure(childWSpec, childHSpec);

            int capContent = vertPad + peekPx;
            int rows = Math.min(maxVisibleRows, grid.getChildCount());
            for (int i = 0; i < rows; i++) {
                View row = grid.getChildAt(i);
                int rowTop = 0;
                int rowBot = 0;
                if (row.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
                    rowTop = mlp.topMargin;
                    rowBot = mlp.bottomMargin;
                }
                capContent += row.getMeasuredHeight() + rowTop + rowBot;
            }
            if (maxHeightPx > 0 && capContent > maxHeightPx) {
                capContent = maxHeightPx;
            }
            int inMode = MeasureSpec.getMode(heightMeasureSpec);
            int inSize = MeasureSpec.getSize(heightMeasureSpec);
            if ((inMode == MeasureSpec.AT_MOST || inMode == MeasureSpec.EXACTLY)
                    && inSize > 0
                    && inSize < capContent) {
                capContent = inSize;
            }
            super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(Math.max(1, capContent), MeasureSpec.AT_MOST));
        }

        @Override
        public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
            childDisallowingIntercept = disallowIntercept;
            super.requestDisallowInterceptTouchEvent(disallowIntercept);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            boolean scrollable = bounded && (canScrollVertically(1) || canScrollVertically(-1));
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                childDisallowingIntercept = false;
            }
            if (scrollable) {
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = ev.getX();
                    downY = ev.getY();
                    draggingVertical = false;
                    setAncestorsDisallowIntercept(true);
                } else if (action == MotionEvent.ACTION_MOVE) {
                    float dx = Math.abs(ev.getX() - downX);
                    float dy = ev.getY() - downY;
                    float absDy = Math.abs(dy);
                    if (!draggingVertical && dx > touchSlop && dx > absDy * 1.25f) {
                        if (!childDisallowingIntercept) {
                            setAncestorsDisallowIntercept(false);
                        }
                    } else if (absDy > touchSlop) {
                        boolean canScrollDir =
                                dy < 0f ? canScrollVertically(1) : canScrollVertically(-1);
                        if (canScrollDir) {
                            draggingVertical = true;
                            setAncestorsDisallowIntercept(true);
                        } else if (!draggingVertical && !childDisallowingIntercept) {
                            setAncestorsDisallowIntercept(false);
                        }
                    }
                } else if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    draggingVertical = false;
                    childDisallowingIntercept = false;
                    setAncestorsDisallowIntercept(false);
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                childDisallowingIntercept = false;
            }
            return super.dispatchTouchEvent(ev);
        }

        void scrollStepDown() {
            int step = Math.max(Math.round(64f * getResources().getDisplayMetrics().density),
                    getHeight() * 2 / 3);
            smoothScrollBy(0, step);
        }

        private void setAncestorsDisallowIntercept(boolean disallow) {
            ViewParent p = getParent();
            while (p != null) {
                p.requestDisallowInterceptTouchEvent(disallow);
                p = p.getParent();
            }
        }
    }

    // -------------------------------------------------------------------------
    // Live Telemetry Panel (Stats Grid + Zero-Allocation Bezier Sparkline Graph)
    // -------------------------------------------------------------------------

    static final class LiveTelemetryPanel extends LinearLayout {
        private static final int METRIC_COUNT_NON_ROOT = 5;
        private static final int METRIC_COUNT_ALL = 8;
        private static final String[] METRIC_LABELS = {
            "Bat %", "Power", "Temp", "RAM %", "Net", "CPU %", "GPU %", "SoC"
        };

        private static final class TabHolder {
            final int index;
            final TextView view;
            final GradientDrawable bg;

            TabHolder(int index, TextView view, GradientDrawable bg) {
                this.index = index;
                this.view = view;
                this.bg = bg;
            }
        }

        private static final class TileHolder {
            final int bit;
            final TextView label;
            final TextView value;
            String lastValue = "";

            TileHolder(int bit, TextView label, TextView value) {
                this.bit = bit;
                this.label = label;
                this.value = value;
            }
        }

        private final Handler handler = new Handler(Looper.getMainLooper());
        private final boolean previewOnly;
        private final TextView titleTv;
        private final TextView subtitleTv;
        private final TextView badgeTv;
        private final ImageView iconIv;
        private final ImageView editBtn;
        private final SparklineChartView chartView;
        private final LinearLayout metricRow;
        private final BoundedTileScrollView statsScroll;
        private final LinearLayout statsGrid;
        private final TextView scrollHintTv;
        private final List<TabHolder> tabHolders = new ArrayList<>();
        private final List<TileHolder> tileHolders = new ArrayList<>();
        private final float[] seriesBuffer = new float[DiyNowBarTelemetry.MAX_SAMPLES];
        private final DiyNowBarTelemetry.TelemetrySample[] lastSampleOut =
                new DiyNowBarTelemetry.TelemetrySample[1];

        private WeakReference<View> hostCardRef = new WeakReference<>(null);
        private String cardId = "";
        private String rawTitle = "Device Stats";
        private String rawSubtitle = "";
        private int accentColor = 0xFF10B981;
        private int statsMask = DiyNowBarCard.STAT_BATTERY | DiyNowBarCard.STAT_RAM;
        private int statsRefreshSec = 3;
        private boolean rootEnabled;
        private int selectedMetric;
        private boolean ignoreBouncer;
        private boolean compactScroll;
        private boolean tabsRootBuilt;
        private int builtStatsMask = -1;
        private boolean builtRootEnabled;
        private boolean pausedForAod;
        private boolean screenInteractive = true;
        private long lastWakeUptimeMs;
        private String lastBadgeKey = "";

        private final Runnable tick =
                new Runnable() {
                    @Override
                    public void run() {
                        if (!canPoll()) return;
                        requestAsyncStats();
                        handler.postDelayed(this, Math.max(2000L, statsRefreshSec * 1000L));
                    }
                };

        LiveTelemetryPanel(Context context, boolean previewOnly) {
            this(context, previewOnly, true);
        }

        LiveTelemetryPanel(Context context, boolean previewOnly, boolean compactScroll) {
            super(context);
            this.previewOnly = previewOnly;
            this.compactScroll = compactScroll;
            setOrientation(VERTICAL);
            setPadding(dp(14), dp(11), dp(14), dp(10));

            // Header
            LinearLayout header = new LinearLayout(context);
            header.setOrientation(HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            iconIv = new ImageView(context);
            header.addView(iconIv, new LayoutParams(dp(30), dp(30)));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(VERTICAL);
            LayoutParams tlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.setMarginStart(dp(9));
            tlp.setMarginEnd(dp(6));

            titleTv = new TextView(context);
            titleTv.setTextColor(Color.WHITE);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            titleTv.setTypeface(TYPEFACE_MEDIUM);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(titleTv);

            subtitleTv = new TextView(context);
            subtitleTv.setTextColor(0xCCFFFFFF);
            subtitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            subtitleTv.setSingleLine(true);
            subtitleTv.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(subtitleTv);
            header.addView(texts, tlp);

            badgeTv = new TextView(context);
            badgeTv.setText(ModuleStrings.getOrFallback(context, R.string.common_badge_live, "LIVE"));
            badgeTv.setTextColor(0xDDFFFFFF);
            badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            badgeTv.setTypeface(TYPEFACE_MEDIUM);
            badgeTv.setPadding(dp(7), dp(2), dp(7), dp(2));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setCornerRadius(dp(9));
            badgeBg.setColor(0x34000000);
            badgeTv.setBackground(badgeBg);
            LayoutParams blp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.setMarginEnd(dp(6));
            header.addView(badgeTv, blp);

            editBtn = new ImageView(context);
            editBtn.setImageBitmap(DiyNowBarIcons.drawActionGlyph("edit", dp(13), Color.WHITE));
            editBtn.setScaleType(ImageView.ScaleType.CENTER);
            GradientDrawable editBg = new GradientDrawable();
            editBg.setCornerRadius(dp(12));
            editBg.setColor(0x34000000);
            editBtn.setBackground(editBg);
            editBtn.setClickable(!previewOnly);
            if (!previewOnly) {
                editBtn.setOnClickListener(v -> launchEditor(getContext(), cardId, ignoreBouncer));
            }
            header.addView(editBtn, new LayoutParams(dp(24), dp(24)));
            addView(header);

            // Interactive metric tabs inside a non-clipping HorizontalScrollView
            HorizontalScrollView tabScroll = new HorizontalScrollView(context);
            tabScroll.setHorizontalScrollBarEnabled(false);
            tabScroll.setFillViewport(true);
            metricRow = new LinearLayout(context);
            metricRow.setOrientation(HORIZONTAL);
            tabScroll.addView(
                    metricRow,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            LayoutParams mlp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = dp(7);
            addView(tabScroll, mlp);

            // Live Canvas Sparkline
            chartView = new SparklineChartView(context);
            LayoutParams clp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(66));
            clp.topMargin = dp(7);
            addView(chartView, clp);

            // Reusable telemetry grid (bounded scrollable up to 3 rows when compact)
            statsScroll = new BoundedTileScrollView(context, 3, 10, compactScroll);
            statsGrid = new LinearLayout(context);
            statsGrid.setOrientation(VERTICAL);
            statsScroll.addView(
                    statsGrid,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            LayoutParams glp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            glp.topMargin = dp(7);
            addView(statsScroll, glp);

            scrollHintTv = new TextView(context);
            scrollHintTv.setTextColor(0xA6FFFFFF);
            scrollHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            scrollHintTv.setGravity(Gravity.CENTER);
            scrollHintTv.setPadding(0, dp(3), 0, 0);
            scrollHintTv.setVisibility(GONE);
            scrollHintTv.setOnClickListener(v -> statsScroll.scrollStepDown());
            addView(
                    scrollHintTv,
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            statsScroll.setOnScrollChangeListener(
                    (v, scrollX, scrollY, oldScrollX, oldScrollY) -> updateStatsScrollHint());
        }

        private String metricLabel(int idx) {
            int res =
                    switch (idx) {
                        case 1 -> R.string.nowbar_stat_power;
                        case 2 -> R.string.nowbar_stat_temp;
                        case 3 -> R.string.nowbar_stat_ram_pct;
                        case 4 -> R.string.nowbar_stat_net_short;
                        case 5 -> R.string.nowbar_stat_cpu_pct;
                        case 6 -> R.string.nowbar_stat_gpu_pct;
                        case 7 -> R.string.nowbar_stat_soc_short;
                        default -> R.string.nowbar_stat_bat_pct;
                    };
            return ModuleStrings.getOrFallback(getContext(), res, METRIC_LABELS[idx]);
        }

        void setDarkAmount(float darkAmount) {
            boolean nowAod = darkAmount >= 0.8f;
            if (nowAod == pausedForAod) return;
            pausedForAod = nowAod;
            handler.removeCallbacks(tick);
            if (!pausedForAod && canPoll()) {
                if (SystemClock.uptimeMillis() - lastWakeUptimeMs < 600L) {
                    handler.postDelayed(tick, 450L);
                } else {
                    requestAsyncStats();
                    handler.postDelayed(tick, Math.max(2000L, statsRefreshSec * 1000L));
                }
            }
        }

        void setScreenInteractive(boolean interactive) {
            if (!interactive) {
                screenInteractive = false;
                handler.removeCallbacks(tick);
                return;
            }
            if (!screenInteractive) {
                screenInteractive = true;
                lastWakeUptimeMs = SystemClock.uptimeMillis();
                handler.removeCallbacks(tick);
                if (canPoll()) {
                    handler.postDelayed(tick, 450L);
                }
            }
        }

        void bind(
                String cardId,
                String title,
                String subtitle,
                int accent,
                int statsMask,
                DiyNowBarCard badgeCard,
                boolean ignoreBouncer) {
            bind(null, cardId, title, subtitle, accent, statsMask, 3, false, badgeCard, ignoreBouncer);
        }

        void bind(
                View cardView,
                String cardId,
                String title,
                String subtitle,
                int accent,
                int statsMask,
                int statsRefreshSec,
                boolean rootEnabled,
                DiyNowBarCard badgeCard,
                boolean ignoreBouncer) {
            this.hostCardRef = new WeakReference<>(cardView);
            this.cardId = cardId == null ? "" : cardId;
            this.rawTitle =
                    title == null || title.isEmpty()
                            ? ModuleStrings.getOrFallback(
                                    getContext(),
                                    R.string.nowbar_default_title_device_stats,
                                    "Device Stats")
                            : title;
            this.rawSubtitle = subtitle == null ? "" : subtitle;
            this.accentColor = accent == 0 ? 0xFF10B981 : accent;
            this.statsMask = statsMask;
            this.statsRefreshSec = Math.max(2, Math.min(30, statsRefreshSec));
            this.rootEnabled = rootEnabled;
            this.ignoreBouncer = ignoreBouncer;

            int maxMetric = rootEnabled ? METRIC_COUNT_ALL : METRIC_COUNT_NON_ROOT;
            Integer savedMetric = selectedMetrics.get(this.cardId);
            if (savedMetric != null && savedMetric >= 0 && savedMetric < maxMetric) {
                this.selectedMetric = savedMetric;
            } else if (this.selectedMetric >= maxMetric) {
                this.selectedMetric = 0;
            }

            if (!this.rawTitle.equals(titleTv.getText().toString())) {
                titleTv.setText(this.rawTitle);
            }
            String badgeKey =
                    badgeCard == null
                            ? ("default:" + accentColor)
                            : (badgeCard.iconType + ":" + badgeCard.iconShape + ":"
                                    + badgeCard.accentColor + ":" + badgeCard.iconValue);
            if (!badgeKey.equals(lastBadgeKey)) {
                lastBadgeKey = badgeKey;
                iconIv.setBackground(null);
                iconIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                if (badgeCard != null) {
                    iconIv.setImageBitmap(
                            DiyNowBarIcons.renderBadgeBitmap(getContext(), badgeCard, dp(30)));
                } else {
                    GradientDrawable iconBg = new GradientDrawable();
                    iconBg.setCornerRadius(dp(9));
                    iconBg.setColor(accentColor);
                    iconIv.setBackground(iconBg);
                    iconIv.setScaleType(ImageView.ScaleType.CENTER);
                    iconIv.setImageBitmap(
                            DiyNowBarIcons.drawSymbolGlyph("cpu", dp(18), Color.WHITE));
                }
            }

            ensureMetricTabs();
            ensureStatsGrid();
            applySnapshot(DiyNowBarTelemetry.cachedSnapshot());
            if (previewOnly || canPoll()) {
                requestAsyncStats();
            }
        }

        private void ensureMetricTabs() {
            int desiredCount = rootEnabled ? METRIC_COUNT_ALL : METRIC_COUNT_NON_ROOT;
            if (tabHolders.isEmpty() || tabsRootBuilt != rootEnabled) {
                tabsRootBuilt = rootEnabled;
                metricRow.removeAllViews();
                tabHolders.clear();
                for (int i = 0; i < desiredCount; i++) {
                    final int idx = i;
                    TextView pill = new TextView(getContext());
                    pill.setText(metricLabel(i));
                    pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    pill.setGravity(Gravity.CENTER);
                    pill.setSingleLine(true);
                    pill.setPadding(dp(8), dp(5), dp(8), dp(5));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(dp(12));
                    pill.setBackground(bg);
                    pill.setClickable(true);
                    pill.setOnClickListener(
                            v -> {
                                selectedMetric = idx;
                                if (!cardId.isEmpty()) selectedMetrics.put(cardId, idx);
                                styleMetricTabs();
                                applySnapshot(DiyNowBarTelemetry.cachedSnapshot());
                            });
                    LayoutParams lp =
                            rootEnabled
                                    ? new LayoutParams(
                                            ViewGroup.LayoutParams.WRAP_CONTENT,
                                            ViewGroup.LayoutParams.WRAP_CONTENT)
                                    : new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (i > 0) lp.setMarginStart(dp(5));
                    metricRow.addView(pill, lp);
                    tabHolders.add(new TabHolder(idx, pill, bg));
                }
            }
            styleMetricTabs();
        }

        private void styleMetricTabs() {
            int activeBg = withAlpha(accentColor, 0xE0);
            for (TabHolder th : tabHolders) {
                boolean active = th.index == selectedMetric;
                th.view.setTextColor(active ? Color.WHITE : 0xDEFFFFFF);
                th.view.setTypeface(active ? TYPEFACE_MEDIUM : TYPEFACE_SANS);
                th.bg.setColor(active ? activeBg : 0x30000000);
            }
        }

        private void ensureStatsGrid() {
            if (builtStatsMask == statsMask && builtRootEnabled == rootEnabled && !tileHolders.isEmpty()) {
                return;
            }
            builtStatsMask = statsMask;
            builtRootEnabled = rootEnabled;
            statsGrid.removeAllViews();
            tileHolders.clear();
            statsScroll.scrollTo(0, 0);

            List<Integer> bits = DiyNowBarCard.enabledStats(statsMask, rootEnabled);
            int count = bits.size();
            for (int r = 0; r < count; r += 2) {
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(HORIZONTAL);
                LayoutParams rlp =
                        new LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rlp.topMargin = dp(5);
                for (int c = 0; c < 2; c++) {
                    int idx = r + c;
                    LinearLayout tile = new LinearLayout(getContext());
                    tile.setOrientation(VERTICAL);
                    tile.setPadding(dp(10), dp(6), dp(10), dp(6));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(dp(11));
                    bg.setColor(0x30000000);
                    tile.setBackground(bg);

                    LayoutParams tlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (c == 0) tlp.setMarginEnd(dp(5));
                    if (idx < count) {
                        int bit = bits.get(idx);
                        TextView l = new TextView(getContext());
                        l.setText(DiyNowBarCard.statName(getContext(), bit));
                        l.setTextColor(0xCCFFFFFF);
                        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                        l.setSingleLine(true);
                        tile.addView(l);

                        TextView v = new TextView(getContext());
                        v.setTextColor(Color.WHITE);
                        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                        v.setTypeface(TYPEFACE_MEDIUM);
                        v.setSingleLine(true);
                        v.setEllipsize(TextUtils.TruncateAt.END);
                        tile.addView(v);
                        tileHolders.add(new TileHolder(bit, l, v));
                    } else {
                        tile.setVisibility(INVISIBLE);
                    }
                    row.addView(tile, tlp);
                }
                statsGrid.addView(row, rlp);
            }
            int hiddenCount =
                    compactScroll ? DiyNowBarCard.overflowHiddenCount(count, 2, 3) : 0;
            if (hiddenCount > 0) {
                scrollHintTv.setText(
                        "\u25BE "
                                + ModuleStrings.getOrFallback(
                                        getContext(),
                                        R.string.nowbar_scroll_more,
                                        "Scroll for %1$d more",
                                        hiddenCount));
                scrollHintTv.setVisibility(VISIBLE);
                scrollHintTv.setAlpha(1f);
                scrollHintTv.setClickable(true);
            } else {
                scrollHintTv.setVisibility(GONE);
                scrollHintTv.setClickable(false);
            }
        }

        private void updateStatsScrollHint() {
            if (scrollHintTv.getVisibility() != VISIBLE) return;
            boolean moreBelow = statsScroll.canScrollVertically(1);
            scrollHintTv.setAlpha(moreBelow ? 1f : 0f);
            scrollHintTv.setClickable(moreBelow);
        }

        private void requestAsyncStats() {
            int effectiveMask =
                    selectedMetric >= METRIC_COUNT_NON_ROOT
                            ? (statsMask | DiyNowBarCard.STAT_ROOT_ALL)
                            : statsMask;
            if (!rawSubtitle.isEmpty() && DiyNowBarCard.templateUsesRootTokens(rawSubtitle)) {
                effectiveMask |= DiyNowBarCard.STAT_ROOT_ALL;
            }
            DiyNowBarTelemetry.collectAsync(
                    getContext(),
                    effectiveMask,
                    rootEnabled,
                    snap -> {
                        if (!isAttachedToWindow()) return;
                        applySnapshot(snap);
                    });
        }

        private void applySnapshot(DiyNowBarPublisher.StatsSnapshot snap) {
            if (snap == null) return;
            String sub =
                    rawSubtitle.isEmpty()
                            ? snap.compact(getContext(), DiyNowBarCard.STAT_BATTERY)
                            : snap.format(rawSubtitle);
            if (!sub.equals(subtitleTv.getText().toString())) {
                subtitleTv.setText(sub);
            }
            int wantVis = sub.isEmpty() ? GONE : VISIBLE;
            if (subtitleTv.getVisibility() != wantVis) {
                subtitleTv.setVisibility(wantVis);
            }

            int len = DiyNowBarTelemetry.fillSeries(selectedMetric, seriesBuffer, lastSampleOut);
            DiyNowBarTelemetry.TelemetrySample last = lastSampleOut[0];
            String currentText;
            switch (selectedMetric) {
                case 1 ->
                        currentText =
                                last == null ? "--W" : String.format(Locale.US, "%.1fW", last.watts);
                case 2 ->
                        currentText =
                                last == null
                                        ? "--\u00B0C"
                                        : String.format(Locale.US, "%.1f\u00B0C", last.tempC);
                case 3 -> currentText = last == null ? "--%" : last.ramPct + "%";
                case 4 ->
                        currentText =
                                last == null
                                        ? "--"
                                        : DiyNowBarCard.formatNetSpeed(
                                                Math.round(last.netKbps * 1024.0));
                case 5 ->
                        currentText =
                                last == null || last.cpuPct < 0 ? "--%" : last.cpuPct + "%";
                case 6 ->
                        currentText =
                                last == null || last.gpuPct < 0 ? "--%" : last.gpuPct + "%";
                case 7 ->
                        currentText =
                                last == null || last.socTempC <= 0f
                                        ? "--\u00B0C"
                                        : String.format(Locale.US, "%.1f\u00B0C", last.socTempC);
                default -> currentText = last == null ? "--%" : last.batteryPct + "%";
            }
            chartView.setSeries(
                    seriesBuffer, len, accentColor, metricLabel(selectedMetric), currentText);

            for (TileHolder holder : tileHolders) {
                String text = snap.detail(getContext(), holder.bit);
                if (!text.equals(holder.lastValue)) {
                    holder.lastValue = text;
                    holder.value.setText(text);
                }
            }
        }

        private boolean canPoll() {
            if (previewOnly
                    || !screenInteractive
                    || pausedForAod
                    || !isAttachedToWindow()
                    || !isShown()) {
                return false;
            }
            PowerManager pm = getContext().getSystemService(PowerManager.class);
            if (pm != null && !pm.isInteractive()) {
                return false;
            }
            View card = hostCardRef.get();
            return card == null || isCardCurrentlyExpanded(card);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(tick);
            if (canPoll()) {
                handler.postDelayed(tick, Math.max(2000L, statsRefreshSec * 1000L));
            }
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (!previewOnly) {
                handler.removeCallbacks(tick);
                if (visibility == VISIBLE && canPoll()) {
                    if (SystemClock.uptimeMillis() - lastWakeUptimeMs < 600L) {
                        handler.postDelayed(tick, 450L);
                    } else {
                        requestAsyncStats();
                        handler.postDelayed(tick, Math.max(2000L, statsRefreshSec * 1000L));
                    }
                }
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            handler.removeCallbacks(tick);
            super.onDetachedFromWindow();
        }

        private int dp(int v) {
            return Math.round(v * getResources().getDisplayMetrics().density);
        }
    }

    /** Zero-allocation GPU-accelerated Canvas Bezier sparkline chart with cached gradient shader. */
    static final class SparklineChartView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path linePath = new Path();
        private final Path fillPath = new Path();
        private final RectF cardRect = new RectF();
        private final float[] values = new float[DiyNowBarTelemetry.MAX_SAMPLES];

        private int sampleCount = 2;
        private int accentColor = 0xFF10B981;
        private String metricName = "Bat %";
        private String currentValue = "--%";

        private LinearGradient cachedGradient;
        private int cachedGradW = -1;
        private float cachedGradTop = -1f;
        private float cachedGradBot = -1f;
        private int cachedGradAccent;

        SparklineChartView(Context context) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;
            bgPaint.setColor(0x30000000);
            gridPaint.setColor(0x22FFFFFF);
            gridPaint.setStrokeWidth(d);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(2.4f * d);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            fillPaint.setStyle(Paint.Style.FILL);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(Color.WHITE);
            glowPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextSize(12f * d);
            textPaint.setTypeface(TYPEFACE_MEDIUM);
            labelPaint.setColor(0xCCFFFFFF);
            labelPaint.setTextSize(10.5f * d);
            values[0] = 50f;
            values[1] = 52f;
        }

        void setSeries(float[] src, int count, int accent, String name, String cur) {
            if (src == null || count <= 0) {
                values[0] = 0f;
                values[1] = 0f;
                sampleCount = 2;
            } else if (count == 1) {
                values[0] = src[0];
                values[1] = src[0];
                sampleCount = 2;
            } else {
                sampleCount = Math.min(count, values.length);
                System.arraycopy(src, 0, values, 0, sampleCount);
            }
            this.accentColor = accent;
            this.metricName = name == null ? "" : name;
            this.currentValue = cur == null ? "" : cur;
            linePaint.setColor(accentColor);
            glowPaint.setColor(withAlpha(accentColor, 0x55));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            float r = 12f * d;
            cardRect.set(0f, 0f, w, h);
            canvas.drawRoundRect(cardRect, r, r, bgPaint);

            float padL = 10f * d;
            float padR = 10f * d;
            float top = 22f * d;
            float bot = h - 8f * d;
            float chartW = Math.max(1f, w - padL - padR);
            float chartH = Math.max(1f, bot - top);

            float midY = top + chartH * 0.5f;
            canvas.drawLine(padL, midY, w - padR, midY, gridPaint);

            canvas.drawText(metricName, padL, 14f * d, labelPaint);
            float valW = textPaint.measureText(currentValue);
            canvas.drawText(currentValue, w - padR - valW, 14.5f * d, textPaint);

            float min = Float.MAX_VALUE;
            float max = -Float.MAX_VALUE;
            for (int i = 0; i < sampleCount; i++) {
                float v = values[i];
                if (v < min) min = v;
                if (v > max) max = v;
            }
            if (Math.abs(max - min) < 0.5f) {
                min = Math.max(0f, min - 5f);
                max = min + 10f;
            } else {
                float span = max - min;
                min = Math.max(0f, min - span * 0.12f);
                max = max + span * 0.12f;
            }
            float range = Math.max(0.1f, max - min);

            linePath.reset();
            fillPath.reset();
            int n = sampleCount;
            float prevX = padL;
            float prevY = bot - ((values[0] - min) / range) * chartH;
            linePath.moveTo(prevX, prevY);
            fillPath.moveTo(prevX, bot);
            fillPath.lineTo(prevX, prevY);
            for (int i = 1; i < n; i++) {
                float x = padL + (chartW * i) / (n - 1);
                float y = bot - ((values[i] - min) / range) * chartH;
                float cx = (prevX + x) * 0.5f;
                linePath.cubicTo(cx, prevY, cx, y, x, y);
                fillPath.cubicTo(cx, prevY, cx, y, x, y);
                prevX = x;
                prevY = y;
            }
            fillPath.lineTo(prevX, bot);
            fillPath.close();

            if (cachedGradient == null
                    || cachedGradW != w
                    || cachedGradTop != top
                    || cachedGradBot != bot
                    || cachedGradAccent != accentColor) {
                cachedGradW = w;
                cachedGradTop = top;
                cachedGradBot = bot;
                cachedGradAccent = accentColor;
                cachedGradient =
                        new LinearGradient(
                                0f,
                                top,
                                0f,
                                bot,
                                withAlpha(accentColor, 0x70),
                                withAlpha(accentColor, 0x05),
                                Shader.TileMode.CLAMP);
            }
            fillPaint.setShader(cachedGradient);
            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);

            canvas.drawCircle(prevX, prevY, 6f * d, glowPaint);
            canvas.drawCircle(prevX, prevY, 3.2f * d, dotPaint);
        }
    }

    // -------------------------------------------------------------------------
    // Live Controls Panel (Brightness & Media Volume One UI Sliders + Quick Toggles)
    // -------------------------------------------------------------------------

    static final class LiveControlsPanel extends LinearLayout {
        private static final class PillHolder {
            final int bit;
            final TextView view;
            final GradientDrawable bg;

            PillHolder(int bit, TextView view, GradientDrawable bg) {
                this.bit = bit;
                this.view = view;
                this.bg = bg;
            }
        }

        private final Handler handler = new Handler(Looper.getMainLooper());
        private final boolean previewOnly;
        private final ImageView iconIv;
        private final TextView titleTv;
        private final TextView subTv;
        private final ImageView editBtn;
        private final LivePillSlider brightnessSlider;
        private final LivePillSlider volumeSlider;
        private final BoundedTileScrollView togglesScroll;
        private final LinearLayout togglesHost;
        private final TextView scrollHintTv;
        private final List<PillHolder> pillHolders = new ArrayList<>();

        private String cardId = "";
        private int accentColor = 0xFF06B6D4;
        private int controlsMask = DiyNowBarCard.CONTROL_DEFAULT;
        private boolean rootEnabled;
        private boolean compactScroll;
        private boolean ignoreBouncer = true;
        private boolean torchActive;
        private boolean lastAutoBrightness;
        private boolean previewTrimmedOnce;
        private boolean initializedOnce;
        private int builtControlsMask = -1;
        private boolean builtRootEnabled;
        private String lastBadgeKey = "";
        private CameraManager.TorchCallback torchCallback;

        LiveControlsPanel(Context context, boolean previewOnly) {
            this(context, previewOnly, true);
        }

        LiveControlsPanel(Context context, boolean previewOnly, boolean compactScroll) {
            super(context);
            this.previewOnly = previewOnly;
            this.compactScroll = compactScroll;
            setOrientation(VERTICAL);
            setPadding(dp(14), dp(12), dp(14), dp(12));

            // Header
            LinearLayout header = new LinearLayout(context);
            header.setOrientation(HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            iconIv = new ImageView(context);
            header.addView(iconIv, new LayoutParams(dp(30), dp(30)));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(VERTICAL);
            LayoutParams tlp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.setMarginStart(dp(9));
            tlp.setMarginEnd(dp(6));

            titleTv = new TextView(context);
            titleTv.setTextColor(Color.WHITE);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            titleTv.setTypeface(TYPEFACE_MEDIUM);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(titleTv);

            subTv = new TextView(context);
            subTv.setTextColor(0xCCFFFFFF);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(subTv);
            header.addView(texts, tlp);

            editBtn = new ImageView(context);
            editBtn.setImageBitmap(DiyNowBarIcons.drawActionGlyph("edit", dp(13), Color.WHITE));
            editBtn.setScaleType(ImageView.ScaleType.CENTER);
            GradientDrawable editBg = new GradientDrawable();
            editBg.setCornerRadius(dp(12));
            editBg.setColor(0x28FFFFFF);
            editBtn.setBackground(editBg);
            editBtn.setClickable(!previewOnly);
            if (!previewOnly) {
                editBtn.setOnClickListener(v -> launchEditor(getContext(), cardId, ignoreBouncer));
            }
            header.addView(editBtn, new LayoutParams(dp(24), dp(24)));
            addView(header);

            // Brightness slider
            brightnessSlider =
                    new LivePillSlider(
                            context,
                            ModuleStrings.getOrFallback(
                                    context, R.string.nowbar_controls_brightness, "Brightness"),
                            "sun",
                            previewOnly);
            brightnessSlider.setOnFractionChanged(
                    frac -> {
                        if (!previewOnly) applyBrightness(getContext(), frac);
                        updateHeaderSummary();
                        if (lastAutoBrightness) {
                            lastAutoBrightness = false;
                            syncTogglePills();
                        }
                    });
            LayoutParams bLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
            bLp.topMargin = dp(8);
            addView(brightnessSlider, bLp);

            // Media volume slider
            volumeSlider =
                    new LivePillSlider(
                            context,
                            ModuleStrings.getOrFallback(context, R.string.extras_tab_media, "Media"),
                            "music",
                            previewOnly);
            volumeSlider.setOnFractionChanged(
                    frac -> {
                        if (!previewOnly) applyMediaVolume(getContext(), frac);
                        updateHeaderSummary();
                    });
            LayoutParams vLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
            vLp.topMargin = dp(6);
            addView(volumeSlider, vLp);

            // Dynamic grid of quick toggles (bounded scrollable up to 2 rows when compact)
            togglesScroll = new BoundedTileScrollView(context, 2, 8, compactScroll);
            togglesHost = new LinearLayout(context);
            togglesHost.setOrientation(VERTICAL);
            togglesScroll.addView(
                    togglesHost,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            LayoutParams tgLp =
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            tgLp.topMargin = dp(8);
            addView(togglesScroll, tgLp);

            scrollHintTv = new TextView(context);
            scrollHintTv.setTextColor(0xA6FFFFFF);
            scrollHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            scrollHintTv.setGravity(Gravity.CENTER);
            scrollHintTv.setPadding(0, dp(3), 0, 0);
            scrollHintTv.setVisibility(GONE);
            scrollHintTv.setOnClickListener(v -> togglesScroll.scrollStepDown());
            addView(
                    scrollHintTv,
                    new LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            togglesScroll.setOnScrollChangeListener(
                    (v, scrollX, scrollY, oldScrollX, oldScrollY) -> updateControlsScrollHint());
        }

        void bind(
                String cardId,
                String title,
                String subtitle,
                int accent,
                DiyNowBarCard badgeCard,
                boolean ignoreBouncer) {
            bind(
                    cardId,
                    title,
                    subtitle,
                    accent,
                    DiyNowBarCard.CONTROL_DEFAULT,
                    false,
                    badgeCard,
                    ignoreBouncer);
        }

        void bind(
                String cardId,
                String title,
                String subtitle,
                int accent,
                int controlsMask,
                boolean rootEnabled,
                DiyNowBarCard badgeCard,
                boolean ignoreBouncer) {
            this.cardId = cardId == null ? "" : cardId;
            this.accentColor = accent == 0 ? 0xFF06B6D4 : accent;
            this.controlsMask = controlsMask;
            this.rootEnabled = rootEnabled;
            this.ignoreBouncer = ignoreBouncer;

            String wantTitle =
                    title == null || title.isEmpty()
                            ? ModuleStrings.getOrFallback(
                                    getContext(),
                                    R.string.nowbar_default_title_live_controls,
                                    "Live Controls")
                            : title;
            if (!wantTitle.equals(titleTv.getText().toString())) {
                titleTv.setText(wantTitle);
            }
            String badgeKey =
                    badgeCard == null
                            ? ("default:" + accentColor)
                            : (badgeCard.iconType + ":" + badgeCard.iconShape + ":"
                                    + badgeCard.accentColor + ":" + badgeCard.iconValue);
            if (!badgeKey.equals(lastBadgeKey)) {
                lastBadgeKey = badgeKey;
                iconIv.setBackground(null);
                iconIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                if (badgeCard != null) {
                    iconIv.setImageBitmap(
                            DiyNowBarIcons.renderBadgeBitmap(getContext(), badgeCard, dp(30)));
                } else {
                    GradientDrawable iconBg = new GradientDrawable();
                    iconBg.setCornerRadius(dp(9));
                    iconBg.setColor(accentColor);
                    iconIv.setBackground(iconBg);
                    iconIv.setScaleType(ImageView.ScaleType.CENTER);
                    iconIv.setImageBitmap(
                            DiyNowBarIcons.drawSymbolGlyph("sliders", dp(18), Color.WHITE));
                }
            }

            brightnessSlider.setAccent(accentColor);
            volumeSlider.setAccent(accentColor);
            ensureToggleGrid();
            if (previewOnly || !initializedOnce || isShown()) {
                initializedOnce = true;
                refreshFromSystem();
            }
        }

        private void ensureToggleGrid() {
            if (builtControlsMask == controlsMask
                    && builtRootEnabled == rootEnabled
                    && !pillHolders.isEmpty()) {
                return;
            }
            builtControlsMask = controlsMask;
            builtRootEnabled = rootEnabled;
            togglesHost.removeAllViews();
            pillHolders.clear();
            togglesScroll.scrollTo(0, 0);

            List<Integer> enabled = DiyNowBarCard.enabledControls(controlsMask, rootEnabled);
            int count = enabled.size();
            int cols = 3;
            for (int r = 0; r < count; r += cols) {
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(HORIZONTAL);
                LayoutParams rlp =
                        new LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rlp.topMargin = dp(6);
                for (int c = 0; c < cols; c++) {
                    int idx = r + c;
                    if (idx >= count) break;
                    int bit = enabled.get(idx);
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(dp(16));
                    bg.setColor(0x30000000);
                    TextView pill = makeTogglePill(getContext(), "");
                    pill.setBackground(bg);
                    pill.setPadding(dp(4), 0, dp(4), 0);
                    pill.setEllipsize(TextUtils.TruncateAt.END);
                    pill.setOnClickListener(v -> onToggleClicked(bit));
                    LayoutParams pLp = new LayoutParams(0, dp(32), 1f);
                    if (c > 0) pLp.setMarginStart(dp(6));
                    row.addView(pill, pLp);
                    pillHolders.add(new PillHolder(bit, pill, bg));
                }
                togglesHost.addView(row, rlp);
            }
            int hiddenCount =
                    compactScroll ? DiyNowBarCard.overflowHiddenCount(count, cols, 2) : 0;
            if (hiddenCount > 0) {
                scrollHintTv.setText(
                        "\u25BE "
                                + ModuleStrings.getOrFallback(
                                        getContext(),
                                        R.string.nowbar_scroll_more,
                                        "Scroll for %1$d more",
                                        hiddenCount));
                scrollHintTv.setVisibility(VISIBLE);
                scrollHintTv.setAlpha(1f);
                scrollHintTv.setClickable(true);
            } else {
                scrollHintTv.setVisibility(GONE);
                scrollHintTv.setClickable(false);
            }
        }

        private void updateControlsScrollHint() {
            if (scrollHintTv.getVisibility() != VISIBLE) return;
            boolean moreBelow = togglesScroll.canScrollVertically(1);
            scrollHintTv.setAlpha(moreBelow ? 1f : 0f);
            scrollHintTv.setClickable(moreBelow);
        }

        private void onToggleClicked(int bit) {
            switch (bit) {
                case DiyNowBarCard.CONTROL_TORCH -> {
                    torchActive =
                            previewOnly
                                    ? !torchActive
                                    : toggleSystemTorch(getContext(), !torchActive);
                    syncTogglePills();
                }
                case DiyNowBarCard.CONTROL_RINGER -> {
                    if (!previewOnly) cycleRingerMode(getContext());
                    syncTogglePills();
                }
                case DiyNowBarCard.CONTROL_AUTO_BRIGHTNESS -> {
                    if (!previewOnly) toggleAutoBrightness(getContext());
                    syncTogglePills();
                }
                case DiyNowBarCard.CONTROL_WIFI -> {
                    if (previewOnly) return;
                    triggerRootToggle("wifi", !readWifiEnabled(getContext()));
                }
                case DiyNowBarCard.CONTROL_DATA -> {
                    if (previewOnly) return;
                    triggerRootToggle("data", !readMobileDataEnabled(getContext()));
                }
                case DiyNowBarCard.CONTROL_BT -> {
                    if (previewOnly) return;
                    triggerRootToggle("bluetooth", !readBluetoothEnabled(getContext()));
                }
                case DiyNowBarCard.CONTROL_POWER_SAVER -> {
                    if (previewOnly) return;
                    triggerRootToggle("power_saver", !readPowerSaverEnabled(getContext()));
                }
                case DiyNowBarCard.CONTROL_REFRESH_RATE -> {
                    if (previewOnly) return;
                    triggerRootToggle("refresh_rate", !readHighRefreshRate(getContext()));
                }
                case DiyNowBarCard.CONTROL_TRIM_RAM -> {
                    if (previewOnly) {
                        previewTrimmedOnce = !previewTrimmedOnce;
                        syncTogglePills();
                        return;
                    }
                    triggerRootToggle("trim_ram", true);
                }
                default -> {}
            }
        }

        private void triggerRootToggle(String op, boolean targetState) {
            Context ctx = getContext();
            CTRL_IO.execute(
                    () -> {
                        DiyNowBarStore.executeRootControl(ctx, op, targetState, null);
                        handler.post(
                                () -> {
                                    if (!isAttachedToWindow()) return;
                                    if ("trim_ram".equals(op)) {
                                        previewTrimmedOnce = true;
                                        syncTogglePills();
                                        handler.postDelayed(
                                                () -> {
                                                    previewTrimmedOnce = false;
                                                    if (isAttachedToWindow()) syncTogglePills();
                                                },
                                                1200L);
                                    } else {
                                        syncTogglePills();
                                        handler.postDelayed(
                                                () -> {
                                                    if (isAttachedToWindow()) syncTogglePills();
                                                },
                                                300L);
                                    }
                                });
                    });
        }

        void refreshFromSystem() {
            brightnessSlider.setFraction(readBrightnessFraction(getContext()));
            volumeSlider.setFraction(readMediaVolumeFraction(getContext()));
            updateHeaderSummary();
            syncTogglePills();
        }

        private void updateHeaderSummary() {
            int bPct = Math.round(brightnessSlider.getFraction() * 100f);
            int vPct = Math.round(volumeSlider.getFraction() * 100f);
            subTv.setText(
                    ModuleStrings.getOrFallback(
                            getContext(),
                            R.string.nowbar_controls_summary,
                            "Bright %1$d%% \u00B7 Vol %2$d%%",
                            bPct,
                            vPct));
        }

        private void syncTogglePills() {
            Context ctx = getContext();
            lastAutoBrightness = isAutoBrightness(ctx);
            for (PillHolder holder : pillHolders) {
                switch (holder.bit) {
                    case DiyNowBarCard.CONTROL_TORCH ->
                            styleTogglePill(
                                    holder,
                                    ModuleStrings.getOrFallback(
                                            ctx,
                                            torchActive
                                                    ? R.string.nowbar_short_torch_on
                                                    : R.string.nowbar_short_torch,
                                            torchActive ? "Torch On" : "Torch"),
                                    torchActive);
                    case DiyNowBarCard.CONTROL_RINGER -> {
                        int ringer = readRingerMode(ctx);
                        String ringerLabel =
                                switch (ringer) {
                                    case AudioManager.RINGER_MODE_SILENT ->
                                            ModuleStrings.getOrFallback(
                                                    ctx, R.string.nowbar_controls_mute, "Mute");
                                    case AudioManager.RINGER_MODE_VIBRATE ->
                                            ModuleStrings.getOrFallback(
                                                    ctx,
                                                    R.string.nowbar_controls_vibrate,
                                                    "Vibrate");
                                    default ->
                                            ModuleStrings.getOrFallback(
                                                    ctx, R.string.nowbar_controls_sound, "Sound");
                                };
                        styleTogglePill(
                                holder, ringerLabel, ringer != AudioManager.RINGER_MODE_SILENT);
                    }
                    case DiyNowBarCard.CONTROL_AUTO_BRIGHTNESS ->
                            styleTogglePill(
                                    holder,
                                    ModuleStrings.getOrFallback(
                                            ctx,
                                            lastAutoBrightness
                                                    ? R.string.nowbar_controls_auto_on
                                                    : R.string.nowbar_controls_auto,
                                            lastAutoBrightness ? "Auto On" : "Auto"),
                                    lastAutoBrightness);
                    case DiyNowBarCard.CONTROL_WIFI -> {
                        boolean on = readWifiEnabled(ctx);
                        styleTogglePill(
                                holder,
                                ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_wifi, "Wi-Fi"),
                                on);
                    }
                    case DiyNowBarCard.CONTROL_DATA -> {
                        boolean on = readMobileDataEnabled(ctx);
                        styleTogglePill(
                                holder,
                                ModuleStrings.getOrFallback(ctx, R.string.nowbar_control_data, "Data"),
                                on);
                    }
                    case DiyNowBarCard.CONTROL_BT -> {
                        boolean on = readBluetoothEnabled(ctx);
                        styleTogglePill(
                                holder,
                                ModuleStrings.getOrFallback(
                                        ctx, R.string.nowbar_control_bluetooth, "Bluetooth"),
                                on);
                    }
                    case DiyNowBarCard.CONTROL_POWER_SAVER -> {
                        boolean on = readPowerSaverEnabled(ctx);
                        styleTogglePill(
                                holder,
                                ModuleStrings.getOrFallback(
                                        ctx, R.string.nowbar_control_power_saver, "Saver"),
                                on);
                    }
                    case DiyNowBarCard.CONTROL_REFRESH_RATE -> {
                        boolean high = readHighRefreshRate(ctx);
                        styleTogglePill(
                                holder,
                                high
                                        ? ModuleStrings.getOrFallback(
                                                ctx, R.string.nowbar_control_hz_120, "120 Hz")
                                        : ModuleStrings.getOrFallback(
                                                ctx, R.string.nowbar_control_hz_60, "60 Hz"),
                                high);
                    }
                    case DiyNowBarCard.CONTROL_TRIM_RAM ->
                            styleTogglePill(
                                    holder,
                                    previewTrimmedOnce
                                            ? ModuleStrings.getOrFallback(
                                                    ctx,
                                                    R.string.nowbar_control_trimmed,
                                                    "Trimmed")
                                            : ModuleStrings.getOrFallback(
                                                    ctx,
                                                    R.string.nowbar_control_trim_ram,
                                                    "Trim RAM"),
                                    previewTrimmedOnce);
                    default -> {}
                }
            }
        }

        private TextView makeTogglePill(Context ctx, String text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setTypeface(TYPEFACE_MEDIUM);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setClickable(true);
            return tv;
        }

        private void styleTogglePill(PillHolder holder, String text, boolean active) {
            if (!text.equals(holder.view.getText().toString())) {
                holder.view.setText(text);
            }
            holder.bg.setColor(active ? withAlpha(accentColor, 0xE0) : 0x30000000);
            holder.view.setTextColor(active ? Color.WHITE : 0xE6FFFFFF);
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (!previewOnly && visibility == VISIBLE && isAttachedToWindow()) {
                refreshFromSystem();
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (previewOnly || torchCallback != null) return;
            try {
                CameraManager cm = getContext().getSystemService(CameraManager.class);
                if (cm != null) {
                    torchCallback =
                            new CameraManager.TorchCallback() {
                                @Override
                                public void onTorchModeChanged(String cameraId, boolean enabled) {
                                    torchActive = enabled;
                                    syncTogglePills();
                                }
                            };
                    cm.registerTorchCallback(torchCallback, new Handler(Looper.getMainLooper()));
                }
            } catch (Throwable ignored) {
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (torchCallback != null) {
                try {
                    CameraManager cm = getContext().getSystemService(CameraManager.class);
                    if (cm != null) cm.unregisterTorchCallback(torchCallback);
                } catch (Throwable ignored) {
                }
                torchCallback = null;
            }
            super.onDetachedFromWindow();
        }

        private int dp(int v) {
            return Math.round(v * getResources().getDisplayMetrics().density);
        }
    }

    /**
     * Smooth Samsung One UI thick rounded pill slider that blocks NowBarCardStackView horizontal
     * swipe interception so dragging feels crisp directly on the Lock Screen.
     */
    static final class LivePillSlider extends View {
        interface OnFractionChanged {
            void onChanged(float fraction);
        }

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path clipPath = new Path();
        private final String label;
        private final String symbolKey;
        private final boolean previewOnly;

        private android.graphics.Bitmap glyphBmp;
        private int accentColor = 0xFF06B6D4;
        private float fraction = 0.5f;
        private OnFractionChanged listener;

        LivePillSlider(Context context, String label, String symbolKey, boolean previewOnly) {
            super(context);
            this.label = label;
            this.symbolKey = symbolKey;
            this.previewOnly = previewOnly;
            float d = context.getResources().getDisplayMetrics().density;
            trackPaint.setColor(0x32000000);
            fillPaint.setColor(withAlpha(accentColor, 0xE0));
            labelPaint.setColor(Color.WHITE);
            labelPaint.setTextSize(12.5f * d);
            labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            valuePaint.setColor(0xE6FFFFFF);
            valuePaint.setTextSize(12f * d);
            valuePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            glyphBmp = DiyNowBarIcons.drawSymbolGlyph(symbolKey, Math.round(18 * d), Color.WHITE);
            setClickable(true);
        }

        void setAccent(int color) {
            this.accentColor = color;
            fillPaint.setColor(withAlpha(color, 0xD8));
            invalidate();
        }

        void setFraction(float f) {
            this.fraction = Math.max(0f, Math.min(1f, f));
            invalidate();
        }

        float getFraction() {
            return fraction;
        }

        void setOnFractionChanged(OnFractionChanged listener) {
            this.listener = listener;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (previewOnly) return super.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                ViewParent parent = getParent();
                while (parent != null) {
                    parent.requestDisallowInterceptTouchEvent(true);
                    parent = parent.getParent();
                }
                updateFromTouch(event.getX());
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                updateFromTouch(event.getX());
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                updateFromTouch(event.getX());
                return true;
            }
            return super.onTouchEvent(event);
        }

        private void updateFromTouch(float x) {
            int w = getWidth();
            if (w <= 0) return;
            float next = Math.max(0f, Math.min(1f, x / w));
            if (Math.abs(next - fraction) >= 0.008f) {
                fraction = next;
                invalidate();
                if (listener != null) listener.onChanged(fraction);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h * 0.5f;
            rect.set(0f, 0f, w, h);
            clipPath.reset();
            clipPath.addRoundRect(rect, r, r, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(0f, 0f, w, h, trackPaint);
            float fillW = Math.max(h * 0.45f, w * fraction);
            canvas.drawRoundRect(0f, 0f, fillW, h, r, r, fillPaint);
            canvas.restoreToCount(save);

            float d = getResources().getDisplayMetrics().density;
            float textX = 12f * d;
            if (glyphBmp != null) {
                float gy = (h - glyphBmp.getHeight()) * 0.5f;
                canvas.drawBitmap(glyphBmp, 11f * d, gy, null);
                textX = 11f * d + glyphBmp.getWidth() + 8f * d;
            }
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            float baseY = (h * 0.5f) - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(label, textX, baseY, labelPaint);

            String pct = Math.round(fraction * 100f) + "%";
            float pw = valuePaint.measureText(pct);
            canvas.drawText(pct, w - 13f * d - pw, baseY, valuePaint);
        }
    }

    // -------------------------------------------------------------------------
    // System Control Helpers (safe inside SystemUI & Activity)
    // -------------------------------------------------------------------------

    static float readBrightnessFraction(Context ctx) {
        try {
            int raw = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0f, Math.min(1f, raw / 255f));
        } catch (Throwable ignored) {
            return 0.5f;
        }
    }

    static void applyBrightness(Context ctx, float fraction) {
        try {
            Settings.System.putInt(
                    ctx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            int value = Math.max(4, Math.min(255, Math.round(fraction * 255f)));
            Settings.System.putInt(
                    ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, value);
        } catch (Throwable ignored) {
        }
    }

    static boolean isAutoBrightness(Context ctx) {
        try {
            return Settings.System.getInt(
                            ctx.getContentResolver(),
                            Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void toggleAutoBrightness(Context ctx) {
        try {
            boolean next = !isAutoBrightness(ctx);
            Settings.System.putInt(
                    ctx.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    next
                            ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                            : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        } catch (Throwable ignored) {
        }
    }

    static float readMediaVolumeFraction(Context ctx) {
        try {
            AudioManager am = ctx.getSystemService(AudioManager.class);
            if (am == null) return 0.5f;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max <= 0) return 0f;
            return Math.max(0f, Math.min(1f, am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max));
        } catch (Throwable ignored) {
            return 0.5f;
        }
    }

    static void applyMediaVolume(Context ctx, float fraction) {
        try {
            AudioManager am = ctx.getSystemService(AudioManager.class);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max <= 0) return;
            int vol = Math.max(0, Math.min(max, Math.round(fraction * max)));
            am.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0);
        } catch (Throwable ignored) {
        }
    }

    static int readRingerMode(Context ctx) {
        try {
            AudioManager am = ctx.getSystemService(AudioManager.class);
            return am == null ? AudioManager.RINGER_MODE_NORMAL : am.getRingerMode();
        } catch (Throwable ignored) {
            return AudioManager.RINGER_MODE_NORMAL;
        }
    }

    static void cycleRingerMode(Context ctx) {
        try {
            AudioManager am = ctx.getSystemService(AudioManager.class);
            if (am == null) return;
            int cur = am.getRingerMode();
            int next =
                    switch (cur) {
                        case AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE;
                        case AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT;
                        default -> AudioManager.RINGER_MODE_NORMAL;
                    };
            am.setRingerMode(next);
        } catch (Throwable ignored) {
        }
    }

    static boolean toggleSystemTorch(Context ctx, boolean enable) {
        try {
            CameraManager cm = ctx.getSystemService(CameraManager.class);
            if (cm == null) return false;
            for (String cameraId : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(cameraId);
                Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash)
                        && (facing == null || facing == CameraCharacteristics.LENS_FACING_BACK)) {
                    cm.setTorchMode(cameraId, enable);
                    return enable;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static String controlsSummary(Context ctx) {
        int bPct = Math.round(readBrightnessFraction(ctx) * 100f);
        int vPct = Math.round(readMediaVolumeFraction(ctx) * 100f);
        return ModuleStrings.getOrFallback(
                ctx, R.string.nowbar_controls_summary, "Bright %1$d%% \u00B7 Vol %2$d%%", bPct, vPct);
    }

    static boolean readWifiEnabled(Context ctx) {
        try {
            WifiManager wm = ctx.getSystemService(WifiManager.class);
            if (wm != null) return wm.isWifiEnabled();
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean readMobileDataEnabled(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), "mobile_data", 1) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean readBluetoothEnabled(Context ctx) {
        try {
            BluetoothManager bm = ctx.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter != null) return adapter.isEnabled();
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean readPowerSaverEnabled(Context ctx) {
        try {
            PowerManager pm = ctx.getSystemService(PowerManager.class);
            if (pm != null) return pm.isPowerSaveMode();
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean readHighRefreshRate(Context ctx) {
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

    static void dispatchShortcutRootAction(
            Context ctx, int action, String target, Runnable onDone) {
        CTRL_IO.execute(
                () -> {
                    switch (action) {
                        case DiyNowBarCard.ACTION_ROOT_SHELL ->
                                DiyNowBarStore.executeRootControl(ctx, "shell", true, target);
                        case DiyNowBarCard.ACTION_TOGGLE_WIFI ->
                                DiyNowBarStore.executeRootControl(
                                        ctx, "wifi", !readWifiEnabled(ctx), null);
                        case DiyNowBarCard.ACTION_TOGGLE_DATA ->
                                DiyNowBarStore.executeRootControl(
                                        ctx, "data", !readMobileDataEnabled(ctx), null);
                        case DiyNowBarCard.ACTION_TOGGLE_BT ->
                                DiyNowBarStore.executeRootControl(
                                        ctx, "bluetooth", !readBluetoothEnabled(ctx), null);
                        case DiyNowBarCard.ACTION_TOGGLE_POWER_SAVER ->
                                DiyNowBarStore.executeRootControl(
                                        ctx, "power_saver", !readPowerSaverEnabled(ctx), null);
                        case DiyNowBarCard.ACTION_TOGGLE_REFRESH_RATE ->
                                DiyNowBarStore.executeRootControl(
                                        ctx, "refresh_rate", !readHighRefreshRate(ctx), null);
                        default -> {}
                    }
                    if (onDone != null) onDone.run();
                });
    }

    static void launchEditor(Context ctx, String cardId, boolean ignoreBouncer) {
        try {
            Intent intent =
                    new Intent()
                            .setClassName(
                                    DiyNowBarCard.PACKAGE_ID,
                                    "dev.denver.dressroomadvanced.NowBarStudioActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (cardId != null && !cardId.isEmpty()) {
                intent.putExtra(NowBarStudioActivity.EXTRA_EDIT_CARD_ID, cardId);
            }
            KeyguardManager km = ctx.getSystemService(KeyguardManager.class);
            if (!ignoreBouncer && km != null && km.isKeyguardLocked()) {
                PendingIntent pi =
                        PendingIntent.getActivity(
                                ctx,
                                Math.abs(("live_edit:" + cardId).hashCode()),
                                intent,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Intent fill = new Intent();
                fill.putExtra("dismissIfInsecure", true);
                Reflect.call(km, "semSetPendingIntentAfterUnlock", pi, fill);
            } else {
                ctx.startActivity(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    static int withAlpha(int color, int alpha) {
        return ((alpha & 0xFF) << 24) | (color & 0xFFFFFF);
    }
}
