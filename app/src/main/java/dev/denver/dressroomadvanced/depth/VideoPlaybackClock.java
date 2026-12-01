package dev.denver.dressroomadvanced;

/**
 * Phase-locked video playback timestamp estimator shared by lockscreen and editor sync loops.
 *
 * <p>{@code SemMediaPlayer.getCurrentPosition()} often updates in coarse 30-50 ms steps across IPC.
 * Anchoring to VSync uptime and smoothly correcting small drift yields monotonic frame-by-frame
 * advancement at 60/120 Hz while snapping immediately on seeks, loop wraps, and resume.
 */
final class VideoPlaybackClock {
    private static final long SNAP_THRESHOLD_MS = 45L;
    private static final long LOOP_WRAP_DROP_MS = 200L;

    private boolean hasAnchor;
    private double anchorPtsMs;
    private long anchorUptimeMs;
    private int lastRawPtsMs = -1;

    synchronized void reset(int ptsMs, long nowUptimeMs) {
        int clamped = Math.max(0, ptsMs);
        hasAnchor = true;
        anchorPtsMs = clamped;
        anchorUptimeMs = nowUptimeMs;
        lastRawPtsMs = clamped;
    }

    synchronized void invalidate() {
        hasAnchor = false;
        lastRawPtsMs = -1;
    }

    synchronized int sample(int rawPtsMs, boolean playing, long nowUptimeMs, int durationMs) {
        if (!playing) {
            if (rawPtsMs >= 0) {
                reset(rawPtsMs, nowUptimeMs);
            }
            int held = hasAnchor ? Math.max(0, (int) Math.round(anchorPtsMs)) : Math.max(0, rawPtsMs);
            return wrap(held, durationMs);
        }

        if (rawPtsMs >= 0) {
            if (!hasAnchor) {
                reset(rawPtsMs, nowUptimeMs);
            } else if (rawPtsMs != lastRawPtsMs) {
                long elapsed = Math.max(0L, nowUptimeMs - anchorUptimeMs);
                double predicted = anchorPtsMs + elapsed;
                boolean looped =
                        durationMs > 0
                                && lastRawPtsMs >= 0
                                && rawPtsMs + LOOP_WRAP_DROP_MS < lastRawPtsMs;
                if (looped) {
                    anchorPtsMs = rawPtsMs;
                    anchorUptimeMs = nowUptimeMs;
                } else {
                    double wrappedPred =
                            durationMs > 0 ? ((predicted % durationMs) + durationMs) % durationMs : predicted;
                    double error = rawPtsMs - wrappedPred;
                    if (durationMs > 0) {
                        if (error > durationMs * 0.5) error -= durationMs;
                        else if (error < -durationMs * 0.5) error += durationMs;
                    }
                    if (Math.abs(error) > SNAP_THRESHOLD_MS) {
                        anchorPtsMs = rawPtsMs;
                    } else {
                        anchorPtsMs = Math.max(0.0, wrappedPred + error * 0.35);
                    }
                    anchorUptimeMs = nowUptimeMs;
                }
                lastRawPtsMs = rawPtsMs;
            }
        }

        if (!hasAnchor) return 0;
        long elapsed = Math.max(0L, nowUptimeMs - anchorUptimeMs);
        long estimated = Math.round(anchorPtsMs + elapsed);
        return wrap(estimated, durationMs);
    }

    private static int wrap(long ptsMs, int durationMs) {
        long clamped = Math.max(0L, ptsMs);
        if (durationMs > 0) {
            return (int) (clamped % durationMs);
        }
        return (int) Math.min(Integer.MAX_VALUE, clamped);
    }
}
