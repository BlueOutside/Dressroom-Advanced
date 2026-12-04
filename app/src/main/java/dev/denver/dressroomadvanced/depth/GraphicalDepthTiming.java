package dev.denver.dressroomadvanced;

/** Module work cadence; this never changes Samsung's display or AOD tick policy. */
final class GraphicalDepthTiming {
    private long settlingSince = -1;
    private boolean visible, settled;

    void update(long now, boolean visible, boolean editor, boolean interactive) {
        this.visible = visible;
        if (!visible || editor || interactive) settlingSince = -1;
        else if (settlingSince < 0) settlingSince = now;
        settled = visible && settlingSince >= 0 && now - settlingSince >= 1500;
    }

    boolean followsVsync() { return visible && !settled; }
    // Visible AOD still needs the publisher heartbeat (expires after 1500 ms).
    int readDelayMs() { return settled ? 250 : 2; }
}
