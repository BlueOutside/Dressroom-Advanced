package dev.denver.dressroomadvanced;

import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Bounded asynchronous matte decoding. The display thread never inflates or traces a frame. */
final class VideoDepthTrack {
    static final int MAX_FRAMES = VideoDepthTimeline.MAX_FRAMES;
    final int coordWidth, coordHeight, durationMs;
    private final VideoDepthTimeline timeline;
    private final LinkedHashMap<Integer, DecodedFrame> cache = new LinkedHashMap<>(8, .75f, true);
    private static final int CACHE_BYTES = 24 * 1024 * 1024;
    private int cacheBytes, requested = -1;
    private boolean running, closed;
    private Runnable notifyReady;
    private static final ExecutorService decoder = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "video-depth-mattes"); thread.setDaemon(true); return thread;
    });
    private static final class Main { static final Handler handler = new Handler(Looper.getMainLooper()); }

    static final class DecodedFrame {
        private final Bitmap mask;
        private final Rect bounds;
        private final Path path;
        private final Path drawPath;
        private final int drawAlpha;
        private final int width, height;
        DecodedFrame(Bitmap mask, Rect bounds, Path path, int width, int height) {
            this.mask = mask; this.bounds = bounds; this.path = path;
            this.width = width; this.height = height;
            this.drawPath=null;this.drawAlpha=255;
        }
        DecodedFrame(Path drawPath,int alpha,Rect bounds,Path clipPath,int width,int height) {
            this.mask=null;this.bounds=bounds;this.path=clipPath;this.width=width;this.height=height;
            this.drawPath=drawPath;this.drawAlpha=alpha;
        }
        boolean drawable() { return mask!=null || drawPath!=null; }
        void draw(Canvas canvas,Matrix transform,Paint paint,Matrix scratch) {
            if(drawPath!=null) {
                int save=canvas.save(),previousAlpha=paint.getAlpha();
                try { canvas.concat(transform);paint.setAlpha(Math.round(previousAlpha*drawAlpha/255f));canvas.drawPath(drawPath,paint); }
                finally { paint.setAlpha(previousAlpha);canvas.restoreToCount(save); }
            } else if(mask!=null) {
                scratch.set(transform);scratch.preTranslate(bounds.left,bounds.top);canvas.drawBitmap(mask,scratch,paint);
            }
        }
        Bitmap mask() { return mask; }
        Rect bounds() { return bounds; }
        Path path() { return path; }
        int coordWidth() { return width; }
        int coordHeight() { return height; }
        int bytes() { return mask == null ? 0 : mask.getAllocationByteCount(); }
    }

    private VideoDepthTrack(VideoDepthTimeline timeline) {
        this.timeline = timeline;
        coordWidth = timeline.width; coordHeight = timeline.height; durationMs = timeline.durationMs;
    }
    static VideoDepthTrack decode(byte[] bytes) {
        VideoDepthTimeline timeline = VideoDepthTimeline.decode(bytes);
        return timeline == null ? null : new VideoDepthTrack(timeline);
    }
    int frameCount() { return timeline.frames.size(); }
    int frameIndexForPts(int ptsMs) { return timeline.frameIndex(ptsMs); }
    boolean isFrameEmpty(int index) { return timeline.frames.get(index).empty(); }

    synchronized DecodedFrame request(int index, Runnable ready) {
        if (closed || index < 0 || index >= frameCount()) return null;
        requested = index;
        notifyReady = ready;
        DecodedFrame hit = cache.get(index);
        if (!running) { running = true; decoder.execute(this::drain); }
        return hit;
    }

    synchronized void close() {
        closed = true; requested = -1; notifyReady = null;
        // RenderNodes may still hold these bitmaps. Let GC release them after the last draw.
        cache.clear(); cacheBytes = 0;
    }

    private void drain() {
        try {
            for (;;) {
                int target;
                synchronized (this) {
                    if (closed || requested < 0) return;
                    target = requested;
                }
                // Latest requested frame first, then a small lookahead; seeks never queue a backlog.
                for (int ahead = 0; ahead < 3; ahead++) {
                    int index = (target + ahead) % frameCount();
                    synchronized (this) {
                        if (closed || requested != target) break;
                        if (cache.containsKey(index)) continue;
                    }
                    DecodedFrame frame = decodeFrame(index);
                    Runnable ready;
                    synchronized (this) {
                        if (closed) return;
                        cache.put(index, frame); cacheBytes += frame.bytes();
                        while (cacheBytes > CACHE_BYTES && cache.size() > 1) {
                            var iterator = cache.entrySet().iterator();
                            var oldest = iterator.next();
                            cacheBytes -= oldest.getValue().bytes(); iterator.remove();
                        }
                        ready = index == requested ? notifyReady : null;
                    }
                    if (ready != null) Main.handler.post(ready);
                }
                synchronized (this) {
                    if (requested == target) { requested = -1; return; }
                }
            }
        } catch (Exception | LinkageError error) {
            android.util.Log.w(DressroomModule.TAG, "Video matte decode failed; depth suspended", error);
            close();
        } finally {
            synchronized (this) {
                running = false;
                if (!closed && requested >= 0) { running = true; decoder.execute(this::drain); }
            }
        }
    }

    private DecodedFrame decodeFrame(int index) throws java.io.IOException {
        var frame = timeline.frames.get(index);
        Rect bounds = new Rect(frame.left(), frame.top(), frame.left() + frame.width(), frame.top() + frame.height());
        if (frame.empty()) return new DecodedFrame(null, bounds, null, coordWidth, coordHeight);
        byte[] alpha = VideoDepthTimeline.inflate(frame);
        Bitmap mask = Bitmap.createBitmap(frame.width(), frame.height(), Bitmap.Config.ALPHA_8);
        int stride = mask.getRowBytes();
        byte[] padded = alpha;
        if (stride != frame.width()) {
            padded = new byte[stride * frame.height()];
            for (int y = 0; y < frame.height(); y++)
                System.arraycopy(alpha, y * frame.width(), padded, y * stride, frame.width());
        }
        mask.copyPixelsFromBuffer(ByteBuffer.wrap(padded));
        // Native blur hosts require a path; glyphs themselves use the original soft alpha tile.
        Region region = new Region();
        for (int y = 0; y < frame.height(); y++) {
            int start = -1;
            for (int x = 0; x <= frame.width(); x++) {
                boolean inside = x < frame.width() && (alpha[y * frame.width() + x] & 255) >= 128;
                if (inside && start < 0) start = x;
                if (!inside && start >= 0) {
                    region.op(start + frame.left(), y + frame.top(), x + frame.left(), y + frame.top() + 1, Region.Op.UNION);
                    start = -1;
                }
            }
        }
        return new DecodedFrame(mask, bounds, region.getBoundaryPath(), coordWidth, coordHeight);
    }
}
