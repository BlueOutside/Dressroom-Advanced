package dev.denver.dressroomadvanced;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** One bounded native foreground matte. Client lease and producer frame use separate fields. */
final class GraphicalDepthPacket {
    static final int MAX_SIDE = 512, HEADER = 64, SIZE = HEADER + MAX_SIDE * MAX_SIDE;
    private static final VarHandle INTS = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());
    private static final VarHandle LONGS = MethodHandles.byteBufferViewVarHandle(long[].class, ByteOrder.nativeOrder());
    record Frame(int revision, int wallpaper, int which, int width, int height,
            boolean supported, byte[] alpha) {}

    static void lease(ByteBuffer memory, long until) { LONGS.setVolatile(memory, 40, until); }
    static boolean leased(ByteBuffer memory, long now) {
        long until = (long) LONGS.getVolatile(memory, 40);
        return until > now && until - now <= 2000L;
    }
    static boolean write(ByteBuffer memory, int wallpaper, int which, int width, int height,
            boolean supported, byte[] alpha) {
        if (memory.capacity() != SIZE || wallpaper < 0 || (which & 3) != 2
                || width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE
                || alpha == null || alpha.length != width * height) return false;
        int sequence = (int) INTS.getVolatile(memory, 0);
        if ((sequence & 1) != 0 || !INTS.compareAndSet(memory, 0, sequence, sequence + 1)) return false;
        int next = sequence + 2;
        if (next == 0) next = 2;
        memory.putInt(4, wallpaper); memory.putInt(8, which);
        memory.putInt(12, width); memory.putInt(16, height);
        memory.putInt(20, supported ? 1 : 0);
        memory.position(HEADER); memory.put(alpha);
        INTS.setVolatile(memory, 0, next);
        return true;
    }
    static Frame read(ByteBuffer memory, int after) {
        if (memory.capacity() != SIZE) return null;
        int sequence = (int) INTS.getVolatile(memory, 0);
        if (sequence == 0 || sequence == after || (sequence & 1) != 0) return null;
        int wallpaper = memory.getInt(4), which = memory.getInt(8);
        int width = memory.getInt(12), height = memory.getInt(16);
        boolean supported = memory.getInt(20) == 1;
        if (wallpaper < 0 || (which & 3) != 2 || (which & ~63) != 0
                || Integer.bitCount(which & 60) > 1 || width <= 0 || height <= 0
                || width > MAX_SIDE || height > MAX_SIDE) return null;
        byte[] alpha = new byte[width * height];
        memory.position(HEADER); memory.get(alpha);
        VarHandle.acquireFence();
        if (sequence != (int) INTS.getVolatile(memory, 0)) return null;
        return new Frame(sequence, wallpaper, which, width, height, supported, alpha);
    }
}
