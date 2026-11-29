package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Offline NPU video wallpaper baker running inside Dressroom.
 *
 * <p>Uses a sequential hardware {@link MediaExtractor} + {@link MediaCodec} pass (~1-2 ms/frame) to
 * segment up to native 60 fps (capped at {@value VideoDepthTrack#MAX_FRAMES} frames / 15 s) on
 * Samsung's fast 2-model NPU stack, with adaptive pacing for slower NPUs and automatic {@link
 * MediaMetadataRetriever} fallback.
 */
final class VideoDepthBaker {
    private static final int MAX_DURATION_MS = 15_000;
    private static final int MAX_FRAMES = VideoDepthTrack.MAX_FRAMES;
    private static final int FALLBACK_FPS = 15;
    private static final int MASK_MAX_LONG_SIDE = 480;
    private static final int NPU_MAX_LONG_SIDE = 512;
    private static final long CODEC_TIMEOUT_US = 10_000L;

    interface Progress {
        void onProgress(int done, int total);

        void onComplete(byte[] trackBytes, int frameCount, int durationMs);

        void onSkipped(String reason);
    }

    private VideoDepthBaker() {}

    static String resolveVideoPath(Object editorData) {
        if (editorData == null) return "";
        for (String getter :
                new String[] {
                    "getVideoEditingPath",
                    "getVideoOriginalFilePath"
                }) {
            try {
                Object value = Reflect.call(editorData, getter);
                if (value != null) {
                    String path = value.toString();
                    if (!path.isEmpty() && new File(path).isFile()) return path;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return "";
    }

    static int[] scaledViewport(int viewWidth, int viewHeight, int maxLongSide) {
        int safeW = Math.max(1, viewWidth);
        int safeH = Math.max(1, viewHeight);
        int longSide = Math.max(safeW, safeH);
        float scale = Math.min(1f, (float) maxLongSide / longSide);
        return new int[] {
            Math.max(16, Math.round(safeW * scale)),
            Math.max(16, Math.round(safeH * scale))
        };
    }

    /**
     * Computes adaptive target frame stride (1 = keep every planned frame, 2 = keep every 2nd, etc.)
     * based on observed average NPU latency so slower devices finish within ~20 s while fast NPUs
     * keep full native frame rate.
     */
    static int adaptiveFrameStride(long avgNpuMs, int remainingFrames) {
        if (avgNpuMs <= 0L || remainingFrames <= 24) return 1;
        long projectedMs = avgNpuMs * remainingFrames;
        if (projectedMs <= 20_000L) return 1;
        int stride = (int) Math.ceil(projectedMs / 18_000.0);
        return Math.max(1, Math.min(4, stride));
    }

    /**
     * Maps a destination pixel {@code (dx, dy)} in a center-cropped {@code dstW x dstH} viewport
     * back to unrotated source coordinates {@code (sx, sy)} inside {@code srcW x srcH} for the
     * video's {@code rotationDegrees} ({@code 0, 90, 180, 270}).
     */
    static void mapRotatedCenterCrop(
            int dx,
            int dy,
            int dstW,
            int dstH,
            int srcW,
            int srcH,
            int rotationDegrees,
            int[] outSrcXY) {
        int normRot = ((rotationDegrees % 360) + 360) % 360;
        boolean swapped = normRot == 90 || normRot == 270;
        int rotW = swapped ? srcH : srcW;
        int rotH = swapped ? srcW : srcH;

        float scale = Math.max((float) dstW / Math.max(1, rotW), (float) dstH / Math.max(1, rotH));
        float cropW = dstW / scale;
        float cropH = dstH / scale;
        float cropLeft = (rotW - cropW) * 0.5f;
        float cropTop = (rotH - cropH) * 0.5f;

        int rx = Math.max(0, Math.min(rotW - 1, (int) (cropLeft + (dx + 0.5f) / scale)));
        int ry = Math.max(0, Math.min(rotH - 1, (int) (cropTop + (dy + 0.5f) / scale)));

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
        outSrcXY[0] = Math.max(0, Math.min(srcW - 1, sx));
        outSrcXY[1] = Math.max(0, Math.min(srcH - 1, sy));
    }

    /**
     * Runs synchronously on the caller's background thread (expected to be {@link
     * DepthEffects}'s serialized scan executor so DVS native state is never touched concurrently).
     */
    static void bakeSync(
            Context editorContext,
            String videoPath,
            int viewportWidth,
            int viewportHeight,
            BooleanSupplier cancelled,
            Progress callback) {
        if (videoPath == null || videoPath.isEmpty() || !new File(videoPath).isFile()) {
            callback.onSkipped("No local video file");
            return;
        }
        if (!NpuSubjectSegmenter.isHardwarePresent()) {
            callback.onSkipped("NPU models unavailable");
            return;
        }
        NpuSubjectSegmenter segmenter =
                new NpuSubjectSegmenter(editorContext == null ? null : editorContext.getClassLoader());
        Bitmap npuBuffer = null;
        Bitmap maskBuffer = null;
        try {
            VideoMeta meta = probeMetadata(videoPath);
            if (meta.durationMs < 250) {
                callback.onSkipped("Video duration unavailable");
                return;
            }
            if (cancelled.getAsBoolean()) return;
            if (!segmenter.ensureInitialized(true)) {
                callback.onSkipped("NPU init failed: " + segmenter.unavailableReason());
                return;
            }

            int[] npuSize = scaledViewport(viewportWidth, viewportHeight, NPU_MAX_LONG_SIDE);
            int[] maskSize = scaledViewport(viewportWidth, viewportHeight, MASK_MAX_LONG_SIDE);
            int npuW = npuSize[0], npuH = npuSize[1];
            int maskW = maskSize[0], maskH = maskSize[1];
            npuBuffer = Bitmap.createBitmap(npuW, npuH, Bitmap.Config.ARGB_8888);
            maskBuffer = Bitmap.createBitmap(maskW, maskH, Bitmap.Config.ARGB_8888);
            Canvas npuCanvas = new Canvas(npuBuffer);
            Canvas maskCanvas = new Canvas(maskBuffer);
            Paint filterPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
            int[] rowPixels = new int[maskW];
            byte[] fullAlpha = new byte[maskW * maskH];

            int clampedDuration = Math.min(meta.durationMs, MAX_DURATION_MS);
            long startedAt = SystemClock.uptimeMillis();
            List<VideoDepthTrack.RawFrame> bakedFrames =
                    bakeViaMediaCodec(
                            videoPath,
                            meta,
                            clampedDuration,
                            segmenter,
                            npuBuffer,
                            maskBuffer,
                            maskCanvas,
                            filterPaint,
                            rowPixels,
                            fullAlpha,
                            cancelled,
                            callback);
            boolean usedCodec = bakedFrames != null && bakedFrames.size() >= 2;
            if (!usedCodec && !cancelled.getAsBoolean()) {
                Log.i(
                        DressroomModule.TAG,
                        "Sequential MediaCodec bake unavailable; falling back to retriever");
                bakedFrames =
                        bakeViaRetriever(
                                videoPath,
                                clampedDuration,
                                segmenter,
                                npuBuffer,
                                npuCanvas,
                                maskBuffer,
                                maskCanvas,
                                filterPaint,
                                rowPixels,
                                fullAlpha,
                                cancelled,
                                callback);
            }
            if (cancelled.getAsBoolean()) return;
            if (bakedFrames == null || bakedFrames.isEmpty()) {
                callback.onSkipped("No frames decoded");
                return;
            }
            int nonEmptyFrames = 0;
            for (VideoDepthTrack.RawFrame f : bakedFrames) {
                if (!f.isEmpty()) nonEmptyFrames++;
            }
            if (nonEmptyFrames == 0) {
                callback.onSkipped("No subject frames segmented");
                return;
            }
            byte[] encoded =
                    VideoDepthTrack.encode(maskW, maskH, clampedDuration, bakedFrames);
            long elapsedMs = SystemClock.uptimeMillis() - startedAt;
            Log.i(
                    DressroomModule.TAG,
                    "NPU video depth baked ("
                            + (usedCodec ? "MediaCodec" : "retriever")
                            + "): frames="
                            + bakedFrames.size()
                            + " nonEmpty="
                            + nonEmptyFrames
                            + " size="
                            + (encoded.length / 1024)
                            + "KB elapsed="
                            + elapsedMs
                            + "ms");
            callback.onComplete(encoded, bakedFrames.size(), clampedDuration);
        } catch (Throwable error) {
            Log.w(DressroomModule.TAG, "NPU video depth bake failed", error);
            callback.onSkipped(
                    error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        } finally {
            segmenter.release();
            if (npuBuffer != null && !npuBuffer.isRecycled()) npuBuffer.recycle();
            if (maskBuffer != null && !maskBuffer.isRecycled()) maskBuffer.recycle();
        }
    }

    private record VideoMeta(int durationMs, float fps, int rotationDegrees) {}

    private static VideoMeta probeMetadata(String videoPath) {
        int durationMs = 0;
        float fps = 30f;
        int rotation = 0;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(videoPath);
            String durText = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (durText != null) durationMs = parsePositiveInt(durText);
            String rotText =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (rotText != null) rotation = parsePositiveInt(rotText);
            String countText =
                    retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
            if (countText != null && durationMs > 0) {
                int count = parsePositiveInt(countText);
                if (count > 1) {
                    float est = (count * 1000f) / durationMs;
                    if (est >= 5f && est <= 120f) fps = est;
                }
            }
        } catch (RuntimeException ignored) {
        } finally {
            try {
                retriever.release();
            } catch (RuntimeException | java.io.IOException ignored) {
            }
        }
        return new VideoMeta(durationMs, fps, rotation);
    }

    private static List<VideoDepthTrack.RawFrame> bakeViaMediaCodec(
            String videoPath,
            VideoMeta meta,
            int clampedDurationMs,
            NpuSubjectSegmenter segmenter,
            Bitmap npuBuffer,
            Bitmap maskBuffer,
            Canvas maskCanvas,
            Paint filterPaint,
            int[] rowPixels,
            byte[] fullAlpha,
            BooleanSupplier cancelled,
            Progress callback) {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(videoPath);
            int videoTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    videoTrack = i;
                    format = f;
                    break;
                }
            }
            if (videoTrack < 0 || format == null) return null;
            extractor.selectTrack(videoTrack);

            float fps = meta.fps;
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                try {
                    int fRate = format.getInteger(MediaFormat.KEY_FRAME_RATE);
                    if (fRate >= 5 && fRate <= 120) fps = fRate;
                } catch (RuntimeException ignored) {
                    try {
                        float fRate = format.getFloat(MediaFormat.KEY_FRAME_RATE);
                        if (fRate >= 5f && fRate <= 120f) fps = fRate;
                    } catch (RuntimeException ignored2) {
                    }
                }
            }
            int rotation = meta.rotationDegrees;
            if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                try {
                    rotation = format.getInteger(MediaFormat.KEY_ROTATION);
                } catch (RuntimeException ignored) {
                }
            }

            List<Integer> plan =
                    VideoDepthTrack.adaptiveSamplePlan(clampedDurationMs, fps, MAX_FRAMES);
            if (plan.size() < 2) return null;
            int totalPlanned = plan.size();

            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) return null;
            format.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            int npuW = npuBuffer.getWidth();
            int npuH = npuBuffer.getHeight();
            int maskW = maskBuffer.getWidth();
            int maskH = maskBuffer.getHeight();
            int[] npuPixels = new int[npuW * npuH];

            List<VideoDepthTrack.RawFrame> bakedFrames = new ArrayList<>(totalPlanned);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int nextPlanIdx = 0;
            int stride = 1;
            long npuSampleTotalMs = 0L;
            int npuSampleCount = 0;
            long maxPtsUs = (clampedDurationMs + 100L) * 1000L;
            int stalledPolls = 0;

            while (!outputDone && nextPlanIdx < totalPlanned) {
                if (cancelled.getAsBoolean()) return null;

                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        int sampleSize = inBuf == null ? -1 : extractor.readSampleData(inBuf, 0);
                        long samplePtsUs = extractor.getSampleTime();
                        if (sampleSize < 0 || samplePtsUs > maxPtsUs) {
                            codec.queueInputBuffer(
                                    inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, samplePtsUs, 0);
                            extractor.advance();
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone && ++stalledPolls > 200) break;
                    continue;
                }
                stalledPolls = 0;
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                        || outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                    continue;
                }
                if (outIdx < 0) continue;

                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                int framePtsMs = (int) Math.max(0L, info.presentationTimeUs / 1000L);
                boolean shouldTake =
                        info.size > 0
                                && nextPlanIdx < totalPlanned
                                && framePtsMs + 4 >= plan.get(nextPlanIdx);

                if (shouldTake) {
                    Image image = null;
                    boolean copied = false;
                    try {
                        image = codec.getOutputImage(outIdx);
                        if (image != null && image.getFormat() == ImageFormat.YUV_420_888) {
                            copied =
                                    yuv420ImageToCenterCropArgb(
                                            image, rotation, npuW, npuH, npuPixels);
                        }
                    } catch (RuntimeException ignored) {
                    } finally {
                        if (image != null) image.close();
                    }
                    codec.releaseOutputBuffer(outIdx, false);

                    if (copied) {
                        npuBuffer.setPixels(npuPixels, 0, npuW, 0, 0, npuW, npuH);
                        long t0 = SystemClock.uptimeMillis();
                        VideoDepthTrack.RawFrame rawFrame =
                                segmentSingleFrame(
                                        framePtsMs,
                                        segmenter,
                                        npuBuffer,
                                        maskBuffer,
                                        maskCanvas,
                                        filterPaint,
                                        maskW,
                                        maskH,
                                        rowPixels,
                                        fullAlpha);
                        long npuMs = SystemClock.uptimeMillis() - t0;
                        bakedFrames.add(rawFrame);

                        if (npuSampleCount < 6) {
                            npuSampleTotalMs += npuMs;
                            npuSampleCount++;
                            if (npuSampleCount == 6) {
                                long avgMs = npuSampleTotalMs / npuSampleCount;
                                stride = adaptiveFrameStride(avgMs, totalPlanned - nextPlanIdx);
                            }
                        }

                        // Advance past all planned slots covered by this decoded frame + stride.
                        nextPlanIdx += stride;
                        while (nextPlanIdx < totalPlanned && plan.get(nextPlanIdx) <= framePtsMs + 4) {
                            nextPlanIdx += stride;
                        }
                        int doneCount = Math.min(totalPlanned, nextPlanIdx);
                        if (bakedFrames.size() == 1
                                || bakedFrames.size() % 4 == 0
                                || doneCount >= totalPlanned) {
                            int reportedTotal =
                                    stride == 1
                                            ? totalPlanned
                                            : bakedFrames.size()
                                                    + Math.max(
                                                            0,
                                                            (totalPlanned - nextPlanIdx + stride - 1)
                                                                    / stride);
                            callback.onProgress(bakedFrames.size(), Math.max(bakedFrames.size(), reportedTotal));
                        }
                    }
                } else {
                    codec.releaseOutputBuffer(outIdx, false);
                }

                if (eos || framePtsMs >= clampedDurationMs) {
                    outputDone = true;
                }
            }
            return bakedFrames;
        } catch (Throwable error) {
            Log.w(DressroomModule.TAG, "MediaCodec video depth decode failed", error);
            return null;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (RuntimeException ignored) {
                }
                try {
                    codec.release();
                } catch (RuntimeException ignored) {
                }
            }
            try {
                extractor.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static List<VideoDepthTrack.RawFrame> bakeViaRetriever(
            String videoPath,
            int clampedDurationMs,
            NpuSubjectSegmenter segmenter,
            Bitmap npuBuffer,
            Canvas npuCanvas,
            Bitmap maskBuffer,
            Canvas maskCanvas,
            Paint filterPaint,
            int[] rowPixels,
            byte[] fullAlpha,
            BooleanSupplier cancelled,
            Progress callback) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(videoPath);
            List<Integer> timestamps =
                    VideoDepthTrack.sampleTimestampsMs(clampedDurationMs, FALLBACK_FPS, 180);
            if (timestamps.size() < 2) return null;
            int npuW = npuBuffer.getWidth();
            int npuH = npuBuffer.getHeight();
            int maskW = maskBuffer.getWidth();
            int maskH = maskBuffer.getHeight();
            int total = timestamps.size();
            List<VideoDepthTrack.RawFrame> bakedFrames = new ArrayList<>(total);

            for (int i = 0; i < total; i++) {
                if (cancelled.getAsBoolean()) return null;
                int ptsMs = timestamps.get(i);
                long ptsUs = ptsMs * 1000L;
                Bitmap raw = null;
                try {
                    raw =
                            retriever.getScaledFrameAtTime(
                                    ptsUs,
                                    MediaMetadataRetriever.OPTION_CLOSEST,
                                    Math.max(npuW, npuH),
                                    Math.max(npuW, npuH));
                } catch (RuntimeException ignored) {
                }
                if (raw == null) {
                    raw =
                            retriever.getFrameAtTime(
                                    ptsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                }
                if (raw == null || raw.isRecycled()) {
                    bakedFrames.add(new VideoDepthTrack.RawFrame(ptsMs, 0, 0, 0, 0, new byte[0]));
                    continue;
                }
                try {
                    drawCenterCrop(raw, npuCanvas, npuW, npuH, filterPaint);
                } finally {
                    raw.recycle();
                }
                bakedFrames.add(
                        segmentSingleFrame(
                                ptsMs,
                                segmenter,
                                npuBuffer,
                                maskBuffer,
                                maskCanvas,
                                filterPaint,
                                maskW,
                                maskH,
                                rowPixels,
                                fullAlpha));
                if (i == 0 || (i + 1) % 4 == 0 || i + 1 == total) {
                    callback.onProgress(i + 1, total);
                }
            }
            return bakedFrames;
        } finally {
            try {
                retriever.release();
            } catch (RuntimeException | java.io.IOException ignored) {
            }
        }
    }

    private static VideoDepthTrack.RawFrame segmentSingleFrame(
            int ptsMs,
            NpuSubjectSegmenter segmenter,
            Bitmap npuBuffer,
            Bitmap maskBuffer,
            Canvas maskCanvas,
            Paint filterPaint,
            int maskW,
            int maskH,
            int[] rowPixels,
            byte[] fullAlpha) {
        Bitmap seg = segmenter.segment(npuBuffer, true);
        if (seg == null || seg.isRecycled()) {
            return new VideoDepthTrack.RawFrame(ptsMs, 0, 0, 0, 0, new byte[0]);
        }
        try {
            maskBuffer.eraseColor(0);
            maskCanvas.drawBitmap(seg, null, new Rect(0, 0, maskW, maskH), filterPaint);
            extractAlpha(maskBuffer, maskW, maskH, rowPixels, fullAlpha);
            return VideoDepthTrack.cropAlpha(ptsMs, maskW, maskH, fullAlpha);
        } finally {
            seg.recycle();
        }
    }

    /**
     * Converts a {@link ImageFormat#YUV_420_888} decoded hardware video frame directly into a
     * rotation-corrected, center-cropped {@code dstW x dstH} ARGB pixel array in ~1 ms without
     * allocating an intermediate full-resolution bitmap.
     */
    private static boolean yuv420ImageToCenterCropArgb(
            Image image, int rotationDegrees, int dstW, int dstH, int[] outPixels) {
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
                int yIdx = py * yRowStride + px * yPixStride;
                int uvX = px >> 1;
                int uvY = py >> 1;
                int uIdx = uvY * uRowStride + uvX * uPixStride;
                int vIdx = uvY * vRowStride + uvX * vPixStride;
                if (yIdx < 0 || yIdx >= yLimit || uIdx < 0 || uIdx >= uLimit || vIdx < 0 || vIdx >= vLimit) {
                    outPixels[dstRow + dx] = 0xff000000;
                    continue;
                }
                int yVal = (yBuf.get(yIdx) & 0xff) - 16;
                if (yVal < 0) yVal = 0;
                int uVal = (uBuf.get(uIdx) & 0xff) - 128;
                int vVal = (vBuf.get(vIdx) & 0xff) - 128;

                int c = 298 * yVal;
                int r = (c + 409 * vVal + 128) >> 8;
                int g = (c - 100 * uVal - 208 * vVal + 128) >> 8;
                int b = (c + 516 * uVal + 128) >> 8;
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

    private static void drawCenterCrop(
            Bitmap src, Canvas dstCanvas, int dstW, int dstH, Paint paint) {
        int srcW = Math.max(1, src.getWidth());
        int srcH = Math.max(1, src.getHeight());
        float scale = Math.max((float) dstW / srcW, (float) dstH / srcH);
        float dx = (dstW - srcW * scale) * 0.5f;
        float dy = (dstH - srcH * scale) * 0.5f;
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(dx, dy);
        dstCanvas.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
        dstCanvas.drawBitmap(src, matrix, paint);
    }

    private static void extractAlpha(
            Bitmap mask, int width, int height, int[] row, byte[] outAlpha) {
        for (int y = 0; y < height; y++) {
            mask.getPixels(row, 0, width, 0, y, width, 1);
            int offset = y * width;
            for (int x = 0; x < width; x++) {
                outAlpha[offset + x] = (byte) (row[x] >>> 24);
            }
        }
    }

    private static int parsePositiveInt(String text) {
        try {
            return Math.max(0, Integer.parseInt(text.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
