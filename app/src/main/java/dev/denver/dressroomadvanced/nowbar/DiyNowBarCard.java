package dev.denver.dressroomadvanced;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Pure-Java model, formatting, and mutation logic for DIY Now Bar cards. */
final class DiyNowBarCard {
    static final String KEY_PREFIX = "dressroom_diy_";
    static final String PACKAGE_ID = "dev.denver.dressroomadvanced";
    static final String DISPLAY_APP_NAME = "Dressroom Advanced";
    static final int MAX_CARDS_SAFETY = 512;

    static String normalizeDisplayAppName(CharSequence label) {
        if (label != null) {
            String trimmed = label.toString().trim();
            if (!trimmed.isEmpty() && !PACKAGE_ID.contentEquals(trimmed)) {
                return trimmed;
            }
        }
        return DISPLAY_APP_NAME;
    }
    static final int MAX_CHECKLIST = 6;
    static final int MAX_SHORTCUTS = 4;

    static final int TYPE_CUSTOM = 0;
    static final int TYPE_TIMER = 1;
    static final int TYPE_GOAL = 2;
    static final int TYPE_STATS = 3;
    static final int TYPE_LAUNCHER = 4;
    static final int TYPE_CHECKLIST = 5;
    static final int TYPE_CONTROLS = 6;
    static final int TYPE_NOTIFICATIONS = 7;

    static final int NOTI_FILTER_ALL = 0;
    static final int NOTI_FILTER_INCLUDE = 1;
    static final int NOTI_FILTER_EXCLUDE = 2;
    static final int NOTI_MAX_ITEMS_DEFAULT = 10;
    static final int NOTI_PILL_BADGE_RIGHT = 0;
    static final int NOTI_PILL_BADGE_SUBTITLE = 1;
    static final int NOTI_PILL_BADGE_NONE = 2;
    static final int NOTI_PILL_LATEST = 0;
    static final int NOTI_PILL_SUMMARY = 1;

    static final int ICON_SYMBOL = 0;
    static final int ICON_EMOJI = 1;
    static final int ICON_APP = 2;
    static final int ICON_PHOTO = 3;

    static final int SHAPE_CIRCLE = 0;
    static final int SHAPE_SQUIRCLE = 1;

    static final int EFFECT_NONE = 0;
    static final int EFFECT_RADIAL_GLOW = 1;
    static final int EFFECT_AI_PRESENCE = 2;
    static final int EFFECT_OUTER_GLOW = 3;
    static final int EFFECT_GRADIENT_FILL = 4;
    static final int EFFECT_AI_MESH_WARP = 5;
    static final int EFFECT_GUIDING_LIGHT = 6;

    static final int ACTION_NONE = 0;
    static final int ACTION_AUTO = 1;
    static final int ACTION_OPEN_APP = 2;
    static final int ACTION_OPEN_URL = 3;
    static final int ACTION_FLASHLIGHT = 4;
    static final int ACTION_OPEN_EDITOR = 5;
    static final int ACTION_ROOT_SHELL = 6;
    static final int ACTION_TOGGLE_WIFI = 7;
    static final int ACTION_TOGGLE_DATA = 8;
    static final int ACTION_TOGGLE_BT = 9;
    static final int ACTION_TOGGLE_POWER_SAVER = 10;
    static final int ACTION_TOGGLE_REFRESH_RATE = 11;
    static final int ACTION_MAX = ACTION_TOGGLE_REFRESH_RATE;

    static final int TIMER_COUNTDOWN = 0;
    static final int TIMER_STOPWATCH = 1;

    static final int STAT_BATTERY = 1;
    static final int STAT_RAM = 2;
    static final int STAT_STORAGE = 4;
    static final int STAT_NETWORK = 8;
    static final int STAT_UPTIME = 16;
    static final int STAT_NET_SPEED = 32;
    static final int STAT_REFRESH_RATE = 64;
    static final int STAT_CPU = 128;
    static final int STAT_GPU = 256;
    static final int STAT_SOC_TEMP = 512;
    static final int STAT_BAT_HEALTH = 1024;
    static final int STAT_NON_ROOT_ALL =
            STAT_BATTERY
                    | STAT_RAM
                    | STAT_STORAGE
                    | STAT_NETWORK
                    | STAT_NET_SPEED
                    | STAT_REFRESH_RATE
                    | STAT_UPTIME;
    static final int STAT_ROOT_ALL = STAT_CPU | STAT_GPU | STAT_SOC_TEMP | STAT_BAT_HEALTH;
    static final int STAT_ALL = STAT_NON_ROOT_ALL | STAT_ROOT_ALL;

    static final int CONTROL_TORCH = 1;
    static final int CONTROL_RINGER = 2;
    static final int CONTROL_AUTO_BRIGHTNESS = 4;
    static final int CONTROL_WIFI = 8;
    static final int CONTROL_DATA = 16;
    static final int CONTROL_BT = 32;
    static final int CONTROL_POWER_SAVER = 64;
    static final int CONTROL_REFRESH_RATE = 128;
    static final int CONTROL_TRIM_RAM = 256;
    static final int CONTROL_DEFAULT = CONTROL_TORCH | CONTROL_RINGER | CONTROL_AUTO_BRIGHTNESS;
    static final int CONTROL_NON_ROOT_ALL = CONTROL_DEFAULT;
    static final int CONTROL_ROOT_ALL =
            CONTROL_WIFI
                    | CONTROL_DATA
                    | CONTROL_BT
                    | CONTROL_POWER_SAVER
                    | CONTROL_REFRESH_RATE
                    | CONTROL_TRIM_RAM;
    static final int CONTROL_ALL = CONTROL_NON_ROOT_ALL | CONTROL_ROOT_ALL;

    static final String[] NON_ROOT_STAT_TOKENS = {
        "{bat}",
        "{temp}",
        "{watts}",
        "{ram}",
        "{ram_pct}",
        "{storage}",
        "{net}",
        "{net_speed}",
        "{net_dl}",
        "{net_ul}",
        "{hz}",
        "{uptime}"
    };
    static final String[] ROOT_STAT_TOKENS = {
        "{cpu}", "{cpu_freq}", "{gpu}", "{soc_temp}", "{bat_health}", "{cycles}"
    };
    static final String[] STAT_TOKENS = {
        "{bat}",
        "{temp}",
        "{watts}",
        "{ram}",
        "{ram_pct}",
        "{storage}",
        "{net}",
        "{net_speed}",
        "{net_dl}",
        "{net_ul}",
        "{hz}",
        "{uptime}",
        "{cpu}",
        "{cpu_freq}",
        "{gpu}",
        "{soc_temp}",
        "{bat_health}",
        "{cycles}"
    };

    static final String MUTATE_GOAL_INC = "goal_inc";
    static final String MUTATE_GOAL_DEC = "goal_dec";
    static final String MUTATE_GOAL_RESET = "goal_reset";
    static final String MUTATE_TIMER_TOGGLE = "timer_toggle";
    static final String MUTATE_TIMER_RESET = "timer_reset";
    static final String MUTATE_CHECK_TOGGLE = "check_toggle";
    static final String MUTATE_CHECK_NEXT = "check_next";
    static final String MUTATE_CHECK_CLEAR = "check_clear";

    static final String EXTRA_EFFECT = "dressroom_diy_effect";
    static final String EXTRA_COLOR_1 = "dressroom_diy_color1";
    static final String EXTRA_COLOR_2 = "dressroom_diy_color2";
    static final String EXTRA_ACCENT = "dressroom_diy_accent";
    static final String EXTRA_EXPANDABLE = "dressroom_diy_expandable";
    static final String EXTRA_ICON_SHAPE = "dressroom_diy_icon_shape";
    static final String EXTRA_ICON_TYPE = "dressroom_diy_icon_type";
    static final String EXTRA_ICON_VALUE = "dressroom_diy_icon_value";
    static final String EXTRA_CARD_ID = "dressroom_diy_card_id";
    static final String EXTRA_CARD_TYPE = "dressroom_diy_card_type";
    static final String EXTRA_LIVE_VIEW = "dressroom_diy_live_view";
    static final String EXTRA_IGNORE_BOUNCER = "dressroom_diy_ignore_bouncer";
    static final String EXTRA_FULLSCREEN = "dressroom_diy_fullscreen";
    static final String EXTRA_STATS_MASK = "dressroom_diy_stats_mask";
    static final String EXTRA_STATS_PRIMARY = "dressroom_diy_stats_primary";
    static final String EXTRA_STATS_REFRESH_SEC = "dressroom_diy_stats_refresh_sec";
    static final String EXTRA_CONTROLS_MASK = "dressroom_diy_controls_mask";
    static final String EXTRA_ROOT_ENABLED = "dressroom_diy_root_enabled";
    static final String EXTRA_CARD_TITLE = "dressroom_diy_card_title";
    static final String EXTRA_CARD_SUBTITLE = "dressroom_diy_card_subtitle";
    static final String EXTRA_NOTI_FILTER_MODE = "dressroom_diy_noti_filter_mode";
    static final String EXTRA_NOTI_PACKAGES = "dressroom_diy_noti_packages";
    static final String EXTRA_NOTI_INCLUDE_ONGOING = "dressroom_diy_noti_include_ongoing";
    static final String EXTRA_NOTI_SHOW_REMOTE_VIEWS = "dressroom_diy_noti_show_remote_views";
    static final String EXTRA_NOTI_MASK_SENSITIVE = "dressroom_diy_noti_mask_sensitive";
    static final String EXTRA_NOTI_MAX_ITEMS = "dressroom_diy_noti_max_items";
    static final String EXTRA_NOTI_COUNT = "dressroom_diy_noti_count";
    static final String EXTRA_NOTI_LIVE_COUNT = "dressroom_diy_noti_live_count";
    static final String EXTRA_NOTI_PILL_BADGE = "dressroom_diy_noti_pill_badge";
    static final String EXTRA_NOTI_GROUP_BY_APP = "dressroom_diy_noti_group_by_app";
    static final String EXTRA_NOTI_PILL_MARQUEE = "dressroom_diy_noti_pill_marquee";
    static final String EXTRA_NOTI_ICON_MODE = "dressroom_diy_noti_icon_mode";
    static final int NOTI_ICON_CURRENT = 0;
    static final int NOTI_ICON_NOTIFICATION = 1;
    static final int NOTI_ICON_APP_MONOCHROME = 2;
    static final String EXTRA_LOCK_EXPANDED_SWIPE = "dressroom_diy_lock_expanded_swipe";

    static final String[] TYPE_NAMES = {
        "Custom", "Timer", "Goal", "Stats", "Launcher", "Checklist", "Controls", "Notifications"
    };

    static final String[] EFFECT_NAMES = {
        "Clean Glass",
        "Radial Glow",
        "AI Presence (Snake)",
        "Outer Glow Ring",
        "Gradient Fill",
        "AI Border Travel",
        "Guiding Light"
    };

    static final String[] SYMBOL_KEYS = {
        "sparkles", "star", "heart", "bolt", "flame", "clock",
        "target", "check", "music", "coffee", "dumbbell", "book",
        "rocket", "calendar", "water", "battery", "cpu", "grid",
        "note", "pin", "moon", "sun", "shield", "bell", "sliders", "terminal", "wifi"
    };

    static final int[] ACCENT_PALETTE = {
        0xFF3B82F6, 0xFF8B5CF6, 0xFFEC4899, 0xFFEF4444,
        0xFFF97316, 0xFFEAB308, 0xFF10B981, 0xFF06B6D4,
        0xFF6366F1, 0xFF14B8A6, 0xFFF43F5E, 0xFF64748B
    };

    static final ShaderPreset[] SHADER_PRESETS = {
        new ShaderPreset("Galaxy AI", 0xFF4E8CFF, 0xFFA86BFF),
        new ShaderPreset("Cyber Neon", 0xFF00E5FF, 0xFFFF3D9A),
        new ShaderPreset("Sunset", 0xFFFF6B4A, 0xFFFFB84D),
        new ShaderPreset("Aurora", 0xFF2EE59D, 0xFF4C8DFF),
        new ShaderPreset("Emerald", 0xFF10B981, 0xFF22D3EE),
        new ShaderPreset("Rose Gold", 0xFFF472B6, 0xFFFBBF24)
    };

    static String typeName(android.content.Context context, int type) {
        int clamped = clamp(type, 0, TYPE_NAMES.length - 1);
        int res =
                switch (clamped) {
                    case TYPE_CUSTOM -> R.string.nowbar_type_custom;
                    case TYPE_TIMER -> R.string.nowbar_type_timer;
                    case TYPE_GOAL -> R.string.nowbar_type_goal;
                    case TYPE_STATS -> R.string.nowbar_type_stats;
                    case TYPE_LAUNCHER -> R.string.nowbar_type_launcher;
                    case TYPE_CHECKLIST -> R.string.nowbar_type_checklist;
                    case TYPE_CONTROLS -> R.string.nowbar_type_controls;
                    case TYPE_NOTIFICATIONS -> R.string.nowbar_type_notifications;
                    default -> R.string.nowbar_type_custom;
                };
        return ModuleStrings.getOrFallback(context, res, TYPE_NAMES[clamped]);
    }

    static String effectName(android.content.Context context, int effect) {
        int clamped = clamp(effect, 0, EFFECT_NAMES.length - 1);
        int res =
                switch (clamped) {
                    case EFFECT_NONE -> R.string.nowbar_effect_clean_glass;
                    case EFFECT_RADIAL_GLOW -> R.string.nowbar_effect_radial_glow;
                    case EFFECT_AI_PRESENCE -> R.string.nowbar_effect_ai_presence;
                    case EFFECT_OUTER_GLOW -> R.string.nowbar_effect_outer_glow;
                    case EFFECT_GRADIENT_FILL -> R.string.nowbar_effect_gradient_fill;
                    case EFFECT_AI_MESH_WARP -> R.string.nowbar_effect_ai_border;
                    case EFFECT_GUIDING_LIGHT -> R.string.nowbar_effect_guiding_light;
                    default -> R.string.nowbar_effect_clean_glass;
                };
        return ModuleStrings.getOrFallback(context, res, EFFECT_NAMES[clamped]);
    }

    static String shaderPresetName(android.content.Context context, int index) {
        int clamped = clamp(index, 0, SHADER_PRESETS.length - 1);
        int res =
                switch (clamped) {
                    case 0 -> R.string.nowbar_preset_galaxy_ai;
                    case 1 -> R.string.nowbar_preset_cyber_neon;
                    case 2 -> R.string.nowbar_preset_sunset;
                    case 3 -> R.string.nowbar_preset_aurora;
                    case 4 -> R.string.nowbar_preset_emerald;
                    case 5 -> R.string.nowbar_preset_rose_gold;
                    default -> R.string.nowbar_preset_galaxy_ai;
                };
        return ModuleStrings.getOrFallback(context, res, SHADER_PRESETS[clamped].name);
    }

    static String statName(android.content.Context context, int bit) {
        int res =
                switch (bit) {
                    case STAT_BATTERY -> R.string.nowbar_stat_battery;
                    case STAT_RAM -> R.string.nowbar_stat_memory;
                    case STAT_STORAGE -> R.string.nowbar_stat_storage;
                    case STAT_NETWORK -> R.string.nowbar_stat_network;
                    case STAT_NET_SPEED -> R.string.nowbar_stat_net_speed;
                    case STAT_REFRESH_RATE -> R.string.nowbar_stat_refresh_rate;
                    case STAT_CPU -> R.string.nowbar_stat_cpu;
                    case STAT_GPU -> R.string.nowbar_stat_gpu;
                    case STAT_SOC_TEMP -> R.string.nowbar_stat_soc_temp;
                    case STAT_BAT_HEALTH -> R.string.nowbar_stat_bat_health;
                    case STAT_UPTIME -> R.string.nowbar_stat_uptime;
                    default -> R.string.nowbar_stat_generic;
                };
        return ModuleStrings.getOrFallback(context, res, statName(bit));
    }

    static String controlName(android.content.Context context, int bit) {
        int res =
                switch (bit) {
                    case CONTROL_TORCH -> R.string.nowbar_short_torch;
                    case CONTROL_RINGER -> R.string.nowbar_controls_sound;
                    case CONTROL_AUTO_BRIGHTNESS -> R.string.nowbar_controls_auto_brightness;
                    case CONTROL_WIFI -> R.string.nowbar_control_wifi;
                    case CONTROL_DATA -> R.string.nowbar_control_data;
                    case CONTROL_BT -> R.string.nowbar_control_bluetooth;
                    case CONTROL_POWER_SAVER -> R.string.nowbar_control_power_saver;
                    case CONTROL_REFRESH_RATE -> R.string.nowbar_control_refresh_rate;
                    case CONTROL_TRIM_RAM -> R.string.nowbar_control_trim_ram;
                    default -> R.string.nowbar_controls_sound;
                };
        return ModuleStrings.getOrFallback(context, res, controlName(bit));
    }

    String checklistSummary(android.content.Context context) {
        int total = checklist.size();
        if (total == 0) {
            return ModuleStrings.getOrFallback(
                    context, R.string.nowbar_checklist_no_items, "No items yet");
        }
        int done = checklistDoneCount();
        if (done == total) {
            return ModuleStrings.getOrFallback(
                    context, R.string.nowbar_checklist_all_done, "All %1$d done", total);
        }
        String next = nextUncheckedText();
        if (next.isEmpty()) {
            return ModuleStrings.getOrFallback(
                    context, R.string.nowbar_checklist_progress_done, "%1$d/%2$d done", done, total);
        }
        return done + "/" + total + " \u00B7 " + next;
    }

    static DiyNowBarCard defaultForType(android.content.Context context, int type, long nowEpochMs) {
        DiyNowBarCard c = defaultForType(type, nowEpochMs);
        if (context == null) return c;
        switch (c.type) {
            case TYPE_TIMER -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_timer_countdown, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_event_timer, c.subtitle);
            }
            case TYPE_GOAL -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_water, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_daily_goal, c.subtitle);
                c.unit = ModuleStrings.getOrFallback(context, R.string.nowbar_default_unit_glasses, c.unit);
            }
            case TYPE_STATS -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_device_stats, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_live_telemetry, c.subtitle);
            }
            case TYPE_LAUNCHER -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_quick_actions, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_tap_expand, c.subtitle);
                if (c.shortcuts.size() >= 2) {
                    c.shortcuts.get(0).label = ModuleStrings.getOrFallback(context, R.string.nowbar_short_torch, "Torch");
                    c.shortcuts.get(1).label = ModuleStrings.getOrFallback(context, R.string.nowbar_short_studio, "Studio");
                }
            }
            case TYPE_CHECKLIST -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_todays_tasks, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_check_off, c.subtitle);
                if (c.checklist.size() >= 3) {
                    c.checklist.get(0).text = ModuleStrings.getOrFallback(context, R.string.nowbar_default_task_stretch, "Morning stretch");
                    c.checklist.get(1).text = ModuleStrings.getOrFallback(context, R.string.nowbar_default_task_water, "Drink water");
                    c.checklist.get(2).text = ModuleStrings.getOrFallback(context, R.string.nowbar_default_task_messages, "Reply to messages");
                }
            }
            case TYPE_CONTROLS -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_live_controls, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_brightness_volume, c.subtitle);
            }
            case TYPE_NOTIFICATIONS -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_notifications, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_notifications, c.subtitle);
            }
            default -> {
                c.title = ModuleStrings.getOrFallback(context, R.string.nowbar_default_title_custom, c.title);
                c.subtitle = ModuleStrings.getOrFallback(context, R.string.nowbar_default_subtitle_tap_expand, c.subtitle);
                c.body = ModuleStrings.getOrFallback(context, R.string.nowbar_default_body_custom, c.body);
            }
        }
        return c.sanitize();
    }

    static final class ShaderPreset {
        final String name;
        final int color1;
        final int color2;

        ShaderPreset(String name, int color1, int color2) {
            this.name = name;
            this.color1 = color1;
            this.color2 = color2;
        }
    }

    static final class CheckItem {
        String text;
        boolean done;

        CheckItem(String text, boolean done) {
            this.text = text == null ? "" : text;
            this.done = done;
        }

        CheckItem copy() {
            return new CheckItem(text, done);
        }
    }

    static final class ShortcutSlot {
        int action;
        String label;
        String target;

        ShortcutSlot(int action, String label, String target) {
            this.action = action;
            this.label = label == null ? "" : label;
            this.target = target == null ? "" : target;
        }

        ShortcutSlot copy() {
            return new ShortcutSlot(action, label, target);
        }
    }

    String id = "";
    boolean enabled = true;
    int type = TYPE_CUSTOM;
    String title = "My Now Bar";
    String subtitle = "";
    String body = "";

    int iconType = ICON_SYMBOL;
    String iconValue = "sparkles";
    int iconShape = SHAPE_SQUIRCLE;
    int accentColor = 0xFF3B82F6;

    int effect = EFFECT_RADIAL_GLOW;
    int effectColor1 = 0xFF4E8CFF;
    int effectColor2 = 0xFFA86BFF;

    boolean expandable = true;
    boolean hideOnLock = false;
    boolean bigChronometer = false;
    boolean ignoreBouncer = false;
    boolean fullscreenExpand = false;
    boolean liveExpandedView = true;
    boolean lockExpandedSwipe = false;
    String secondaryIcon = "";

    int quickAction = ACTION_AUTO;
    String quickActionTarget = "";
    int tapAction = ACTION_NONE;
    String tapActionTarget = "";

    // Custom optional progress & Goal tracker fields
    boolean showProgress = false;
    String progressLabel = "";
    int currentValue = 0;
    int targetValue = 10;
    int stepValue = 1;
    String unit = "";

    // Timer / Countdown / Stopwatch fields
    int timerMode = TIMER_COUNTDOWN;
    long timerCreatedAtMs = 0L;
    long timerTargetAtMs = 0L;
    boolean timerRunning = false;
    long timerStartedAtMs = 0L;
    long timerAccumulatedMs = 0L;

    // System stats fields
    int statsMask = STAT_BATTERY | STAT_RAM | STAT_STORAGE | STAT_NETWORK;
    int statsPrimary = STAT_BATTERY;
    String statsFormat = "";
    int statsRefreshSec = 3;

    // Live Controls fields
    int controlsMask = CONTROL_DEFAULT;

    // Live Notifications fields
    int notiFilterMode = NOTI_FILTER_ALL;
    final List<String> notiPackages = new ArrayList<>();
    boolean notiIncludeOngoing = true;
    boolean notiShowRemoteViews = true;
    boolean notiAutoHideEmpty = true;
    boolean notiHideLockscreenCards = false;
    boolean notiMaskSensitive = true;
    int notiMaxItems = NOTI_MAX_ITEMS_DEFAULT;
    int notiPillBadge = NOTI_PILL_BADGE_RIGHT;
    int notiPillMode = NOTI_PILL_LATEST;
    boolean notiGroupByApp = true;
    boolean notiPillMarquee = true;
    int notiIconMode = NOTI_ICON_CURRENT;

    // Checklist items & Quick launcher slots
    final List<CheckItem> checklist = new ArrayList<>();
    final List<ShortcutSlot> shortcuts = new ArrayList<>();

    static DiyNowBarCard defaultForType(int type, long nowEpochMs) {
        DiyNowBarCard c = new DiyNowBarCard();
        c.id = generateId();
        c.enabled = true;
        c.type = clamp(type, TYPE_CUSTOM, TYPE_NOTIFICATIONS);
        c.iconShape = SHAPE_SQUIRCLE;
        c.expandable = true;
        c.liveExpandedView = true;
        c.quickAction = ACTION_AUTO;
        switch (c.type) {
            case TYPE_TIMER -> {
                c.title = "Countdown";
                c.subtitle = "Event timer";
                c.iconValue = "clock";
                c.accentColor = 0xFF8B5CF6;
                c.effect = EFFECT_AI_PRESENCE;
                c.effectColor1 = 0xFF4E8CFF;
                c.effectColor2 = 0xFFA86BFF;
                c.timerMode = TIMER_COUNTDOWN;
                c.timerCreatedAtMs = nowEpochMs;
                c.timerTargetAtMs = nowEpochMs + 3_600_000L;
            }
            case TYPE_GOAL -> {
                c.title = "Water Intake";
                c.subtitle = "Daily goal";
                c.iconValue = "water";
                c.accentColor = 0xFF06B6D4;
                c.effect = EFFECT_RADIAL_GLOW;
                c.effectColor1 = 0xFF06B6D4;
                c.effectColor2 = 0xFF3B82F6;
                c.showProgress = true;
                c.currentValue = 3;
                c.targetValue = 8;
                c.stepValue = 1;
                c.unit = "glasses";
            }
            case TYPE_STATS -> {
                c.title = "Device Stats";
                c.subtitle = "Live telemetry";
                c.iconValue = "cpu";
                c.accentColor = 0xFF10B981;
                c.effect = EFFECT_OUTER_GLOW;
                c.effectColor1 = 0xFF2EE59D;
                c.effectColor2 = 0xFF4C8DFF;
                c.statsMask = STAT_BATTERY | STAT_RAM | STAT_STORAGE | STAT_NETWORK;
                c.statsPrimary = STAT_BATTERY;
            }
            case TYPE_LAUNCHER -> {
                c.title = "Quick Actions";
                c.subtitle = "Tap to expand";
                c.iconValue = "grid";
                c.accentColor = 0xFFF97316;
                c.effect = EFFECT_RADIAL_GLOW;
                c.effectColor1 = 0xFFFF6B4A;
                c.effectColor2 = 0xFFFFB84D;
                c.shortcuts.add(new ShortcutSlot(ACTION_FLASHLIGHT, "Torch", ""));
                c.shortcuts.add(new ShortcutSlot(ACTION_OPEN_EDITOR, "Studio", ""));
                c.shortcuts.add(new ShortcutSlot(ACTION_NONE, "", ""));
                c.shortcuts.add(new ShortcutSlot(ACTION_NONE, "", ""));
            }
            case TYPE_CHECKLIST -> {
                c.title = "Today's Tasks";
                c.subtitle = "Tap to check off";
                c.iconValue = "check";
                c.accentColor = 0xFFEC4899;
                c.effect = EFFECT_GRADIENT_FILL;
                c.effectColor1 = 0xFFEC4899;
                c.effectColor2 = 0xFF8B5CF6;
                c.checklist.add(new CheckItem("Morning stretch", true));
                c.checklist.add(new CheckItem("Drink water", false));
                c.checklist.add(new CheckItem("Reply to messages", false));
            }
            case TYPE_CONTROLS -> {
                c.title = "Live Controls";
                c.subtitle = "Brightness & Volume";
                c.iconValue = "sliders";
                c.accentColor = 0xFF06B6D4;
                c.effect = EFFECT_GUIDING_LIGHT;
                c.effectColor1 = 0xFF00E5FF;
                c.effectColor2 = 0xFF8B5CF6;
                c.ignoreBouncer = true;
                c.lockExpandedSwipe = true;
            }
            case TYPE_NOTIFICATIONS -> {
                c.title = "Notifications";
                c.subtitle = "Live inbox";
                c.iconValue = "bell";
                c.accentColor = 0xFF3B82F6;
                c.effect = EFFECT_RADIAL_GLOW;
                c.effectColor1 = 0xFF4E8CFF;
                c.effectColor2 = 0xFFA86BFF;
                c.notiFilterMode = NOTI_FILTER_ALL;
                c.notiIncludeOngoing = true;
                c.notiShowRemoteViews = true;
                c.notiAutoHideEmpty = true;
                c.notiHideLockscreenCards = false;
                c.notiMaskSensitive = true;
                c.notiMaxItems = NOTI_MAX_ITEMS_DEFAULT;
                c.notiPillBadge = NOTI_PILL_BADGE_RIGHT;
                c.notiPillMode = NOTI_PILL_LATEST;
                c.notiGroupByApp = true;
                c.notiPillMarquee = true;
                c.lockExpandedSwipe = true;
                c.quickAction = ACTION_NONE;
            }
            default -> {
                c.title = "My Now Bar";
                c.subtitle = "Tap to expand";
                c.body = "Customize this card with icons, progress bars, quick actions, and live AGSL shaders.";
                c.iconValue = "sparkles";
                c.accentColor = 0xFF3B82F6;
                c.effect = EFFECT_AI_PRESENCE;
                c.effectColor1 = 0xFF4E8CFF;
                c.effectColor2 = 0xFFA86BFF;
            }
        }
        return c.sanitize();
    }

    static String generateId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    DiyNowBarCard copy() {
        DiyNowBarCard c = new DiyNowBarCard();
        c.id = id;
        c.enabled = enabled;
        c.type = type;
        c.title = title;
        c.subtitle = subtitle;
        c.body = body;
        c.iconType = iconType;
        c.iconValue = iconValue;
        c.iconShape = iconShape;
        c.accentColor = accentColor;
        c.effect = effect;
        c.effectColor1 = effectColor1;
        c.effectColor2 = effectColor2;
        c.expandable = expandable;
        c.hideOnLock = hideOnLock;
        c.bigChronometer = bigChronometer;
        c.ignoreBouncer = ignoreBouncer;
        c.fullscreenExpand = fullscreenExpand;
        c.liveExpandedView = liveExpandedView;
        c.lockExpandedSwipe = lockExpandedSwipe;
        c.secondaryIcon = secondaryIcon;
        c.quickAction = quickAction;
        c.quickActionTarget = quickActionTarget;
        c.tapAction = tapAction;
        c.tapActionTarget = tapActionTarget;
        c.showProgress = showProgress;
        c.progressLabel = progressLabel;
        c.currentValue = currentValue;
        c.targetValue = targetValue;
        c.stepValue = stepValue;
        c.unit = unit;
        c.timerMode = timerMode;
        c.timerCreatedAtMs = timerCreatedAtMs;
        c.timerTargetAtMs = timerTargetAtMs;
        c.timerRunning = timerRunning;
        c.timerStartedAtMs = timerStartedAtMs;
        c.timerAccumulatedMs = timerAccumulatedMs;
        c.statsMask = statsMask;
        c.statsPrimary = statsPrimary;
        c.statsFormat = statsFormat;
        c.statsRefreshSec = statsRefreshSec;
        c.controlsMask = controlsMask;
        c.notiFilterMode = notiFilterMode;
        c.notiPackages.addAll(notiPackages);
        c.notiIncludeOngoing = notiIncludeOngoing;
        c.notiShowRemoteViews = notiShowRemoteViews;
        c.notiAutoHideEmpty = notiAutoHideEmpty;
        c.notiHideLockscreenCards = notiHideLockscreenCards;
        c.notiMaskSensitive = notiMaskSensitive;
        c.notiMaxItems = notiMaxItems;
        c.notiPillBadge = notiPillBadge;
        c.notiPillMode = notiPillMode;
        c.notiGroupByApp = notiGroupByApp;
        c.notiPillMarquee = notiPillMarquee;
        c.notiIconMode = notiIconMode;
        for (CheckItem item : checklist) c.checklist.add(item.copy());
        for (ShortcutSlot slot : shortcuts) c.shortcuts.add(slot.copy());
        return c;
    }

    DiyNowBarCard sanitize() {
        id = cleanId(id);
        if (id.isEmpty()) id = generateId();
        type = clamp(type, TYPE_CUSTOM, TYPE_NOTIFICATIONS);
        title = cleanText(title, 60);
        if (title.isEmpty()) title = TYPE_NAMES[type];
        subtitle = cleanText(subtitle, 80);
        body = cleanMultiline(body, 280);
        iconType = clamp(iconType, ICON_SYMBOL, ICON_PHOTO);
        iconValue = cleanText(iconValue, 120);
        if (iconType == ICON_SYMBOL && !isValidSymbol(iconValue)) iconValue = SYMBOL_KEYS[0];
        if (iconType == ICON_EMOJI && iconValue.isEmpty()) iconValue = "\u2728";
        iconShape = clamp(iconShape, SHAPE_CIRCLE, SHAPE_SQUIRCLE);
        accentColor = opaque(accentColor, 0xFF3B82F6);
        effect = clamp(effect, EFFECT_NONE, EFFECT_GUIDING_LIGHT);
        effectColor1 = opaque(effectColor1, accentColor);
        effectColor2 = opaque(effectColor2, 0xFFA86BFF);
        secondaryIcon = cleanText(secondaryIcon, 24);
        if (!secondaryIcon.isEmpty() && !isValidSymbol(secondaryIcon)) secondaryIcon = "";
        quickAction = clamp(quickAction, ACTION_NONE, ACTION_MAX);
        quickActionTarget = cleanText(quickActionTarget, 240);
        tapAction = clamp(tapAction, ACTION_NONE, ACTION_MAX);
        tapActionTarget = cleanText(tapActionTarget, 240);
        progressLabel = cleanText(progressLabel, 40);
        targetValue = clamp(targetValue, 1, 100_000);
        stepValue = clamp(stepValue, 1, 10_000);
        currentValue = clamp(currentValue, 0, targetValue * 10);
        unit = cleanText(unit, 20);
        timerMode = clamp(timerMode, TIMER_COUNTDOWN, TIMER_STOPWATCH);
        timerAccumulatedMs = Math.max(0L, timerAccumulatedMs);
        statsMask &= STAT_ALL;
        if (statsMask == 0) statsMask = STAT_BATTERY | STAT_RAM;
        if ((statsMask & statsPrimary) == 0) {
            statsPrimary = firstStatBit(statsMask);
        }
        statsFormat = cleanText(statsFormat, 80);
        statsRefreshSec = clamp(statsRefreshSec, 2, 30);
        controlsMask &= CONTROL_ALL;
        if (controlsMask == 0) controlsMask = CONTROL_DEFAULT;
        notiFilterMode = clamp(notiFilterMode, NOTI_FILTER_ALL, NOTI_FILTER_EXCLUDE);
        notiMaxItems = clamp(notiMaxItems, 3, 25);
        notiPillBadge = clamp(notiPillBadge, NOTI_PILL_BADGE_RIGHT, NOTI_PILL_BADGE_NONE);
        notiPillMode = clamp(notiPillMode, NOTI_PILL_LATEST, NOTI_PILL_SUMMARY);
        notiIconMode = clamp(notiIconMode, NOTI_ICON_CURRENT, NOTI_ICON_APP_MONOCHROME);
        List<String> cleanPkgs = new ArrayList<>();
        for (String rawPkg : notiPackages) {
            if (rawPkg == null) continue;
            String p = rawPkg.trim();
            if (!p.isEmpty() && !cleanPkgs.contains(p)) cleanPkgs.add(p);
        }
        notiPackages.clear();
        notiPackages.addAll(cleanPkgs);
        while (checklist.size() > MAX_CHECKLIST) checklist.remove(checklist.size() - 1);
        for (int i = checklist.size() - 1; i >= 0; i--) {
            CheckItem item = checklist.get(i);
            item.text = cleanText(item.text, 64);
            if (item.text.isEmpty()) checklist.remove(i);
        }
        while (shortcuts.size() > MAX_SHORTCUTS) shortcuts.remove(shortcuts.size() - 1);
        while (shortcuts.size() < MAX_SHORTCUTS) {
            shortcuts.add(new ShortcutSlot(ACTION_NONE, "", ""));
        }
        for (ShortcutSlot slot : shortcuts) {
            slot.action = clamp(slot.action, ACTION_NONE, ACTION_MAX);
            if (slot.action == ACTION_AUTO) slot.action = ACTION_NONE;
            slot.label = cleanText(slot.label, 24);
            slot.target = cleanText(slot.target, 240);
        }
        return this;
    }

    static boolean isRootAction(int action) {
        return action >= ACTION_ROOT_SHELL && action <= ACTION_MAX;
    }

    static boolean isRootStat(int bit) {
        return (bit & STAT_ROOT_ALL) != 0;
    }

    static boolean hasRootStats(int mask) {
        return (mask & STAT_ROOT_ALL) != 0;
    }

    static boolean isRootControl(int bit) {
        return (bit & CONTROL_ROOT_ALL) != 0;
    }

    String configSignature() {
        StringBuilder sb = new StringBuilder(128);
        sb.append(id).append('|').append(enabled ? 1 : 0).append('|').append(type)
                .append('|').append(title).append('|').append(subtitle).append('|').append(body)
                .append('|').append(iconType).append('|').append(iconValue).append('|').append(iconShape)
                .append('|').append(accentColor).append('|').append(effect).append('|').append(effectColor1)
                .append('|').append(effectColor2).append('|').append(expandable ? 1 : 0)
                .append('|').append(hideOnLock ? 1 : 0).append('|').append(bigChronometer ? 1 : 0)
                .append('|').append(ignoreBouncer ? 1 : 0).append('|').append(fullscreenExpand ? 1 : 0)
                .append('|').append(liveExpandedView ? 1 : 0).append('|').append(secondaryIcon)
                .append('|').append(quickAction).append('|').append(quickActionTarget)
                .append('|').append(tapAction).append('|').append(tapActionTarget)
                .append('|').append(showProgress ? 1 : 0).append('|').append(progressLabel)
                .append('|').append(currentValue).append('|').append(targetValue)
                .append('|').append(stepValue).append('|').append(unit)
                .append('|').append(timerMode).append('|').append(timerCreatedAtMs)
                .append('|').append(timerTargetAtMs).append('|').append(timerRunning ? 1 : 0)
                .append('|').append(timerStartedAtMs).append('|').append(timerAccumulatedMs)
                .append('|').append(statsMask).append('|').append(statsPrimary)
                .append('|').append(statsFormat).append('|').append(statsRefreshSec)
                .append('|').append(controlsMask)
                .append('|').append(notiFilterMode)
                .append('|').append(notiIncludeOngoing ? 1 : 0)
                .append('|').append(notiShowRemoteViews ? 1 : 0)
                .append('|').append(notiAutoHideEmpty ? 1 : 0)
                .append('|').append(notiHideLockscreenCards ? 1 : 0)
                .append('|').append(notiMaskSensitive ? 1 : 0)
                .append('|').append(notiMaxItems)
                .append('|').append(notiPillBadge)
                .append('|').append(notiPillMode)
                .append('|').append(notiGroupByApp ? 1 : 0)
                .append('|').append(notiPillMarquee ? 1 : 0)
                .append('|').append(notiIconMode)
                .append('|').append(lockExpandedSwipe ? 1 : 0);
        for (String pkg : notiPackages) {
            sb.append("|np:").append(pkg);
        }
        for (CheckItem item : checklist) {
            sb.append("|c:").append(item.done ? 1 : 0).append(':').append(item.text);
        }
        for (ShortcutSlot slot : shortcuts) {
            sb.append("|s:").append(slot.action).append(':').append(slot.label).append(':').append(slot.target);
        }
        return sb.toString();
    }

    String nowBarKey() {
        return KEY_PREFIX + id;
    }

    int stableNotiId() {
        return 9000 + Math.floorMod(id.hashCode(), 80000);
    }

    String notiKey() {
        return "0|" + PACKAGE_ID + "|" + stableNotiId() + "|" + id;
    }

    int goalPercent() {
        if (targetValue <= 0) return 0;
        return clamp((int) Math.round((currentValue * 100.0) / targetValue), 0, 100);
    }

    String goalSummary() {
        String base = currentValue + " / " + targetValue;
        if (!unit.isEmpty()) base = base + " " + unit;
        return base + " \u00B7 " + goalPercent() + "%";
    }

    int checklistDoneCount() {
        int done = 0;
        for (CheckItem item : checklist) if (item.done) done++;
        return done;
    }

    String checklistSummary() {
        int total = checklist.size();
        if (total == 0) return "No items yet";
        int done = checklistDoneCount();
        if (done == total) return "All " + total + " done";
        String next = nextUncheckedText();
        return done + "/" + total + (next.isEmpty() ? " done" : " \u00B7 " + next);
    }

    String nextUncheckedText() {
        for (CheckItem item : checklist) {
            if (!item.done && !item.text.isEmpty()) return item.text;
        }
        return "";
    }

    int activeShortcutCount() {
        int count = 0;
        for (ShortcutSlot slot : shortcuts) {
            if (slot.action != ACTION_NONE) count++;
        }
        return count;
    }

    long stopwatchElapsedMs(long nowEpochMs) {
        long elapsed = Math.max(0L, timerAccumulatedMs);
        if (timerRunning && timerStartedAtMs > 0L && nowEpochMs > timerStartedAtMs) {
            elapsed += (nowEpochMs - timerStartedAtMs);
        }
        return elapsed;
    }

    long countdownRemainingMs(long nowEpochMs) {
        return Math.max(0L, timerTargetAtMs - nowEpochMs);
    }

    int countdownProgress(long nowEpochMs) {
        long span = timerTargetAtMs - timerCreatedAtMs;
        if (span <= 0L) return timerTargetAtMs <= nowEpochMs ? 100 : 0;
        long done = nowEpochMs - timerCreatedAtMs;
        return clamp((int) Math.round((done * 100.0) / span), 0, 100);
    }

    /** Delay until the formatted readout changes. Zero means no tick is needed. */
    long timerTickDelay(long now) {
        if (type != TYPE_TIMER) return 0L;
        boolean stopwatch = timerMode == TIMER_STOPWATCH;
        if (stopwatch && !timerRunning) return 0L;
        long value = stopwatch ? stopwatchElapsedMs(now) : countdownRemainingMs(now);
        if (!stopwatch && value == 0L) return 0L;
        long unit = value >= 86_400_000L ? 60_000L : 1000L;
        return stopwatch ? unit - value % unit : Math.min(value, value % unit + 1L);
    }

    boolean useLiveChronometer(long nowEpochMs) {
        if (type != TYPE_TIMER) return false;
        if (timerMode == TIMER_STOPWATCH) return timerRunning;
        long remaining = countdownRemainingMs(nowEpochMs);
        return remaining > 0L && remaining < 86_400_000L;
    }

    boolean applyMutation(String action, int index, long nowEpochMs) {
        if (action == null) return false;
        switch (action) {
            case MUTATE_GOAL_INC -> {
                int next = clamp(currentValue + stepValue, 0, targetValue * 10);
                if (next == currentValue) return false;
                currentValue = next;
                return true;
            }
            case MUTATE_GOAL_DEC -> {
                int next = clamp(currentValue - stepValue, 0, targetValue * 10);
                if (next == currentValue) return false;
                currentValue = next;
                return true;
            }
            case MUTATE_GOAL_RESET -> {
                if (currentValue == 0) return false;
                currentValue = 0;
                return true;
            }
            case MUTATE_TIMER_TOGGLE -> {
                if (timerMode != TIMER_STOPWATCH) {
                    // For countdown, add +15 min if finished or reset start to now
                    if (timerTargetAtMs <= nowEpochMs) {
                        timerCreatedAtMs = nowEpochMs;
                        timerTargetAtMs = nowEpochMs + 15 * 60_000L;
                        return true;
                    }
                    return false;
                }
                if (timerRunning) {
                    timerAccumulatedMs = stopwatchElapsedMs(nowEpochMs);
                    timerRunning = false;
                    timerStartedAtMs = 0L;
                } else {
                    timerRunning = true;
                    timerStartedAtMs = nowEpochMs;
                }
                return true;
            }
            case MUTATE_TIMER_RESET -> {
                if (timerMode == TIMER_STOPWATCH) {
                    boolean changed = timerRunning || timerAccumulatedMs != 0L;
                    timerRunning = false;
                    timerStartedAtMs = 0L;
                    timerAccumulatedMs = 0L;
                    return changed;
                }
                long span = Math.max(60_000L, timerTargetAtMs - timerCreatedAtMs);
                timerCreatedAtMs = nowEpochMs;
                timerTargetAtMs = nowEpochMs + span;
                return true;
            }
            case MUTATE_CHECK_TOGGLE -> {
                if (index < 0 || index >= checklist.size()) return false;
                CheckItem item = checklist.get(index);
                item.done = !item.done;
                return true;
            }
            case MUTATE_CHECK_NEXT -> {
                for (CheckItem item : checklist) {
                    if (!item.done) {
                        item.done = true;
                        return true;
                    }
                }
                return false;
            }
            case MUTATE_CHECK_CLEAR -> {
                boolean removed = false;
                for (CheckItem item : checklist) {
                    if (item.done) {
                        item.done = false;
                        removed = true;
                    }
                }
                return removed;
            }
            default -> {
                return false;
            }
        }
    }

    static String formatDuration(long millis) {
        long totalSec = Math.max(0L, millis / 1000L);
        long days = totalSec / 86400L;
        long hours = (totalSec % 86400L) / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;
        if (days > 0) {
            return String.format(Locale.US, "%dd %dh %dm", days, hours, minutes);
        }
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    static String formatCountdownBadge(long remainingMs) {
        if (remainingMs <= 0L) return "Done";
        long totalMin = (remainingMs + 59_999L) / 60_000L;
        long days = totalMin / 1440L;
        long hours = (totalMin % 1440L) / 60L;
        long mins = totalMin % 60L;
        if (days > 0) return days + "d " + hours + "h left";
        if (hours > 0) return hours + "h " + mins + "m left";
        return Math.max(1L, mins) + "m left";
    }

    static String formatUptime(long uptimeMs) {
        long totalMin = Math.max(0L, uptimeMs / 60_000L);
        long days = totalMin / 1440L;
        long hours = (totalMin % 1440L) / 60L;
        long mins = totalMin % 60L;
        if (days > 0) return days + "d " + hours + "h";
        if (hours > 0) return hours + "h " + mins + "m";
        return mins + "m";
    }

    static String formatBytesGb(long bytes) {
        double gb = Math.max(0L, bytes) / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 100.0) return String.format(Locale.US, "%.0f GB", gb);
        return String.format(Locale.US, "%.1f GB", gb);
    }

    static int parseHexColor(String input, int fallback) {
        if (input == null) return fallback;
        String s = input.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 6) {
            try {
                return 0xFF000000 | Integer.parseInt(s, 16);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        if (s.length() == 8) {
            try {
                return (int) Long.parseLong(s, 16);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    static String formatHexColor(int color) {
        return String.format(Locale.US, "#%06X", color & 0xFFFFFF);
    }

    static boolean isDiyKey(String key) {
        return key != null && key.startsWith(KEY_PREFIX);
    }

    static boolean isValidSymbol(String key) {
        if (key == null) return false;
        for (String symbol : SYMBOL_KEYS) {
            if (symbol.equals(key)) return true;
        }
        return false;
    }

    private static final int[] STAT_ORDER = {
        STAT_BATTERY,
        STAT_CPU,
        STAT_GPU,
        STAT_SOC_TEMP,
        STAT_RAM,
        STAT_NET_SPEED,
        STAT_NETWORK,
        STAT_STORAGE,
        STAT_REFRESH_RATE,
        STAT_BAT_HEALTH,
        STAT_UPTIME
    };

    private static final int[] CONTROL_ORDER = {
        CONTROL_TORCH,
        CONTROL_RINGER,
        CONTROL_AUTO_BRIGHTNESS,
        CONTROL_WIFI,
        CONTROL_DATA,
        CONTROL_BT,
        CONTROL_POWER_SAVER,
        CONTROL_REFRESH_RATE,
        CONTROL_TRIM_RAM
    };

    static List<Integer> enabledStats(int mask) {
        return enabledStats(mask, true);
    }

    static List<Integer> enabledStats(int mask, boolean includeRoot) {
        List<Integer> out = new ArrayList<>();
        for (int bit : STAT_ORDER) {
            if ((mask & bit) != 0 && (includeRoot || !isRootStat(bit))) {
                out.add(bit);
            }
        }
        if (out.isEmpty()) out.add(STAT_BATTERY);
        return Collections.unmodifiableList(out);
    }

    static List<Integer> enabledControls(int mask, boolean includeRoot) {
        List<Integer> out = new ArrayList<>();
        for (int bit : CONTROL_ORDER) {
            if ((mask & bit) != 0 && (includeRoot || !isRootControl(bit))) {
                out.add(bit);
            }
        }
        if (out.isEmpty()) {
            out.add(CONTROL_TORCH);
            out.add(CONTROL_RINGER);
            out.add(CONTROL_AUTO_BRIGHTNESS);
        }
        return Collections.unmodifiableList(out);
    }

    static int gridRowCount(int itemCount, int columns) {
        if (itemCount <= 0 || columns <= 0) return 0;
        return (itemCount + columns - 1) / columns;
    }

    static int overflowHiddenCount(int itemCount, int columns, int maxVisibleRows) {
        if (itemCount <= 0 || columns <= 0 || maxVisibleRows <= 0) return 0;
        return Math.max(0, itemCount - columns * maxVisibleRows);
    }

    static boolean shouldIgnoreNotification(
            String pkg,
            int flags,
            boolean hasMediaSession,
            boolean hasSamsungOngoingStyle,
            boolean isSystemSilentOngoing) {
        if (pkg == null || pkg.isEmpty() || PACKAGE_ID.equals(pkg)) return true;
        if ((flags & 0x00000200) != 0) return true; // Notification.FLAG_GROUP_SUMMARY
        return hasMediaSession || hasSamsungOngoingStyle || isSystemSilentOngoing;
    }

    static boolean matchesNotificationFilter(
            String pkg,
            boolean ongoing,
            boolean hasProgress,
            boolean usesChronometer,
            int filterMode,
            List<String> packages,
            boolean includeOngoing) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (!includeOngoing && ongoing && !hasProgress && !usesChronometer) return false;
        if (filterMode == NOTI_FILTER_INCLUDE) {
            return packages != null && packages.contains(pkg);
        }
        if (filterMode == NOTI_FILTER_EXCLUDE) {
            return packages == null || !packages.contains(pkg);
        }
        return true;
    }

    static int notificationPriorityTier(
            boolean hasProgress, boolean usesChronometer, boolean ongoing) {
        if (hasProgress || usesChronometer) return 0;
        return ongoing ? 2 : 1;
    }

    static int compareNotifications(
            boolean hasProgressA,
            boolean chronoA,
            boolean ongoingA,
            long timeA,
            boolean hasProgressB,
            boolean chronoB,
            boolean ongoingB,
            long timeB) {
        int tierCmp =
                Integer.compare(
                        notificationPriorityTier(hasProgressA, chronoA, ongoingA),
                        notificationPriorityTier(hasProgressB, chronoB, ongoingB));
        if (tierCmp != 0) return tierCmp;
        return Long.compare(timeB, timeA);
    }

    static String formatRelativeAge(long postTimeMs, long nowMs) {
        long delta = Math.max(0L, nowMs - postTimeMs);
        if (delta < 60_000L) return "now";
        if (delta < 3_600_000L) return (delta / 60_000L) + "m";
        if (delta < 86_400_000L) return (delta / 3_600_000L) + "h";
        return (delta / 86_400_000L) + "d";
    }

    static String formatProgressPercent(int progress, int max, boolean indeterminate) {
        if (indeterminate) return "Live";
        if (max <= 0) return "";
        return clamp(Math.round(progress * 100f / max), 0, 100) + "%";
    }

    static int normalizeNotificationAccent(int rawColor, int fallbackAccent) {
        if (rawColor == 0) return opaque(fallbackAccent, 0xFF3B82F6);
        int r = (rawColor >> 16) & 0xFF;
        int g = (rawColor >> 8) & 0xFF;
        int b = rawColor & 0xFF;
        float luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
        int maxC = Math.max(r, Math.max(g, b));
        int minC = Math.min(r, Math.min(g, b));
        float sat = maxC == 0 ? 0f : (maxC - minC) / (float) maxC;
        if (luma < 0.22f || (sat < 0.14f && (luma < 0.30f || luma > 0.82f))) {
            return opaque(fallbackAccent, 0xFF3B82F6);
        }
        if (luma < 0.38f) {
            r = clamp(r + Math.round((255 - r) * 0.25f), 0, 255);
            g = clamp(g + Math.round((255 - g) * 0.25f), 0, 255);
            b = clamp(b + Math.round((255 - b) * 0.25f), 0, 255);
        }
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static boolean shouldShowNotificationFilterChips(
            int totalCount, int distinctApps, boolean hasActiveFilter) {
        return hasActiveFilter || distinctApps >= 3 || (distinctApps >= 2 && totalCount >= 4);
    }

    static String formatNotificationPillCountBadge(int totalCount) {
        if (totalCount <= 1) return "";
        if (totalCount >= 10) return "9+";
        return String.valueOf(totalCount);
    }

    static String statName(int bit) {
        return switch (bit) {
            case STAT_BATTERY -> "Battery";
            case STAT_RAM -> "Memory";
            case STAT_STORAGE -> "Storage";
            case STAT_NETWORK -> "Network";
            case STAT_NET_SPEED -> "Net Speed";
            case STAT_REFRESH_RATE -> "Display Hz";
            case STAT_CPU -> "CPU";
            case STAT_GPU -> "GPU";
            case STAT_SOC_TEMP -> "SoC Temp";
            case STAT_BAT_HEALTH -> "Bat Health";
            case STAT_UPTIME -> "Uptime";
            default -> "Stat";
        };
    }

    static String controlName(int bit) {
        return switch (bit) {
            case CONTROL_TORCH -> "Torch";
            case CONTROL_RINGER -> "Sound";
            case CONTROL_AUTO_BRIGHTNESS -> "Auto-Bright";
            case CONTROL_WIFI -> "Wi-Fi";
            case CONTROL_DATA -> "Data";
            case CONTROL_BT -> "Bluetooth";
            case CONTROL_POWER_SAVER -> "Saver";
            case CONTROL_REFRESH_RATE -> "Refresh Hz";
            case CONTROL_TRIM_RAM -> "Trim RAM";
            default -> "Control";
        };
    }

    static boolean templateUsesRootTokens(String template) {
        if (template == null || template.indexOf('{') < 0) return false;
        String lower = template.toLowerCase(Locale.US);
        for (String token : ROOT_STAT_TOKENS) {
            if (lower.contains(token)) return true;
        }
        return false;
    }

    static String formatNetSpeed(long bytesPerSec) {
        if (bytesPerSec < 0L) return "--";
        if (bytesPerSec < 1024L) return bytesPerSec + " B/s";
        double kb = bytesPerSec / 1024.0;
        if (kb < 10.0) return String.format(Locale.US, "%.1f KB/s", kb);
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB/s", kb);
        double mb = kb / 1024.0;
        if (mb < 100.0) return String.format(Locale.US, "%.1f MB/s", mb);
        return String.format(Locale.US, "%.0f MB/s", mb);
    }

    static String formatFreqMhz(int mhz) {
        if (mhz <= 0) return "--";
        if (mhz >= 1000) return String.format(Locale.US, "%.2f GHz", mhz / 1000.0);
        return mhz + " MHz";
    }

    /** Expands live telemetry placeholders in custom Stats pill/subtitle text. */
    static String formatStatsTemplate(
            String template,
            int batteryPct,
            float batteryTempC,
            float batteryWatts,
            long ramUsedBytes,
            long ramTotalBytes,
            long storageFreeBytes,
            long storageTotalBytes,
            String networkLabel,
            long uptimeMs) {
        return formatStatsTemplate(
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
                0L,
                0L,
                0f,
                -1,
                0,
                -1,
                0,
                0f,
                -1,
                -1);
    }

    /** Extended template formatter including network speed, refresh rate, and optional root metrics. */
    static String formatStatsTemplate(
            String template,
            int batteryPct,
            float batteryTempC,
            float batteryWatts,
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
            int batCycles) {
        if (template == null || template.isEmpty()) return "";
        if (template.indexOf('{') < 0) return template;
        int ramPct =
                ramTotalBytes > 0L
                        ? clamp((int) Math.round(ramUsedBytes * 100.0 / ramTotalBytes), 0, 100)
                        : 0;
        String bat = batteryPct + "%";
        String temp =
                batteryTempC > 0f
                        ? String.format(Locale.US, "%.1f\u00B0C", batteryTempC)
                        : "--\u00B0C";
        String watts = String.format(Locale.US, "%.1fW", Math.abs(batteryWatts));
        String ram = formatBytesGb(ramUsedBytes);
        String ramTotal = formatBytesGb(ramTotalBytes);
        String storage = formatBytesGb(storageFreeBytes);
        String storageTotal = formatBytesGb(storageTotalBytes);
        String net = networkLabel == null || networkLabel.isEmpty() ? "Offline" : networkLabel;
        String up = formatUptime(uptimeMs);
        String netDl = formatNetSpeed(rxBytesPerSec);
        String netUl = formatNetSpeed(txBytesPerSec);
        String netSpeed =
                formatNetSpeed(Math.max(0L, rxBytesPerSec) + Math.max(0L, txBytesPerSec));
        String hz = refreshHz > 0f ? Math.round(refreshHz) + "Hz" : "--Hz";
        String cpu = cpuPct >= 0 ? cpuPct + "%" : "--%";
        String cpuFreq = formatFreqMhz(cpuFreqMhz);
        String gpu =
                gpuPct >= 0
                        ? gpuPct + "%"
                        : (gpuFreqMhz > 0 ? gpuFreqMhz + "MHz" : "--%");
        String soc =
                socTempC > 0f
                        ? String.format(Locale.US, "%.1f\u00B0C", socTempC)
                        : "--\u00B0C";
        String health = batHealthPct > 0 ? batHealthPct + "%" : "--%";
        String cycles = batCycles >= 0 ? batCycles + "c" : "--";

        String out = replaceToken(template, "{bat_health}", health);
        out = replaceToken(out, "{bat}", bat);
        out = replaceToken(out, "{temp}", temp);
        out = replaceToken(out, "{watts}", watts);
        out = replaceToken(out, "{ram_pct}", ramPct + "%");
        out = replaceToken(out, "{ram_total}", ramTotal);
        out = replaceToken(out, "{ram}", ram);
        out = replaceToken(out, "{storage_total}", storageTotal);
        out = replaceToken(out, "{storage}", storage);
        out = replaceToken(out, "{net_speed}", netSpeed);
        out = replaceToken(out, "{net_dl}", netDl);
        out = replaceToken(out, "{net_ul}", netUl);
        out = replaceToken(out, "{net}", net);
        out = replaceToken(out, "{hz}", hz);
        out = replaceToken(out, "{uptime}", up);
        out = replaceToken(out, "{cpu_freq}", cpuFreq);
        out = replaceToken(out, "{cpu}", cpu);
        out = replaceToken(out, "{gpu}", gpu);
        out = replaceToken(out, "{soc_temp}", soc);
        out = replaceToken(out, "{cycles}", cycles);
        return out;
    }

    private static String replaceToken(String src, String token, String value) {
        String lowerSrc = src.toLowerCase(Locale.US);
        int idx = lowerSrc.indexOf(token);
        if (idx < 0) return src;
        StringBuilder sb = new StringBuilder(src.length() + 16);
        int pos = 0;
        int len = token.length();
        while (idx >= 0) {
            sb.append(src, pos, idx).append(value);
            pos = idx + len;
            idx = lowerSrc.indexOf(token, pos);
        }
        sb.append(src, pos, src.length());
        return sb.toString();
    }

    private static int firstStatBit(int mask) {
        for (int bit : STAT_ORDER) {
            if ((mask & bit) != 0) return bit;
        }
        return STAT_BATTERY;
    }

    private static int opaque(int color, int fallback) {
        if (color == 0) return fallback;
        return 0xFF000000 | (color & 0xFFFFFF);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String cleanId(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < 24; i++) {
            char ch = raw.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-') {
                out.append(ch);
            } else if (ch >= 'A' && ch <= 'Z') {
                out.append((char) (ch + 32));
            }
        }
        return out.toString();
    }

    private static String cleanText(String raw, int limit) {
        if (raw == null) return "";
        String clean = raw.replace('\u0000', ' ').replace('\r', ' ').replace('\n', ' ').trim();
        return clean.codePointCount(0, clean.length()) <= limit
                ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, limit));
    }

    private static String cleanMultiline(String raw, int limit) {
        if (raw == null) return "";
        String clean = raw.replace('\u0000', ' ').replace("\r\n", "\n").replace('\r', '\n').trim();
        return clean.codePointCount(0, clean.length()) <= limit
                ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, limit));
    }
}
