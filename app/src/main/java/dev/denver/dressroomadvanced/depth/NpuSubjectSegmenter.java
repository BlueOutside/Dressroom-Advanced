package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Log;

import srib.vizinsight.dvs.DVS;
import srib.vizinsight.dvs.UNF_Object_RoI_Info;
import srib.vizinsight.dvs.UNF_Object_Segment_Info;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Predicate;

/**
 * Hardware-accelerated subject segmenter backed by Samsung's on-device NPU DVS stack
 * ({@code libdvs.camera.samsung.so} + SNAP AIDL HTP/NPU daemon).
 *
 * <p>Supports two-model fast mode (object detector + segmenter without refiner, ~33 ms/frame on
 * Hexagon V81) with automatic fallback to three-model precision mode when refiner output is
 * required by a device's DVS binary.
 */
final class NpuSubjectSegmenter {
    static final int DEFAULT_DETECT_THR = 35;
    static final int DEFAULT_QUALITY_THR = 65;
    static final int DEFAULT_SEG_THR = 40;
    static final int DEFAULT_MAX_PASS = 3;

    private static final String[] MODEL_DIRS = {
        "/vendor/etc/saiv/image_understanding/db/dvs",
        "/system/etc/saiv/image_understanding/db/dvs",
        "/system_ext/etc/saiv/image_understanding/db/dvs"
    };

    private static final String[][] MODEL_EXTENSIONS = {
        {"dlc", "dvs_segmenter_cnn.dlc", "dvs_od_cnn.dlc", "dis_refiner_cnn.dlc"},
        {"nnc", "dvs_segmenter_cnn.nnc", "dvs_od_cnn.nnc", "dis_refiner_cnn.nnc"},
        {"dla", "dvs_segmenter_cnn.dla", "dvs_od_cnn.dla", "dis_refiner_cnn.dla"},
        {"tflite", "dvs_segmenter_cnn.tflite", "dvs_od_cnn.tflite", "dis_refiner_cnn.tflite"}
    };

    record ModelSet(String segmenter, String detector, String refiner, String format) {
        boolean hasRefiner() {
            return refiner != null && !refiner.isEmpty();
        }
    }

    private final ClassLoader hostLoader;
    private ModelSet models;
    private DVS localDvs;
    private Object hostDvs;
    private Method hostInitJni;
    private Method hostDetectSegmentJni;
    private Method hostGetSegmentInfoJni;
    private Method hostDeInitJni;
    private boolean initialized;
    private boolean initializedFastMode;
    private boolean fastModeRejected;
    private boolean permanentlyUnavailable;
    private String unavailableReason;
    private final int[] detectDims = new int[4];
    private final int[] detectBox = new int[8];
    private int[] alphaPixels;

    NpuSubjectSegmenter() {
        this(null);
    }

    NpuSubjectSegmenter(ClassLoader hostLoader) {
        this.hostLoader = hostLoader;
    }

    /** One-shot fallback after the editor SDK has released its detector session. */
    static Bitmap detectPreviewFrame(ClassLoader loader, Bitmap wallpaper) {
        if (wallpaper == null || wallpaper.isRecycled() || !isHardwarePresent()) return null;
        NpuSubjectSegmenter detector = new NpuSubjectSegmenter(loader);
        Bitmap input = null, mask = null;
        try {
            int[] size = VideoDepthBaker.scaledViewport(
                    wallpaper.getWidth(), wallpaper.getHeight(), 512);
            input = wallpaper.getWidth() == size[0] && wallpaper.getHeight() == size[1]
                    ? wallpaper : Bitmap.createScaledBitmap(wallpaper, size[0], size[1], true);
            mask = detector.segment(input, true);
            if (mask == null) return null;
            Bitmap result = mask.getWidth() == wallpaper.getWidth()
                            && mask.getHeight() == wallpaper.getHeight()
                    ? mask : Bitmap.createScaledBitmap(
                            mask, wallpaper.getWidth(), wallpaper.getHeight(), true);
            if (mask != result) mask.recycle();
            mask = null;
            return result;
        } finally {
            if (mask != null && !mask.isRecycled()) mask.recycle();
            if (input != null && input != wallpaper && !input.isRecycled()) input.recycle();
            detector.release();
        }
    }

    static ModelSet discoverModels() {
        for (String dir : MODEL_DIRS) {
            ModelSet found = selectModels(dir, path -> new File(path).canRead());
            if (found != null) return found;
        }
        return null;
    }

    static ModelSet selectModels(String baseDir, Predicate<String> readable) {
        if (baseDir == null || baseDir.isEmpty() || readable == null) return null;
        String prefix = baseDir.endsWith("/") ? baseDir : baseDir + "/";
        for (String[] spec : MODEL_EXTENSIONS) {
            String seg = prefix + spec[1];
            String od = prefix + spec[2];
            if (!readable.test(seg) || !readable.test(od)) continue;
            String refiner = prefix + spec[3];
            return new ModelSet(seg, od, readable.test(refiner) ? refiner : "", spec[0]);
        }
        return null;
    }

    static boolean isHardwarePresent() {
        if (discoverModels() == null) return false;
        for (String path :
                new String[] {
                    "/system/lib64/libdvs.camera.samsung.so",
                    "/system_ext/lib64/libdvs.camera.samsung.so",
                    "/vendor/lib64/libdvs.camera.samsung.so"
                }) {
            if (new File(path).isFile()) return true;
        }
        return false;
    }

    static boolean normalizeAlphaBytes(byte[] raw) {
        if (raw == null || raw.length == 0) return false;
        int max = 0;
        for (byte value : raw) {
            int alpha = value & 0xff;
            if (alpha > max) max = alpha;
            if (max >= 32) break;
        }
        if (max == 0) return false;
        // detectSegmentJni mode=0 returns object-ID label masks (0 = background, 1..K = object IDs).
        // Promote binary/label masks to full 255 alpha while keeping true soft 0..255 alpha intact.
        if (max < 32) {
            for (int i = 0; i < raw.length; i++) {
                if (raw[i] != 0) raw[i] = (byte) 255;
            }
        }
        return true;
    }

    static int[] resolveRoi(float x1, float y1, float x2, float y2, int inputW, int inputH) {
        if (inputW <= 0 || inputH <= 0) return null;
        if (!Float.isFinite(x1)
                || !Float.isFinite(y1)
                || !Float.isFinite(x2)
                || !Float.isFinite(y2)) return null;
        boolean normalized =
                x1 >= 0f
                        && y1 >= 0f
                        && x2 <= 1.01f
                        && y2 <= 1.01f
                        && x2 > x1
                        && y2 > y1
                        && Math.max(inputW, inputH) > 2;
        int left = Math.round(normalized ? x1 * inputW : x1);
        int top = Math.round(normalized ? y1 * inputH : y1);
        int right = Math.round(normalized ? x2 * inputW : x2);
        int bottom = Math.round(normalized ? y2 * inputH : y2);
        left = Math.max(0, Math.min(inputW, left));
        top = Math.max(0, Math.min(inputH, top));
        right = Math.max(0, Math.min(inputW, right));
        bottom = Math.max(0, Math.min(inputH, bottom));
        if (right <= left || bottom <= top) return null;
        return new int[] {left, top, right, bottom};
    }

    /** Mean per-channel absolute RGB difference (0..255) over equal-sized thumbnail samples. */
    static int frameDelta(int[] prev, int[] curr) {
        if (prev == null || curr == null || prev.length != curr.length || prev.length == 0) {
            return 255;
        }
        long sum = 0;
        for (int i = 0; i < prev.length; i++) {
            int a = prev[i];
            int b = curr[i];
            sum += Math.abs(((a >>> 16) & 0xff) - ((b >>> 16) & 0xff));
            sum += Math.abs(((a >>> 8) & 0xff) - ((b >>> 8) & 0xff));
            sum += Math.abs((a & 0xff) - (b & 0xff));
        }
        return (int) (sum / (prev.length * 3L));
    }

    /** Coarse illumination-tolerant 64-bit perceptual hash over a small pixel grid (e.g. 16x16). */
    static long frameHash(int[] sample) {
        if (sample == null || sample.length == 0) return 0L;
        long sum = 0;
        int[] luma = new int[sample.length];
        for (int i = 0; i < sample.length; i++) {
            int px = sample[i];
            int y = (((px >>> 16) & 0xff) * 77 + ((px >>> 8) & 0xff) * 150 + (px & 0xff) * 29) >> 8;
            luma[i] = y;
            sum += y;
        }
        int mean = (int) (sum / sample.length);
        long hash = 0L;
        int stride = Math.max(1, sample.length / 64);
        int bit = 0;
        for (int i = 0; i < sample.length && bit < 64; i += stride, bit++) {
            if (luma[i] >= mean) hash |= (1L << bit);
        }
        // Mix coarse color moments into high/low bits to separate same-luma slides.
        int quant = ((mean >>> 4) & 0xf);
        return hash ^ (0x9e3779b97f4a7c15L * (quant + 1L));
    }

    synchronized boolean isPermanentlyUnavailable() {
        return permanentlyUnavailable;
    }

    synchronized String unavailableReason() {
        return unavailableReason;
    }

    synchronized boolean isInitialized() {
        return initialized;
    }

    synchronized boolean ensureInitialized(boolean fastTwoModel) {
        if (permanentlyUnavailable) return false;
        boolean wantFast = fastTwoModel && !fastModeRejected;
        if (initialized && initializedFastMode == wantFast) return true;
        if (initialized) releaseInternal();

        if (models == null) {
            models = discoverModels();
            if (models == null) {
                permanentlyUnavailable = true;
                unavailableReason = "No readable DVS NPU model files found";
                Log.i(DressroomModule.TAG, "NPU segmenter unavailable: " + unavailableReason);
                return false;
            }
        }
        if (!ensureBridge()) return false;

        String refinerPath = wantFast ? "" : models.refiner();
        if (!wantFast && (refinerPath == null || refinerPath.isEmpty())) {
            // Precision 3-model getSegmentInfoJni requires the refiner model; stay in 2-model mode.
            wantFast = true;
            refinerPath = "";
        }
        boolean ok = callInit(models.segmenter(), models.detector(), refinerPath);
        if (!ok && wantFast && models.hasRefiner()) {
            fastModeRejected = true;
            wantFast = false;
            ok = callInit(models.segmenter(), models.detector(), models.refiner());
        }
        if (!ok) {
            permanentlyUnavailable = true;
            unavailableReason = "DVS NPU init failed (" + models.format() + ")";
            Log.w(DressroomModule.TAG, "NPU segmenter disabled: " + unavailableReason);
            return false;
        }
        initialized = true;
        initializedFastMode = wantFast;
        Log.i(
                DressroomModule.TAG,
                "NPU segmenter initialized: format="
                        + models.format()
                        + " mode="
                        + (wantFast ? "fast-2model" : "precision-3model"));
        return true;
    }

    /**
     * Segments salient foreground subjects in {@code input} on the NPU and returns an
     * {@link Bitmap.Config#ARGB_8888} white alpha mask matching {@code input}'s dimensions, or
     * {@code null} if no salient subject is detected.
     */
    synchronized Bitmap segment(Bitmap input, boolean fastTwoModel) {
        if (input == null || input.isRecycled()) return null;
        if (!ensureInitialized(fastTwoModel)) return null;

        if (initializedFastMode) {
            // Fast 2-model NPU path (OD + Segmenter without refiner): uses detectSegmentJni so
            // libdvs never enters refine_mask() without a refiner session.
            java.util.Arrays.fill(detectDims, 0);
            java.util.Arrays.fill(detectBox, 0);
            byte[] raw = callDetectSegment(input, detectDims, detectBox);
            if (raw == null || raw.length == 0) return null;
            if (alphaPixels == null || alphaPixels.length != raw.length)
                alphaPixels = new int[raw.length];
            return maskFromAlphaBytes(raw, input.getWidth(), input.getHeight(), detectDims, alphaPixels);
        }

        // Precision 3-model NPU path (OD + Segmenter + Refiner).
        Object info = callSegmentInfo(input);
        return extractMaskFromSegmentInfo(info, input.getWidth(), input.getHeight());
    }

    static Bitmap maskFromAlphaBytes(byte[] raw, int inputW, int inputH, int[] dims) {
        return maskFromAlphaBytes(raw, inputW, inputH, dims, null);
    }

    static Bitmap maskFromAlphaBytes(byte[] raw, int inputW, int inputH, int[] dims, int[] scratch) {
        if (raw == null || raw.length == 0 || inputW <= 0 || inputH <= 0) return null;
        if (!normalizeAlphaBytes(raw)) return null;
        // libdvs writes OpenCV Mat dimensions into dims: dims[0] = rows (height), dims[1] = cols (width).
        int maskW = inputW;
        int maskH = inputH;
        if (dims != null && dims.length >= 2 && dims[0] > 0 && dims[1] > 0) {
            if ((long) dims[0] * dims[1] == raw.length) {
                maskH = dims[0];
                maskW = dims[1];
            }
        }
        if ((long) maskW * maskH != raw.length) return null;
        int[] pixels = scratch != null && scratch.length == raw.length ? scratch : new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            int alpha = raw[i] & 0xff;
            pixels[i] = alpha == 0 ? 0 : (alpha << 24) | 0x00ffffff;
        }
        Bitmap mask = Bitmap.createBitmap(maskW, maskH, Bitmap.Config.ARGB_8888);
        mask.setPixels(pixels, 0, maskW, 0, 0, maskW, maskH);
        if (maskW == inputW && maskH == inputH) return mask;
        Bitmap scaled = Bitmap.createBitmap(inputW, inputH, Bitmap.Config.ARGB_8888);
        try {
            new Canvas(scaled)
                    .drawBitmap(
                            mask,
                            null,
                            new Rect(0, 0, inputW, inputH),
                            new Paint(Paint.FILTER_BITMAP_FLAG));
            return scaled;
        } finally {
            mask.recycle();
        }
    }

    synchronized void release() {
        releaseInternal();
    }

    private void releaseInternal() {
        if (!initialized) return;
        initialized = false;
        alphaPixels = null;
        try {
            if (hostDvs != null && hostDeInitJni != null) {
                hostDeInitJni.invoke(hostDvs);
            } else if (localDvs != null) {
                localDvs.deInit();
            }
        } catch (Throwable error) {
            DressroomModule.note("NPU segmenter deInit failed", error);
        }
    }

    private boolean ensureBridge() {
        if (hostDvs != null || localDvs != null) return true;
        if (hostLoader != null) {
            try {
                Class<?> dvsClass = Class.forName("srib.vizinsight.dvs.DVS", false, hostLoader);
                Object instance = dvsClass.getDeclaredConstructor().newInstance();
                Method init =
                        dvsClass.getDeclaredMethod(
                                "initJni",
                                String.class,
                                String.class,
                                String.class,
                                int.class,
                                int.class,
                                int.class,
                                int.class);
                Method detect =
                        dvsClass.getDeclaredMethod(
                                "detectSegmentJni",
                                Bitmap.class,
                                int.class,
                                int.class,
                                int[].class,
                                int[].class,
                                int.class);
                Method segInfo =
                        dvsClass.getDeclaredMethod("getSegmentInfoJni", Bitmap.class);
                Method deInit = dvsClass.getDeclaredMethod("deInitJni");
                init.setAccessible(true);
                detect.setAccessible(true);
                segInfo.setAccessible(true);
                deInit.setAccessible(true);
                hostDvs = instance;
                hostInitJni = init;
                hostDetectSegmentJni = detect;
                hostGetSegmentInfoJni = segInfo;
                hostDeInitJni = deInit;
                return true;
            } catch (Throwable fallback) {
                DressroomModule.note("Host DVS JNI bridge unavailable; trying direct JNI", fallback);
            }
        }
        if (!DVS.ensureLoaded()) {
            permanentlyUnavailable = true;
            Throwable err = DVS.loadError();
            unavailableReason =
                    "libdvs.camera.samsung.so load failed"
                            + (err == null ? "" : ": " + err.getMessage());
            Log.w(DressroomModule.TAG, "NPU segmenter unavailable: " + unavailableReason);
            return false;
        }
        localDvs = new DVS();
        return true;
    }

    private boolean callInit(String seg, String od, String refiner) {
        try {
            String safeRefiner = refiner == null ? "" : refiner;
            if (hostDvs != null && hostInitJni != null) {
                Object result =
                        hostInitJni.invoke(
                                hostDvs,
                                seg,
                                od,
                                safeRefiner,
                                DEFAULT_DETECT_THR,
                                DEFAULT_QUALITY_THR,
                                DEFAULT_SEG_THR,
                                DEFAULT_MAX_PASS);
                return Boolean.TRUE.equals(result);
            }
            return localDvs != null
                    && localDvs.init(
                            seg,
                            od,
                            safeRefiner,
                            DEFAULT_DETECT_THR,
                            DEFAULT_QUALITY_THR,
                            DEFAULT_SEG_THR,
                            DEFAULT_MAX_PASS);
        } catch (Throwable error) {
            DressroomModule.note("NPU DVS init invocation failed", error);
            return false;
        }
    }

    private byte[] callDetectSegment(Bitmap input, int[] dims, int[] box) {
        try {
            if (hostDvs != null && hostDetectSegmentJni != null) {
                return (byte[]) hostDetectSegmentJni.invoke(hostDvs, input, -1, -1, dims, box, 0);
            }
            return localDvs == null ? null : localDvs.detectSegment(input, -1, -1, dims, box, 0);
        } catch (Throwable error) {
            DressroomModule.note("NPU DVS detectSegment invocation failed", error);
            return null;
        }
    }

    private Object callSegmentInfo(Bitmap input) {
        try {
            if (hostDvs != null && hostGetSegmentInfoJni != null) {
                return hostGetSegmentInfoJni.invoke(hostDvs, input);
            }
            return localDvs == null ? null : localDvs.segmentInfo(input);
        } catch (Throwable error) {
            DressroomModule.note("NPU DVS segmentInfo invocation failed", error);
            return null;
        }
    }

    private static Bitmap extractMaskFromSegmentInfo(Object info, int inputW, int inputH) {
        if (info == null || inputW <= 0 || inputH <= 0) return null;
        Bitmap singleBitmap;
        Object singleRect;
        Bitmap[] objectsBitmap;
        Object[] objectsRect;
        int salientNum;
        if (info instanceof UNF_Object_Segment_Info local) {
            singleBitmap = local.mSingleBitmap;
            singleRect = local.mSingleRect;
            objectsBitmap = local.mObjectsBitmap;
            objectsRect = local.mObjectsRect;
            salientNum = local.mSalientNum;
        } else {
            try {
                Class<?> type = info.getClass();
                singleBitmap = (Bitmap) type.getField("mSingleBitmap").get(info);
                singleRect = type.getField("mSingleRect").get(info);
                objectsBitmap = (Bitmap[]) type.getField("mObjectsBitmap").get(info);
                objectsRect = (Object[]) type.getField("mObjectsRect").get(info);
                salientNum = type.getField("mSalientNum").getInt(info);
            } catch (ReflectiveOperationException | RuntimeException error) {
                DressroomModule.note("Could not read host DVS segment info", error);
                return null;
            }
        }

        Bitmap combined = Bitmap.createBitmap(inputW, inputH, Bitmap.Config.ARGB_8888);
        int drawn = 0;
        try {
            Paint alphaPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            alphaPaint.setColorFilter(new BlendModeColorFilter(Color.WHITE, BlendMode.SRC_IN));
            Canvas canvas = new Canvas(combined);

            if (singleBitmap != null && !singleBitmap.isRecycled()) {
                if (drawSubjectLayer(canvas, combined, singleBitmap, singleRect, inputW, inputH, alphaPaint)) {
                    drawn++;
                }
            }
            if (drawn == 0 && objectsBitmap != null && objectsBitmap.length > 0 && salientNum >= 0) {
                for (int i = 0; i < objectsBitmap.length; i++) {
                    Bitmap obj = objectsBitmap[i];
                    if (obj == null || obj.isRecycled()) continue;
                    Object rect = objectsRect != null && i < objectsRect.length ? objectsRect[i] : null;
                    if (drawSubjectLayer(canvas, combined, obj, rect, inputW, inputH, alphaPaint)) {
                        drawn++;
                    }
                }
            }
            if (drawn == 0) {
                combined.recycle();
                return null;
            }
            return combined;
        } catch (RuntimeException | Error error) {
            combined.recycle();
            throw error;
        } finally {
            if (singleBitmap != null && !singleBitmap.isRecycled()) singleBitmap.recycle();
            if (objectsBitmap != null) {
                for (Bitmap obj : objectsBitmap) {
                    if (obj != null && !obj.isRecycled()) obj.recycle();
                }
            }
        }
    }

    private static boolean drawSubjectLayer(
            Canvas canvas,
            Bitmap target,
            Bitmap subject,
            Object roiObj,
            int inputW,
            int inputH,
            Paint alphaPaint) {
        if (subject.getWidth() <= 0 || subject.getHeight() <= 0) return false;
        int[] rect = readRoi(roiObj, inputW, inputH);
        if (rect == null) {
            if (subject.getWidth() == inputW && subject.getHeight() == inputH) {
                rect = new int[] {0, 0, inputW, inputH};
            } else {
                return false;
            }
        }
        Rect clip = new Rect(rect[0], rect[1], rect[2], rect[3]);
        if (clip.isEmpty()) return false;
        if (subject.getConfig() == Bitmap.Config.ALPHA_8) {
            Paint white = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            white.setColor(Color.WHITE);
            canvas.drawBitmap(subject, null, new RectF(clip), white);
            return true;
        }
        Bitmap tile = Bitmap.createBitmap(clip.width(), clip.height(), Bitmap.Config.ARGB_8888);
        try {
            new Canvas(tile)
                    .drawBitmap(
                            subject,
                            null,
                            new RectF(0, 0, clip.width(), clip.height()),
                            alphaPaint);
            MaskAlpha.maximum(target, tile, clip.left, clip.top);
            return true;
        } finally {
            tile.recycle();
        }
    }

    private static int[] readRoi(Object roiObj, int inputW, int inputH) {
        if (roiObj == null) return null;
        if (roiObj instanceof UNF_Object_RoI_Info roi) {
            return resolveRoi(roi.x1, roi.y1, roi.x2, roi.y2, inputW, inputH);
        }
        try {
            Class<?> type = roiObj.getClass();
            float x1 = type.getField("x1").getFloat(roiObj);
            float y1 = type.getField("y1").getFloat(roiObj);
            float x2 = type.getField("x2").getFloat(roiObj);
            float y2 = type.getField("y2").getFloat(roiObj);
            return resolveRoi(x1, y1, x2, y2, inputW, inputH);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
