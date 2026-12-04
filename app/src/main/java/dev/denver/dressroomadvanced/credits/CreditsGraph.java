package dev.denver.dressroomadvanced;

/** Small spring graph in local coordinates. No Android objects or per-step allocations. */
final class CreditsGraph {
    final float[] x, y, vx, vy, homeX, homeY, radius;
    private final float[] forceX, forceY, lengths;
    private boolean initialized;
    int dragged = -1;

    CreditsGraph(int count) {
        x = new float[count]; y = new float[count];
        vx = new float[count]; vy = new float[count];
        homeX = new float[count]; homeY = new float[count]; radius = new float[count];
        forceX = new float[count]; forceY = new float[count]; lengths = new float[count];
    }
    void layout(float orbitX, float orbitY, float offsetX, float offsetY, boolean reset) {
        homeX[0] = offsetX; homeY[0] = offsetY;
        for (int i = 1; i < x.length; i++) {
            double angle = Math.toRadians(-30 + (i - 1) * 360f / (x.length - 1));
            homeX[i] = offsetX + (float) Math.cos(angle) * orbitX;
            homeY[i] = offsetY + (float) Math.sin(angle) * orbitY;
            lengths[i] = (float) Math.hypot(homeX[i] - offsetX, homeY[i] - offsetY);
        }
        if (!initialized || reset) snap();
        initialized = true;
    }
    void snap() {
        for (int i = 0; i < x.length; i++) {
            if (i != dragged) { x[i] = homeX[i]; y[i] = homeY[i]; vx[i] = vy[i] = 0; }
        }
    }
    void dragTo(int node, float px, float py) {
        dragged = node;
        x[node] = px; y[node] = py;
        vx[node] = vy[node] = 0;
    }
    void release() {
        if (dragged >= 0) {
            homeX[dragged] = x[dragged]; homeY[dragged] = y[dragged];
        }
        dragged = -1;
    }
    void pan(float dx, float dy) {
        for (int i = 0; i < x.length; i++) {
            homeX[i] += dx; homeY[i] += dy;
            float follow = i == 0 ? 1 : .9f;
            x[i] += dx * follow; y[i] += dy * follow;
            // Only branches carry a little inertia; the grabbed center follows the hand.
            if (i != 0) { vx[i] += dx * 3; vy[i] += dy * 3; }
        }
    }
    void translate(float dx, float dy) {
        for (int i = 0; i < x.length; i++) {
            homeX[i] += dx; homeY[i] += dy;
            x[i] += dx; y[i] += dy;
        }
    }
    void fling(int node, float velocityX, float velocityY) {
        vx[node] = Math.max(-1800, Math.min(1800, velocityX * .3f));
        vy[node] = Math.max(-1800, Math.min(1800, velocityY * .3f));
    }
    void step(float seconds) {
        // Bound catch-up after a stall; small substeps keep high-refresh gestures stable.
        int steps = Math.max(1, (int) Math.ceil(Math.min(.05f, Math.max(0, seconds)) * 120));
        float dt = Math.min(.05f, Math.max(0, seconds)) / steps;
        for (int step = 0; step < steps; step++) advance(dt);
    }
    private void advance(float dt) {
        for (int i = 0; i < x.length; i++) {
            forceX[i] = (homeX[i] - x[i]) * 75 - vx[i] * 17;
            forceY[i] = (homeY[i] - y[i]) * 75 - vy[i] * 17;
        }
        for (int i = 1; i < x.length; i++) {
            float dx = x[i] - x[0], dy = y[i] - y[0];
            float distance = Math.max(1, (float) Math.hypot(dx, dy));
            float spring = (distance - lengths[i]) * 95 / distance;
            forceX[i] -= dx * spring; forceY[i] -= dy * spring;
            forceX[0] += dx * spring * .35f; forceY[0] += dy * spring * .35f;
        }
        for (int i = 0; i < x.length; i++) for (int j = i + 1; j < x.length; j++) {
            float dx = x[j] - x[i], dy = y[j] - y[i];
            float distance = (float) Math.hypot(dx, dy);
            float overlap = radius[i] + radius[j] + 8 - distance;
            if (overlap > 0) {
                if (distance < .01f) { dx = 1; dy = 0; distance = 1; }
                float repulsion = overlap * 55 / distance;
                forceX[i] -= dx * repulsion; forceY[i] -= dy * repulsion;
                forceX[j] += dx * repulsion; forceY[j] += dy * repulsion;
            }
        }
        for (int i = 0; i < x.length; i++) if (i != dragged) {
            vx[i] += forceX[i] * dt; vy[i] += forceY[i] * dt;
            x[i] += vx[i] * dt; y[i] += vy[i] * dt;
        }
    }
}
