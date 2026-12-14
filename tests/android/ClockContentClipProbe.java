package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.*;
import android.os.Looper;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import java.io.ByteArrayOutputStream;

public final class ClockContentClipProbe {
    private static int checks;

    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
        checks++;
    }

    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks=0;
        context=context.createPackageContext("com.samsung.android.app.dressroom",Context.CONTEXT_IGNORE_SECURITY);
        FrameLayout main = new FrameLayout(context), tile = new FrameLayout(context);
        View clock = new View(context), thumbnail = new View(context);
        main.setId(
                context.getResources()
                        .getIdentifier("clock_preview", "id", "com.samsung.android.app.dressroom"));
        tile.setId(
                context.getResources()
                        .getIdentifier(
                                "clock_container", "id", "com.samsung.android.app.dressroom"));
        check(main.getId() != 0 && tile.getId() != 0, "Native resource identities missing");
        main.addView(clock);
        tile.addView(thumbnail);
        check(DepthEffects.isEditorClock(clock), "Main clock rejected");
        check(!DepthEffects.isEditorClock(thumbnail), "Picker thumbnail hijacks depth");
        int w = context.getResources().getDisplayMetrics().widthPixels,
                h = context.getResources().getDisplayMetrics().heightPixels;
        scene.attach(main,w,h);
        main.layout(0, 0, w, h);
        clock.layout(0, 0, w, h);
        Bitmap mask = Bitmap.createBitmap(144, 312, Bitmap.Config.ARGB_8888);
        new Canvas(mask)
                .drawRect(
                        0,
                        0,
                        72,
                        312,
                        new Paint() {
                            {
                                setColor(Color.WHITE);
                            }
                        });
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        mask.compress(Bitmap.CompressFormat.PNG, 100, png);
        ViewOutlineProvider original = clock.getOutlineProvider();
        boolean originalClip = clock.getClipToOutline();
        DepthEffects.apply(clock, true, png.toByteArray());
        ClockContentClip.watch(clock, true);
        check(clock.getClipToOutline(), "Render-node clip not active");
        Outline outline = new Outline();
        clock.getOutlineProvider().getOutline(clock, outline);
        Bitmap visible = AndroidProbeActivity.Scene.outlinePixels(outline,w,h);
        check(
                visible.getPixel(50,100)==Color.BLUE && visible.getPixel(150,100)==Color.RED,
                "Clock bitmap/background clip lost subject geometry");
        visible.recycle();
        DepthEffects.media(clock, true);
        clock.getViewTreeObserver().dispatchOnPreDraw();
        check(
                clock.getOutlineProvider() == original && clock.getClipToOutline() == originalClip,
                "Media did not suspend clip");
        DepthEffects.media(clock, false);
        clock.getViewTreeObserver().dispatchOnPreDraw();
        check(clock.getClipToOutline(), "Depth did not resume after media");
        DepthEffects.apply(clock, false, null);
        check(
                clock.getOutlineProvider() == original && clock.getClipToOutline() == originalClip,
                "Disable did not restore native outline");
        ViewOutlineProvider containerOutline = main.getOutlineProvider();
        boolean containerClip = main.getClipToOutline();
        DepthSafetyProbe.Crop source = DepthSafetyProbe.bind(context, png.toByteArray(), w, h);
        scene.attach(source,w,h);
        source.getDrawable().setBounds(0,0,w,h);
        check(DepthEffects.editorMask(png.toByteArray())!=null,"Attached crop fixture lost its restored subject");
        DepthEffects.applyEditorPreview(main, true, png.toByteArray(), true);
        check(main.getClipToOutline(), "Composite city container not clipped");
        outline = new Outline();
        main.getOutlineProvider().getOutline(main, outline);
        visible = AndroidProbeActivity.Scene.outlinePixels(outline,w,h);
        check(
                visible.getPixel(50,100)==Color.BLUE && visible.getPixel(150,100)==Color.RED,
                "Composite clip lost selected subject");
        visible.recycle();
        DepthEffects.applyEditorPreview(main, true, png.toByteArray(), false);
        check(
                main.getOutlineProvider() == containerOutline
                        && main.getClipToOutline() == containerClip,
                "Switching style left composite clip enabled");
        DepthEffects.applyEditorPreview(main, true, png.toByteArray(), true);
        DepthEffects.resetEditor();
        check(
                main.getOutlineProvider() == containerOutline
                        && main.getClipToOutline() == containerClip,
                "Draft reset retained composite clip");
        mask.recycle();
        inlineSecondsViewportChecks(context, scene);
        System.out.println(
                "Clock style clipping and editor ownership: " + checks + " checks passed");
    }

    private static void inlineSecondsViewportChecks(Context context, AndroidProbeActivity.Scene scene) {
        FrameLayout root = new FrameLayout(context), stage = new FrameLayout(context), time = new FrameLayout(context);
        android.widget.TextView digit = new android.widget.TextView(context);
        root.addView(stage, new FrameLayout.LayoutParams(320, 220));
        stage.setPadding(12, 0, 16, 0);
        stage.addView(time, new FrameLayout.LayoutParams(300, 180));
        time.addView(digit, new FrameLayout.LayoutParams(100, 180));
        scene.attach(root, 600, 400);
        root.layout(0, 0, 600, 400);
        stage.layout(80, 60, 400, 280);
        time.layout(0, 0, 300, 180);
        ClockSecondsTarget target = new ClockSecondsTarget(stage, time, digit, null, time, false, false);
        RectF original = target.viewportInWindow();
        check(Math.abs(original.width() - 292f) < .05f, "Seconds viewport excludes native container padding");
        time.setScaleX(.6f); time.setTranslationX(-40f);
        check(target.viewportInWindow().equals(original), "Inline reveal cannot feed its own scale back into the viewport");
        stage.setPivotX(0f); stage.setPivotY(0f);
        stage.setScaleX(.75f); stage.setTranslationX(23f);
        RectF transformed = target.viewportInWindow();
        check(Math.abs(transformed.width() - 219f) < .05f, "Native container scale is included in window bounds");
        float[] timePoints = {0f, 0f, 300f, 180f};
        Matrix matrix = new Matrix(); stage.transformMatrixToGlobal(matrix); matrix.mapPoints(timePoints);
        ClockSecondsLayout.Plan plan = ClockSecondsLayout.computePlan(
                0f, 0f, 300f, 180f, 300f, 0f, 160f, .75f,
                timePoints[0], timePoints[2], context.getResources().getDisplayMetrics().widthPixels,
                0f, android.view.Gravity.CENTER_HORIZONTAL, false, 60f, transformed.left, transformed.right);
        float left = timePoints[0] + .75f * plan.shiftX();
        check(plan.fitScale() < 1f && left >= transformed.left - .05f
                && left + .75f * 460f * plan.fitScale() <= transformed.right + .05f,
                "Seconds fit the transformed native container rather than the wider display");
        stage.layout(80, 60, 480, 280);
        check(target.viewportInWindow().width() > transformed.width(),
                "Container-only resizing changes the fitting viewport");
    }
}
