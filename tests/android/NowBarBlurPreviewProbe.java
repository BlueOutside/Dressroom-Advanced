package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Matrix;
import android.os.Bundle;
import android.widget.FrameLayout;

/** Native placement transport and wallpaper crop, without changing lockscreen settings. */
public final class NowBarBlurPreviewProbe {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private static Bundle sample() {
        Bundle value = new Bundle();
        value.putInt("width", 1440); value.putInt("height", 3120);
        value.putFloat("left", .2f); value.putFloat("right", .8f);
        value.putFloat("top", .84f); value.putFloat("bottom", .91f);
        value.putInt("radius", 200); value.putInt("color", 0x44000000);
        value.putFloatArray("curve", new float[]{-.3f, 0, 0, 255, 0, 255});
        value.putInt(LayoutOrientation.FIELD, 1);
        return value;
    }
    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks = 0;
        Bundle value = sample();
        check(NowBarBlurPreviewState.valid(value), "Valid collapsed native pill rejected");
        NowBarBlurPreviewState.store(context, value);
        Bundle restored = NowBarBlurPreviewState.read(context, value);
        check(NowBarBlurPreviewState.valid(restored) && restored.getFloat("top") == .84f,
                "Optical/fingerprint clearance changed in storage");
        check(restored.getInt("color") == 0x44000000 && restored.getFloatArray("curve")[0] == -.3f,
                "Native blur appearance was lost in storage");
        Bundle alternate = new Bundle(value); alternate.putInt(LayoutOrientation.FIELD, 2);
        check(NowBarBlurPreviewState.read(context, alternate).isEmpty(), "Portrait placement leaked into landscape");
        alternate = new Bundle(value); alternate.putInt(ScreenIdentity.FIELD, ScreenIdentity.SUB);
        check(NowBarBlurPreviewState.read(context, alternate).isEmpty(), "Main-screen placement leaked onto the cover display");
        for (String key : new String[]{"left", "right", "top", "bottom"}) {
            Bundle invalid = new Bundle(value); invalid.putFloat(key, Float.NaN);
            check(!NowBarBlurPreviewState.valid(invalid), "Non-finite geometry accepted: " + key);
        }
        Bundle invalid = new Bundle(value); invalid.putFloat("top", .1f); invalid.putFloat("bottom", .8f);
        check(!NowBarBlurPreviewState.valid(invalid), "Expanded media page accepted as a collapsed pill");
        invalid = new Bundle(value); invalid.putFloatArray("curve", new float[]{Float.POSITIVE_INFINITY});
        check(NowBarBlurPreviewState.encode(invalid) == null, "Malformed blur curve accepted");

        FrameLayout frame = new FrameLayout(context), parent = new FrameLayout(context);
        frame.addView(parent, new FrameLayout.LayoutParams(400, 800));
        scene.attach(frame, 400, 800);
        frame.setScaleX(.6f); frame.setScaleY(.6f); frame.setTranslationX(45); frame.setTranslationY(70);
        parent.setTranslationX(10); parent.setTranslationY(30);
        Matrix mapping = new Matrix();
        check(EditorNowBarPreview.map(mapping, parent, frame, 200, 80, .875f), "Preview transform failed");
        float[] point = {190, 670}; mapping.mapPoints(point);
        check(Math.abs(point[0] - 100) < .01f && Math.abs(point[1] - 40) < .01f,
                "Native pill center did not sample the corresponding preview wallpaper location");
        frame.setTranslationY(160);
        EditorNowBarPreview.map(mapping, parent, frame, 200, 80, .875f);
        point = new float[]{190, 670}; mapping.mapPoints(point);
        check(Math.abs(point[1] - 40) < .01f, "Editor sheet movement displaced wallpaper sampling");
        EditorNowBarPreview.map(mapping, parent, frame, 200, 80, .775f);
        point = new float[]{190, 590}; mapping.mapPoints(point);
        check(Math.abs(point[1] - 40) < .01f, "Raised fingerprint layout sampled the lower wallpaper band");
        check(!EditorNowBarPreview.map(mapping, parent, frame, 0, 80, .8f), "Unmeasured preview accepted");
        scene.root.removeView(frame);
        System.out.println("Now Bar native preview geometry and crop: " + checks + " checks passed");
    }
    static void appearance() throws Exception {
        checks = 0;
        Bundle value = sample();
        Bundle settings = new Bundle();
        Object nativeInfo = BlurAppearance.nowBarPreviewInfo(value, settings, 20, .5f);
        check(nativeInfo != null, "Samsung preview request unavailable");
        var radius = nativeInfo.getClass().getDeclaredField("mBlurRadius"); radius.setAccessible(true);
        var color = nativeInfo.getClass().getDeclaredField("mBackgroundBlurColor"); color.setAccessible(true);
        check(radius.getInt(nativeInfo) == 100 && color.getInt(nativeInfo) == 0x44000000,
                "Default preview changed the native preset or ignored scale");
        settings.putBoolean("nowBarBlurCustom", true); settings.putInt("nowBarBlurRadius", 300);
        settings.putInt("nowBarBlurTint", 1); settings.putInt("nowBarBlurTintOpacity", 50);
        Object custom = BlurAppearance.nowBarPreviewInfo(value, settings, 20, .5f);
        check(radius.getInt(custom) == 150 && color.getInt(custom) == 0x80000000,
                "Preview did not use the runtime Now Bar radius/tint policy");
        check(radius.getInt(nativeInfo) == 100, "Preview edit mutated its native baseline");
        Object canvas = BlurAppearance.nowBarPreviewCanvas(custom);
        var mode = custom.getClass().getDeclaredField("mBlurMode"); mode.setAccessible(true);
        check(mode.getInt(canvas) == 2 && color.getInt(canvas) == 0
                        && BlurAppearance.nowBarPreviewTint(custom) == 0x80000000,
                "Canvas preview lost the separate tint or retained a window blur request");
        check(mode.getInt(custom) == 0 && EditorWidgetBlur.isCanvasRequest(canvas),
                "Canvas conversion mutated its baseline or was not isolated from runtime styling");
        System.out.println("Now Bar preview native appearance: " + checks + " checks passed");
    }
}
