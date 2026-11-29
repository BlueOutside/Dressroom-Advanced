package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.os.Looper;
import dalvik.system.DexClassLoader;

/** Resolve signatures against the supplied APK; does not construct native models or hook anything. */
public final class GraphicalDepthBindingProbe {
    public static void main(String[] args) {
        if (args.length < 1) {
            System.out.println("Usage: GraphicalDepthBindingProbe <apk>");
            System.exit(2);
        }
        try {
            Looper.prepareMainLooper();
            Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
            memory.getMethod("setInstance",memory).invoke(null,memory.getMethod("create").invoke(null));
            Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
            ClassLoader loader = new DexClassLoader(args[0], "/data/local/tmp", null,
                    GraphicalDepthBindingProbe.class.getClassLoader());
            GraphicalDepthBinding binding = new GraphicalDepthBinding(loader);
            System.out.println("Resolved native renderer: " + binding.render + "; identity argument=" + binding.whichArgument);
            Bitmap mask = GraphicalDepthClient.decode(new GraphicalDepthPacket.Frame(2,91,6,2,2,true,
                    new byte[]{0,1,127,(byte)255}));
            if (mask == null || (mask.getPixel(1,0)>>>24) != 1 || (mask.getPixel(0,1)>>>24) != 127)
                throw new AssertionError("Native opacity was treated as a binary NPU mask");
            mask.recycle();
            System.out.println("Native foreground alpha preserved");
            System.exit(0);
        } catch(Throwable error) { error.printStackTrace(System.out); System.exit(1); }
    }
}
