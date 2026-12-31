package dev.denver.dressroomadvanced;

import java.util.List;

public final class DiyNowBarLogicTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void verifyDefaultsAndSanitize() {
        long now = 1_700_000_000_000L;
        for (int t = DiyNowBarCard.TYPE_CUSTOM; t <= DiyNowBarCard.TYPE_NOTIFICATIONS; t++) {
            DiyNowBarCard c = DiyNowBarCard.defaultForType(t, now);
            check(!c.id.isEmpty(), "Card id must be generated for type " + t);
            check(c.enabled, "New card should default to enabled");
            check(c.type == t, "Card type must match requested type");
            check(!c.title.isEmpty(), "Card title must be non-empty");
            check(c.shortcuts.size() == DiyNowBarCard.MAX_SHORTCUTS, "Shortcuts must pad to 4");
            check(DiyNowBarCard.isDiyKey(c.nowBarKey()), "nowBarKey must carry DIY prefix");
            check(c.notiKey().startsWith("0|" + DiyNowBarCard.PACKAGE_ID + "|"), "notiKey format");
        }

        DiyNowBarCard dirty = new DiyNowBarCard();
        dirty.id = "A!B@C#123";
        dirty.type = 99;
        dirty.title = "   ";
        dirty.iconType = DiyNowBarCard.ICON_SYMBOL;
        dirty.iconValue = "does_not_exist";
        dirty.secondaryIcon = "invalid_sym";
        dirty.accentColor = 0;
        dirty.effect = -5;
        dirty.targetValue = -10;
        dirty.stepValue = 0;
        dirty.currentValue = 999999;
        dirty.statsMask = 0;
        dirty.statsPrimary = DiyNowBarCard.STAT_UPTIME;
        for (int i = 0; i < 10; i++) {
            dirty.checklist.add(new DiyNowBarCard.CheckItem(i == 0 ? "   " : "Item " + i, false));
        }
        dirty.sanitize();
        check("abc123".equals(dirty.id), "ID must be lowercased and stripped: " + dirty.id);
        check(dirty.type == DiyNowBarCard.TYPE_NOTIFICATIONS, "Type must clamp to max");
        check("Notifications".equals(dirty.title), "Blank title falls back to type name");
        check("sparkles".equals(dirty.iconValue), "Invalid symbol falls back to sparkles");
        check("".equals(dirty.secondaryIcon), "Invalid secondaryIcon clears to empty");
        check(dirty.accentColor == 0xFF3B82F6, "Zero accent falls back to blue");
        check(dirty.effect == DiyNowBarCard.EFFECT_NONE, "Negative effect clamps to NONE");
        dirty.effect = 99;
        dirty.secondaryIcon = "bolt";
        dirty.sanitize();
        check(dirty.effect == DiyNowBarCard.EFFECT_GUIDING_LIGHT, "High effect clamps to GUIDING_LIGHT");
        check("bolt".equals(dirty.secondaryIcon), "Valid secondaryIcon preserved");
        check(dirty.targetValue == 1, "Target clamps to >= 1");
        check(dirty.stepValue == 1, "Step clamps to >= 1");
        check(dirty.currentValue == 10, "Current clamps to target * 10");
        check(dirty.statsMask == (DiyNowBarCard.STAT_BATTERY | DiyNowBarCard.STAT_RAM), "Empty stats mask fallback");
        check(dirty.statsPrimary == DiyNowBarCard.STAT_BATTERY, "Primary falls back to enabled bit");
        check(dirty.checklist.size() == DiyNowBarCard.MAX_CHECKLIST - 1, "Blank item removed and clamped");
    }

    private static void verifyGoalMutations() {
        DiyNowBarCard goal = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_GOAL, 1000L);
        goal.currentValue = 2;
        goal.targetValue = 8;
        goal.stepValue = 2;
        goal.unit = "cups";
        check(goal.goalPercent() == 25, "2/8 should be 25%");
        check("2 / 8 cups \u00B7 25%".equals(goal.goalSummary()), "Summary mismatch: " + goal.goalSummary());

        check(goal.applyMutation(DiyNowBarCard.MUTATE_GOAL_INC, -1, 2000L), "INC should mutate");
        check(goal.currentValue == 4 && goal.goalPercent() == 50, "4/8 should be 50%");

        check(goal.applyMutation(DiyNowBarCard.MUTATE_GOAL_DEC, -1, 2000L), "DEC should mutate");
        check(goal.currentValue == 2, "DEC should subtract step");

        check(goal.applyMutation(DiyNowBarCard.MUTATE_GOAL_RESET, -1, 2000L), "RESET should mutate");
        check(goal.currentValue == 0, "RESET must zero current");
        check(!goal.applyMutation(DiyNowBarCard.MUTATE_GOAL_RESET, -1, 2000L), "Second RESET no-op");
        check(!goal.applyMutation(DiyNowBarCard.MUTATE_GOAL_DEC, -1, 2000L), "DEC at 0 no-op");
    }

    private static void verifyTimerMutations() {
        long t0 = 1_700_000_000_000L;
        DiyNowBarCard cd = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_TIMER, t0);
        check(cd.timerMode == DiyNowBarCard.TIMER_COUNTDOWN, "Default timer mode is countdown");
        check(cd.useLiveChronometer(t0), "1h countdown uses live chronometer");
        check(cd.countdownProgress(t0 + 1_800_000L) == 50, "Halfway countdown progress is 50%");
        check(!cd.useLiveChronometer(t0 + 3_600_001L), "Finished countdown stops live chronometer");

        check(cd.timerTickDelay(t0 + 3_599_600L) == 400L, "Refresh at completion");
        check(cd.timerTickDelay(t0 + 3_600_000L) == 0L, "Completed timer sleeps");
        // Multi-day countdown disables live chronometer (>24h)
        cd.timerTargetAtMs = t0 + 3 * 86_400_000L;
        check(!cd.useLiveChronometer(t0), "3-day countdown must not use 24h chronometer");

        check(cd.timerTickDelay(t0 + 1L) == 60_000L, "Multi-day readout ticks by minute");
        // Finished countdown toggle adds +15m
        cd.timerTargetAtMs = t0 - 1000L;
        check(cd.applyMutation(DiyNowBarCard.MUTATE_TIMER_TOGGLE, -1, t0), "Finished countdown toggle extends");
        check(cd.countdownRemainingMs(t0) == 15 * 60_000L, "Extended by 15 minutes");

        // Stopwatch lifecycle
        DiyNowBarCard sw = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_TIMER, t0);
        sw.timerMode = DiyNowBarCard.TIMER_STOPWATCH;
        check(sw.timerTickDelay(t0) == 0L, "Paused stopwatch sleeps");
        check(!sw.useLiveChronometer(t0), "Paused stopwatch not live");
        check(sw.applyMutation(DiyNowBarCard.MUTATE_TIMER_TOGGLE, -1, t0), "Start stopwatch");
        check(sw.timerRunning && sw.useLiveChronometer(t0), "Running stopwatch is live");
        check(sw.stopwatchElapsedMs(t0 + 5000L) == 5000L, "Elapsed 5s while running");
        check(sw.applyMutation(DiyNowBarCard.MUTATE_TIMER_TOGGLE, -1, t0 + 5000L), "Pause stopwatch");
        check(!sw.timerRunning && sw.stopwatchElapsedMs(t0 + 99_000L) == 5000L, "Frozen at 5s while paused");
        check(sw.applyMutation(DiyNowBarCard.MUTATE_TIMER_RESET, -1, t0 + 100_000L), "Reset stopwatch");
        check(sw.stopwatchElapsedMs(t0 + 100_000L) == 0L, "Zero after reset");
    }

    private static void verifyChecklistMutations() {
        DiyNowBarCard cl = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CHECKLIST, 1000L);
        check(cl.checklist.size() == 3, "Default checklist has 3 items");
        check(cl.checklistDoneCount() == 1, "1 done initially");
        check("Drink water".equals(cl.nextUncheckedText()), "Next unchecked matches");

        check(!cl.applyMutation(DiyNowBarCard.MUTATE_CHECK_TOGGLE, 99, 1000L), "Out-of-bounds ignored");
        check(cl.applyMutation(DiyNowBarCard.MUTATE_CHECK_NEXT, -1, 1000L), "Check next marks second");
        check(cl.checklistDoneCount() == 2, "2 done after check next");
        check(cl.applyMutation(DiyNowBarCard.MUTATE_CHECK_TOGGLE, 2, 1000L), "Toggle last item");
        check("All 3 done".equals(cl.checklistSummary()), "All done summary: " + cl.checklistSummary());
        check(!cl.applyMutation(DiyNowBarCard.MUTATE_CHECK_NEXT, -1, 1000L), "Check next no-op when all done");
        check(cl.applyMutation(DiyNowBarCard.MUTATE_CHECK_CLEAR, -1, 1000L), "Clear unchecks all");
        check(cl.checklistDoneCount() == 0, "Zero done after clear");
    }

    private static void verifyFormattersAndCopy() {
        check("05:09".equals(DiyNowBarCard.formatDuration(309_000L)), "mm:ss format");
        check("2:05:09".equals(DiyNowBarCard.formatDuration(7_509_000L)), "h:mm:ss format");
        check("2d 3h 4m".equals(DiyNowBarCard.formatDuration(2 * 86_400_000L + 3 * 3_600_000L + 4 * 60_000L)), "d h m format");
        check("Done".equals(DiyNowBarCard.formatCountdownBadge(0L)), "Zero countdown badge");
        check("1d 2h left".equals(DiyNowBarCard.formatCountdownBadge(26 * 3_600_000L)), "Day badge");
        check("3h 15m".equals(DiyNowBarCard.formatUptime(195 * 60_000L)), "Uptime format");
        check("4.0 GB".equals(DiyNowBarCard.formatBytesGb(4L * 1024 * 1024 * 1024)), "GB format");
        check(DiyNowBarCard.parseHexColor("#3b82f6", 0) == 0xFF3B82F6, "Hex 6-digit parse");
        check(DiyNowBarCard.parseHexColor("bad", 0xFF112233) == 0xFF112233, "Hex fallback");
        check("#3B82F6".equals(DiyNowBarCard.formatHexColor(0xFF3B82F6)), "Hex format");
        check(
                List.of(DiyNowBarCard.STAT_BATTERY, DiyNowBarCard.STAT_NETWORK)
                        .equals(
                                DiyNowBarCard.enabledStats(
                                        DiyNowBarCard.STAT_BATTERY | DiyNowBarCard.STAT_NETWORK)),
                "Enabled stats order");

        DiyNowBarCard original = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CHECKLIST, 1000L);
        DiyNowBarCard clone = original.copy();
        clone.checklist.get(0).text = "Mutated";
        check(!"Mutated".equals(original.checklist.get(0).text), "Deep copy must isolate checklist");

        String formatted =
                DiyNowBarCard.formatStatsTemplate(
                        "S26 \u00B7 {bat} {TEMP} {watts} {ram}/{ram_pct} {storage} {net} {uptime}",
                        87,
                        31.5f,
                        -14.2f,
                        6L * 1024 * 1024 * 1024,
                        12L * 1024 * 1024 * 1024,
                        140L * 1024 * 1024 * 1024,
                        256L * 1024 * 1024 * 1024,
                        "Wi-Fi",
                        95 * 60_000L);
        check(
                "S26 \u00B7 87% 31.5\u00B0C 14.2W 6.0 GB/50% 140 GB Wi-Fi 1h 35m".equals(formatted),
                "Stats template mismatch: " + formatted);
        check(
                "Plain telemetry".equals(
                        DiyNowBarCard.formatStatsTemplate(
                                "Plain telemetry", 50, 0f, 0f, 0, 0, 0, 0, "Offline", 0)),
                "Plain text template unchanged");
    }

    private static void verifyStackOrder() {
        DiyNowBarStackOrder.LiveEntry diy =
                DiyNowBarStackOrder.classifyItem(
                        "0|dev.denver.dressroomadvanced|9001|abc123",
                        "dressroom_diy_abc123",
                        "dev.denver.dressroomadvanced",
                        0,
                        false,
                        "My Card",
                        "Hello",
                        "",
                        "",
                        "",
                        "",
                        0xFF3B82F6);
        check("diy:abc123".equals(diy.slotId), "DIY slot classification: " + diy.slotId);
        check(DiyNowBarStackOrder.KIND_DIY.equals(diy.kind), "DIY kind");

        DiyNowBarStackOrder.LiveEntry media =
                DiyNowBarStackOrder.classifyItem(
                        "0|servicebox_music|1|",
                        "media_key",
                        "com.spotify.music",
                        DiyNowBarStackOrder.STYLE_MEDIA,
                        false,
                        "",
                        "",
                        "Starboy",
                        "The Weeknd",
                        "Spotify",
                        "com.spotify.music",
                        0);
        check(DiyNowBarStackOrder.SLOT_MEDIA.equals(media.slotId), "Media slot");
        check("Starboy \u00B7 The Weeknd".equals(media.subtitle), "Media subtitle: " + media.subtitle);

        DiyNowBarStackOrder.LiveEntry dnd =
                DiyNowBarStackOrder.classifyItem(
                        "0|android|1|noti_DoNotDisturb",
                        "dnd_key",
                        "android",
                        0,
                        false,
                        "Do Not Disturb",
                        "On",
                        "",
                        "",
                        "",
                        "",
                        0);
        check(DiyNowBarStackOrder.SLOT_DND.equals(dnd.slotId), "DND slot: " + dnd.slotId);

        DiyNowBarStackOrder.LiveEntry mode =
                DiyNowBarStackOrder.classifyItem(
                        "",
                        "mode_sleep",
                        "com.samsung.android.app.routines",
                        DiyNowBarStackOrder.STYLE_MODE,
                        false,
                        "Sleep",
                        "",
                        "",
                        "",
                        "",
                        "",
                        0);
        check(DiyNowBarStackOrder.SLOT_MODE.equals(mode.slotId), "Mode slot");

        DiyNowBarStackOrder.LiveEntry charging =
                DiyNowBarStackOrder.classifyItem(
                        "",
                        "charging",
                        "com.android.systemui",
                        DiyNowBarStackOrder.STYLE_CHARGING_VI,
                        false,
                        "85%",
                        "",
                        "",
                        "",
                        "",
                        "",
                        0);
        check(DiyNowBarStackOrder.SLOT_CHARGING.equals(charging.slotId), "Charging slot");

        DiyNowBarStackOrder.LiveEntry uber =
                DiyNowBarStackOrder.classifyItem(
                        "0|com.ubercab|7|",
                        "uber_trip",
                        "com.ubercab",
                        0,
                        false,
                        "Arriving in 3 min",
                        "Toyota Prius",
                        "",
                        "",
                        "",
                        "",
                        0);
        check("pkg:com.ubercab".equals(uber.slotId), "3P app slot: " + uber.slotId);

        // Stable priority sorting
        List<String> current =
                List.of("sys:dnd", "pkg:com.ubercab", "sys:media", "diy:abc123", "pkg:com.unknown");
        List<String> preferred = List.of("diy:abc123", "sys:media", "sys:dnd");
        int[] perm = DiyNowBarStackOrder.sortIndices(current, preferred);
        check(!DiyNowBarStackOrder.isIdentityOrder(perm), "Non-identity sort expected");
        check(perm[0] == 3 && perm[1] == 2 && perm[2] == 0, "Preferred slots ordered first");
        check(perm[3] == 1 && perm[4] == 4, "Unranked slots preserve relative order");

        // Order-independent multiset signature ignores manual swipes
        String sigA = DiyNowBarStackOrder.multisetSignature(List.of("diy:a", "sys:media", "sys:dnd"));
        String sigB = DiyNowBarStackOrder.multisetSignature(List.of("sys:media", "sys:dnd", "diy:a"));
        String sigC = DiyNowBarStackOrder.multisetSignature(List.of("diy:a", "sys:media"));
        check(sigA.equals(sigB), "Swiped stack keeps identical multiset signature");
        check(!sigA.equals(sigC), "Removed card changes multiset signature");

        // Display list merges live cards, enabled DIY cards, and built-in cards cleanly
        DiyNowBarCard c1 = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CUSTOM, 1000L);
        c1.id = "abc123";
        c1.title = "S26 Ultra";
        DiyNowBarStackOrder.Config cfg = new DiyNowBarStackOrder.Config();
        cfg.enabled = true;
        cfg.order.add(DiyNowBarStackOrder.SLOT_DND);
        cfg.order.add("diy:abc123");
        List<DiyNowBarStackOrder.LiveEntry> display =
                DiyNowBarStackOrder.buildDisplayList(cfg, List.of(media, dnd, uber), List.of(c1));
        check(DiyNowBarStackOrder.SLOT_DND.equals(display.get(0).slotId) && display.get(0).live, "DND first & live");
        check("diy:abc123".equals(display.get(1).slotId) && "S26 Ultra".equals(display.get(1).label), "DIY second");
        check(
                display.stream().anyMatch(e -> "pkg:com.ubercab".equals(e.slotId) && e.live),
                "Live 3P app included in display list");
        check(
                display.stream().anyMatch(e -> DiyNowBarStackOrder.SLOT_MEDIA.equals(e.slotId) && e.live),
                "Live media included in display list");

        // Scrapped Native Battery & Contact Info stack classification
        DiyNowBarStackOrder.LiveEntry nativeBat =
                DiyNowBarStackOrder.classifyItem(
                        "",
                        DiyNowBarLabs.KEY_NATIVE_BATTERY,
                        "com.samsung.android.app.aodservice",
                        DiyNowBarStackOrder.STYLE_BATTERY,
                        false,
                        "battery_plugged_in",
                        "88%",
                        "",
                        "",
                        "",
                        "",
                        0);
        check(
                DiyNowBarStackOrder.SLOT_NATIVE_BATTERY.equals(nativeBat.slotId),
                "Native Battery slot: " + nativeBat.slotId);

        DiyNowBarStackOrder.LiveEntry contact =
                DiyNowBarStackOrder.classifyItem(
                        "",
                        DiyNowBarLabs.KEY_NATIVE_CONTACT,
                        "com.samsung.android.app.aodservice",
                        DiyNowBarStackOrder.STYLE_CONTACT_INFO,
                        false,
                        "Contact Info",
                        "Owner",
                        "",
                        "",
                        "",
                        "",
                        0);
        check(
                DiyNowBarStackOrder.SLOT_CONTACT_INFO.equals(contact.slotId),
                "Native Contact Info slot: " + contact.slotId);
    }

    private static void verifyLabsAndExtraFlags() {
        DiyNowBarLabs labs = new DiyNowBarLabs();
        check(!labs.nativeBatteryCard && !labs.nativeContactCard, "Labs cards default off");
        check(labs.longPressOpensStudio, "Long-press Studio defaults on");
        labs.nativeBatteryCard = true;
        labs.unlockGoogleCommute = true;
        labs.globalCardShader = 999; // invalid
        labs.globalColor1 = 0;
        labs.sanitize();
        check(labs.globalCardShader == DiyNowBarCard.EFFECT_NONE, "Invalid global shader resets to NONE");
        check(labs.globalColor1 == 0xFF4E8CFF, "Zero global color falls back to Galaxy blue");

        labs.globalCardShader = DiyNowBarCard.EFFECT_AI_MESH_WARP;
        labs.sanitize();
        check(labs.globalCardShader == DiyNowBarCard.EFFECT_AI_MESH_WARP, "Valid global shader kept");
        check(
                "AI Border Travel".equals(DiyNowBarLabs.globalShaderLabel(labs.globalCardShader)),
                "Global shader label");

        DiyNowBarLabs copy = labs.copy();
        check(labs.sameContent(copy), "Copy matches original");
        copy.unlockGoogleFinance = true;
        check(!labs.sameContent(copy), "Content diff detected");
        labs.unlockGoogleSports = true;
        labs.unlockNaverSports = true;
        labs.geminiCommuteRecap = true;
        labs.budsInMusicCard = true;
        DiyNowBarLabs sportsCopy = labs.copy();
        check(
                sportsCopy.unlockGoogleSports
                        && sportsCopy.unlockNaverSports
                        && sportsCopy.geminiCommuteRecap
                        && sportsCopy.budsInMusicCard
                        && labs.sameContent(sportsCopy),
                "Sports, Gemini recap, and Buds Labs flags preserved on copy");
        sportsCopy.unlockNaverSports = false;
        check(!labs.sameContent(sportsCopy), "Naver Sports diff detected");
        sportsCopy.unlockNaverSports = true;
        sportsCopy.unlockGoogleSports = false;
        check(!labs.sameContent(sportsCopy), "Google Sports diff detected");
        DiyNowBarLabs roundTripped = DiyNowBarStore.labsFromJson(DiyNowBarStore.labsToJson(labs));
        check(labs.sameContent(roundTripped), "Labs JSON round-trip preserves all switches");
        check(DiyNowBarLabs.isNativeLabKey(DiyNowBarLabs.KEY_NATIVE_BATTERY), "Native battery lab key");
        check(DiyNowBarLabs.isNativeLabKey(DiyNowBarLabs.KEY_NATIVE_CONTACT), "Native contact lab key");
        check(!DiyNowBarLabs.isNativeLabKey("dressroom_diy_123"), "DIY key is not a native lab key");

        DiyNowBarCard card = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_TIMER, 1000L);
        card.bigChronometer = true;
        card.ignoreBouncer = true;
        card.fullscreenExpand = true;
        card.liveExpandedView = false;
        card.secondaryIcon = "flame";
        DiyNowBarCard clone = card.copy();
        check(
                clone.bigChronometer
                        && clone.ignoreBouncer
                        && clone.fullscreenExpand
                        && !clone.liveExpandedView
                        && "flame".equals(clone.secondaryIcon),
                "All new extra flags preserved on copy");
    }

    public static void main(String[] args) {
        verifyDefaultsAndSanitize();
        verifyGoalMutations();
        verifyTimerMutations();
        verifyChecklistMutations();
        verifyFormattersAndCopy();
        verifyStackOrder();
        verifyLabsAndExtraFlags();
        verifyMaskedDisplayName();
        verifyUncappedCardsAndExtendedTelemetry();
        verifyRootParsersAndActions();
        verifyNotificationCardLogic();
        System.out.println("DiyNowBar logic tests: " + checks + " checks passed");
    }

    private static void verifyUncappedCardsAndExtendedTelemetry() {
        List<DiyNowBarCard> many = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            DiyNowBarCard c = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CUSTOM, 1000L + i);
            c.id = "card_" + i;
            c.title = "Card " + i;
            many.add(c);
        }
        List<DiyNowBarCard> parsed = DiyNowBarStore.fromJson(DiyNowBarStore.toJson(many));
        check(parsed.size() == 20, "Uncapped store must preserve all 20 cards: " + parsed.size());
        check("Card 19".equals(parsed.get(19).title), "20th card title preserved");

        DiyNowBarStackOrder.Config orderCfg = new DiyNowBarStackOrder.Config();
        for (int i = 0; i < 45; i++) orderCfg.order.add("diy:card_" + i);
        orderCfg.sanitize();
        check(orderCfg.order.size() == 45, "Stack order must preserve >32 slots");

        check(DiyNowBarCard.isRootStat(DiyNowBarCard.STAT_CPU), "CPU is root stat");
        check(DiyNowBarCard.isRootStat(DiyNowBarCard.STAT_GPU), "GPU is root stat");
        check(DiyNowBarCard.isRootStat(DiyNowBarCard.STAT_SOC_TEMP), "SoC temp is root stat");
        check(DiyNowBarCard.isRootStat(DiyNowBarCard.STAT_BAT_HEALTH), "Bat health is root stat");
        check(!DiyNowBarCard.isRootStat(DiyNowBarCard.STAT_NET_SPEED), "Net speed is non-root");
        check(!DiyNowBarCard.isRootStat(DiyNowBarCard.STAT_REFRESH_RATE), "Refresh rate is non-root");

        int allMask = DiyNowBarCard.STAT_ALL;
        List<Integer> filteredNoRoot = DiyNowBarCard.enabledStats(allMask, false);
        for (int bit : filteredNoRoot) {
            check(!DiyNowBarCard.isRootStat(bit), "Non-root filter excluded root bit " + bit);
        }
        check(
                DiyNowBarCard.enabledStats(DiyNowBarCard.STAT_ROOT_ALL, false)
                        .equals(List.of(DiyNowBarCard.STAT_BATTERY)),
                "Root-only mask falls back to Battery when root off");

        check(DiyNowBarCard.templateUsesRootTokens("CPU {cpu} @ {cpu_freq}"), "Detects root token");
        check(!DiyNowBarCard.templateUsesRootTokens("{net_speed} {hz}"), "Non-root tokens return false");
        check("512 B/s".equals(DiyNowBarCard.formatNetSpeed(512L)), "Net speed B/s");
        check("4.5 KB/s".equals(DiyNowBarCard.formatNetSpeed(4608L)), "Net speed KB/s");
        check("2.5 MB/s".equals(DiyNowBarCard.formatNetSpeed(2621440L)), "Net speed MB/s");
        check("2.40 GHz".equals(DiyNowBarCard.formatFreqMhz(2400)), "Freq GHz");
        check("680 MHz".equals(DiyNowBarCard.formatFreqMhz(680)), "Freq MHz");

        String ext =
                DiyNowBarCard.formatStatsTemplate(
                        "{net_dl} {net_ul} {hz} {cpu}/{cpu_freq} {gpu} {soc_temp} {bat_health} {cycles}",
                        80,
                        30.0f,
                        0f,
                        4L * 1024 * 1024 * 1024,
                        8L * 1024 * 1024 * 1024,
                        50L * 1024 * 1024 * 1024,
                        128L * 1024 * 1024 * 1024,
                        "Wi-Fi",
                        60_000L,
                        1024L * 1024L,
                        2048L,
                        120f,
                        34,
                        2850,
                        42,
                        650,
                        41.5f,
                        97,
                        123);
        check(
                "1.0 MB/s 2.0 KB/s 120Hz 34%/2.85 GHz 42% 41.5\u00B0C 97% 123c".equals(ext),
                "Extended stats template mismatch: " + ext);

        DiyNowBarCard ctrlCard = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CONTROLS, 1000L);
        ctrlCard.controlsMask = DiyNowBarCard.CONTROL_ALL;
        ctrlCard.statsRefreshSec = 1;
        ctrlCard.sanitize();
        check(ctrlCard.statsRefreshSec == 2, "Refresh clamps to >= 2s");
        ctrlCard.statsRefreshSec = 99;
        ctrlCard.sanitize();
        check(ctrlCard.statsRefreshSec == 30, "Refresh clamps to <= 30s");
        check(
                DiyNowBarCard.enabledControls(DiyNowBarCard.CONTROL_ALL, false)
                        .equals(
                                List.of(
                                        DiyNowBarCard.CONTROL_TORCH,
                                        DiyNowBarCard.CONTROL_RINGER,
                                        DiyNowBarCard.CONTROL_AUTO_BRIGHTNESS)),
                "Controls filter excludes root pills when root off");
        check(
                DiyNowBarCard.enabledControls(DiyNowBarCard.CONTROL_ALL, true).size() == 9,
                "Controls list includes all 9 toggles when root active");
        check(
                DiyNowBarCard.enabledStats(DiyNowBarCard.STAT_ALL, true).size() == 11,
                "Stats list includes all 11 metrics when root active");
        check(DiyNowBarCard.gridRowCount(0, 2) == 0, "gridRowCount 0 items");
        check(DiyNowBarCard.gridRowCount(6, 2) == 3, "gridRowCount 6 items 2 cols");
        check(DiyNowBarCard.gridRowCount(11, 2) == 6, "gridRowCount 11 items 2 cols");
        check(DiyNowBarCard.gridRowCount(9, 3) == 3, "gridRowCount 9 items 3 cols");
        check(DiyNowBarCard.overflowHiddenCount(6, 2, 3) == 0, "overflowHiddenCount stats 6");
        check(DiyNowBarCard.overflowHiddenCount(7, 2, 3) == 1, "overflowHiddenCount stats 7");
        check(DiyNowBarCard.overflowHiddenCount(11, 2, 3) == 5, "overflowHiddenCount stats 11");
        check(DiyNowBarCard.overflowHiddenCount(6, 3, 2) == 0, "overflowHiddenCount ctrl 6");
        check(DiyNowBarCard.overflowHiddenCount(9, 3, 2) == 3, "overflowHiddenCount ctrl 9");
        String sig1 = ctrlCard.configSignature();
        String sig2 = ctrlCard.copy().configSignature();
        check(sig1.equals(sig2), "configSignature deterministic across copies");
        ctrlCard.controlsMask = DiyNowBarCard.CONTROL_TORCH;
        check(!sig1.equals(ctrlCard.configSignature()), "configSignature reflects controlsMask change");

        DiyNowBarCard round =
                DiyNowBarStore.fromJson(DiyNowBarStore.toJson(List.of(ctrlCard))).get(0);
        check(
                round.controlsMask == DiyNowBarCard.CONTROL_TORCH && round.statsRefreshSec == 30,
                "Store round-trip preserves controlsMask and statsRefreshSec");

        DiyNowBarLabs rootLabs = new DiyNowBarLabs();
        check(!rootLabs.rootFeaturesEnabled, "rootFeaturesEnabled defaults false");
        rootLabs.rootFeaturesEnabled = true;
        DiyNowBarLabs labsRound =
                DiyNowBarStore.labsFromJson(DiyNowBarStore.labsToJson(rootLabs));
        check(labsRound.rootFeaturesEnabled && rootLabs.sameContent(labsRound), "Labs root flag round-trip");
    }

    private static void verifyRootParsersAndActions() {
        check(DiyNowBarCard.isRootAction(DiyNowBarCard.ACTION_ROOT_SHELL), "Root shell is root action");
        check(DiyNowBarCard.isRootAction(DiyNowBarCard.ACTION_TOGGLE_WIFI), "Wi-Fi toggle is root action");
        check(DiyNowBarCard.isRootAction(DiyNowBarCard.ACTION_TOGGLE_REFRESH_RATE), "Hz toggle is root action");
        check(!DiyNowBarCard.isRootAction(DiyNowBarCard.ACTION_FLASHLIGHT), "Flashlight is non-root action");

        long[] t1 = DiyNowBarRoot.parseProcStatTotals("cpu  1000 100 500 8000 400 0 0 0 0 0");
        long[] t2 = DiyNowBarRoot.parseProcStatTotals("STAT:cpu  1200 100 600 8600 500 0 0 0 0 0");
        check(t1 != null && t1[0] == 10000L && t1[1] == 8400L, "Proc stat parse t1");
        check(t2 != null && t2[0] == 11000L && t2[1] == 9100L, "Proc stat parse t2");
        check(
                DiyNowBarRoot.computeCpuPercent(t1[0], t1[1], t2[0], t2[1]) == 30,
                "CPU delta 300/1000 == 30%");
        check(DiyNowBarRoot.computeCpuPercent(0, 0, 100, 50) == -1, "First sample returns -1");
        check(DiyNowBarRoot.parseProcStatTotals("cpu0 1 2 3 4") == null, "Reject cpu0 per-core line");

        check(DiyNowBarRoot.parseFreqToMhz("2841600") == 2841, "kHz -> MHz parse");
        check(DiyNowBarRoot.parseFreqToMhz("680000000") == 680, "Hz -> MHz parse");
        check(DiyNowBarRoot.parseFreqToMhz("770 MHz") == 770, "MHz -> MHz parse");
        check(DiyNowBarRoot.parseGpuBusyPercent(" 47 %") == 47, "KGSL gpu_busy parse");
        check(DiyNowBarRoot.parseGpuBusyPercent("0.35") == 35, "Decimal gpu_busy parse");
        check(
                Math.abs(DiyNowBarRoot.parseTempCelsius("43200") - 43.2f) < 0.05f,
                "milli-C thermal parse");
        check(
                Math.abs(DiyNowBarRoot.parseTempCelsius("415") - 41.5f) < 0.05f,
                "deci-C thermal parse");
        check(DiyNowBarRoot.parseTempCelsius("999999") == 0f, "Out-of-range thermal rejected");
        check(DiyNowBarRoot.parsePositiveInt("142") == 142, "Positive int parse");

        check(DiyNowBarRoot.controlCommandForOp("wifi", true) != null, "Allowlisted wifi command");
        check(DiyNowBarRoot.controlCommandForOp("refresh_rate", false) != null, "Allowlisted Hz command");
        check(DiyNowBarRoot.controlCommandForOp("unknown_op", true) == null, "Unknown op rejected");
    }

    private static void verifyMaskedDisplayName() {
        check(
                "Dressroom Advanced".equals(DiyNowBarCard.DISPLAY_APP_NAME),
                "display app name must match user-facing app label");
        check(
                !DiyNowBarCard.DISPLAY_APP_NAME.equals(DiyNowBarCard.PACKAGE_ID),
                "display app name must not equal raw package id");
        check(
                "Dressroom Advanced"
                        .equals(DiyNowBarCard.normalizeDisplayAppName("Dressroom Advanced")),
                "normalize preserves app label");
        check(
                "Dressroom Advanced"
                        .equals(DiyNowBarCard.normalizeDisplayAppName(DiyNowBarCard.PACKAGE_ID)),
                "normalize rejects raw package id");
        check(
                "Dressroom Advanced".equals(DiyNowBarCard.normalizeDisplayAppName("")),
                "normalize falls back on empty string");
        check(
                "Dressroom Advanced".equals(DiyNowBarCard.normalizeDisplayAppName(null)),
                "normalize falls back on null");
        check(
                "Custom Label".equals(DiyNowBarCard.normalizeDisplayAppName("  Custom Label  ")),
                "normalize trims valid custom label");
    }

    private static void verifyNotificationCardLogic() {
        long now = 1_700_000_000_000L;
        DiyNowBarCard noti = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_NOTIFICATIONS, now);
        check(
                noti.type == DiyNowBarCard.TYPE_NOTIFICATIONS,
                "Notification card type must match");
        check(
                noti.notiFilterMode == DiyNowBarCard.NOTI_FILTER_ALL,
                "Default filter mode is ALL");
        check(noti.notiIncludeOngoing, "Default includes ongoing notifications");
        check(noti.notiShowRemoteViews, "Default enables custom RemoteViews");
        check(noti.notiAutoHideEmpty, "Default enables auto-hide when empty");
        check(!noti.notiHideLockscreenCards, "Default keeps stock lockscreen cards");
        check(noti.notiMaskSensitive, "Default enables maskSensitive");
        check(
                noti.notiMaxItems == DiyNowBarCard.NOTI_MAX_ITEMS_DEFAULT,
                "Default max items matches constant");
        check(
                noti.notiPillBadge == DiyNowBarCard.NOTI_PILL_BADGE_RIGHT,
                "Default pill count badge uses right capsule");
        check(
                noti.notiPillMode == DiyNowBarCard.NOTI_PILL_LATEST,
                "Default pill mode shows latest notification");
        check(noti.notiGroupByApp, "Default enables app grouping");
        check(noti.notiIconMode == DiyNowBarCard.NOTI_ICON_CURRENT, "Existing cards retain their current icon style");
        check(noti.liveExpandedView, "Default enables live interactive hub");

        noti.notiFilterMode = DiyNowBarCard.NOTI_FILTER_INCLUDE;
        noti.notiPackages.add(" com.whatsapp ");
        noti.notiPackages.add("com.whatsapp");
        noti.notiPackages.add("org.telegram.messenger");
        noti.notiHideLockscreenCards = true;
        noti.notiAutoHideEmpty = false;
        noti.notiIncludeOngoing = false;
        noti.notiShowRemoteViews = false;
        noti.notiMaskSensitive = false;
        noti.notiMaxItems = 15;
        noti.notiPillBadge = DiyNowBarCard.NOTI_PILL_BADGE_SUBTITLE;
        noti.notiPillMode = DiyNowBarCard.NOTI_PILL_SUMMARY;
        noti.notiGroupByApp = false;
        noti.notiIconMode = DiyNowBarCard.NOTI_ICON_APP_MONOCHROME;
        noti.sanitize();

        check(noti.notiPackages.size() == 2, "Packages trimmed and deduplicated");
        check("com.whatsapp".equals(noti.notiPackages.get(0)), "Trimmed package preserved");

        DiyNowBarCard copy = noti.copy();
        copy.notiPackages.add("com.slack");
        check(noti.notiPackages.size() == 2, "copy() deep-copies notiPackages");
        check(
                copy.notiPillBadge == DiyNowBarCard.NOTI_PILL_BADGE_SUBTITLE
                        && copy.notiPillMode == DiyNowBarCard.NOTI_PILL_SUMMARY
                        && !copy.notiGroupByApp
                        && copy.notiIconMode == DiyNowBarCard.NOTI_ICON_APP_MONOCHROME,
                "copy() preserves new notification pill & grouping flags");

        String sigBefore = noti.configSignature();
        noti.notiHideLockscreenCards = false;
        check(!sigBefore.equals(noti.configSignature()), "configSignature tracks noti flags");
        String iconSig = noti.configSignature();
        noti.notiIconMode = DiyNowBarCard.NOTI_ICON_NOTIFICATION;
        check(!iconSig.equals(noti.configSignature()), "Switching icon style triggers a republish");
        String sigBeforeBadge = noti.configSignature();
        noti.notiPillBadge = DiyNowBarCard.NOTI_PILL_BADGE_NONE;
        check(
                !sigBeforeBadge.equals(noti.configSignature()),
                "configSignature tracks notiPillBadge");

        DiyNowBarCard clamp = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_NOTIFICATIONS, now);
        clamp.notiFilterMode = -5;
        clamp.notiMaxItems = 1;
        clamp.notiPillBadge = -3;
        clamp.notiPillMode = -1;
        clamp.sanitize();
        check(clamp.notiFilterMode == DiyNowBarCard.NOTI_FILTER_ALL, "Filter clamps >= ALL");
        check(clamp.notiMaxItems == 3, "Max items clamps >= 3");
        check(
                clamp.notiPillBadge == DiyNowBarCard.NOTI_PILL_BADGE_RIGHT,
                "Pill badge clamps >= RIGHT");
        check(
                clamp.notiPillMode == DiyNowBarCard.NOTI_PILL_LATEST,
                "Pill mode clamps >= LATEST");

        clamp.notiFilterMode = 99;
        clamp.notiMaxItems = 999;
        clamp.notiPillBadge = 99;
        clamp.notiPillMode = 99;
        clamp.sanitize();
        check(
                clamp.notiFilterMode == DiyNowBarCard.NOTI_FILTER_EXCLUDE,
                "Filter clamps <= EXCLUDE");
        check(clamp.notiMaxItems == 25, "Max items clamps <= 25");
        check(
                clamp.notiPillBadge == DiyNowBarCard.NOTI_PILL_BADGE_NONE,
                "Pill badge clamps <= NONE");
        check(
                clamp.notiPillMode == DiyNowBarCard.NOTI_PILL_SUMMARY,
                "Pill mode clamps <= SUMMARY");

        DiyNowBarCard rt =
                DiyNowBarStore.fromJson(DiyNowBarStore.toJson(List.of(copy))).get(0);
        check(
                rt.notiFilterMode == copy.notiFilterMode
                        && rt.notiPackages.equals(copy.notiPackages)
                        && rt.notiIncludeOngoing == copy.notiIncludeOngoing
                        && rt.notiShowRemoteViews == copy.notiShowRemoteViews
                        && rt.notiAutoHideEmpty == copy.notiAutoHideEmpty
                        && rt.notiHideLockscreenCards == copy.notiHideLockscreenCards
                        && rt.notiMaskSensitive == copy.notiMaskSensitive
                        && rt.notiMaxItems == copy.notiMaxItems
                        && rt.notiPillBadge == copy.notiPillBadge
                        && rt.notiPillMode == copy.notiPillMode
                        && rt.notiGroupByApp == copy.notiGroupByApp
                        && rt.notiIconMode == copy.notiIconMode,
                "Store JSON round-trips all notification fields");

        check(
                DiyNowBarCard.shouldIgnoreNotification(
                        DiyNowBarCard.PACKAGE_ID, 0, false, false, false),
                "Ignore own package notifications");
        check(
                DiyNowBarCard.shouldIgnoreNotification("com.whatsapp", 0x200, false, false, false),
                "Ignore group summary notifications");
        check(
                DiyNowBarCard.shouldIgnoreNotification("com.spotify", 0, true, false, false),
                "Ignore media session notifications");
        check(
                DiyNowBarCard.shouldIgnoreNotification("com.ubercab.eats", 0, false, true, false),
                "Ignore native ongoing activity style notifications");
        check(
                DiyNowBarCard.shouldIgnoreNotification("android", 2, false, false, true),
                "Ignore system silent ongoing notifications");
        check(
                !DiyNowBarCard.shouldIgnoreNotification("com.whatsapp", 0, false, false, false),
                "Accept regular app notifications");

        List<String> filterPkgs = List.of("com.whatsapp", "com.ubercab.eats");
        check(
                DiyNowBarCard.matchesNotificationFilter(
                        "com.slack", false, false, false, DiyNowBarCard.NOTI_FILTER_ALL, filterPkgs, true),
                "ALL matches any app");
        check(
                DiyNowBarCard.matchesNotificationFilter(
                        "com.whatsapp", false, false, false, DiyNowBarCard.NOTI_FILTER_INCLUDE, filterPkgs, true),
                "INCLUDE accepts selected app");
        check(
                !DiyNowBarCard.matchesNotificationFilter(
                        "com.slack", false, false, false, DiyNowBarCard.NOTI_FILTER_INCLUDE, filterPkgs, true),
                "INCLUDE rejects unselected app");
        check(
                !DiyNowBarCard.matchesNotificationFilter(
                        "com.whatsapp", false, false, false, DiyNowBarCard.NOTI_FILTER_EXCLUDE, filterPkgs, true),
                "EXCLUDE rejects excluded app");
        check(
                DiyNowBarCard.matchesNotificationFilter(
                        "com.slack", false, false, false, DiyNowBarCard.NOTI_FILTER_EXCLUDE, filterPkgs, true),
                "EXCLUDE accepts other app");
        check(
                !DiyNowBarCard.matchesNotificationFilter(
                        "com.slack", true, false, false, DiyNowBarCard.NOTI_FILTER_ALL, filterPkgs, false),
                "includeOngoing=false filters plain ongoing");
        check(
                DiyNowBarCard.matchesNotificationFilter(
                        "com.ubercab.eats", true, true, false, DiyNowBarCard.NOTI_FILTER_ALL, filterPkgs, false),
                "Live progress notifications remain visible even when plain ongoing disabled");

        check(
                DiyNowBarCard.compareNotifications(
                                true, false, true, 100L, false, false, false, 999L)
                        < 0,
                "Live progress notification sorts ahead of standard notification");
        check(
                DiyNowBarCard.compareNotifications(
                                false, false, false, 100L, false, false, true, 999L)
                        < 0,
                "Standard notification sorts ahead of plain ongoing");
        check(
                DiyNowBarCard.compareNotifications(
                                false, false, false, 500L, false, false, false, 200L)
                        < 0,
                "Newer postTime sorts first within same tier");

        check("now".equals(DiyNowBarCard.formatRelativeAge(1_000_000L, 1_030_000L)), "Age <1m");
        check("5m".equals(DiyNowBarCard.formatRelativeAge(1_000_000L, 1_300_000L)), "Age minutes");
        check("2h".equals(DiyNowBarCard.formatRelativeAge(1_000_000L, 8_200_000L)), "Age hours");
        check("3d".equals(DiyNowBarCard.formatRelativeAge(1_000_000L, 260_200_000L)), "Age days");

        check("72%".equals(DiyNowBarCard.formatProgressPercent(72, 100, false)), "Determinate %");
        check("Live".equals(DiyNowBarCard.formatProgressPercent(0, 0, true)), "Indeterminate label");
        check("".equals(DiyNowBarCard.formatProgressPercent(0, 0, false)), "Zero max empty");

        check(
                DiyNowBarCard.normalizeNotificationAccent(0, 0xFF3B82F6) == 0xFF3B82F6,
                "Zero raw accent falls back");
        check(
                DiyNowBarCard.normalizeNotificationAccent(0xFF000000, 0xFF3B82F6) == 0xFF3B82F6,
                "Near-black accent falls back");
        check(
                DiyNowBarCard.normalizeNotificationAccent(0xFFF8F8F8, 0xFF3B82F6) == 0xFF3B82F6,
                "Pale white accent falls back");
        check(
                DiyNowBarCard.normalizeNotificationAccent(0xFF25D366, 0xFF3B82F6) == 0xFF25D366,
                "Vibrant green accent preserved");
        int liftedNavy = DiyNowBarCard.normalizeNotificationAccent(0xFF284890, 0xFF3B82F6);
        check(
                liftedNavy != 0xFF3B82F6 && liftedNavy != 0xFF284890,
                "Dim navy color gets lifted for readability on dark glass");

        check(
                !DiyNowBarCard.shouldShowNotificationFilterChips(2, 2, false),
                "Hide filter bar for 2 notifications across 2 apps");
        check(
                !DiyNowBarCard.shouldShowNotificationFilterChips(3, 2, false),
                "Hide filter bar for 3 notifications across 2 apps");
        check(
                DiyNowBarCard.shouldShowNotificationFilterChips(4, 2, false),
                "Show filter bar for >=4 notifications across 2 apps");
        check(
                DiyNowBarCard.shouldShowNotificationFilterChips(3, 3, false),
                "Show filter bar for >=3 distinct apps");
        check(
                DiyNowBarCard.shouldShowNotificationFilterChips(1, 1, true),
                "Always show filter bar while a filter is active");

        check(
                "".equals(DiyNowBarCard.formatNotificationPillCountBadge(0)),
                "Badge empty for 0");
        check(
                "".equals(DiyNowBarCard.formatNotificationPillCountBadge(1)),
                "Badge empty for 1");
        check(
                "2".equals(DiyNowBarCard.formatNotificationPillCountBadge(2)),
                "Badge displays 2");
        check(
                "9".equals(DiyNowBarCard.formatNotificationPillCountBadge(9)),
                "Badge displays 9");
        check(
                "9+".equals(DiyNowBarCard.formatNotificationPillCountBadge(10)),
                "Badge caps at 9+ for 10");
        check(
                "9+".equals(DiyNowBarCard.formatNotificationPillCountBadge(42)),
                "Badge caps at 9+ for 42");

        DiyNowBarCard notiCard = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_NOTIFICATIONS, 1000L);
        check(notiCard.notiPillMarquee, "Collapsed pill marquee enabled by default for notifications");
        DiyNowBarCard notiCopy = notiCard.copy();
        check(notiCopy.notiPillMarquee, "copy() preserves notiPillMarquee");
        String sigBeforeMarquee = notiCard.configSignature();
        notiCopy.notiPillMarquee = false;
        check(!notiCopy.copy().notiPillMarquee, "copy() preserves disabled notiPillMarquee");
        check(!sigBeforeMarquee.equals(notiCopy.configSignature()), "configSignature() includes notiPillMarquee");

        DiyNowBarCard controlsCard = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CONTROLS, 1000L);
        DiyNowBarCard customCard = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_CUSTOM, 1000L);
        check(notiCard.lockExpandedSwipe, "Notification card defaults to lockExpandedSwipe=true");
        check(controlsCard.lockExpandedSwipe, "Controls card defaults to lockExpandedSwipe=true");
        check(!customCard.lockExpandedSwipe, "Custom card defaults to lockExpandedSwipe=false");
        DiyNowBarCard swipeCopy = customCard.copy();
        swipeCopy.lockExpandedSwipe = true;
        check(swipeCopy.copy().lockExpandedSwipe, "copy() preserves lockExpandedSwipe");
        check(
                !customCard.configSignature().equals(swipeCopy.configSignature()),
                "configSignature() includes lockExpandedSwipe");

        DiyNowBarLabs labsA = new DiyNowBarLabs();
        check(!labsA.lockExpandedCardSwipe, "Global lockExpandedCardSwipe defaults to false");
        DiyNowBarLabs labsB = labsA.copy();
        labsB.lockExpandedCardSwipe = true;
        check(labsB.copy().lockExpandedCardSwipe, "DiyNowBarLabs.copy() preserves lockExpandedCardSwipe");
        check(!labsA.sameContent(labsB), "DiyNowBarLabs.sameContent detects lockExpandedCardSwipe");
    }
}
