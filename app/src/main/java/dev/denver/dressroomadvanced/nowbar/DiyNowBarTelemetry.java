package dev.denver.dressroomadvanced;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.view.Display;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Shared, off-main-thread telemetry engine for DIY Now Bar System Status cards and Studio previews.
 * Uses tiered caching (battery Intent push, 60s StatFs, 10s network transport, TrafficStats delta,
 * 1.5s throttled persistent-su root reads) and a fixed-size ring buffer for sparkline series.
 */
final class DiyNowBarTelemetry {
    static final int MAX_SAMPLES = 30;
    private static final long STORAGE_CACHE_MS = 60_000L;
    private static final long NETWORK_CACHE_MS = 10_000L;
    private static final long BATTERY_CURRENT_CACHE_MS = 2_000L;
    private static final long ROOT_CACHE_MS = 1_500L;
    private static final long ROOT_HEALTH_INTERVAL_MS = 60_000L;
    private static final long SAMPLE_INTERVAL_MS = 2_500L;

    static final class TelemetrySample {
        final int batteryPct;
        final float watts;
        final float tempC;
        final int ramPct;
        final float netKbps;
        final int cpuPct;
        final int gpuPct;
        final float socTempC;

        TelemetrySample(
                int batteryPct,
                float watts,
                float tempC,
                int ramPct,
                float netKbps,
                int cpuPct,
                int gpuPct,
                float socTempC) {
            this.batteryPct = batteryPct;
            this.watts = watts;
            this.tempC = tempC;
            this.ramPct = ramPct;
            this.netKbps = netKbps;
            this.cpuPct = cpuPct;
            this.gpuPct = gpuPct;
            this.socTempC = socTempC;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService STATS_IO =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "Dressroom-nowbar-stats");
                        t.setDaemon(true);
                        return t;
                    });

    private static final Object COLLECT_LOCK = new Object();
    private static final TelemetrySample[] ring = new TelemetrySample[MAX_SAMPLES];
    private static int ringHead;
    private static int ringCount;
    private static long lastSampleMs;

    private static volatile boolean batterySeeded;
    private static volatile int cachedBatPct;
    private static volatile float cachedBatTempC;
    private static volatile int cachedVoltMv;
    private static volatile boolean cachedCharging;
    private static volatile float cachedBatWatts;
    private static long batCurrentAtMs;

    private static long cachedStorageFree;
    private static long cachedStorageTotal;
    private static long storageAtMs;

    private static String cachedNetLabel = "Offline";
    private static long netAtMs;

    private static long prevRxBytes = -1L;
    private static long prevTxBytes = -1L;
    private static long prevTrafficMs;
    private static long cachedRxBps;
    private static long cachedTxBps;

    private static boolean cachedRootValid;
    private static int cachedCpuPct = -1;
    private static int cachedCpuFreqMhz;
    private static int cachedGpuPct = -1;
    private static int cachedGpuFreqMhz;
    private static float cachedSocTempC;
    private static int cachedBatHealthPct = -1;
    private static int cachedBatCycles = -1;
    private static long rootAtMs;
    private static long rootHealthAtMs;

    private static volatile DiyNowBarPublisher.StatsSnapshot latestSnapshot;

    private DiyNowBarTelemetry() {}

    static void updateBatteryFromIntent(Intent bat) {
        if (bat == null) return;
        int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) {
            cachedBatPct = Math.round(level * 100f / scale);
        }
        cachedBatTempC = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
        cachedVoltMv = bat.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
        cachedCharging = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        batterySeeded = true;
    }

    static void invalidateNetwork() {
        netAtMs = 0L;
    }

    static DiyNowBarPublisher.StatsSnapshot cachedSnapshot() {
        DiyNowBarPublisher.StatsSnapshot snap = latestSnapshot;
        if (snap != null) return snap;
        return new DiyNowBarPublisher.StatsSnapshot(
                cachedBatPct,
                cachedBatTempC,
                cachedBatWatts,
                cachedCharging,
                0L,
                0L,
                cachedStorageFree,
                cachedStorageTotal,
                cachedNetLabel,
                SystemClock.elapsedRealtime(),
                cachedRxBps,
                cachedTxBps,
                60f,
                cachedCpuPct,
                cachedCpuFreqMhz,
                cachedGpuPct,
                cachedGpuFreqMhz,
                cachedSocTempC,
                cachedBatHealthPct,
                cachedBatCycles,
                cachedRootValid);
    }

    static void collectAsync(
            Context ctx,
            int statsMask,
            boolean includeRoot,
            Consumer<DiyNowBarPublisher.StatsSnapshot> onMainThread) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        STATS_IO.execute(
                () -> {
                    DiyNowBarPublisher.StatsSnapshot snap =
                            collect(app, statsMask, includeRoot);
                    if (onMainThread != null) {
                        MAIN.post(() -> onMainThread.accept(snap));
                    }
                });
    }

    static DiyNowBarPublisher.StatsSnapshot collect(
            Context ctx, int statsMask, boolean includeRoot) {
        synchronized (COLLECT_LOCK) {
            long now = SystemClock.uptimeMillis();
            if (ctx != null && !batterySeeded) {
                try {
                    updateBatteryFromIntent(
                            ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
                } catch (Throwable ignored) {
                }
            }
            if (ctx != null && cachedVoltMv > 0 && now - batCurrentAtMs >= BATTERY_CURRENT_CACHE_MS) {
                try {
                    BatteryManager bm = ctx.getSystemService(BatteryManager.class);
                    if (bm != null) {
                        int currentUa =
                                bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                        if (currentUa != Integer.MIN_VALUE && currentUa != 0) {
                            float amps =
                                    Math.abs(currentUa) > 10_000
                                            ? currentUa / 1_000_000f
                                            : currentUa / 1000f;
                            cachedBatWatts = (cachedVoltMv / 1000f) * amps;
                        } else {
                            cachedBatWatts = 0f;
                        }
                    }
                } catch (Throwable ignored) {
                }
                batCurrentAtMs = now;
            }

            long ramUsed = 0L;
            long ramTotal = 0L;
            if (ctx != null) {
                try {
                    ActivityManager am = ctx.getSystemService(ActivityManager.class);
                    if (am != null) {
                        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                        am.getMemoryInfo(mi);
                        ramTotal = mi.totalMem;
                        ramUsed = Math.max(0L, mi.totalMem - mi.availMem);
                    }
                } catch (Throwable ignored) {
                }
            }

            if (storageAtMs == 0L || now - storageAtMs >= STORAGE_CACHE_MS) {
                try {
                    StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                    cachedStorageFree = sf.getAvailableBytes();
                    cachedStorageTotal = sf.getTotalBytes();
                    storageAtMs = now;
                } catch (Throwable ignored) {
                }
            }

            if (ctx != null && (netAtMs == 0L || now - netAtMs >= NETWORK_CACHE_MS)) {
                cachedNetLabel = readNetworkLabel(ctx);
                netAtMs = now;
            }

            updateNetworkSpeed(now);
            float hz = readRefreshRateHz(ctx);

            boolean wantRoot = includeRoot && (statsMask == 0 || DiyNowBarCard.hasRootStats(statsMask));
            if (wantRoot) {
                if (rootAtMs == 0L || now - rootAtMs >= ROOT_CACHE_MS) {
                    boolean wantHealth =
                            (statsMask & DiyNowBarCard.STAT_BAT_HEALTH) != 0
                                    && (rootHealthAtMs == 0L
                                            || now - rootHealthAtMs >= ROOT_HEALTH_INTERVAL_MS);
                    Bundle rootData = DiyNowBarStore.readRootTelemetry(ctx, wantHealth);
                    if (rootData != null && rootData.getBoolean("valid", false)) {
                        cachedRootValid = true;
                        int cpu = rootData.getInt("cpuPct", -1);
                        if (cpu >= 0) cachedCpuPct = cpu;
                        cachedCpuFreqMhz = rootData.getInt("cpuFreqMhz", 0);
                        cachedGpuPct = rootData.getInt("gpuPct", -1);
                        cachedGpuFreqMhz = rootData.getInt("gpuFreqMhz", 0);
                        cachedSocTempC = rootData.getFloat("socTempC", 0f);
                        cachedBatHealthPct = rootData.getInt("batHealthPct", -1);
                        cachedBatCycles = rootData.getInt("batCycles", -1);
                        if (wantHealth) rootHealthAtMs = now;
                    } else {
                        cachedRootValid = false;
                    }
                    rootAtMs = now;
                }
            } else if (!includeRoot) {
                cachedRootValid = false;
                rootAtMs = 0L;
            }

            DiyNowBarPublisher.StatsSnapshot snap =
                    new DiyNowBarPublisher.StatsSnapshot(
                            cachedBatPct,
                            cachedBatTempC,
                            cachedBatWatts,
                            cachedCharging,
                            ramUsed,
                            ramTotal,
                            cachedStorageFree,
                            cachedStorageTotal,
                            cachedNetLabel,
                            SystemClock.elapsedRealtime(),
                            cachedRxBps,
                            cachedTxBps,
                            hz,
                            cachedRootValid ? cachedCpuPct : -1,
                            cachedRootValid ? cachedCpuFreqMhz : 0,
                            cachedRootValid ? cachedGpuPct : -1,
                            cachedRootValid ? cachedGpuFreqMhz : 0,
                            cachedRootValid ? cachedSocTempC : 0f,
                            cachedRootValid ? cachedBatHealthPct : -1,
                            cachedRootValid ? cachedBatCycles : -1,
                            cachedRootValid);
            latestSnapshot = snap;
            recordSampleLocked(snap, now);
            return snap;
        }
    }

    static synchronized void recordSample(DiyNowBarPublisher.StatsSnapshot snap) {
        if (snap == null) return;
        recordSampleLocked(snap, SystemClock.uptimeMillis());
    }

    private static synchronized void recordSampleLocked(
            DiyNowBarPublisher.StatsSnapshot snap, long now) {
        if (ringCount > 0 && now - lastSampleMs < SAMPLE_INTERVAL_MS) return;
        lastSampleMs = now;
        int ramPct =
                snap.ramTotalBytes > 0L
                        ? Math.max(
                                0,
                                Math.min(
                                        100,
                                        (int) Math.round(snap.ramUsedBytes * 100.0 / snap.ramTotalBytes)))
                        : 0;
        float netKbps = Math.max(0L, snap.rxBytesPerSec + snap.txBytesPerSec) / 1024f;
        TelemetrySample sample =
                new TelemetrySample(
                        snap.batteryPct,
                        Math.abs(snap.batteryWatts),
                        snap.batteryTempC,
                        ramPct,
                        netKbps,
                        snap.cpuPct,
                        snap.gpuPct,
                        snap.socTempC);
        int idx = (ringHead + ringCount) % MAX_SAMPLES;
        ring[idx] = sample;
        if (ringCount < MAX_SAMPLES) {
            ringCount++;
        } else {
            ringHead = (ringHead + 1) % MAX_SAMPLES;
        }
    }

    /** Copies the selected metric series into {@code dst} (length >= MAX_SAMPLES) with zero allocations. */
    static synchronized int fillSeries(int metricIndex, float[] dst, TelemetrySample[] lastOut) {
        if (ringCount == 0 && latestSnapshot != null) {
            recordSampleLocked(latestSnapshot, SystemClock.uptimeMillis());
        }
        if (ringCount == 0) {
            if (lastOut != null && lastOut.length > 0) lastOut[0] = null;
            return 0;
        }
        TelemetrySample last = null;
        int limit = Math.min(ringCount, dst.length);
        for (int i = 0; i < limit; i++) {
            TelemetrySample s = ring[(ringHead + i) % MAX_SAMPLES];
            last = s;
            dst[i] = metricValue(s, metricIndex);
        }
        if (lastOut != null && lastOut.length > 0) {
            lastOut[0] = last;
        }
        return limit;
    }

    private static float metricValue(TelemetrySample s, int metricIndex) {
        if (s == null) return 0f;
        return switch (metricIndex) {
            case 1 -> s.watts;
            case 2 -> s.tempC;
            case 3 -> s.ramPct;
            case 4 -> s.netKbps;
            case 5 -> Math.max(0, s.cpuPct);
            case 6 -> Math.max(0, s.gpuPct);
            case 7 -> Math.max(0f, s.socTempC);
            default -> s.batteryPct;
        };
    }

    private static void updateNetworkSpeed(long now) {
        try {
            long rx = TrafficStats.getTotalRxBytes();
            long tx = TrafficStats.getTotalTxBytes();
            if (rx < 0L || tx < 0L) return;
            if (prevTrafficMs > 0L && now - prevTrafficMs >= 300L) {
                long dtMs = now - prevTrafficMs;
                long dRx = Math.max(0L, rx - prevRxBytes);
                long dTx = Math.max(0L, tx - prevTxBytes);
                cachedRxBps = (dRx * 1000L) / dtMs;
                cachedTxBps = (dTx * 1000L) / dtMs;
            }
            prevRxBytes = rx;
            prevTxBytes = tx;
            prevTrafficMs = now;
        } catch (Throwable ignored) {
        }
    }

    private static float readRefreshRateHz(Context ctx) {
        if (ctx == null) return 60f;
        try {
            DisplayManager dm = ctx.getSystemService(DisplayManager.class);
            if (dm != null) {
                Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
                if (d != null && d.getRefreshRate() > 0f) {
                    return d.getRefreshRate();
                }
            }
        } catch (Throwable ignored) {
        }
        return 60f;
    }

    private static String readNetworkLabel(Context ctx) {
        String net = ModuleStrings.getOrFallback(ctx, R.string.nowbar_net_offline, "Offline");
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
                if (caps != null) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        net = ModuleStrings.getOrFallback(ctx, R.string.nowbar_net_wifi, "Wi-Fi");
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        net =
                                ModuleStrings.getOrFallback(
                                        ctx, R.string.nowbar_net_mobile, "Mobile Data");
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                        net =
                                ModuleStrings.getOrFallback(
                                        ctx, R.string.nowbar_net_ethernet, "Ethernet");
                    } else {
                        net =
                                ModuleStrings.getOrFallback(
                                        ctx, R.string.nowbar_net_connected, "Connected");
                    }
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        net =
                                ModuleStrings.getOrFallback(
                                        ctx,
                                        R.string.nowbar_net_with_vpn,
                                        "%1$s \u00B7 VPN",
                                        net);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return net;
    }
}
