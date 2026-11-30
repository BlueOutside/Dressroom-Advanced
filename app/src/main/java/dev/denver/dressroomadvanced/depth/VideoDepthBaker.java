package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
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
 * Offline NPU baker for video wallpapers, run inside Dressroom.
 *
 * <p>A sequential hardware {@link MediaExtractor} + {@link MediaCodec} pass yields every decoded
 * frame at the video's own rate, each one segmented on Samsung's DVS NPU stack and reduced to a
 * simplified outline. Nothing is subsampled, throttled or cached: the track covers the whole video
 * at native frame rate, and only its outline payload bounds how long a video may be.
 */
final class VideoDepthBaker {
    /** Safety bound for the detector input; phone panels stay below it, so baking runs native. */
    private static final int MAX_NPU_LONG_SIDE = 4096;

    private static final float CONTOUR_TOLERANCE = 2.5f;
    private static final long CODEC_TIMEOUT_US = 10_000L;
    private static final int TRACK_BYTE_BUDGET = 6 * 1024 * 1024;

    interface Progress {
        void onProgress(int done, int total);

        void onComplete(byte[] trackBytes, int frameCount, int durationMs);

        void onSkipped(String reason);
    }

    private VideoDepthBaker() {}

    private static final String[] VIDEO_EXTENSIONS = {
        ".mp4", ".m4v", ".mkv", ".webm", ".mov", ".3gp", ".ts"
    };

    /** The editor's video file, whether it points at the original or its own working copy. */
    static String resolveVideoPath(Object editorData) {
        if (editorData == null) return "";
        for (String getter :
                new String[] {
                    "getVideoEditingPath",
                    "getVideoOriginalFilePath",
                    "getStorageFilePath",
                    "getFilePath"
                }) {
            try {
                Object value = Reflect.call(editorData, getter);
                if (value == null) continue;
                String path = value.toString();
                if (path.startsWith("file://")) path = path.substring("file://".length());
                if (!path.isEmpty() && isVideoFile(path)) return path;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
        return "";
    }

    static boolean isVideoFile(String path) {
        if (path == null || path.isEmpty()) return false;
        if (!new File(path).isFile()) return false;
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        for (String extension : VIDEO_EXTENSIONS) {
            if (lower.endsWith(extension)) return true;
        }
        return false;
    }

    /** Scales {@code viewWidth x viewHeight} down to {@code maxLongSide} at most, never up. */
    static int[] scaledViewport(int viewWidth, int viewHeight, int maxLongSide) {
        int safeW = Math.max(1, viewWidth);
        int safeH = Math.max(1, viewHeight);
        int longSide = Math.max(safeW, safeH);
        float scale = Math.min(1f, (float) maxLongSide / longSide);
        return new int[] {
            Math.max(16, Math.round(safeW * scale)), Math.max(16, Math.round(safeH * scale))
        };
    }

    /** Size handed to the detector: the picker viewport itself unless it exceeds the safety bound. */
    static int[] npuInputSize(int viewportWidth, int viewportHeight) {
        return scaledViewport(viewportWidth, viewportHeight, MAX_NPU_LONG_SIDE);
    }

    /**
     * Runs synchronously on the caller's background thread (expected to be {@link DepthEffects}'s
     * serialized scan executor so DVS native state is never touched concurrently).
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
        Bitmap input = null;
        try {
            VideoMeta meta = probeMetadata(videoPath);
            if (meta.durationMs() < 250) {
                callback.onSkipped("Video duration unavailable");
                return;
            }
            if (cancelled.getAsBoolean()) return;
            if (!segmenter.ensureInitialized(true)) {
                callback.onSkipped("NPU init failed: " + segmenter.unavailableReason());
                return;
            }

            int[] inputSize = npuInputSize(viewportWidth, viewportHeight);
            int inputW = inputSize[0], inputH = inputSize[1];
            int coordWidth = Math.max(1, viewportWidth);
            int coordHeight = Math.max(1, viewportHeight);
            input = Bitmap.createBitmap(inputW, inputH, Bitmap.Config.ARGB_8888);
            FrameSink sink =
                    new FrameSink(segmenter, input, coordWidth, coordHeight, meta.fps());
            long startedAt = SystemClock.uptimeMillis();
            List<VideoDepthTrack.RawFrame> bakedFrames =
                    bakeViaMediaCodec(videoPath, meta, inputW, inputH, sink, cancelled, callback);
            boolean usedCodec = bakedFrames != null && bakedFrames.size() >= 2;
            if (!usedCodec && !cancelled.getAsBoolean()) {
                Log.i(
                        DressroomModule.TAG,
                        "Sequential MediaCodec bake unavailable; falling back to retriever");
                bakedFrames = bakeViaRetriever(videoPath, meta, inputW, inputH, sink, cancelled, callback);
            }
            if (cancelled.getAsBoolean()) return;
            if (bakedFrames == null || bakedFrames.isEmpty()) {
                callback.onSkipped("No frames decoded");
                return;
            }
            int nonEmptyFrames = 0;
            for (VideoDepthTrack.RawFrame frame : bakedFrames) {
                if (!frame.isEmpty()) nonEmptyFrames++;
            }
            if (nonEmptyFrames == 0) {
                callback.onSkipped("No subject frames segmented");
                return;
            }
            int durationMs = bakedFrames.get(bakedFrames.size() - 1).ptsMs();
            byte[] encoded =
                    VideoDepthTrack.encode(coordWidth, coordHeight, durationMs, bakedFrames);
            Log.i(
                    DressroomModule.TAG,
                    "NPU video depth baked ("
                            + (usedCodec ? "MediaCodec" : "retriever")
                            + ", native fps): frames="
                            + bakedFrames.size()
                            + " nonEmpty="
                            + nonEmptyFrames
                            + " input="
                            + inputW
                            + "x"
                            + inputH
                            + " track="
                            + (encoded.length / 1024)
                            + "KB elapsed="
                            + (SystemClock.uptimeMillis() - startedAt)
                            + "ms");
            callback.onComplete(encoded, bakedFrames.size(), durationMs);
        } catch (Throwable error) {
            Log.w(DressroomModule.TAG, "NPU video depth bake failed", error);
            callback.onSkipped(
                    error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        } finally {
            segmenter.release();
            if (input != null && !input.isRecycled()) input.recycle();
        }
    }

    private record VideoMeta(int durationMs, float fps, int rotationDegrees) {}

    /** Turns decoded frames into outline frames, tracking the budget for the finished track. */
    private static final class FrameSink {
        private final NpuSubjectSegmenter segmenter;
        private final Bitmap input;
        private final int coordWidth;
        private final int coordHeight;
        private final float scaleX;
        private final float scaleY;
        private final int[] row;
        private final byte[] alpha;
        private final List<VideoDepthTrack.RawFrame> frames = new ArrayList<>();
        private int payloadBytes;
        private boolean budgetReached;

        FrameSink(
                NpuSubjectSegmenter segmenter,
                Bitmap input,
                int coordWidth,
                int coordHeight,
                float sourceFps) {
            this.segmenter = segmenter;
            this.input = input;
            this.coordWidth = coordWidth;
            this.coordHeight = coordHeight;
            this.scaleX = coordWidth / (float) Math.max(1, input.getWidth());
            this.scaleY = coordHeight / (float) Math.max(1, input.getHeight());
            this.row = new int[input.getWidth()];
            this.alpha = new byte[input.getWidth() * input.getHeight()];
            this.sourceFps = sourceFps;
        }

        private final float sourceFps;

        boolean budgetReached() {
            return budgetReached;
        }

        int frameCount() {
            return frames.size();
        }

        List<VideoDepthTrack.RawFrame> frames() {
            return frames;
        }

        /** Planned frame total, used only to size the progress bar. */
        int expectedFrames(int durationMs) {
            float fps = Float.isFinite(sourceFps) && sourceFps >= 5f ? sourceFps : 30f;
            int planned = Math.round((durationMs * fps) / 1000f);
            return Math.max(1, Math.min(VideoDepthTrack.MAX_FRAMES, planned));
        }

        void add(int ptsMs) {
            if (budgetReached) return;
            if (frames.size() >= VideoDepthTrack.MAX_FRAMES) {
                budgetReached = true;
                Log.w(
                        DressroomModule.TAG,
                        "Video depth track stopped at " + frames.size() + " frames (frame limit)");
                return;
            }
            VideoDepthTrack.RawFrame frame = segment(ptsMs);
            if (frame != null) frames.add(frame);
            payloadBytes += frame == null ? 0 : frame.pointCount() * 4;
            if (payloadBytes > TRACK_BYTE_BUDGET) {
                budgetReached = true;
                Log.w(
                        DressroomModule.TAG,
                        "Video depth track stopped at " + frames.size() + " frames (size limit)");
            }
        }

        private VideoDepthTrack.RawFrame segment(int ptsMs) {
            Bitmap mask = segmenter.segment(input, true);
            if (mask == null || mask.isRecycled()) return new VideoDepthTrack.RawFrame(ptsMs, null);
            try {
                int width = Math.min(input.getWidth(), mask.getWidth());
                int height = Math.min(input.getHeight(), mask.getHeight());
                extractAlpha(mask, width, height);
                Path traced = DepthGeometry.alphaContour(alpha, width, height, 0, 0, CONTOUR_TOLERANCE);
                if (traced == null) return new VideoDepthTrack.RawFrame(ptsMs, null);
                short[][] contours = VideoDepthTrack.contoursOf(traced, coordWidth, coordHeight);
                if (contours == null) return new VideoDepthTrack.RawFrame(ptsMs, null);
                if (scaleX != 1f || scaleY != 1f) scale(contours);
                return new VideoDepthTrack.RawFrame(ptsMs, contours);
            } finally {
                mask.recycle();
            }
        }

        private void scale(short[][] contours) {
            for (short[] contour : contours) {
                for (int i = 0; i + 1 < contour.length; i += 2) {
                    int x = Math.round(contour[i] * scaleX);
                    int y = Math.round(contour[i + 1] * scaleY);
                    contour[i] = (short) Math.max(0, Math.min(coordWidth, x));
                    contour[i + 1] = (short) Math.max(0, Math.min(coordHeight, y));
                }
            }
        }

        private void extractAlpha(Bitmap mask, int width, int height) {
            for (int y = 0; y < height; y++) {
                mask.getPixels(row, 0, width, 0, y, width, 1);
                int offset = y * input.getWidth();
                for (int x = 0; x < width; x++) alpha[offset + x] = (byte) (row[x] >>> 24);
            }
        }
    }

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
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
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

    /** Decodes the whole video in order and bakes every frame it emits. */
    private static List<VideoDepthTrack.RawFrame> bakeViaMediaCodec(
            String videoPath,
            VideoMeta meta,
            int inputW,
            int inputH,
            FrameSink sink,
            BooleanSupplier cancelled,
            Progress callback) {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(videoPath);
            int videoTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat candidate = extractor.getTrackFormat(i);
                String mime = candidate.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    videoTrack = i;
                    format = candidate;
                    break;
                }
            }
            if (videoTrack < 0 || format == null) return null;
            extractor.selectTrack(videoTrack);

            int rotation = meta.rotationDegrees();
            if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                try {
                    rotation = format.getInteger(MediaFormat.KEY_ROTATION);
                } catch (RuntimeException ignored) {
                }
            }
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) return null;
            format.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            int[] pixels = new int[inputW * inputH];
            int total = sink.expectedFrames(meta.durationMs());
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int stalledPolls = 0;
            int lastPtsMs = -1;

            while (!outputDone && !sink.budgetReached()) {
                if (cancelled.getAsBoolean()) return null;

                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        int sampleSize = inBuf == null ? -1 : extractor.readSampleData(inBuf, 0);
                        long samplePtsUs = extractor.getSampleTime();
                        if (sampleSize < 0 || samplePtsUs < 0) {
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
                boolean take = info.size > 0 && framePtsMs != lastPtsMs;
                if (take) {
                    Image image = null;
                    boolean copied = false;
                    try {
                        image = codec.getOutputImage(outIdx);
                        if (image != null && image.getFormat() == ImageFormat.YUV_420_888) {
                            copied = yuv420ImageToCenterCropArgb(image, rotation, inputW, inputH, pixels);
                        }
                    } catch (RuntimeException ignored) {
                    } finally {
                        if (image != null) image.close();
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if (copied) {
                        sink.input.setPixels(pixels, 0, inputW, 0, 0, inputW, inputH);
                        sink.add(framePtsMs);
                        lastPtsMs = framePtsMs;
                        int done = sink.frameCount();
                        if (done == 1 || done % 8 == 0) {
                            callback.onProgress(done, Math.max(done, total));
                        }
                    }
                } else {
                    codec.releaseOutputBuffer(outIdx, false);
                }
                if (eos) outputDone = true;
            }
            return sink.frames();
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

    /** Fallback when the hardware decoder path is unavailable: sample at the video's own rate. */
    private static List<VideoDepthTrack.RawFrame> bakeViaRetriever(
            String videoPath,
            VideoMeta meta,
            int inputW,
            int inputH,
            FrameSink sink,
            BooleanSupplier cancelled,
            Progress callback) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        try {
            retriever.setDataSource(videoPath);
            List<Integer> timestamps =
                    VideoDepthTrack.sampleTimestampsMs(
                            meta.durationMs(), meta.fps(), VideoDepthTrack.MAX_FRAMES);
            if (timestamps.size() < 2) return null;
            int total = timestamps.size();
            for (int i = 0; i < total && !sink.budgetReached(); i++) {
                if (cancelled.getAsBoolean()) return null;
                int ptsMs = timestamps.get(i);
                Bitmap raw = null;
                try {
                    raw =
                            retriever.getScaledFrameAtTime(
                                    ptsMs * 1000L,
                                    MediaMetadataRetriever.OPTION_CLOSEST,
                                    Math.max(inputW, inputH),
                                    Math.max(inputW, inputH));
                } catch (RuntimeException ignored) {
                }
                if (raw == null) {
                    raw =
                            retriever.getFrameAtTime(
                                    ptsMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                }
                if (raw == null || raw.isRecycled()) {
                    sink.add(ptsMs);
                    continue;
                }
                try {
                    new Canvas(sink.input)
                            .drawBitmap(raw, centerCrop(raw, inputW, inputH), paint);
                } finally {
                    raw.recycle();
                }
                sink.add(ptsMs);
                if (i == 0 || (i + 1) % 4 == 0 || i + 1 == total) callback.onProgress(i + 1, total);
            }
            return sink.frames();
        } catch (RuntimeException error) {
            Log.w(DressroomModule.TAG, "Retriever video depth decode failed", error);
            return null;
        } finally {
            try {
                retriever.release();
            } catch (RuntimeException | java.io.IOException ignored) {
            }
        }
    }

    private static Matrix centerCrop(Bitmap source, int dstW, int dstH) {
        float scale =
                Math.max(
                        dstW / (float) Math.max(1, source.getWidth()),
                        dstH / (float) Math.max(1, source.getHeight()));
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(
                (dstW - source.getWidth() * scale) * 0.5f,
                (dstH - source.getHeight() * scale) * 0.5f);
        return matrix;
    }

    /**
     * Converts a {@link ImageFormat#YUV_420_888} decoded hardware video frame directly into a
     * rotation-corrected, center-cropped {@code dstW x dstH} ARGB pixel array without allocating an
     * intermediate full-resolution bitmap.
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
                if (yIdx < 0
                        || yIdx >= yLimit
                        || uIdx < 0
                        || uIdx >= uLimit
                        || vIdx < 0
                        || vIdx >= vLimit) {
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

    private static int parsePositiveInt(String text) {
        try {
            return Math.max(0, Integer.parseInt(text.trim()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
