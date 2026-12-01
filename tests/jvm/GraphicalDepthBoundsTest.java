package dev.denver.dressroomadvanced;

public final class GraphicalDepthBoundsTest {
    private static int checks;
    private static float[] identity() { return new float[]{1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1}; }
    private static void equal(GraphicalDepthBounds.Box actual, GraphicalDepthBounds.Box expected, String message) {
        if (!actual.equals(expected)) throw new AssertionError(message + ": " + actual + " != " + expected);
        checks++;
    }
    private static GraphicalDepthBounds.Box project(float[] projection, float[] world, float x, float y, float z,
            float hx, float hy, float hz) {
        return GraphicalDepthBounds.project(projection,world,x,y,z,hx,hy,hz,1000,2000);
    }
    public static void main(String[] args) {
        float[] identity=identity();
        equal(project(identity,identity,0,0,0,.5f,.25f,.1f),new GraphicalDepthBounds.Box(248,748,752,1252),"Orthographic bounds/padding");
        float[] world=identity(); world[12]=.25f; world[13]=-.5f;
        equal(project(identity,world,0,0,0,.5f,.25f,.1f),new GraphicalDepthBounds.Box(373,248,877,752),"World translation");
        world=identity(); world[0]=0; world[1]=1; world[4]=-1; world[5]=0;
        equal(project(identity,world,0,0,0,.5f,.25f,.1f),new GraphicalDepthBounds.Box(373,498,627,1502),"World rotation");
        equal(project(identity,identity,4,0,0,.5f,.25f,.1f),new GraphicalDepthBounds.Box(1000,748,1000,1252),"Offscreen subject");
        equal(project(identity,identity,0,0,-1,.1f,.1f,.2f),GraphicalDepthBounds.full(1000,2000),"Near-plane intersection must not truncate");
        float[] perspective=identity(); perspective[15]=0; perspective[11]=-1;
        equal(project(perspective,identity,0,0,0,.1f,.1f,.2f),GraphicalDepthBounds.full(1000,2000),"Behind-camera bounds must fall back safely");
        world=identity(); world[12]=Float.NaN;
        equal(project(identity,world,0,0,0,.1f,.1f,.1f),GraphicalDepthBounds.full(1000,2000),"Nonfinite transform");
        var empty=new GraphicalDepthBounds.Box(0,0,0,0);
        var first=new GraphicalDepthBounds.Box(10,20,30,40);
        equal(empty.union(first),first,"Empty union");
        equal(first.union(new GraphicalDepthBounds.Box(15,10,50,35)),new GraphicalDepthBounds.Box(10,10,50,40),"Multiple subject union");
        System.out.println("Graphical depth bounds: " + checks + " checks pass");
    }
}
