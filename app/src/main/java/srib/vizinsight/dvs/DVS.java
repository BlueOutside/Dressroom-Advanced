package srib.vizinsight.dvs;

import android.graphics.Bitmap;

import java.io.File;

/**
 * Minimal JNI binding for Samsung's public NPU segmentation library
 * ({@code /system/lib64/libdvs.camera.samsung.so}).
 *
 * <p>Native method signatures intentionally avoid overloads because {@code libdvs.camera.samsung.so}
 * exports single unmangled JNI entry points ({@code Java_srib_vizinsight_dvs_DVS_initJni},
 * {@code Java_srib_vizinsight_dvs_DVS_getSegmentInfoJni}, etc.).
 */
public final class DVS {
    private static final String[] LIBRARY_PATHS = {
        "/system/lib64/libdvs.camera.samsung.so",
        "/system_ext/lib64/libdvs.camera.samsung.so",
        "/vendor/lib64/libdvs.camera.samsung.so"
    };

    private static volatile boolean loadAttempted;
    private static volatile boolean loaded;
    private static volatile Throwable loadError;

    public static synchronized boolean ensureLoaded() {
        if (loadAttempted) return loaded;
        loadAttempted = true;
        // Preload SNAP AIDL and DVS in the BootClassLoader (default/system linker namespace) so
        // libdvs.camera.samsung.so can dlopen libsnap_aidl.snap.samsung.so even when DVS is
        // loaded inside a module ClassLoader (clns-N).
        preloadInBootNamespace("snap_aidl.snap.samsung");
        preloadInBootNamespace("dvs.camera.samsung");
        try {
            System.loadLibrary("dvs.camera.samsung");
            loaded = true;
            return true;
        } catch (Throwable primary) {
            loadError = primary;
        }
        try {
            for (String path : LIBRARY_PATHS) {
                if (new File(path).isFile()) {
                    System.load(path);
                    loaded = true;
                    loadError = null;
                    return true;
                }
            }
        } catch (Throwable fallback) {
            loadError = fallback;
        }
        loaded = false;
        return false;
    }

    private static void preloadInBootNamespace(String libName) {
        try {
            java.lang.reflect.Method loadLib0 =
                    Runtime.class.getDeclaredMethod("loadLibrary0", ClassLoader.class, String.class);
            loadLib0.setAccessible(true);
            loadLib0.invoke(Runtime.getRuntime(), (ClassLoader) null, libName);
        } catch (Throwable ignored) {
        }
    }

    public static Throwable loadError() {
        return loadError;
    }

    private native boolean checkLinkJni();

    private native boolean initJni(
            String segPath,
            String odPath,
            String refinerPath,
            int detectThr,
            int qualityThr,
            int segThr,
            int maxPass);

    private native boolean deInitJni();

    private native boolean resetFrameCounterJni(boolean reset);

    private native UNF_Object_Segment_Info getSegmentInfoJni(Bitmap bitmap);

    private native byte[] detectSegmentJni(
            Bitmap bitmap, int touchX, int touchY, int[] outDims, int[] outBox, int mode);

    public boolean checkLink() {
        return ensureLoaded() && checkLinkJni();
    }

    public boolean init(
            String segPath,
            String odPath,
            String refinerPath,
            int detectThr,
            int qualityThr,
            int segThr,
            int maxPass) {
        if (!ensureLoaded()) return false;
        return initJni(
                segPath == null ? "" : segPath,
                odPath == null ? "" : odPath,
                refinerPath == null ? "" : refinerPath,
                detectThr,
                qualityThr,
                segThr,
                maxPass);
    }

    public boolean deInit() {
        if (!loaded) return false;
        return deInitJni();
    }

    public boolean resetFrameCounter(boolean reset) {
        if (!loaded) return false;
        return resetFrameCounterJni(reset);
    }

    public UNF_Object_Segment_Info segmentInfo(Bitmap bitmap) {
        if (!loaded || bitmap == null || bitmap.isRecycled()) return null;
        return getSegmentInfoJni(bitmap);
    }

    public byte[] detectSegment(
            Bitmap bitmap, int touchX, int touchY, int[] outDims, int[] outBox, int mode) {
        if (!loaded || bitmap == null || bitmap.isRecycled()) return null;
        return detectSegmentJni(bitmap, touchX, touchY, outDims, outBox, mode);
    }
}
