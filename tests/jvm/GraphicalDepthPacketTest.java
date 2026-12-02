package dev.denver.dressroomadvanced;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class GraphicalDepthPacketTest {
    private static int checks;
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); checks++; }
    public static void main(String[] args) throws Exception {
        ByteBuffer data = ByteBuffer.allocateDirect(GraphicalDepthPacket.bytes(64, 32)).order(ByteOrder.nativeOrder());
        GraphicalDepthPacket.initialize(data, 64, 32);
        check(!GraphicalDepthPacket.complete(data, 0), "Unwritten frame accepted");
        check(!GraphicalDepthPacket.wanted(data, 100), "Capture without a consumer");
        check(GraphicalDepthScene.canonicalPackage("com.samsung.android.wallpaper.content.stairs85.zip")
                .equals("com.samsung.android.wallpaper.content.stairs85"), "Samsung preview cache suffix leaked into source ID");
        check(GraphicalDepthScene.canonicalPackage("com.samsung.android.wallpaper.content.basketball85")
                .equals("com.samsung.android.wallpaper.content.basketball85"), "Unpacked source ID changed");
        check(GraphicalDepthScene.canonicalPackage("com.samsung.android.wallpaper.content.other.zip").isEmpty(), "Unknown family claimed mesh support");
        byte[] mask = {1,2,3};
        check(GraphicalDepthScene.foregroundPieces("com.samsung.android.wallpaper.content.gate85")
                .equals(java.util.Set.of("Object_02","Object_03")),"Gate background planes classified as subject");
        check(GraphicalDepthScene.foregroundPieces("com.samsung.android.wallpaper.content.geometry85")
                .equals(java.util.Set.of("Object_08","Object_09")),"Geometry background planes classified as subject");
        check(GraphicalDepthScene.foregroundPieces("com.samsung.android.wallpaper.content.basketball85").isEmpty(),
                "Physical actor selection changed");
        check(GraphicalDepthScene.ownsMask("stairs", "stairs", mask, mask.clone()), "Native graphical seed was rejected by the editor");
        check(!GraphicalDepthScene.ownsMask("stairs", "basketball", mask, mask), "Another scene's seed was reused");
        check(!GraphicalDepthScene.ownsMask("", "", mask, mask), "Unbound seed was accepted");
        check(!GraphicalDepthScene.ownsMask("stairs", "stairs", mask, new byte[]{3,2,1}), "Another detector's mask was accepted");
        check(!GraphicalDepthScene.ownsMask("stairs", "stairs", null, null), "Missing graphical mask accepted");
        GraphicalDepthPacket.heartbeat(data, Integer.MAX_VALUE - 100);
        check(GraphicalDepthPacket.wanted(data, Integer.MIN_VALUE + 100), "Uptime wrap rejected");
        check(!GraphicalDepthPacket.wanted(data, Integer.MIN_VALUE + 1600), "Expired client still captures");
        int first = GraphicalDepthPacket.begin(data);
        check(!GraphicalDepthPacket.complete(data, GraphicalDepthPacket.sequence(data)), "In-progress frame accepted");
        GraphicalDepthPacket.finish(data, first, 64, 32);
        check(GraphicalDepthPacket.complete(data, first) && data.getInt(4) == 64 && data.getInt(8) == 32, "Frame dimensions lost");
        int overwriting = GraphicalDepthPacket.begin(data);
        check(!GraphicalDepthPacket.complete(data, first), "Overwritten frame accepted");
        check(GraphicalDepthPacket.pin(data) == 0, "Reader pinned an in-progress GPU write");
        GraphicalDepthPacket.finish(data, overwriting, 64, 32);
        int pinned = GraphicalDepthPacket.pin(data);
        check(pinned != 0, "Completed snapshot cannot be pinned");
        check(GraphicalDepthPacket.begin(data) == 0, "GPU writer overwrote a pinned reader");
        check(GraphicalDepthPacket.complete(data, pinned), "Pinned snapshot changed");
        GraphicalDepthPacket.unpin(data);
        // Stale reader pin recovery: active pin blocks writes, crashed reader pin (> STALE_PIN_MS) is reclaimed.
        int timedPin = GraphicalDepthPacket.pin(data, 1000);
        check(timedPin != 0, "Timed snapshot pin failed");
        check(GraphicalDepthPacket.begin(data, 1100) == 0, "Active timed pin was overwritten early");
        int reclaimed = GraphicalDepthPacket.begin(data, 1000 + (int) GraphicalDepthPacket.STALE_PIN_MS);
        check(reclaimed != 0, "Dead consumer pin permanently deadlocked GPU writes");
        GraphicalDepthPacket.finish(data, reclaimed, 64, 32);
        int readerPin = GraphicalDepthPacket.pin(data, 2000);
        check(readerPin == reclaimed, "Consumer could not pin after stale pin recovery");
        check(GraphicalDepthPacket.pin(data, 2000 + (int) GraphicalDepthPacket.STALE_PIN_MS) == reclaimed,
                "Second consumer could not recover an abandoned reader pin");
        GraphicalDepthPacket.unpin(data);
        data.putInt(12,GraphicalDepthPacket.FULL_FRAME_MAGIC);
        check(GraphicalDepthPacket.pin(data)!=0,"Previous full-frame publisher was rejected after update");
        GraphicalDepthPacket.unpin(data);
        check(!GraphicalDepthPacket.readable(0x47445031) && !GraphicalDepthPacket.readable(0x47445034),
                "Incompatible protocol accepted");
        data.putInt(12,GraphicalDepthPacket.MAGIC);
        int roiSequence = GraphicalDepthPacket.begin(data);
        GraphicalDepthPacket.finish(data, roiSequence, 64, 32, 7, 9, 20, 12);
        int roiPin = GraphicalDepthPacket.pin(data);
        check(roiPin == roiSequence && data.getInt(32) == 7 && data.getInt(36) == 9
                && data.getInt(40) == 20 && data.getInt(44) == 12, "Cropped frame coordinates lost");
        GraphicalDepthPacket.unpin(data);
        roiSequence = GraphicalDepthPacket.begin(data);
        GraphicalDepthPacket.finish(data, roiSequence, 64, 32, 0, 0, 0, 0);
        check(GraphicalDepthPacket.complete(data,roiSequence) && data.getInt(40) == 0 && data.getInt(44) == 0,
                "Offscreen subject did not publish an empty frame");
        for (int[] size : new int[][]{{0,1},{1,0},{-1,2},{4097,1},{4096,4096},{1,Integer.MAX_VALUE},{Integer.MAX_VALUE,Integer.MAX_VALUE}}) {
            boolean rejected = false;
            try { GraphicalDepthPacket.bytes(size[0], size[1]); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "Unbounded frame accepted");
        }
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread writer = new Thread(() -> {
            for (int n = 1; n <= 2000; n++) {
                int sequence = GraphicalDepthPacket.begin(data);
                for (int i = GraphicalDepthPacket.HEADER; i < data.capacity(); i += 4) data.putInt(i, n);
                GraphicalDepthPacket.finish(data, sequence, 64, 32);
            }
            running.set(false);
        });
        writer.start(); int complete = 0;
        while (running.get() || complete == 0) {
            int sequence = GraphicalDepthPacket.sequence(data);
            if (sequence == 0 || (sequence & 1) != 0) continue;
            int value = data.getInt(GraphicalDepthPacket.HEADER); boolean consistent = true;
            for (int i = GraphicalDepthPacket.HEADER; i < data.capacity(); i += 4) consistent &= data.getInt(i) == value;
            if (GraphicalDepthPacket.complete(data, sequence)) { check(consistent, "Torn frame accepted"); complete++; }
        }
        writer.join();
        System.out.println("Graphical depth packet: " + checks + " checks pass");
    }
}
