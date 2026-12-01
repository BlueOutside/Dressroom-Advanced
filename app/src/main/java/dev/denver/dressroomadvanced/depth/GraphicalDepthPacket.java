package dev.denver.dressroomadvanced;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** One replaceable RGBA frame. Readers never accept a partially written image. */
final class GraphicalDepthPacket {
    static final int HEADER = 64, MAX_PIXELS = 8 * 1024 * 1024;
    static final int MAGIC = 0x47445033;
    static final int FULL_FRAME_MAGIC = 0x47445032;
    static boolean readable(int magic) { return magic == MAGIC || magic == FULL_FRAME_MAGIC; }
    private static final VarHandle INTS = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.nativeOrder());
    static int bytes(int width, int height) {
        if (width <= 0 || height <= 0 || width > 4096 || height > 4096
                || (long) width * height > MAX_PIXELS) throw new IllegalArgumentException("Graphical frame dimensions");
        return Math.addExact(HEADER, Math.multiplyExact(width * height, 4));
    }
    static int sequence(ByteBuffer data) { return (int) INTS.getVolatile(data, 0); }
    static void initialize(ByteBuffer data, int width, int height) {
        data.putInt(4, width); data.putInt(8, height); data.putInt(12, MAGIC);
    }
    static int pin(ByteBuffer data) {
        if (!readable(data.getInt(12)) || !INTS.compareAndSet(data, 24, 0, 1)) return 0;
        int sequence = sequence(data);
        if (sequence == 0 || (sequence & 1) != 0) { unpin(data); return 0; }
        return sequence;
    }
    static void unpin(ByteBuffer data) { INTS.setVolatile(data, 24, 0); }
    static void invalidate(ByteBuffer data) { data.putInt(20, 1); INTS.setVolatile(data, 0, 0); }
    static void heartbeat(ByteBuffer data, int now) { INTS.setVolatile(data, 16, now); }
    static boolean wanted(ByteBuffer data, int now) {
        int last = (int) INTS.getVolatile(data, 16);
        return last != 0 && Integer.toUnsignedLong(now - last) < 1500;
    }
    static int begin(ByteBuffer data) {
        if (!INTS.compareAndSet(data, 24, 0, -1)) return 0;
        int next = (sequence(data) & ~1) + 2;
        if (next == 0) next = 2;
        INTS.setVolatile(data, 0, next - 1);
        return next;
    }
    static void finish(ByteBuffer data, int sequence, int width, int height) {
        finish(data, sequence, width, height, 0, 0, width, height);
    }
    static void finish(ByteBuffer data, int sequence, int width, int height, int left, int top, int tileWidth, int tileHeight) {
        data.putInt(4, width); data.putInt(8, height);
        data.putInt(32, left); data.putInt(36, top); data.putInt(40, tileWidth); data.putInt(44, tileHeight);
        INTS.setVolatile(data, 0, sequence);
        INTS.setVolatile(data, 24, 0);
    }
    static boolean complete(ByteBuffer data, int sequence) {
        VarHandle.acquireFence();
        return sequence != 0 && (sequence & 1) == 0 && sequence == sequence(data);
    }
}
