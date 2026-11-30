package dev.denver.dressroomadvanced;

import android.graphics.Path;
import android.graphics.PathIterator;
import android.graphics.Rect;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Subject outlines baked for every sampled frame of a video wallpaper.
 *
 * <p>Frames carry simplified vector contours in viewport pixel coordinates rather than a stored
 * mask, so a track stays small enough for native frame rate across a whole video and playback
 * scales crisply to any panel size instead of upscaling a low resolution alpha.
 */
final class VideoDepthTrack {
    static final int MAGIC = 0x44525654; // "DRVT"
    static final int VERSION = 2;
    static final int FLAG_HIGH_FPS = 1;
    static final int MAX_WIDTH = 4096;
    static final int MAX_HEIGHT = 4096;
    static final int MAX_FRAMES = 7200;
    static final int MAX_CONTOURS = 12;
    static final int MAX_POINTS = 1024;
    static final int MAX_TRACK_BYTES = 12 * 1024 * 1024;
    private static final int COORD_LIMIT = 32767;

    /** One baked frame: {@code contours} holds flat {@code x, y} point pairs per outline. */
    record RawFrame(int ptsMs, short[][] contours) {
        boolean isEmpty() {
            if (contours == null || contours.length == 0) return true;
            for (short[] contour : contours) {
                if (contour != null && contour.length >= 6) return false;
            }
            return true;
        }

        int pointCount() {
            int total = 0;
            if (contours != null) {
                for (short[] contour : contours) {
                    if (contour != null) total += contour.length / 2;
                }
            }
            return total;
        }
    }

    record FrameEntry(int ptsMs, byte[] deflated, int points) {
        boolean isEmpty() {
            return deflated == null || deflated.length == 0 || points < 3;
        }
    }

    /** A frame ready to draw: its outlines and the box they occupy in viewport coordinates. */
    static final class DecodedFrame {
        private final int index;
        private final int ptsMs;
        private final int coordWidth;
        private final int coordHeight;
        private final short[][] contours;
        private final Rect bounds;
        private volatile Path path;

        DecodedFrame(
                int index,
                int ptsMs,
                int coordWidth,
                int coordHeight,
                short[][] contours,
                Rect bounds) {
            this.index = index;
            this.ptsMs = ptsMs;
            this.coordWidth = coordWidth;
            this.coordHeight = coordHeight;
            this.contours = contours;
            this.bounds = bounds;
        }

        int index() {
            return index;
        }

        int ptsMs() {
            return ptsMs;
        }

        /** Width of the coordinate space the outlines are expressed in. */
        int coordWidth() {
            return coordWidth;
        }

        int coordHeight() {
            return coordHeight;
        }

        /** The outline box in viewport coordinates. Read it; the frame keeps ownership. */
        Rect bounds() {
            return bounds;
        }

        short[][] contours() {
            return contours;
        }

        int pointCount() {
            int total = 0;
            for (short[] contour : contours) total += contour.length / 2;
            return total;
        }

        /** The outlines as one filled path in viewport coordinates, built on first use. */
        Path path() {
            Path built = path;
            if (built != null) return built;
            synchronized (this) {
                if (path == null) path = buildPath(contours);
                return path;
            }
        }
    }

    final int coordWidth;
    final int coordHeight;
    final int durationMs;
    final int flags;
    private final FrameEntry[] frames;
    private final int[] timestamps;

    private VideoDepthTrack(
            int coordWidth, int coordHeight, int durationMs, int flags, FrameEntry[] frames) {
        this.coordWidth = coordWidth;
        this.coordHeight = coordHeight;
        this.durationMs = durationMs;
        this.flags = flags;
        this.frames = frames;
        this.timestamps = new int[frames.length];
        for (int i = 0; i < frames.length; i++) this.timestamps[i] = frames[i].ptsMs();
    }

    boolean isHighFps() {
        return (flags & FLAG_HIGH_FPS) != 0;
    }

    int frameCount() {
        return frames.length;
    }

    FrameEntry frame(int index) {
        return frames[index];
    }

    boolean isFrameEmpty(int index) {
        return index < 0 || index >= frames.length || frames[index].isEmpty();
    }

    /** Reads frame {@code index} into drawable outlines, or {@code null} when it holds no subject. */
    DecodedFrame decodeFrame(int index) {
        if (index < 0 || index >= frames.length) return null;
        FrameEntry entry = frames[index];
        if (entry.isEmpty()) return null;
        short[][] contours = decodeContours(entry);
        if (contours == null || contours.length == 0) return null;
        return new DecodedFrame(
                index,
                entry.ptsMs(),
                coordWidth,
                coordHeight,
                contours,
                boundsOf(contours));
    }

    static short[][] decodeContours(FrameEntry entry) {
        if (entry == null || entry.isEmpty()) return null;
        int limit = MAX_CONTOURS * (2 + MAX_POINTS * 4);
        byte[] raw = inflate(entry.deflated(), limit);
        if (raw == null) return null;
        java.nio.ShortBuffer shorts = java.nio.ByteBuffer.wrap(raw).asShortBuffer();
        List<short[]> contours = new ArrayList<>();
        int total = 0;
        while (shorts.remaining() > 0 && contours.size() < MAX_CONTOURS) {
            int count = shorts.get() & 0xffff;
            if (count < 3 || count > MAX_POINTS || shorts.remaining() < count * 2) break;
            short[] contour = new short[count * 2];
            shorts.get(contour);
            contours.add(contour);
            total += count;
            if (total > MAX_POINTS) break;
        }
        if (contours.isEmpty()) return null;
        return contours.toArray(new short[0][]);
    }

    private Rect boundsOf(short[][] contours) {
        int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE, bottom = Integer.MIN_VALUE;
        for (short[] contour : contours) {
            for (int i = 0; i + 1 < contour.length; i += 2) {
                int x = contour[i], y = contour[i + 1];
                if (x < left) left = x;
                if (x > right) right = x;
                if (y < top) top = y;
                if (y > bottom) bottom = y;
            }
        }
        if (left > right || top > bottom) return new Rect();
        return new Rect(
                Math.max(0, left),
                Math.max(0, top),
                Math.min(coordWidth, right + 1),
                Math.min(coordHeight, bottom + 1));
    }

    private static Path buildPath(short[][] contours) {
        Path path = new Path();
        for (short[] contour : contours) {
            if (contour == null || contour.length < 6) continue;
            path.moveTo(contour[0], contour[1]);
            for (int i = 2; i + 1 < contour.length; i += 2) path.lineTo(contour[i], contour[i + 1]);
            path.close();
        }
        return path;
    }

    /** Returns the frame index whose PTS best matches {@code ptsMs} (with loop wrap-around). */
    int frameIndexForPts(int ptsMs) {
        if (frames.length == 0) return -1;
        int normalized = Math.max(0, ptsMs);
        if (durationMs > 0) normalized %= durationMs;
        int pos = Arrays.binarySearch(timestamps, normalized);
        if (pos >= 0) return pos;
        int insert = -(pos + 1);
        if (insert <= 0) return 0;
        if (insert >= frames.length) return frames.length - 1;
        int prevDist = normalized - timestamps[insert - 1];
        int nextDist = timestamps[insert] - normalized;
        return nextDist < prevDist ? insert : insert - 1;
    }

    /** Flattens a traced outline into serializable point pairs, one array per subpath. */
    static short[][] contoursOf(Path path, int coordWidth, int coordHeight) {
        if (path == null) return null;
        List<short[]> contours = new ArrayList<>();
        float[] coords = new float[8];
        List<Float> pending = new ArrayList<>();
        try {
            PathIterator iterator = path.getPathIterator();
            boolean open = false;
            int verb;
            while ((verb = iterator.next(coords, 0)) != PathIterator.VERB_DONE) {
                switch (verb) {
                    case PathIterator.VERB_MOVE:
                        if (open) addContour(contours, pending, coordWidth, coordHeight);
                        open = true;
                        pending.add(coords[0]);
                        pending.add(coords[1]);
                        break;
                    case PathIterator.VERB_LINE:
                        if (open) {
                            pending.add(coords[0]);
                            pending.add(coords[1]);
                        }
                        break;
                    case PathIterator.VERB_QUAD:
                    case PathIterator.VERB_CONIC:
                        if (open) {
                            // Traced masks are polygons; a curve still ends where its end point is.
                            pending.add(coords[2]);
                            pending.add(coords[3]);
                        }
                        break;
                    case PathIterator.VERB_CUBIC:
                        if (open) {
                            pending.add(coords[4]);
                            pending.add(coords[5]);
                        }
                        break;
                    case PathIterator.VERB_CLOSE:
                        if (open) addContour(contours, pending, coordWidth, coordHeight);
                        open = false;
                        break;
                    default:
                        break;
                }
            }
            if (open) addContour(contours, pending, coordWidth, coordHeight);
        } catch (RuntimeException ignored) {
            return null;
        }
        return contours.isEmpty() ? null : contours.toArray(new short[0][]);
    }

    private static void addContour(
            List<short[]> contours, List<Float> pending, int coordWidth, int coordHeight) {
        int pairs = pending.size() / 2;
        if (pairs < 3) {
            pending.clear();
            return;
        }
        if (pairs > MAX_POINTS) pairs = MAX_POINTS;
        short[] contour = new short[pairs * 2];
        for (int i = 0; i < pairs; i++) {
            contour[i * 2] = clampCoord(pending.get(i * 2), coordWidth);
            contour[i * 2 + 1] = clampCoord(pending.get(i * 2 + 1), coordHeight);
        }
        contours.add(contour);
        pending.clear();
    }

    private static short clampCoord(float value, int limit) {
        if (!Float.isFinite(value)) return 0;
        int rounded = Math.round(value);
        if (rounded < 0) rounded = 0;
        int max = Math.min(COORD_LIMIT, Math.max(0, limit));
        if (rounded > max) rounded = max;
        return (short) rounded;
    }

    static byte[] encode(int coordWidth, int coordHeight, int durationMs, List<RawFrame> inputFrames)
            throws IOException {
        if (coordWidth <= 0
                || coordWidth > MAX_WIDTH
                || coordHeight <= 0
                || coordHeight > MAX_HEIGHT) {
            throw new IllegalArgumentException("Invalid video depth track dimensions");
        }
        if (inputFrames == null || inputFrames.isEmpty() || inputFrames.size() > MAX_FRAMES) {
            throw new IllegalArgumentException("Invalid video depth track frame count");
        }
        List<RawFrame> sorted = new ArrayList<>(inputFrames);
        sorted.sort(Comparator.comparingInt(RawFrame::ptsMs));
        int safeDuration = Math.max(0, durationMs);
        int highFps = 0;
        if (sorted.size() > 1) {
            int span = sorted.get(sorted.size() - 1).ptsMs() - sorted.get(0).ptsMs();
            int gaps = sorted.size() - 1;
            if (gaps > 0 && span > 0 && (float) span / gaps <= 20.5f) highFps |= FLAG_HIGH_FPS;
        }
        ByteArrayOutputStream rawOut =
                new ByteArrayOutputStream(Math.min(1 << 20, sorted.size() * 512));
        try (DataOutputStream out = new DataOutputStream(rawOut)) {
            out.writeInt(MAGIC);
            out.writeShort(VERSION);
            out.writeShort(highFps);
            out.writeInt(coordWidth);
            out.writeInt(coordHeight);
            out.writeInt(safeDuration);
            out.writeInt(sorted.size());
            for (RawFrame frame : sorted) {
                int pts = Math.max(0, frame.ptsMs());
                out.writeInt(pts);
                if (frame.isEmpty()) {
                    out.writeInt(0);
                    out.writeInt(0);
                    continue;
                }
                byte[] packed = packContours(frame.contours());
                byte[] deflated = deflate(packed);
                out.writeInt(frame.pointCount());
                out.writeInt(deflated.length);
                out.write(deflated);
            }
        }
        byte[] result = rawOut.toByteArray();
        if (result.length > MAX_TRACK_BYTES) {
            throw new IllegalStateException("Encoded video depth track exceeds size limit");
        }
        return result;
    }

    private static byte[] packContours(short[][] contours) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            int used = 0;
            for (short[] contour : contours) {
                if (contour == null || contour.length < 6) continue;
                if (used >= MAX_CONTOURS) break;
                int pairs = contour.length / 2;
                out.writeShort(pairs);
                for (int i = 0; i < pairs * 2; i++) out.writeShort(contour[i]);
                used++;
            }
        }
        return buffer.toByteArray();
    }

    static VideoDepthTrack decode(byte[] data) {
        if (data == null || data.length < 24 || data.length > MAX_TRACK_BYTES) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = in.readInt();
            if (magic != MAGIC) return null;
            int version = in.readUnsignedShort();
            if (version != VERSION) return null;
            int flags = in.readUnsignedShort();
            int coordWidth = in.readInt();
            int coordHeight = in.readInt();
            int durationMs = in.readInt();
            int count = in.readInt();
            if (coordWidth <= 0
                    || coordWidth > MAX_WIDTH
                    || coordHeight <= 0
                    || coordHeight > MAX_HEIGHT
                    || durationMs < 0
                    || count <= 0
                    || count > MAX_FRAMES) {
                return null;
            }
            FrameEntry[] entries = new FrameEntry[count];
            for (int i = 0; i < count; i++) {
                int pts = in.readInt();
                int points = in.readInt();
                int length = in.readInt();
                if (pts < 0 || points < 0 || points > MAX_POINTS || length < 0 || length > data.length) {
                    return null;
                }
                if (length == 0) {
                    entries[i] = new FrameEntry(pts, new byte[0], 0);
                    continue;
                }
                byte[] payload = new byte[length];
                in.readFully(payload);
                entries[i] = new FrameEntry(pts, payload, points);
            }
            return new VideoDepthTrack(coordWidth, coordHeight, durationMs, flags, entries);
        } catch (IOException error) {
            return null;
        }
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, input.length / 2));
            byte[] buffer = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                if (count <= 0) break;
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] input, int maxLength) {
        if (input == null || input.length == 0 || maxLength <= 0) return null;
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(input);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, input.length * 2));
            byte[] buffer = new byte[4096];
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                }
                if (out.size() + count > maxLength) return null;
                out.write(buffer, 0, count);
            }
            return out.size() == 0 ? null : out.toByteArray();
        } catch (DataFormatException error) {
            return null;
        } finally {
            inflater.end();
        }
    }

    /**
     * Timestamps for the retriever fallback, which has no real frame timing: samples the whole
     * video at its own frame rate, bounded only by {@code maxFrames}.
     */
    static List<Integer> sampleTimestampsMs(int durationMs, float sourceFps, int maxFrames) {
        if (durationMs <= 0 || maxFrames <= 0) return Collections.emptyList();
        float fps =
                Float.isFinite(sourceFps) && sourceFps >= 5f ? Math.min(120f, sourceFps) : 30f;
        int nativeCount = Math.max(1, Math.round((durationMs * fps) / 1000f));
        int count = Math.max(1, Math.min(maxFrames, nativeCount));
        List<Integer> timestamps = new ArrayList<>(count);
        double step = count <= 1 ? 0.0 : (double) durationMs / count;
        for (int i = 0; i < count; i++) {
            int pts = Math.min(durationMs - 1, (int) Math.round(i * step));
            if (!timestamps.isEmpty() && timestamps.get(timestamps.size() - 1) == pts) continue;
            timestamps.add(pts);
        }
        return timestamps;
    }
}
