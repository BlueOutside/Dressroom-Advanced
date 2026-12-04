package dev.denver.dressroomadvanced;

public final class CreditsGraphTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static CreditsGraph scene() {
        CreditsGraph graph = new CreditsGraph(7);
        for (int i = 0; i < graph.radius.length; i++) graph.radius[i] = i == 0 ? 64 : 34;
        graph.layout(160, 160, 0, 0, true);
        return graph;
    }
    public static void main(String[] args) {
        CreditsGraph graph = scene();
        float neighborX = graph.x[0], neighborY = graph.y[0];
        graph.dragTo(1, graph.x[1] + 130, graph.y[1] + 70);
        float heldX = graph.x[1], heldY = graph.y[1];
        for (int i = 0; i < 60; i++) graph.step(1f / 120);
        check(graph.x[1] == heldX && graph.y[1] == heldY, "Dragged node left the finger");
        check(Math.hypot(graph.x[0] - neighborX, graph.y[0] - neighborY) > 1,
                "Connected node did not respond to pulling a branch");
        graph.release();
        for (int i = 0; i < 1200; i++) graph.step(1f / 120);
        for (int i = 0; i < graph.x.length; i++) {
            check(Float.isFinite(graph.x[i]) && Float.isFinite(graph.y[i]), "Graph became non-finite");
            check(Math.hypot(graph.vx[i], graph.vy[i]) < .02, "Springs did not settle");
        }
        CreditsGraph a = scene(), b = scene();
        float grabbedX = a.x[0], grabbedY = a.y[0];
        a.pan(40, -25);
        check(a.x[0] == grabbedX + 40 && a.y[0] == grabbedY - 25,
                "Whole-graph dragging lagged behind the hand");
        a.layout(160, 160, 0, 0, true);
        a.layout(160, 160, 100, -60, false);
        b.layout(160, 160, 100, -60, false);
        for (int i = 0; i < 120; i++) a.step(1f / 60);
        for (int i = 0; i < 240; i++) b.step(1f / 120);
        for (int i = 0; i < a.x.length; i++) {
            check(Math.abs(a.x[i] - b.x[i]) < .1 && Math.abs(a.y[i] - b.y[i]) < .1,
                    "Graph behavior changed with display refresh rate");
        }
        a.dragTo(2, 0, 0);
        a.snap();
        check(a.x[2] == 0 && a.y[2] == 0, "Reduced motion moved the held node");
        a.release();
        a.layout(160, 160, 0, 0, false);
        a.snap();
        check(a.x[0] == 0 && a.y[0] == 0, "Reset did not restore the center");
        a.dragTo(1, a.x[0], a.y[0]);
        a.release();
        for (int i = 0; i < 200; i++) a.step(5);
        check(Float.isFinite(a.x[1]) && Float.isFinite(a.y[1]), "Stall/overlap destabilized the graph");
        System.out.println("Credits graph drag, coupling, settling, reset and refresh-rate checks pass.");
    }
}
