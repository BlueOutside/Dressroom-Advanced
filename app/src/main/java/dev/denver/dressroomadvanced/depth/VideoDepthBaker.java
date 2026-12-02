package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.*;
import android.media.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Prepares every video frame using the same Object Capture SDK and detail pass as static depth. */
final class VideoDepthBaker {
    interface Progress {
        default void onStage(String stage) {}
        void onProgress(int done, int total);
        void onComplete(byte[] trackBytes, int frameCount, int durationMs);
        void onSkipped(String reason);
        default void onWaitingForTrim(String reason) { onSkipped(reason); }
    }
    private static final java.util.Map<Object, java.lang.ref.WeakReference<Object>> sourceOwners = new java.util.WeakHashMap<>();
    static void observeEditorSource(Object data, Object owner) {
        if (data != null && owner != null) sourceOwners.put(data, new java.lang.ref.WeakReference<>(owner));
    }
    private static final ClassValue<java.util.Optional<java.lang.reflect.Field>> currentPathField = new ClassValue<>() {
        protected java.util.Optional<java.lang.reflect.Field> computeValue(Class<?> owner) {
            try {
                String anchor = "reInitialize : videoPath is NULL or empty";
                java.lang.reflect.Field found = null;
                for (var body : DexSignatures.findInClass(owner, Set.of(anchor))) {
                    if (!body.parameters().equals(List.of("Ljava/lang/String;")) || !body.result().equals("V")) continue;
                    var field = body.uniqueWrite(DexSignatures.descriptor(owner), "Ljava/lang/String;", null).field(owner.getClassLoader());
                    if (found != null) throw new NoSuchFieldException("Ambiguous current video path");
                    found = field;
                }
                if (found == null) throw new NoSuchFieldException("Current video path signature unavailable");
                return java.util.Optional.of(found);
            } catch (ReflectiveOperationException | IOException | RuntimeException error) { return java.util.Optional.empty(); }
        }
    };
    private static String controllerPath(Object data) {
        var reference = sourceOwners.get(data);
        Object owner = reference == null ? null : reference.get();
        if (owner == null) return "";
        try {
            var field = currentPathField.get(owner.getClass()).orElse(null);
            Object path = field == null ? null : field.get(owner);
            return path instanceof String value ? value : "";
        } catch (ReflectiveOperationException | RuntimeException unavailableOnOlderEditor) { return ""; }
    }
    private static String localPath(String path) {
        if (path.startsWith("file://")) path = android.net.Uri.parse(path).getPath();
        return path == null ? "" : path;
    }
    static String resolveVideoPath(Object editorData) {
        if (editorData == null) return "";
        String active = localPath(controllerPath(editorData));
        if (!active.isEmpty() && new File(active).isFile() && new File(active).canRead()) return active;
        for (String getter : new String[]{"getVideoEditingPath", "getVideoOriginalFilePath", "getStorageFilePath", "getFilePath"}) {
            try {
                Object value = Reflect.call(editorData, getter);
                if (value == null) continue;
                String path = value.toString();
                if (path.startsWith("file://")) path = android.net.Uri.parse(path).getPath();
                if (path == null || path.isEmpty()) continue;
                if (!new File(path).isFile() || !new File(path).canRead()) {
                    continue;
                }
                String lower = path.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".mp4") || lower.endsWith(".m4v") || lower.endsWith(".mkv")
                        || lower.endsWith(".webm") || lower.endsWith(".mov") || lower.endsWith(".3gp")) return path;
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        return "";
    }

    static boolean pendingEdit(Object data) {
        if (data == null) return false;
        String active = localPath(controllerPath(data));
        if (!active.isEmpty()) return !new File(active).isFile() || !new File(active).canRead();
        try {
            Object value = Reflect.call(data, "getVideoEditingPath");
            if (!(value instanceof String path) || path.isEmpty()) return false;
            if (path.startsWith("file://")) path = android.net.Uri.parse(path).getPath();
            return path != null && (!new File(path).isFile() || !new File(path).canRead());
        } catch (ReflectiveOperationException | RuntimeException missingOnOlderEditor) { return false; }
    }

    static void bakeSync(Context context, String path, int viewportWidth, int viewportHeight,
            BooleanSupplier cancelled, Progress callback) {
        bakeSync(context, path, viewportWidth, viewportHeight, false, cancelled, callback);
    }

    static void bakeSync(Context context, String path, int viewportWidth, int viewportHeight,
            boolean fresh, BooleanSupplier cancelled, Progress callback) {
        int priority = android.os.Process.getThreadPriority(android.os.Process.myTid());
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            checkCancelled(cancelled);
            // Inspect the file before initializing either detector or creating a decoder.
            requireTrimmedFile(path);
            checkCancelled(cancelled);
            VideoDepthCache cache = null;
            String cacheKey = null;
            String sourceStamp = VideoDepthPolicy.fileStamp(path);
            if (context != null) try {
                callback.onStage("Checking prepared video depth...");
                cache = new VideoDepthCache(new File(context.getCacheDir(), "dressroom-advanced-video-depth-v1"));
                String backend = android.os.Build.FINGERPRINT + "\n"
                        + VideoDepthPolicy.fileStamp(context.getApplicationInfo().sourceDir);
                cacheKey = VideoDepthCache.key(path, viewportWidth, viewportHeight, backend, cancelled);
                checkCancelled(cancelled);
                if (!sourceStamp.equals(VideoDepthPolicy.fileStamp(path))) throw new InterruptedException("Video changed");
                byte[] saved = fresh ? null : cache.read(cacheKey, cancelled);
                if (saved != null) {
                    VideoDepthTimeline timeline = VideoDepthTimeline.decode(saved);
                    checkCancelled(cancelled);
                    callback.onStage("Restoring prepared video depth...");
                    callback.onComplete(saved, timeline.frames.size(), timeline.durationMs);
                    return;
                }
            } catch (IOException | RuntimeException cacheUnavailable) {
                cache = null; // Optional cache I/O must not disable full-quality preparation.
            }
            callback.onStage("Preparing full-quality video depth...");
            byte[] result = ObjectCaptureBackend.detect(context, context.getClassLoader(),
                    detector -> {
                        checkCancelled(cancelled);
                        return bake(path, viewportWidth, viewportHeight, detector, cancelled, callback);
                    });
            if (cancelled.getAsBoolean()) return;
            if (result == null) { callback.onSkipped("No subject found in the video"); return; }
            VideoDepthTimeline timeline = VideoDepthTimeline.decode(result);
            if (timeline == null) throw new IOException("Video matte validation failed");
            if (cache != null && cacheKey != null && sourceStamp.equals(VideoDepthPolicy.fileStamp(path))) {
                callback.onStage("Saving prepared video depth...");
                try { cache.put(cacheKey, result, cancelled); }
                catch (IOException | RuntimeException cacheUnavailable) { /* Preparation remains usable without a cache. */ }
            }
            checkCancelled(cancelled);
            callback.onComplete(result, timeline.frames.size(), timeline.durationMs);
        } catch (VideoDepthPolicy.InputNotReady pending) {
            if (!cancelled.getAsBoolean()) callback.onWaitingForTrim(pending.getMessage());
        } catch (VideoDepthPolicy.TrimRequired trim) {
            if (!cancelled.getAsBoolean()) callback.onWaitingForTrim(trim.getMessage());
        } catch (InterruptedException cancelledWork) {
            // Cancellation is generation-based; never poison the shared detector executor.
        } catch (Exception | LinkageError error) {
            android.util.Log.w(DressroomModule.TAG, "Full-quality video depth preparation failed", error);
            if (!cancelled.getAsBoolean()) callback.onSkipped(error.getMessage() == null
                    ? error.getClass().getSimpleName() : error.getMessage());
        } finally { android.os.Process.setThreadPriority(priority); }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedException {
        if (cancelled.getAsBoolean()) throw new InterruptedException("Video depth cancelled");
    }

    private static void requireTrimmedFile(String path) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(path);
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    VideoDepthPolicy.requireDuration(format.containsKey(MediaFormat.KEY_DURATION)
                            ? format.getLong(MediaFormat.KEY_DURATION) : -1);
                    return;
                }
            }
            throw new VideoDepthPolicy.InputNotReady();
        } catch (VideoDepthPolicy.TrimRequired | VideoDepthPolicy.InputNotReady pending) {
            throw pending;
        } catch (IOException | RuntimeException writingOutput) {
            throw new VideoDepthPolicy.InputNotReady();
        } finally { extractor.release(); }
    }

    private static byte[] bake(String path, int viewportWidth, int viewportHeight, Object detector,
            BooleanSupplier cancelled, Progress progress) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        Bitmap input = null;
        DetailPass detail = null;
        try {
            extractor.setDataSource(path);
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String mime = candidate.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    extractor.selectTrack(i); format = candidate; break;
                }
            }
            if (format == null) throw new IOException("No video stream");
            long durationUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : -1;
            VideoDepthPolicy.requireDuration(durationUs);
            checkCancelled(cancelled);
            int durationMs = (int) ((durationUs + 999) / 1000);
            int rotation = format.containsKey(MediaFormat.KEY_ROTATION) ? format.getInteger(MediaFormat.KEY_ROTATION) : 0;
            int width = format.getInteger(MediaFormat.KEY_WIDTH), height = format.getInteger(MediaFormat.KEY_HEIGHT);
            if (rotation == 90 || rotation == 270) { int swap = width; width = height; height = swap; }
            double scale = Math.min(1d, Math.min(4096d / Math.max(width, height), Math.sqrt(4_500_000d / ((double) width * height))));
            width = Math.max(1, (int) Math.floor(width * scale)); height = Math.max(1, (int) Math.floor(height * scale));
            input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            detail = new DetailPass(width, height, viewportWidth, viewportHeight);
            final DetailPass detailPass = detail;
            PackWorkspace packing = new PackWorkspace();
            int[] pixels = new int[width * height];
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = startDecoder(format);
            var info = new MediaCodec.BufferInfo();
            List<VideoDepthTimeline.Frame> frames = new ArrayList<>();
            boolean inputDone = false, outputDone = false, anySubject = false;
            int lastPts = -1, idle = 0, bytes = 24;
            int fps = frameRate(format);
            while (!outputDone) {
                if (cancelled.getAsBoolean()) throw new InterruptedException("Video depth cancelled");
                if (!inputDone) {
                    int index = codec.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(index);
                        if (buffer == null) throw new IOException("Decoder input unavailable");
                        int count = extractor.readSampleData(buffer, 0);
                        long pts = extractor.getSampleTime();
                        if (count < 0 || pts < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true;
                        } else { codec.queueInputBuffer(index, 0, count, pts, 0); extractor.advance(); }
                    }
                }
                int index = codec.dequeueOutputBuffer(info, 10_000);
                if (index < 0) {
                    if (++idle > 300) throw new IOException("Video decoder stalled; no partial depth track saved");
                    continue;
                }
                idle = 0;
                outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                int pts = (int) (info.presentationTimeUs / 1000);
                boolean frame = info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
                if (frame && info.presentationTimeUs < 0 && lastPts < 0) frame = false;
                if (frame) {
                    if (info.presentationTimeUs > VideoDepthPolicy.MAX_DURATION_US)
                        throw new VideoDepthPolicy.TrimRequired();
                    int maxDurationMs = (int) (VideoDepthPolicy.MAX_DURATION_US / 1000);
                    if (pts == lastPts && pts + 1 < maxDurationMs) pts = lastPts + 1;
                    if (pts >= maxDurationMs && lastPts < maxDurationMs - 1) pts = maxDurationMs - 1;
                    if (pts >= durationMs && pts < maxDurationMs) durationMs = pts + 1;
                }
                try {
                    if (frame) {
                        if (pts < 0 || pts <= lastPts || pts >= durationMs) throw new IOException("Non-monotonic video frame timestamps");
                        try (Image image = codec.getOutputImage(index)) {
                            MediaFormat output = codec.getOutputFormat();
                            int standard = output.containsKey(MediaFormat.KEY_COLOR_STANDARD)
                                    ? output.getInteger(MediaFormat.KEY_COLOR_STANDARD) : MediaFormat.COLOR_STANDARD_BT709;
                            int range = output.containsKey(MediaFormat.KEY_COLOR_RANGE)
                                    ? output.getInteger(MediaFormat.KEY_COLOR_RANGE) : MediaFormat.COLOR_RANGE_LIMITED;
                            int transfer = output.containsKey(MediaFormat.KEY_COLOR_TRANSFER)
                                    ? output.getInteger(MediaFormat.KEY_COLOR_TRANSFER) : MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
                            if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG)
                                throw new IOException("HDR video needs a tone-mapped SDR source for accurate depth");
                            if (image == null || image.getFormat() != ImageFormat.YUV_420_888
                                    || !yuv420ImageToCenterCropArgb(image, rotation, width, height, pixels, standard, range))
                                throw new IOException("Decoder cannot supply exact video frames");
                            input.setPixels(pixels, 0, width, 0, 0, width, height);
                        }
                    }
                } finally { codec.releaseOutputBuffer(index, false); }
                if (!frame) continue;
                lastPts = pts;
                Bitmap mask = null;
                VideoDepthTimeline.Frame matte;
                try {
                    checkCancelled(cancelled);
                    mask = MaskAlpha.detect(detector, input, "video frame");
                    checkCancelled(cancelled);
                    if (mask == null) mask = MaskAlpha.detect(detector, input, "video frame retry");
                    checkCancelled(cancelled);
                    final Bitmap fullInput = input;
                    mask = MaskAlpha.refine(mask, () -> detailPass.detect(detector, fullInput, cancelled));
                    checkCancelled(cancelled);
                    matte = mask == null ? VideoDepthTimeline.compress(pts, 0, 0, 0, 0, new byte[0]) : packFrame(pts, mask, packing);
                    checkCancelled(cancelled);
                } finally { if (mask != null && !mask.isRecycled()) mask.recycle(); }
                anySubject |= !matte.empty();
                frames.add(matte); bytes += 24 + matte.compressed().length;
                if (frames.size() > VideoDepthTimeline.MAX_FRAMES || bytes > VideoDepthTimeline.MAX_BYTES)
                    throw new IOException("Full-quality video depth exceeds budget; choose a shorter video");
                if (frames.size() == 1 || frames.size() % 4 == 0)
                    progress.onProgress(frames.size(), Math.max(frames.size(), Math.round(durationMs * Math.max(1, fps) / 1000f)));
            }
            checkCancelled(cancelled);
            if (frames.isEmpty()) throw new IOException("No video frames decoded");
            return anySubject ? new VideoDepthTimeline(width, height, durationMs, frames).encode() : null;
        } finally {
            if (detail != null) detail.close();
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) {}
                try { codec.release(); } catch (RuntimeException ignored) {}
            }
            try { extractor.release(); } finally { if (input != null) input.recycle(); }
        }
    }

    static int frameRate(MediaFormat format) {
        if (format == null || !format.containsKey(MediaFormat.KEY_FRAME_RATE)) return 30;
        try {
            Number value = format.getNumber(MediaFormat.KEY_FRAME_RATE);
            if (value != null && Double.isFinite(value.doubleValue()) && value.doubleValue() > 0d)
                return Math.max(1, (int) Math.round(value.doubleValue()));
        } catch (RuntimeException ignored) {}
        return 30;
    }

    private static MediaCodec startDecoder(MediaFormat format) throws IOException {
        String mime = format.getString(MediaFormat.KEY_MIME);
        IOException failure = new IOException("No decoder can supply exact video frames");
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder()) continue;
            MediaCodec candidate = null;
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                if (!caps.isFormatSupported(format)) continue;
                candidate = MediaCodec.createByCodecName(info.getName());
                candidate.configure(format, null, null, 0); candidate.start();
                return candidate;
            } catch (IOException | RuntimeException error) {
                failure.addSuppressed(error);
                if (candidate != null) {
                    try { candidate.release(); } catch (RuntimeException ignored) {}
                }
            }
        }
        throw failure;
    }

    static VideoDepthTimeline.Frame packFrame(int pts, Bitmap mask) {
        return packFrame(pts, mask, new PackWorkspace());
    }

    private static final class PackWorkspace {
        byte[] alpha = new byte[0];
        int[] row = new int[0];
    }

    private static VideoDepthTimeline.Frame packFrame(int pts, Bitmap mask, PackWorkspace workspace) {
        Rect bounds = MaskAlpha.bounds(mask);
        if (bounds.isEmpty()) return VideoDepthTimeline.compress(pts, 0, 0, 0, 0, new byte[0]);
        int width = bounds.width(), length = width * bounds.height();
        if (workspace.alpha.length < length) workspace.alpha = new byte[length];
        if (workspace.row.length < width) workspace.row = new int[width];
        byte[] alpha = workspace.alpha;
        int[] row = workspace.row;
        for (int y = 0; y < bounds.height(); y++) {
            mask.getPixels(row, 0, width, bounds.left, bounds.top + y, width, 1);
            for (int x = 0; x < width; x++) alpha[y * width + x] = (byte) (row[x] >>> 24);
        }
        return VideoDepthTimeline.compress(pts, bounds.left, bounds.top, bounds.width(), bounds.height(), alpha, length);
    }

    private static final class DetailPass implements AutoCloseable {
        final int width, height;
        final Matrix mapping = new Matrix(), inverse = new Matrix();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Bitmap bitmap;
        Canvas canvas;
        DetailPass(int inputWidth, int inputHeight, int viewportWidth, int viewportHeight) {
            if (viewportWidth <= 0 || viewportHeight <= 0) { width = height = 0; return; }
            float scale = Math.min(1f, Math.min(1440f / viewportWidth, 4096f / viewportHeight));
            width = Math.max(1, Math.round(viewportWidth * scale));
            height = Math.max(1, Math.round(viewportHeight * scale));
            float zoom = Math.max(width / (float) inputWidth, height / (float) inputHeight);
            mapping.setScale(zoom, zoom);
            mapping.postTranslate((width - inputWidth * zoom) * .5f, (height - inputHeight * zoom) * .5f);
            mapping.invert(inverse);
        }
        Bitmap detect(Object detector, Bitmap input, BooleanSupplier cancelled) throws Exception {
            if (width <= 0 || height <= 0) return null;
            if (bitmap == null) {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                canvas = new Canvas(bitmap);
            }
            bitmap.eraseColor(Color.TRANSPARENT);
            canvas.drawBitmap(input, mapping, paint);
            Bitmap mask = null;
            try {
                checkCancelled(cancelled);
                mask = MaskAlpha.detect(detector, bitmap, "video visible detail");
                checkCancelled(cancelled);
                if (mask == null) mask = MaskAlpha.detect(detector, bitmap, "video visible detail retry");
                checkCancelled(cancelled);
                if (mask == null) return null;
                Bitmap full = Bitmap.createBitmap(input.getWidth(), input.getHeight(), Bitmap.Config.ARGB_8888);
                new Canvas(full).drawBitmap(mask, inverse, paint);
                return full;
            } finally { if (mask != null) mask.recycle(); }
        }
        public void close() {
            if (bitmap != null) bitmap.recycle();
            bitmap = null; canvas = null;
        }
    }

    private static boolean yuv420ImageToCenterCropArgb(
            Image image, int rotationDegrees, int dstW, int dstH, int[] outPixels, int standard, int range) {
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) return false;
        Rect crop = image.getCropRect();
        int cropLeft = crop.left;
        int cropTop = crop.top;
        int srcW = crop.width();
        int srcH = crop.height();
        if (srcW <= 0 || srcH <= 0) return false;

        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int yPixStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixStride = planes[2].getPixelStride();
        int yBase = yBuf.position(), uBase = uBuf.position(), vBase = vBuf.position();
        boolean full = range == MediaFormat.COLOR_RANGE_FULL;
        int yc = full ? 256 : 298;
        int rc, gu, gv, bc;
        if (standard == MediaFormat.COLOR_STANDARD_BT2020) {
            rc = full ? 377 : 430; gu = full ? 42 : 48; gv = full ? 146 : 167; bc = full ? 482 : 548;
        } else if (standard == MediaFormat.COLOR_STANDARD_BT709) {
            rc = full ? 403 : 459; gu = full ? 48 : 55; gv = full ? 120 : 136; bc = full ? 475 : 541;
        } else {
            rc = full ? 359 : 409; gu = full ? 88 : 100; gv = full ? 183 : 208; bc = full ? 454 : 516;
        }
        int yLimit = yBuf.limit();
        int uLimit = uBuf.limit();
        int vLimit = vBuf.limit();

        int normRot = ((rotationDegrees % 360) + 360) % 360;
        boolean swapped = normRot == 90 || normRot == 270;
        int rotW = swapped ? srcH : srcW;
        int rotH = swapped ? srcW : srcH;

        float scale = Math.max((float) dstW / rotW, (float) dstH / rotH);
        float invScale = 1f / scale;
        float offsetX = (rotW - dstW * invScale) * 0.5f;
        float offsetY = (rotH - dstH * invScale) * 0.5f;

        int[] rxTable = new int[dstW];
        for (int dx = 0; dx < dstW; dx++) {
            int rx = (int) (offsetX + (dx + 0.5f) * invScale);
            rxTable[dx] = Math.max(0, Math.min(rotW - 1, rx));
        }

        for (int dy = 0; dy < dstH; dy++) {
            int ry = Math.max(0, Math.min(rotH - 1, (int) (offsetY + (dy + 0.5f) * invScale)));
            int dstRow = dy * dstW;
            for (int dx = 0; dx < dstW; dx++) {
                int rx = rxTable[dx];
                int sx;
                int sy;
                switch (normRot) {
                    case 90 -> {
                        sx = ry;
                        sy = srcH - 1 - rx;
                    }
                    case 180 -> {
                        sx = srcW - 1 - rx;
                        sy = srcH - 1 - ry;
                    }
                    case 270 -> {
                        sx = srcW - 1 - ry;
                        sy = rx;
                    }
                    default -> {
                        sx = rx;
                        sy = ry;
                    }
                }
                int px = cropLeft + sx;
                int py = cropTop + sy;
                int yIdx = yBase + py * yRowStride + px * yPixStride;
                int uvX = px >> 1;
                int uvY = py >> 1;
                int uIdx = uBase + uvY * uRowStride + uvX * uPixStride;
                int vIdx = vBase + uvY * vRowStride + uvX * vPixStride;
                if (yIdx < 0
                        || yIdx >= yLimit
                        || uIdx < 0
                        || uIdx >= uLimit
                        || vIdx < 0
                        || vIdx >= vLimit) {
                    return false;
                }
                int yVal = (yBuf.get(yIdx) & 0xff) - (full ? 0 : 16);
                if (yVal < 0) yVal = 0;
                int uVal = (uBuf.get(uIdx) & 0xff) - 128;
                int vVal = (vBuf.get(vIdx) & 0xff) - 128;

                int c = yc * yVal;
                int r = (c + rc * vVal + 128) >> 8;
                int g = (c - gu * uVal - gv * vVal + 128) >> 8;
                int b = (c + bc * uVal + 128) >> 8;
                if (r < 0) r = 0;
                else if (r > 255) r = 255;
                if (g < 0) g = 0;
                else if (g > 255) g = 255;
                if (b < 0) b = 0;
                else if (b > 255) b = 255;
                outPixels[dstRow + dx] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        return true;
    }

}
