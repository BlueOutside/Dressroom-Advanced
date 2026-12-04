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
        System.out.println(
                "Clock style clipping and editor ownership: " + checks + " checks passed");
    }
}
