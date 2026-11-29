package dev.denver.dressroomadvanced;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.ArrayList;

public final class GraphicalDepthTest {
    private static int checks;
    private static void check(boolean value, String why) { if (!value) throw new AssertionError(why); checks++; }
    public static void main(String[] args) {
        ByteBuffer memory = ByteBuffer.allocateDirect(GraphicalDepthPacket.SIZE).order(ByteOrder.nativeOrder());
        check(GraphicalDepthPacket.read(memory, 0) == null, "Unwritten channel exposed a mask");
        GraphicalDepthPacket.lease(memory, 2500);
        check(GraphicalDepthPacket.leased(memory, 1000), "Valid lease rejected");
        check(!GraphicalDepthPacket.leased(memory, 3000), "Expired lease accepted");
        check(!GraphicalDepthPacket.leased(memory, 100), "Unbounded lease accepted");
        byte[] alpha = {0, 1, 127, (byte)255};
        check(GraphicalDepthPacket.write(memory, 91, 6, 2, 2, true, alpha), "Valid native frame rejected");
        var frame = GraphicalDepthPacket.read(memory, 0);
        check(frame != null && Arrays.equals(alpha, frame.alpha()) && frame.wallpaper() == 91
                && frame.which() == 6 && frame.supported(), "Native frame changed identity or opacity");
        check(GraphicalDepthPacket.read(memory, frame.revision()) == null, "Stationary frame duplicated");
        check(GraphicalDepthPacket.leased(memory, 1000), "Producer overwrote the client lease");
        check(!GraphicalDepthPacket.write(memory, 91, 6, 600, 2, true, new byte[1200]), "Oversized mask accepted");
        memory.putInt(0, frame.revision() + 1);
        check(GraphicalDepthPacket.read(memory, 0) == null, "Partial producer frame exposed");
        memory.putInt(0, frame.revision());
        memory.putInt(12, -1);
        check(GraphicalDepthPacket.read(memory, 0) == null, "Corrupt dimensions accepted");
        memory.putInt(12, 2);
        check(GraphicalDepthPacket.write(memory, 92, 18, 2, 2, false, alpha), "Unsupported scene notification rejected");
        frame = GraphicalDepthPacket.read(memory, 0);
        check(frame != null && !frame.supported() && frame.which() == 18, "Unsupported/fold source lost");

        float[] identity = new float[16]; for (int i = 0; i < 16; i += 5) identity[i] = 1;
        float[] translation = identity.clone(); translation[12] = .5f;
        check(Arrays.equals(MeshProjection.multiply(identity, translation), translation), "Matrix multiplication layout differs from libGDX");
        float[] xyz = {-0.5f,-0.5f,0, 0.5f,-0.5f,0, 0,0.5f,0};
        var polygons = new ArrayList<float[]>();
        MeshProjection.triangles(xyz, new short[]{0,1,2}, 0, 3, identity, 100, 200,
                (xy,n) -> polygons.add(Arrays.copyOf(xy,n*2)));
        check(polygons.size() == 1 && polygons.get(0)[0] == 25f && polygons.get(0)[1] == 150f,
                "Native projection or top-down bitmap Y changed");
        polygons.clear();
        float[] behind = identity.clone(); behind[14] = 3;
        MeshProjection.triangles(xyz, new short[]{0,1,2},0,3,behind,100,100,(xy,n)->polygons.add(Arrays.copyOf(xy,n*2)));
        check(polygons.isEmpty(), "Far-clipped triangles survived");
        polygons.clear();
        float[] crossing = {-2,0,0, 0,-.5f,0, 0,.5f,0};
        MeshProjection.triangles(crossing,new short[]{0,1,2},0,3,identity,100,100,(xy,n)->polygons.add(Arrays.copyOf(xy,n*2)));
        check(polygons.size()==1 && polygons.get(0).length==8, "Viewport intersection was not clipped to a polygon");
        for(float coordinate:polygons.get(0)) check(coordinate>=0 && coordinate<=100,"Clipped point outside viewport");
        polygons.clear();
        crossing[0] = Float.NaN;
        MeshProjection.triangles(crossing,new short[]{0,1,2},0,3,identity,100,100,(xy,n)->polygons.add(xy.clone()));
        check(polygons.isEmpty(), "Invalid native geometry reached rendering");
        System.out.println("Native graphical depth: "+checks+" checks passed");
    }
}
