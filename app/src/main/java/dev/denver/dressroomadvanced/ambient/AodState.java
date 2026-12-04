package dev.denver.dressroomadvanced;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Observations, not a replacement for Samsung's policy/state machines. No Android dependencies. */
final class AodState {
    static final int UNKNOWN_DISPLAY = -1;

    record Snapshot(int displayId, int displayState, Boolean interactive, int wakefulness,
            Boolean panelDozing, Boolean dreamActive, Boolean pluginDozing,
            Float linearDoze, Float easedDoze, Integer wallpaper, Integer aodMode,
            Boolean screenOff) {
        boolean interactiveOr(boolean fallback) { return interactive == null ? fallback : interactive; }
        boolean physicalDoze() { return displayState == 3 || displayState == 4; }
        boolean displayOff() { return displayState == 1; }
        boolean sleeping() { return wakefulness == 0 || wakefulness == 3; }
        boolean panelAsleep() { return Boolean.TRUE.equals(panelDozing); }
        boolean sleepRequested() {
            return sleeping() || panelAsleep() || Boolean.TRUE.equals(pluginDozing)
                    || Boolean.TRUE.equals(screenOff) || !interactiveOr(true) || physicalDoze();
        }
        boolean wallpaperOr(boolean fallback) { return wallpaper == null ? fallback : wallpaper == 1; }
        boolean aodEnabledOr(boolean fallback) { return aodMode == null ? fallback : aodMode == 1; }
        boolean sameMediaState(Snapshot other) {
            return other != null && displayId == other.displayId && displayState == other.displayState
                    && Objects.equals(interactive, other.interactive) && sleeping() == other.sleeping()
                    && Objects.equals(panelDozing, other.panelDozing)
                    && Objects.equals(pluginDozing, other.pluginDozing)
                    && Objects.equals(wallpaper, other.wallpaper) && Objects.equals(aodMode, other.aodMode)
                    && Objects.equals(screenOff, other.screenOff);
        }
    }

    private static final class DisplayState {
        int state;
        Boolean panelDozing, dreamActive, pluginDozing;
        Float linear, eased;
        long session;
    }
    private final Map<Integer, DisplayState> displays = new HashMap<>();
    private final Map<Integer, Snapshot[]> snapshots = new HashMap<>();
    private Boolean interactive, screenOff;
    private int wakefulness = -1;
    private Integer mainWallpaper, coverWallpaper, aodMode;

    synchronized Snapshot snapshot(int display, boolean cover) {
        Snapshot[] cached = snapshots.computeIfAbsent(display, ignored -> new Snapshot[2]);
        int slot = cover ? 1 : 0;
        if (cached[slot] == null) {
            DisplayState d = displays.get(display);
            cached[slot] = new Snapshot(display, d == null ? 0 : d.state, interactive,
                    display == 0 ? wakefulness : -1, d == null ? null : d.panelDozing,
                    d == null ? null : d.dreamActive, d == null ? null : d.pluginDozing,
                    d == null ? null : d.linear, d == null ? null : d.eased,
                    cover && coverWallpaper != null ? coverWallpaper : mainWallpaper,
                    aodMode, screenOff);
        }
        return cached[slot];
    }

    synchronized boolean power(Boolean value, Boolean broadcast) {
        if (Objects.equals(interactive, value) && Objects.equals(screenOff, broadcast)) return false;
        interactive = value; screenOff = broadcast; snapshots.clear(); return true;
    }

    synchronized Boolean screenOff() { return screenOff; }

    synchronized boolean wakefulness(int value) {
        if (value < 0 || value > 3 || wakefulness == value) return false;
        wakefulness = value; snapshots.clear(); return true;
    }

    synchronized boolean policy(Integer main, Integer cover, Integer mode) {
        if (Objects.equals(mainWallpaper, main) && Objects.equals(coverWallpaper, cover)
                && Objects.equals(aodMode, mode)) return false;
        mainWallpaper = main; coverWallpaper = cover; aodMode = mode;
        snapshots.clear(); return true;
    }

    synchronized boolean display(int id, int value) {
        if (id < 0 || value < 0 || value > 6) return false;
        DisplayState d = displays.computeIfAbsent(id, ignored -> new DisplayState());
        if (d.state == value) return false;
        d.state = value; snapshots.clear(); return true;
    }

    synchronized boolean panel(int id, boolean value) {
        if (id < 0) return false;
        DisplayState d = displays.computeIfAbsent(id, ignored -> new DisplayState());
        if (Objects.equals(d.panelDozing, value)) return false;
        d.panelDozing = value; snapshots.clear(); return true;
    }

    synchronized boolean startSession(int id, long token) {
        if (id < 0 || token <= 0) return false;
        DisplayState d = displays.computeIfAbsent(id, ignored -> new DisplayState());
        if (token <= d.session) return false;
        // A replaced dream must not inherit the previous dream's fractions or doze flag.
        d.session = token; d.dreamActive = true; d.pluginDozing = null;
        d.linear = d.eased = null; snapshots.clear(); return true;
    }

    synchronized boolean plugin(int id, long token, Boolean dozing, Float linear, Float eased) {
        DisplayState d = displays.get(id);
        if (d == null || d.session != token || !Boolean.TRUE.equals(d.dreamActive)) return false;
        Float l = fraction(linear), e = fraction(eased);
        boolean changed = dozing != null && !Objects.equals(d.pluginDozing, dozing)
                || l != null && !Objects.equals(d.linear, l) || e != null && !Objects.equals(d.eased, e);
        if (dozing != null) d.pluginDozing = dozing;
        if (l != null) d.linear = l;
        if (e != null) d.eased = e;
        if (changed) snapshots.clear();
        return changed;
    }

    synchronized boolean stopSession(int id, long token) {
        DisplayState d = displays.get(id);
        if (d == null || d.session != token || !Boolean.TRUE.equals(d.dreamActive)) return false;
        d.dreamActive = false; d.pluginDozing = null;
        d.linear = d.eased = null; snapshots.clear(); return true;
    }

    synchronized boolean ownsSession(int id, long token) {
        DisplayState d = displays.get(id);
        return d != null && d.session == token && Boolean.TRUE.equals(d.dreamActive);
    }

    synchronized boolean removeDisplay(int id) {
        boolean changed = displays.remove(id) != null;
        if (changed) snapshots.clear();
        return changed;
    }

    private static Float fraction(Float value) {
        return value != null && Float.isFinite(value) ? Math.max(0f, Math.min(1f, value)) : null;
    }
}
