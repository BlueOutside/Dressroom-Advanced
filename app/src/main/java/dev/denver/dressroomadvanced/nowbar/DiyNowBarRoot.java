package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Module-owned optional root (su) bridge running strictly inside SettingsProvider / module process.
 * Maintains a single persistent su shell with batched telemetry reads and allowlisted toggles so
 * SystemUI never forks su processes on its own.
 */
final class DiyNowBarRoot {
    private static final long TELEMETRY_CACHE_MS = 1500L;
    private static final long HEALTH_CACHE_MS = 60_000L;
    private static final long IDLE_SHUTDOWN_MS = 60_000L;
    private static final int MAX_LINE_LENGTH = 4096;

    private static final Object STATUS_LOCK = new Object();
    private static final Object TELEMETRY_LOCK = new Object();
    private static final PersistentSuShell SHELL = new PersistentSuShell();

    private static volatile boolean statusChecked;
    private static volatile boolean statusAvailable;
    private static volatile String statusDetail = "";

    private static long prevCpuTotal = -1L;
    private static long prevCpuIdle = -1L;
    private static long lastTelemetryMs;
    private static Bundle lastTelemetryBundle = Bundle.EMPTY;
    private static long lastHealthMs;
    private static int cachedAsoc = -1;
    private static int cachedCycles = -1;

    private DiyNowBarRoot() {}

    static Bundle checkStatusLocal(boolean force) {
        synchronized (STATUS_LOCK) {
            if (force || !statusChecked) {
                RootUpdater.CommandResult res = RootUpdater.rootStatus();
                statusAvailable = RootUpdater.isRootOutput(res);
                statusDetail =
                        res == null || res.output() == null ? "" : res.output().trim();
                statusChecked = true;
                if (!statusAvailable) {
                    SHELL.close();
                }
            }
            Bundle out = new Bundle();
            out.putBoolean("checked", statusChecked);
            out.putBoolean("available", statusAvailable);
            out.putString("detail", statusDetail);
            return out;
        }
    }

    static void shutdownShell() {
        SHELL.close();
        synchronized (TELEMETRY_LOCK) {
            lastTelemetryMs = 0L;
            lastTelemetryBundle = Bundle.EMPTY;
            prevCpuTotal = -1L;
            prevCpuIdle = -1L;
        }
    }

    static Bundle readTelemetryLocal(Context ctx, boolean requestHealth) {
        if (!DiyNowBarStore.isRootFeaturesEnabledLocal(ctx)) {
            Bundle off = new Bundle();
            off.putBoolean("valid", false);
            return off;
        }
        long now = SystemClock.uptimeMillis();
        synchronized (TELEMETRY_LOCK) {
            if (!lastTelemetryBundle.isEmpty() && now - lastTelemetryMs < TELEMETRY_CACHE_MS) {
                return new Bundle(lastTelemetryBundle);
            }
            boolean fetchHealth =
                    requestHealth || lastHealthMs == 0L || now - lastHealthMs >= HEALTH_CACHE_MS;
            ShellResult res = SHELL.exec(buildTelemetryCommand(fetchHealth), 2500L);
            if (!res.ok) {
                Bundle invalid = new Bundle();
                invalid.putBoolean("valid", false);
                return invalid;
            }
            int cpuPct = -1;
            int cpuFreqMhz = 0;
            int gpuPct = -1;
            int gpuFreqMhz = 0;
            float socTempC = 0f;
            int asoc = cachedAsoc;
            int cycles = cachedCycles;

            String[] lines = res.output.split("\n");
            for (String rawLine : lines) {
                if (rawLine.startsWith("STAT:")) {
                    long[] totals = parseProcStatTotals(rawLine.substring(5));
                    if (totals != null) {
                        if (prevCpuTotal > 0L) {
                            cpuPct = computeCpuPercent(prevCpuTotal, prevCpuIdle, totals[0], totals[1]);
                        }
                        prevCpuTotal = totals[0];
                        prevCpuIdle = totals[1];
                    }
                } else if (rawLine.startsWith("CPUF:")) {
                    cpuFreqMhz = parseFreqToMhz(rawLine.substring(5));
                } else if (rawLine.startsWith("GPUB:")) {
                    gpuPct = parseGpuBusyPercent(rawLine.substring(5));
                } else if (rawLine.startsWith("GPUF:")) {
                    gpuFreqMhz = parseFreqToMhz(rawLine.substring(5));
                } else if (rawLine.startsWith("SOCT:")) {
                    socTempC = parseTempCelsius(rawLine.substring(5));
                } else if (rawLine.startsWith("ASOC:")) {
                    int parsed = parsePositiveInt(rawLine.substring(5));
                    if (parsed > 0 && parsed <= 120) asoc = parsed;
                } else if (rawLine.startsWith("CYC:")) {
                    int parsed = parsePositiveInt(rawLine.substring(4));
                    if (parsed >= 0) cycles = parsed;
                }
            }
            if (fetchHealth) {
                cachedAsoc = asoc;
                cachedCycles = cycles;
                lastHealthMs = now;
            }
            Bundle out = new Bundle();
            out.putBoolean("valid", true);
            out.putInt("cpuPct", cpuPct);
            out.putInt("cpuFreqMhz", cpuFreqMhz);
            out.putInt("gpuPct", gpuPct);
            out.putInt("gpuFreqMhz", gpuFreqMhz);
            out.putFloat("socTempC", socTempC);
            out.putInt("batHealthPct", asoc);
            out.putInt("batCycles", cycles);
            lastTelemetryBundle = out;
            lastTelemetryMs = now;
            return new Bundle(out);
        }
    }

    static Bundle executeControlLocal(Context ctx, int callingUid, Bundle extras) {
        Bundle out = new Bundle();
        if (!DiyNowBarStore.isRootFeaturesEnabledLocal(ctx)) {
            out.putBoolean("ok", false);
            out.putString("reason", "disabled");
            return out;
        }
        String op = extras == null ? "" : extras.getString("op", "");
        boolean enable = extras != null && extras.getBoolean("enable", true);
        String shellCmd;
        long timeoutMs;
        if ("shell".equals(op)) {
            String rawCmd = extras.getString("command", "");
            boolean trusted =
                    callingUid == android.os.Process.myUid()
                            || DiyNowBarStore.isAuthorizedShellCommandLocal(ctx, rawCmd);
            if (!trusted || rawCmd == null || rawCmd.trim().isEmpty()) {
                out.putBoolean("ok", false);
                out.putString("reason", "unauthorized");
                return out;
            }
            shellCmd = rawCmd.trim();
            timeoutMs = 8000L;
        } else {
            shellCmd = controlCommandForOp(op, enable);
            if (shellCmd == null) {
                out.putBoolean("ok", false);
                out.putString("reason", "unknown_op");
                return out;
            }
            timeoutMs = 4000L;
        }
        ShellResult res = SHELL.exec(shellCmd, timeoutMs);
        out.putBoolean("ok", res.ok && res.exitCode == 0);
        out.putInt("exitCode", res.exitCode);
        out.putString("output", res.output);
        return out;
    }

    static String controlCommandForOp(String op, boolean enable) {
        if (op == null) return null;
        return switch (op) {
            case "wifi" ->
                    enable
                            ? "cmd wifi set-wifi-enabled enabled 2>/dev/null || svc wifi enable"
                            : "cmd wifi set-wifi-enabled disabled 2>/dev/null || svc wifi disable";
            case "data" -> enable ? "svc data enable" : "svc data disable";
            case "bluetooth" ->
                    enable
                            ? "cmd bluetooth_manager enable 2>/dev/null || svc bluetooth enable"
                            : "cmd bluetooth_manager disable 2>/dev/null || svc bluetooth disable";
            case "power_saver" ->
                    enable
                            ? "cmd power set-mode 1 2>/dev/null; settings put global low_power 1"
                            : "cmd power set-mode 0 2>/dev/null; settings put global low_power 0";
            case "refresh_rate" ->
                    enable
                            ? "settings put system peak_refresh_rate 120.0; settings put system min_refresh_rate 0.0"
                            : "settings put system peak_refresh_rate 60.0; settings put system min_refresh_rate 0.0";
            case "trim_ram" -> "am kill-all";
            case "lock_screen" -> "input keyevent 26";
            default -> null;
        };
    }

    static long[] parseProcStatTotals(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (s.startsWith("STAT:")) s = s.substring(5).trim();
        if (!s.startsWith("cpu")) return null;
        String[] parts = s.split("\\s+");
        if (parts.length < 5 || !"cpu".equals(parts[0])) return null;
        long total = 0L;
        long idle = 0L;
        int limit = Math.min(parts.length, 11);
        for (int i = 1; i < limit; i++) {
            long val;
            try {
                val = Long.parseLong(parts[i]);
            } catch (NumberFormatException ignored) {
                return null;
            }
            if (val < 0L) return null;
            total += val;
            if (i == 4 || i == 5) {
                idle += val;
            }
        }
        return new long[] {total, idle};
    }

    static int computeCpuPercent(long prevTotal, long prevIdle, long curTotal, long curIdle) {
        if (prevTotal <= 0L || curTotal <= prevTotal) return -1;
        long totalDelta = curTotal - prevTotal;
        long idleDelta = Math.max(0L, curIdle - prevIdle);
        long busyDelta = Math.max(0L, totalDelta - idleDelta);
        return (int) Math.max(0L, Math.min(100L, Math.round((busyDelta * 100.0) / totalDelta)));
    }

    static int parseFreqToMhz(String raw) {
        if (raw == null) return 0;
        String cleaned = extractFirstNumberToken(raw, false);
        if (cleaned.isEmpty()) return 0;
        try {
            long val = Long.parseLong(cleaned);
            if (val <= 0L) return 0;
            if (val >= 10_000_000L) return (int) (val / 1_000_000L);
            if (val >= 10_000L) return (int) (val / 1_000L);
            return (int) val;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    static int parseGpuBusyPercent(String raw) {
        if (raw == null) return -1;
        String token = extractFirstNumberToken(raw, true);
        if (token.isEmpty()) return -1;
        try {
            double val = Double.parseDouble(token);
            if (Double.isNaN(val) || val < 0.0) return -1;
            if (token.indexOf('.') >= 0 && val > 0.0 && val <= 1.0 && !raw.contains("%")) {
                val *= 100.0;
            }
            return (int) Math.max(0L, Math.min(100L, Math.round(val)));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    static float parseTempCelsius(String raw) {
        if (raw == null) return 0f;
        String token = extractFirstNumberToken(raw, true);
        if (token.isEmpty()) return 0f;
        try {
            double val = Double.parseDouble(token);
            if (Math.abs(val) >= 1000.0) val /= 1000.0;
            else if (Math.abs(val) >= 150.0) val /= 10.0;
            if (val < 5.0 || val > 130.0) return 0f;
            return (float) val;
        } catch (NumberFormatException ignored) {
            return 0f;
        }
    }

    static int parsePositiveInt(String raw) {
        if (raw == null) return -1;
        String token = extractFirstNumberToken(raw, false);
        if (token.isEmpty()) return -1;
        try {
            long val = Long.parseLong(token);
            return val >= 0L && val <= Integer.MAX_VALUE ? (int) val : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String extractFirstNumberToken(String raw, boolean allowDecimal) {
        StringBuilder sb = new StringBuilder();
        boolean seenDigit = false;
        boolean seenDot = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= '0' && ch <= '9') {
                sb.append(ch);
                seenDigit = true;
            } else if (allowDecimal && ch == '.' && seenDigit && !seenDot) {
                sb.append(ch);
                seenDot = true;
            } else if (seenDigit) {
                break;
            }
        }
        return sb.toString();
    }

    private static String buildTelemetryCommand(boolean includeHealth) {
        StringBuilder sb = new StringBuilder(640);
        sb.append(
                "if [ -z \"$SOC_ZONE\" ]; then "
                        + "for z in /sys/class/thermal/thermal_zone*; do "
                        + "[ -r \"$z/type\" ] && [ -r \"$z/temp\" ] || continue; "
                        + "read -r t < \"$z/type\" 2>/dev/null || continue; "
                        + "case \"$t\" in *battery*|*usb*|*skin*|*charger*|*pmic*) continue ;; "
                        + "*cpu*|*ap*|*soc*|*tsens*|*big*|*prime*|*cluster*|*exynos*) SOC_ZONE=\"$z\"; break ;; esac; "
                        + "done; [ -z \"$SOC_ZONE\" ] && SOC_ZONE=/sys/class/thermal/thermal_zone0; fi; "
                        + "read -r stat_line < /proc/stat 2>/dev/null && printf 'STAT:%s\\n' \"$stat_line\"; "
                        + "max_cpu=0; for f in /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq; do "
                        + "[ -r \"$f\" ] || continue; read -r v < \"$f\" 2>/dev/null || continue; "
                        + "if [ \"$v\" -gt \"$max_cpu\" ] 2>/dev/null; then max_cpu=\"$v\"; fi; done; "
                        + "printf 'CPUF:%s\\n' \"$max_cpu\"; "
                        + "for g in /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage /sys/kernel/gpu/gpu_busy; do "
                        + "if [ -r \"$g\" ]; then read -r gv < \"$g\" 2>/dev/null && printf 'GPUB:%s\\n' \"$gv\"; break; fi; done; "
                        + "for gf in /sys/class/kgsl/kgsl-3d0/devfreq/cur_freq /sys/class/kgsl/kgsl-3d0/clock_mhz /sys/kernel/gpu/gpu_clock; do "
                        + "if [ -r \"$gf\" ]; then read -r gfv < \"$gf\" 2>/dev/null && printf 'GPUF:%s\\n' \"$gfv\"; break; fi; done; "
                        + "if [ -r \"$SOC_ZONE/temp\" ]; then read -r st < \"$SOC_ZONE/temp\" 2>/dev/null && printf 'SOCT:%s\\n' \"$st\"; fi");
        if (includeHealth) {
            sb.append(
                    "; for ha in /sys/class/power_supply/battery/batt_asoc /sys/class/power_supply/battery/health_percent; do "
                            + "if [ -r \"$ha\" ]; then read -r hav < \"$ha\" 2>/dev/null && printf 'ASOC:%s\\n' \"$hav\"; break; fi; done; "
                            + "for cy in /sys/class/power_supply/battery/fg_cycle /sys/class/power_supply/battery/cycle_count /sys/class/power_supply/battery/batt_charge_count; do "
                            + "if [ -r \"$cy\" ]; then read -r cyv < \"$cy\" 2>/dev/null && printf 'CYC:%s\\n' \"$cyv\"; break; fi; done");
        }
        return sb.toString();
    }

    private record ShellResult(boolean ok, int exitCode, String output) {}

    private static final class PersistentSuShell {
        private final AtomicInteger seq = new AtomicInteger(1);
        private final ScheduledExecutorService reaper =
                Executors.newSingleThreadScheduledExecutor(
                        r -> {
                            Thread t = new Thread(r, "Dressroom-su-reaper");
                            t.setDaemon(true);
                            return t;
                        });
        private final ExecutorService readerPool =
                Executors.newSingleThreadExecutor(
                        r -> {
                            Thread t = new Thread(r, "Dressroom-su-reader");
                            t.setDaemon(true);
                            return t;
                        });

        private Process process;
        private BufferedWriter stdin;
        private BufferedReader stdout;
        private ScheduledFuture<?> idleCloseFuture;

        synchronized ShellResult exec(String command, long timeoutMs) {
            if (command == null || command.isEmpty()) {
                return new ShellResult(false, -1, "");
            }
            cancelIdleClose();
            try {
                if (!ensureOpen()) {
                    return new ShellResult(false, -1, "su unavailable");
                }
                int id = seq.getAndIncrement();
                String marker = "__DR_SENTINEL_" + id + "__ ";
                stdin.write(command);
                stdin.write("\nprintf '\\n");
                stdin.write(marker);
                stdin.write("%d\\n' $?\n");
                stdin.flush();

                Future<ShellResult> future =
                        readerPool.submit(
                                (Callable<ShellResult>) () -> readUntilMarker(marker));
                ShellResult res = future.get(timeoutMs, TimeUnit.MILLISECONDS);
                if (!res.ok) {
                    close();
                } else {
                    scheduleIdleClose();
                }
                return res;
            } catch (TimeoutException | InterruptedException | ExecutionException | IOException error) {
                if (error instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                close();
                return new ShellResult(false, -1, "");
            }
        }

        private ShellResult readUntilMarker(String marker) throws IOException {
            StringBuilder out = new StringBuilder();
            String line;
            while ((line = stdout.readLine()) != null) {
                if (line.startsWith(marker)) {
                    int exitCode = 0;
                    try {
                        exitCode = Integer.parseInt(line.substring(marker.length()).trim());
                    } catch (NumberFormatException ignored) {
                    }
                    return new ShellResult(true, exitCode, out.toString());
                }
                if (out.length() < 16_384 && line.length() <= MAX_LINE_LENGTH) {
                    if (out.length() > 0) out.append('\n');
                    out.append(line);
                }
            }
            return new ShellResult(false, -1, out.toString());
        }

        private boolean ensureOpen() {
            if (process != null && process.isAlive()) return true;
            close();
            try {
                process =
                        new ProcessBuilder("su")
                                .redirectError(new File("/dev/null"))
                                .start();
                stdin =
                        new BufferedWriter(
                                new OutputStreamWriter(
                                        process.getOutputStream(), StandardCharsets.UTF_8));
                stdout =
                        new BufferedReader(
                                new InputStreamReader(
                                        process.getInputStream(), StandardCharsets.UTF_8));
                return true;
            } catch (IOException error) {
                close();
                return false;
            }
        }

        private void cancelIdleClose() {
            if (idleCloseFuture != null) {
                idleCloseFuture.cancel(false);
                idleCloseFuture = null;
            }
        }

        private void scheduleIdleClose() {
            cancelIdleClose();
            idleCloseFuture = reaper.schedule(this::close, IDLE_SHUTDOWN_MS, TimeUnit.MILLISECONDS);
        }

        synchronized void close() {
            cancelIdleClose();
            if (stdin != null) {
                try {
                    stdin.close();
                } catch (IOException ignored) {
                }
                stdin = null;
            }
            if (stdout != null) {
                try {
                    stdout.close();
                } catch (IOException ignored) {
                }
                stdout = null;
            }
            if (process != null) {
                process.destroyForcibly();
                process = null;
            }
        }
    }
}
