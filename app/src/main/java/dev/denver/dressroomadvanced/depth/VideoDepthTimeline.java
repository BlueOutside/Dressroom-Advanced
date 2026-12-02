package dev.denver.dressroomadvanced;

import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Lossless, cropped 8-bit mattes with actual decoder presentation timestamps. No polygonisation. */
final class VideoDepthTimeline {
    private static final int MAGIC = 0x44524133; // DRA3; deliberately rejects old lossy tracks.
    static final int MAX_BYTES = 15 * 1024 * 1024;
    static final int MAX_PIXELS = 4_500_000, MAX_SIDE = 4096, MAX_FRAMES = 1800;
    record Frame(int ptsMs, int left, int top, int width, int height, byte[] compressed) {
        boolean empty() { return width == 0 && height == 0; }
    }
    final int width, height, durationMs;
    final List<Frame> frames;

    VideoDepthTimeline(int width, int height, int durationMs, List<Frame> frames) {
        if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE
                || (long) width * height > MAX_PIXELS || durationMs <= 0
                || durationMs > VideoDepthPolicy.MAX_DURATION_US / 1000 || frames.isEmpty() || frames.size() > MAX_FRAMES)
            throw new IllegalArgumentException("Video depth dimensions/duration exceed quality budget");
        int previous = -1;
        long bytes = 24;
        for (Frame frame : frames) {
            if (frame.ptsMs <= previous || frame.ptsMs >= durationMs || frame.left < 0
                    || frame.top < 0 || frame.width < 0 || frame.height < 0
                    || (long) frame.left + frame.width > width
                    || (long) frame.top + frame.height > height
                    || (frame.width == 0) != (frame.height == 0)
                    || frame.compressed == null
                    || frame.empty() != (frame.compressed.length == 0))
                throw new IllegalArgumentException("Invalid video matte frame");
            previous = frame.ptsMs;
            bytes += 24L + frame.compressed.length;
            if (bytes > MAX_BYTES) throw new IllegalArgumentException("Full-quality video depth exceeds storage budget");
        }
        this.width = width;
        this.height = height;
        this.durationMs = durationMs;
        this.frames = List.copyOf(frames);
    }

    int frameIndex(int ptsMs) {
        int pts = Math.floorMod(ptsMs, durationMs);
        int low = 0, high = frames.size() - 1, found = 0;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (frames.get(middle).ptsMs <= pts) { found = middle; low = middle + 1; }
            else high = middle - 1;
        }
        return found;
    }

    static Frame compress(int ptsMs, int left, int top, int width, int height, byte[] alpha) {
        return compress(ptsMs, left, top, width, height, alpha, alpha.length);
    }

    static Frame compress(int ptsMs, int left, int top, int width, int height, byte[] alpha, int length) {
        if (width < 0 || height < 0 || (long) width * height > MAX_PIXELS
                || length != (long) width * height || length > alpha.length)
            throw new IllegalArgumentException("Invalid video alpha size");
        if (length == 0) return new Frame(ptsMs, 0, 0, 0, 0, new byte[0]);
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(alpha, 0, length);
            deflater.finish();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] chunk = new byte[16_384];
            while (!deflater.finished()) {
                int count = deflater.deflate(chunk);
                if (count <= 0) throw new IllegalArgumentException("Video alpha compression stalled");
                output.write(chunk, 0, count);
            }
            return new Frame(ptsMs, left, top, width, height, output.toByteArray());
        } finally { deflater.end(); }
    }

    static byte[] inflate(Frame frame) throws IOException {
        if (frame.empty()) return new byte[0];
        int length = Math.multiplyExact(frame.width, frame.height);
        if (length <= 0 || length > MAX_PIXELS) throw new IOException("Invalid matte size");
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(frame.compressed);
            byte[] result = new byte[length];
            int offset = 0;
            while (offset < length) {
                int count = inflater.inflate(result, offset, length - offset);
                if (count <= 0) throw new IOException("Incomplete video matte");
                offset += count;
            }
            // Reading the end marker also detects payloads expanding beyond the declared tile.
            if (inflater.inflate(new byte[1]) != 0 || !inflater.finished() || inflater.getRemaining() != 0)
                throw new IOException("Video matte length mismatch");
            return result;
        } catch (DataFormatException error) { throw new IOException("Invalid video matte", error); }
        finally { inflater.end(); }
    }

    byte[] encode() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC); out.writeInt(width); out.writeInt(height);
            out.writeInt(durationMs); out.writeInt(frames.size()); out.writeInt(0);
            for (Frame f : frames) {
                out.writeInt(f.ptsMs); out.writeInt(f.left); out.writeInt(f.top);
                out.writeInt(f.width); out.writeInt(f.height); out.writeInt(f.compressed.length);
                out.write(f.compressed);
            }
        }
        return bytes.toByteArray();
    }

    static VideoDepthTimeline decode(byte[] bytes) {
        if (bytes == null || bytes.length < 24 || bytes.length > MAX_BYTES) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC) return null;
            int width = in.readInt(), height = in.readInt(), duration = in.readInt(), count = in.readInt();
            if (in.readInt() != 0 || count < 1 || count > MAX_FRAMES) return null;
            List<Frame> frames = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int pts = in.readInt(), left = in.readInt(), top = in.readInt();
                int w = in.readInt(), h = in.readInt(), size = in.readInt();
                if (size < 0 || size > in.available()) return null;
                frames.add(new Frame(pts, left, top, w, h, in.readNBytes(size)));
            }
            if (in.available() != 0) return null;
            return new VideoDepthTimeline(width, height, duration, frames);
        } catch (IOException | IllegalArgumentException error) { return null; }
    }
}
