package dev.denver.dressroomadvanced.lyrics;

/** Monotonic media time, independent of scrolling and presentation animation. */
public final class LyricsPlaybackClock {
    private static final long SEEK_ACK_TIMEOUT_MS = 1500L;
    private long position, updatedAt, receivedAt;
    private float speed;
    private boolean playing, initialized;
    private long seekPosition = -1L, seekStarted, seekSampled;

    public void reset() {
        position = updatedAt = receivedAt = 0L;
        speed = 0f; playing = initialized = false; seekPosition = -1L;
    }

    public void seek(long targetMs, long now) {
        seekPosition = Math.max(0L, targetMs);
        seekStarted = seekSampled = now;
    }

    /** Returns false for a reordered sample in the same playback state. */
    public boolean update(long positionMs, long updateElapsed, float playbackSpeed,
            boolean isPlaying, long now) {
        if (initialized && playing == isPlaying && updateElapsed > 0L
                && updatedAt > 0L && updateElapsed < updatedAt) return false;
        long pending = seekPosition >= 0L ? positionAt(now) : -1L;
        float rate = Float.isFinite(playbackSpeed) ? playbackSpeed : 1f;
        boolean repeatWithoutTimestamp = initialized && updateElapsed <= 0L && updatedAt <= 0L
                && position == Math.max(0L, positionMs) && playing == isPlaying && speed == rate;
        position = Math.max(0L, positionMs);
        updatedAt = updateElapsed;
        if (!repeatWithoutTimestamp) receivedAt = now;
        speed = rate;
        playing = isPlaying; initialized = true;
        if (seekPosition >= 0L) {
            long actual = project(position, updatedAt > 0L ? updatedAt : receivedAt, speed, playing, now);
            boolean fresh = updateElapsed <= 0L || updateElapsed >= seekStarted;
            if (now - seekStarted >= SEEK_ACK_TIMEOUT_MS
                    || fresh && Math.abs(actual - pending) <= 500L) {
                seekPosition = -1L;
            } else {
                // Pause/speed changes affect the optimistic seek from this instant onward.
                seekPosition = pending; seekSampled = now;
            }
        }
        return true;
    }

    public long positionAt(long now) {
        if (seekPosition >= 0L && now - seekStarted < SEEK_ACK_TIMEOUT_MS)
            return project(seekPosition, seekSampled, speed, playing, now);
        seekPosition = -1L;
        // A provider with no timestamp is anchored to receipt, never to boot time.
        return project(position, updatedAt > 0L ? updatedAt : receivedAt, speed, playing, now);
    }

    public static long project(long position, long updatedAt, float speed, boolean playing, long now) {
        double result = Math.max(0L, position);
        if (playing && updatedAt > 0L) {
            float rate = Float.isFinite(speed) ? speed : 1f;
            result += Math.max(0L, now - updatedAt) * (double) rate;
        }
        return result >= Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0L, Math.round(result));
    }
}
