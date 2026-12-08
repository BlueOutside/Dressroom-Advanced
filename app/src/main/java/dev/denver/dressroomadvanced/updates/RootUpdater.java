package dev.denver.dressroomadvanced;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Optional root helpers to install updates silently and relaunch scoped host processes. */
final class RootUpdater {
    static final List<String> HOOKED_PACKAGES =
            List.of(
                    "com.samsung.android.app.dressroom",
                    "com.samsung.android.app.aodservice",
                    "com.samsung.android.app.clockpack",
                    "com.samsung.android.wallpaper.live",
                    "com.android.systemui");
    private static final int MAX_OUTPUT_BYTES = 8192;

    record CommandResult(int exitCode, String output, boolean timedOut) {}

    private RootUpdater() {}

    static String shellQuote(String value) {
        if (value == null
                || value.indexOf('\0') >= 0
                || value.indexOf('\r') >= 0
                || value.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Unsupported shell argument");
        }
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    static String installCommand(String apkPath, long sizeBytes) {
        if (apkPath == null || apkPath.isEmpty()) {
            throw new IllegalArgumentException("APK path is missing");
        }
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("APK size must be positive");
        }
        // Terminate option parsing before the stdin path. Samsung treats a bare '-' as an option.
        return "cat " + shellQuote(apkPath) + " | cmd package install -r -S " + sizeBytes + " -- -";
    }

    /**
     * Stops every process of the scoped host packages so they load the new module.
     *
     * <p>The listing asks for {@code ARGS}, the full command line, rather than {@code NAME}: NAME
     * PIDs come from a pure POSIX shell pipeline instead of awk or a heredoc: stock Android shells
     * can omit awk, and mksh needs a writable temporary directory for a heredoc. A process that
     * outlives TERM is escalated to KILL instead of being reported as restarted.
     */
    static String relaunchCommand() {
        String packages =
                String.join(" ", HOOKED_PACKAGES.stream().map(RootUpdater::shellQuote).toList());
        return """
                proc_list=$(ps -A -o PID,ARGS) || exit 1
                failed=0
                pending=
                for target in @PACKAGES@
                do
                    pids=$(printf '%s\\n' "$proc_list" | while read -r pid cmd rest
                    do
                        case "$pid" in ''|*[!0-9]*) continue ;; esac
                        case "$cmd" in "$target"|"$target":*) printf '%s\\n' "$pid" ;; esac
                    done)
                    if [ -z "$pids" ]; then
                        printf 'No process for %s\\n' "$target"
                        continue
                    fi
                    for pid in $pids
                    do
                        if kill -TERM "$pid" 2>/dev/null; then
                            printf 'Restarted %s (pid %s)\\n' "$target" "$pid"
                            pending="$pending $pid:$target"
                        elif kill -0 "$pid" 2>/dev/null; then
                            printf 'Could not stop %s (pid %s)\\n' "$target" "$pid"
                            failed=1
                        fi
                    done
                done
                tries=0
                while [ -n "$pending" ] && [ "$tries" -lt 6 ]
                do
                    sleep 0.25
                    tries=$((tries + 1))
                    alive=
                    for entry in $pending
                    do
                        if kill -0 "${entry%%:*}" 2>/dev/null; then alive="$alive $entry"; fi
                    done
                    pending=$alive
                done
                for entry in $pending
                do
                    pid=${entry%%:*}
                    target=${entry#*:}
                    if kill -KILL "$pid" 2>/dev/null; then
                        printf 'Force-stopped %s (pid %s)\\n' "$target" "$pid"
                    elif kill -0 "$pid" 2>/dev/null; then
                        printf 'Could not stop %s (pid %s)\\n' "$target" "$pid"
                        failed=1
                    fi
                done
                exit "$failed"
                """
                .replace("@PACKAGES@", packages);
    }

    static boolean isRootOutput(CommandResult result) {
        return result != null
                && !result.timedOut()
                && result.exitCode() == 0
                && result.output() != null
                && result.output().contains("uid=0");
    }

    static boolean isInstallSuccess(CommandResult result) {
        return result != null
                && !result.timedOut()
                && result.exitCode() == 0
                && result.output() != null
                && result.output().contains("Success")
                && !result.output().contains("Failure");
    }

    static CommandResult rootStatus() {
        return runSu("id", 15_000L);
    }

    static boolean hasRoot() {
        return isRootOutput(rootStatus());
    }

    static CommandResult installApk(File apk) {
        if (apk == null || !apk.isFile() || apk.length() <= 0) {
            throw new IllegalArgumentException("Update APK is missing or empty");
        }
        return runSu(installCommand(apk.getAbsolutePath(), apk.length()), 60_000L);
    }

    static CommandResult relaunchHookedProcesses() {
        return runSu(relaunchCommand(), 6_000L);
    }

    private static CommandResult runSu(String command, long timeoutMs) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            process.getOutputStream().close();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            InputStream stream = process.getInputStream();
            Thread reader = new Thread(() -> drain(stream, buffer), "root-updater-io");
            reader.setDaemon(true);
            reader.start();
            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                reader.join(500L);
                return new CommandResult(-1, buffer.toString(StandardCharsets.UTF_8), true);
            }
            reader.join(500L);
            return new CommandResult(
                    process.exitValue(), buffer.toString(StandardCharsets.UTF_8), false);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            return new CommandResult(-1, "Interrupted", false);
        } catch (IOException error) {
            if (process != null) process.destroyForcibly();
            return new CommandResult(
                    -1, error.getMessage() == null ? "IOException" : error.getMessage(), false);
        }
    }

    private static void drain(InputStream stream, ByteArrayOutputStream buffer) {
        byte[] chunk = new byte[1024];
        try {
            int count;
            while ((count = stream.read(chunk)) != -1) {
                int remaining = MAX_OUTPUT_BYTES - buffer.size();
                if (remaining > 0) {
                    buffer.write(chunk, 0, Math.min(count, remaining));
                }
            }
        } catch (IOException ignored) {
        }
    }
}
