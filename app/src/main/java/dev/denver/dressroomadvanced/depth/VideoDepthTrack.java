package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Compact binary container for a pre-baked, PTS-indexed video/GIF subject matte sequence.
 *
 * <p>Each frame stores only the zlib-deflated 8-bit alpha channel inside its tight non-zero
 * bounding box. Decoded frames are cached as cropped {@link Bitmap.Config#ALPHA_8} masks inside a
 * RAM-budgeted LRU so full 60 fps short loops hit memory synchronously with zero thread hops.
 */
final class VideoDepthTrack {
    static final int MAGIC = 0x44525654; // "DRVT"
    static final int VERSION = 1;
    static final int FLAG_HIGH_FPS = 1;
    static final int MAX_WIDTH = 1024;
    static final int MAX_HEIGHT = 2048;
    static final int MAX_FRAMES = 360;
    static final int MAX_TRACK_BYTES = 14 * 1024 * 1024;
    private static final int MAX_CACHE_BYTES = 24 * 1024 * 1024;

    record RawFrame(int ptsMs, int left, int top, int right, int bottom, byte[] alpha) {
        boolean isEmpty() {
            return right <= left || bottom <= top || alpha == null || alpha.length == 0;
        }
    }

    record FrameEntry(int ptsMs, int left, int top, int right, int bottom, byte[] deflated) {
        boolean isEmpty() {
            return right <= left || bottom <= top || deflated == null || deflated.length == 0;
        }
    }

    static final class DecodedFrame {
        private final Bitmap mask;
        private final int logicalWidth;
        private final int logicalHeight;
        private final int offsetX;
        private final int offsetY;
        private final Rect alphaBounds;
        private final int byteCount;
        private final FrameEntry sourceEntry;
        private volatile Path cachedContour;
        private volatile boolean contourComputed;
        private volatile Object blurClipKey;
        private volatile Path blurClipPath;

        DecodedFrame(
                Bitmap mask,
                int logicalWidth,
                int logicalHeight,
                int offsetX,
                int offsetY,
                Rect alphaBounds,
                int byteCount,
                FrameEntry sourceEntry) {
            this.mask = mask;
            this.logicalWidth = logicalWidth;
            this.logicalHeight = logicalHeight;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.alphaBounds = alphaBounds;
            this.byteCount = Math.max(1, byteCount);
            this.sourceEntry = sourceEntry;
        }

        Bitmap mask() {
            return mask;
        }

        int logicalWidth() {
            return logicalWidth;
        }

        int logicalHeight() {
            return logicalHeight;
        }

        int offsetX() {
            return offsetX;
        }

        int offsetY() {
            return offsetY;
        }

        Rect alphaBounds() {
            return alphaBounds;
        }

        int byteCount() {
            return byteCount;
        }

        /**
         * Lazily builds the simplified vector contour on first demand (e.g. when clock blur or
         * widget depth requests a path), avoiding contour cost entirely on non-blur clocks.
         */
        Path contour() {
            if (contourComputed) return cachedContour;
            synchronized (this) {
                if (contourComputed) return cachedContour;
                Path built = null;
                if (sourceEntry != null && !sourceEntry.isEmpty()) {
                    int boxW = sourceEntry.right() - sourceEntry.left();
                    int boxH = sourceEntry.bottom() - sourceEntry.top();
                    byte[] box = inflate(sourceEntry.deflated(), boxW * boxH);
                    if (box != null && NpuSubjectSegmenter.normalizeAlphaBytes(box)) {
                        built =
                                DepthEffects.buildAlphaContour(
                                        box, boxW, boxH, sourceEntry.left(), sourceEntry.top());
                    }
                }
                cachedContour = built;
                contourComputed = true;
                return built;
            }
        }

        Path cachedBlurClip(Object key) {
            return key != null && key.equals(blurClipKey) ? blurClipPath : null;
        }

        void putBlurClip(Object key, Path visible) {
            if (key == null) return;
            blurClipPath = visible;
            blurClipKey = key;
        }
    }

    final int width;
    final int height;
    final int durationMs;
    final int flags;
    private final FrameEntry[] frames;
    private final int[] timestamps;
    private final Map<Integer, DecodedFrame> decodedCache = new LinkedHashMap<>(64, 0.75f, true);
    private int cachedBytes;

    private VideoDepthTrack(int width, int height, int durationMs, int flags, FrameEntry[] frames) {
        this.width = width;
        this.height = height;
        this.durationMs = durationMs;
        this.flags = flags;
        this.frames = frames;
        this.timestamps = new int[frames.length];
        for (int i = 0; i < frames.length; i++) {
            this.timestamps[i] = frames[i].ptsMs();
        }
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

    DecodedFrame getCachedFrame(int index) {
        if (index < 0 || index >= frames.length) return null;
        synchronized (decodedCache) {
            DecodedFrame cached = decodedCache.get(index);
            if (cached != null && cached.mask() != null && !cached.mask().isRecycled()) {
                return cached;
            }
            if (cached != null) {
                decodedCache.remove(index);
                cachedBytes = Math.max(0, cachedBytes - cached.byteCount());
            }
            return null;
        }
    }

    boolean isCachedOrEmpty(int index) {
        if (index < 0 || index >= frames.length) return true;
        if (frames[index].isEmpty()) return true;
        return getCachedFrame(index) != null;
    }

    /** Crops a full-frame {@code width * height} 8-bit alpha array to its tight foreground box. */
    static RawFrame cropAlpha(int ptsMs, int width, int height, byte[] fullAlpha) {
        if (width <= 0 || height <= 0 || fullAlpha == null || fullAlpha.length < width * height) {
            return new RawFrame(Math.max(0, ptsMs), 0, 0, 0, 0, new byte[0]);
        }
        int left = width;
        int top = height;
        int right = 0;
        int bottom = 0;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            int x = 0;
            while (x < width && fullAlpha[row + x] == 0) x++;
            if (x == width) continue;
            int end = width - 1;
            while (end > x && fullAlpha[row + end] == 0) end--;
            if (x < left) left = x;
            if (end + 1 > right) right = end + 1;
            if (y < top) top = y;
            bottom = y + 1;
        }
        if (left >= right || top >= bottom) {
            return new RawFrame(Math.max(0, ptsMs), 0, 0, 0, 0, new byte[0]);
        }
        int boxW = right - left;
        int boxH = bottom - top;
        byte[] cropped = new byte[boxW * boxH];
        for (int y = 0; y < boxH; y++) {
            System.arraycopy(fullAlpha, (top + y) * width + left, cropped, y * boxW, boxW);
        }
        return new RawFrame(Math.max(0, ptsMs), left, top, right, bottom, cropped);
    }

    static byte[] encode(int width, int height, int durationMs, List<RawFrame> inputFrames)
            throws IOException {
        if (width <= 0 || width > MAX_WIDTH || height <= 0 || height > MAX_HEIGHT) {
            throw new IllegalArgumentException("Invalid video depth track dimensions");
        }
        if (inputFrames == null || inputFrames.isEmpty() || inputFrames.size() > MAX_FRAMES) {
            throw new IllegalArgumentException("Invalid video depth track frame count");
        }
        List<RawFrame> sorted = new ArrayList<>(inputFrames);
        sorted.sort(Comparator.comparingInt(RawFrame::ptsMs));
        int safeDuration = Math.max(0, durationMs);
        ByteArrayOutputStream rawOut = new ByteArrayOutputStream(Math.min(65536, sorted.size() * 4096));
        try (DataOutputStream out = new DataOutputStream(rawOut)) {
            out.writeInt(MAGIC);
            out.writeShort(VERSION);
            out.writeShort(FLAG_HIGH_FPS);
            out.writeInt(width);
            out.writeInt(height);
            out.writeInt(safeDuration);
            out.writeInt(sorted.size());
            for (RawFrame frame : sorted) {
                int pts = Math.max(0, frame.ptsMs());
                if (frame.isEmpty()) {
                    out.writeInt(pts);
                    out.writeShort(0);
                    out.writeShort(0);
                    out.writeShort(0);
                    out.writeShort(0);
                    out.writeInt(0);
                    continue;
                }
                int left = Math.max(0, Math.min(width, frame.left()));
                int top = Math.max(0, Math.min(height, frame.top()));
                int right = Math.max(left, Math.min(width, frame.right()));
                int bottom = Math.max(top, Math.min(height, frame.bottom()));
                int expected = (right - left) * (bottom - top);
                if (expected <= 0 || frame.alpha().length != expected) {
                    throw new IllegalArgumentException("Frame alpha length mismatch");
                }
                byte[] deflated = deflate(frame.alpha());
                out.writeInt(pts);
                out.writeShort(left);
                out.writeShort(top);
                out.writeShort(right);
                out.writeShort(bottom);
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

    static VideoDepthTrack decode(byte[] data) {
        if (data == null || data.length < 24 || data.length > MAX_TRACK_BYTES) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = in.readInt();
            if (magic != MAGIC) return null;
            int version = in.readUnsignedShort();
            if (version != VERSION) return null;
            int flags = in.readUnsignedShort();
            int width = in.readInt();
            int height = in.readInt();
            int durationMs = in.readInt();
            int count = in.readInt();
            if (width <= 0
                    || width > MAX_WIDTH
                    || height <= 0
                    || height > MAX_HEIGHT
                    || durationMs < 0
                    || count <= 0
                    || count > MAX_FRAMES) {
                return null;
            }
            FrameEntry[] entries = new FrameEntry[count];
            for (int i = 0; i < count; i++) {
                int pts = in.readInt();
                int left = in.readUnsignedShort();
                int top = in.readUnsignedShort();
                int right = in.readUnsignedShort();
                int bottom = in.readUnsignedShort();
                int len = in.readInt();
                if (pts < 0
                        || left > right
                        || top > bottom
                        || right > width
                        || bottom > height
                        || len < 0
                        || len > data.length) {
                    return null;
                }
                byte[] payload;
                if (len == 0) {
                    payload = new byte[0];
                } else {
                    if (left == right || top == bottom) return null;
                    payload = new byte[len];
                    in.readFully(payload);
                }
                entries[i] = new FrameEntry(pts, left, top, right, bottom, payload);
            }
            return new VideoDepthTrack(width, height, durationMs, flags, entries);
        } catch (IOException error) {
            return null;
        }
    }

    /** Returns the frame index whose PTS best matches {@code ptsMs} (with loop wrap-around). */
    int frameIndexForPts(int ptsMs) {
        if (frames.length == 0) return -1;
        int normalized = Math.max(0, ptsMs);
        if (durationMs > 0) {
            normalized %= durationMs;
        }
        int pos = Arrays.binarySearch(timestamps, normalized);
        if (pos >= 0) return pos;
        int insert = -(pos + 1);
        if (insert <= 0) return 0;
        if (insert >= frames.length) return frames.length - 1;
        int prevDist = normalized - timestamps[insert - 1];
        int nextDist = timestamps[insert] - normalized;
        return nextDist < prevDist ? insert : insert - 1;
    }

    /** Inflates frame {@code index} into a full {@code width * height} 8-bit alpha array. */
    byte[] inflateFrameAlpha(int index) {
        if (index < 0 || index >= frames.length) return null;
        FrameEntry entry = frames[index];
        byte[] full = new byte[width * height];
        if (entry.isEmpty()) return full;
        int boxW = entry.right() - entry.left();
        int boxH = entry.bottom() - entry.top();
        byte[] box = inflate(entry.deflated(), boxW * boxH);
        if (box == null) return null;
        for (int y = 0; y < boxH; y++) {
            System.arraycopy(box, y * boxW, full, (entry.top() + y) * width + entry.left(), boxW);
        }
        return full;
    }

    /**
     * Materializes and caches the tightly cropped {@link Bitmap.Config#ALPHA_8} mask for {@code
     * index}. Vector contours are computed lazily on demand so non-blur playback skips contour work
     * completely.
     */
    DecodedFrame decodeBitmapFrame(int index) {
        if (index < 0 || index >= frames.length) return null;
        DecodedFrame cached = getCachedFrame(index);
        if (cached != null) return cached;

        FrameEntry entry = frames[index];
        if (entry.isEmpty()) return null;
        int boxW = entry.right() - entry.left();
        int boxH = entry.bottom() - entry.top();
        byte[] box = inflate(entry.deflated(), boxW * boxH);
        if (box == null) return null;
        if (!NpuSubjectSegmenter.normalizeAlphaBytes(box)) return null;

        Bitmap mask = Bitmap.createBitmap(boxW, boxH, Bitmap.Config.ALPHA_8);
        mask.copyPixelsFromBuffer(ByteBuffer.wrap(box));
        Rect bounds =
                new Rect(
                        Math.max(0, entry.left() - 1),
                        Math.max(0, entry.top() - 1),
                        Math.min(width, entry.right() + 1),
                        Math.min(height, entry.bottom() + 1));
        DecodedFrame decoded =
                new DecodedFrame(
                        mask,
                        width,
                        height,
                        entry.left(),
                        entry.top(),
                        bounds,
                        box.length,
                        entry);
        synchronized (decodedCache) {
            DecodedFrame existing = decodedCache.get(index);
            if (existing != null && existing.mask() != null && !existing.mask().isRecycled()) {
                mask.recycle();
                return existing;
            }
            if (existing != null) {
                cachedBytes = Math.max(0, cachedBytes - existing.byteCount());
            }
            decodedCache.put(index, decoded);
            cachedBytes += decoded.byteCount();
            Iterator<Map.Entry<Integer, DecodedFrame>> it = decodedCache.entrySet().iterator();
            while (cachedBytes > MAX_CACHE_BYTES && decodedCache.size() > 8 && it.hasNext()) {
                Map.Entry<Integer, DecodedFrame> eldest = it.next();
                if (eldest.getKey() == index) continue;
                cachedBytes = Math.max(0, cachedBytes - eldest.getValue().byteCount());
                it.remove();
            }
        }
        return decoded;
    }

    void clearCache() {
        synchronized (decodedCache) {
            decodedCache.clear();
            cachedBytes = 0;
        }
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, input.length / 6));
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

    private static byte[] inflate(byte[] input, int expectedLength) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(input);
            byte[] output = new byte[expectedLength];
            int offset = 0;
            while (offset < expectedLength && !inflater.finished()) {
                int count = inflater.inflate(output, offset, expectedLength - offset);
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                }
                offset += count;
            }
            return offset == expectedLength ? output : null;
        } catch (DataFormatException error) {
            return null;
        } finally {
            inflater.end();
        }
    }

    static List<Integer> sampleTimestampsMs(int durationMs, int targetFps, int maxFrames) {
        if (durationMs <= 0 || targetFps <= 0 || maxFrames <= 0) return Collections.emptyList();
        int clampedDuration = Math.min(durationMs, 15_000);
        int stepMs = Math.max(16, Math.round(1000f / targetFps));
        int count = Math.max(1, Math.min(maxFrames, (clampedDuration + stepMs - 1) / stepMs));
        if (count > 1) {
            stepMs = Math.max(stepMs, clampedDuration / count);
        }
        List<Integer> timestamps = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int pts = Math.min(clampedDuration - 1, i * stepMs);
            if (!timestamps.isEmpty() && timestamps.get(timestamps.size() - 1) == pts) break;
            timestamps.add(pts);
        }
        return timestamps;
    }

    /**
     * Plans PTS samples matching the video's native frame rate up to 60 fps (so short 60 fps loops
     * segment every single frame 1:1), evenly scaling down only when total frames exceed {@code
     * maxFrames}.
     */
    static List<Integer> adaptiveSamplePlan(int durationMs, float sourceFps, int maxFrames) {
        if (durationMs <= 0 || maxFrames <= 0) return Collections.emptyList();
        int clampedDuration = Math.min(durationMs, 15_000);
        float safeFps =
                Float.isFinite(sourceFps) && sourceFps >= 5f
                        ? Math.min(60f, sourceFps)
                        : 30f;
        int nativeCount = Math.max(1, Math.round((clampedDuration * safeFps) / 1000f));
        int count = Math.max(1, Math.min(maxFrames, nativeCount));
        List<Integer> plan = new ArrayList<>(count);
        double step = count <= 1 ? 0.0 : (double) clampedDuration / count;
        for (int i = 0; i < count; i++) {
            int pts = Math.min(clampedDuration - 1, (int) Math.round(i * step));
            if (!plan.isEmpty() && plan.get(plan.size() - 1) == pts) continue;
            plan.add(pts);
        }
        return plan;
    }
}
