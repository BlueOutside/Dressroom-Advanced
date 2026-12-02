package dev.denver.dressroomadvanced;

/** Temporary standalone test APK entry point; never included in the module manifest. */
public final class GraphicalDepthProbeActivity extends android.app.Activity {
    @Override public void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        setShowWhenLocked(true); setTurnScreenOn(true);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (getIntent().getBooleanExtra("statusDepth", false)) {
            try {StatusDepthTransitionProbe.run(this);}
            catch(Throwable error){android.util.Log.e("StatusDepthProbe","FAIL: status/depth transition",error);}
            finally {finish();}
            return;
        }
        if (getIntent().getBooleanExtra("videoPreparation", false)) {
            new Thread(() -> {
                try { VideoDepthCodecProbe.run(this); android.util.Log.i("VideoPrepareProbe","PASS: video preparation"); }
                catch(Throwable error) { android.util.Log.e("VideoPrepareProbe","FAIL: video preparation",error); }
                finally { runOnUiThread(this::finish); }
            },"video-preparation-check").start();
            return;
        }
        if (getIntent().getBooleanExtra("options", false)) {
            try { OptionControlsProbe.run(this); WidgetTouchBoundsProbe.run(this); }
            catch (Throwable error) { android.util.Log.e("OptionControlsProbe", "FAIL: option state", error); }
            finally { finish(); }
            return;
        }
        if (getIntent().getBooleanExtra("editorBlur", false)) {
            try { EditorLiveBlurProbe.run(this); }
            catch (Throwable error) { android.util.Log.e("EditorBlurProbe", "FAIL: GPU editor blur", error); }
            finally { finish(); }
            return;
        }
        try { VideoDepthRenderProbe.run(this); }
        catch(Throwable error) { android.util.Log.e("GraphicalGpuProbe","FAIL: dynamic blur lifecycle",error);finish();return; }
        new Thread(() -> {
            try {
                GraphicalDepthDecodeProbe.run(this);
                java.io.File directory = new java.io.File(getFilesDir(), "packs");
                for (String pack : getAssets().list(""))
                    if (pack.startsWith("com.samsung.android.wallpaper.content.")) copyAssets(pack, new java.io.File(directory, pack));
                GraphicalDepthGpuProbe.run(this, directory.getPath());
                android.util.Log.i("GraphicalGpuProbe", "PASS: all graphical coverage checks");
            } catch (Throwable error) { android.util.Log.e("GraphicalGpuProbe", "FAIL: graphical coverage check", error); }
            finally { runOnUiThread(this::finish); }
        }, "graphical-isolated-check").start();
    }
    private void copyAssets(String path, java.io.File destination) throws Exception {
        String[] children = getAssets().list(path);
        if (children != null && children.length > 0) {
            destination.mkdirs();
            for (String child : children) copyAssets(path.isEmpty() ? child : path + "/" + child, new java.io.File(destination, child));
        } else {
            destination.getParentFile().mkdirs();
            try (java.io.InputStream input = getAssets().open(path); java.io.OutputStream output = new java.io.FileOutputStream(destination)) { input.transferTo(output); }
        }
    }
}
