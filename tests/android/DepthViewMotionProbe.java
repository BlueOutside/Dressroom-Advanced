package dev.denver.dressroomadvanced;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

public final class DepthViewMotionProbe {
    private static int checks;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
    private static final class Child extends View {
        int redraws;
        Child(Context context) { super(context); }
        @Override public void invalidate() { redraws++; super.invalidate(); }
    }
    static void run(Context context, AndroidProbeActivity.Scene scene) throws Exception {
        checks=0;
        FrameLayout parent = new FrameLayout(context), owner = new FrameLayout(context);
        Child child = new Child(context);
        parent.addView(owner); owner.addView(child);
        scene.attach(parent,200,400);
        parent.layout(0, 0, 200, 400); owner.layout(0, 0, 100, 200); child.layout(0, 0, 80, 80);
        android.graphics.Bitmap mask = android.graphics.Bitmap.createBitmap(16, 16,
                android.graphics.Bitmap.Config.ARGB_8888);
        mask.eraseColor(android.graphics.Color.WHITE);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        mask.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes);
        DepthEffects.apply(owner, true, bytes.toByteArray());
        mask.recycle();
        DepthViewMotion.watch(owner, true);
        owner.getViewTreeObserver().dispatchOnPreDraw();
        child.redraws = 0;
        parent.setTranslationY(30);
        child.redraws = 0;
        owner.getViewTreeObserver().dispatchOnPreDraw();
        check(child.redraws > 0, "Parent swipe reused a stale child display list");
        child.redraws = 0;
        owner.getViewTreeObserver().dispatchOnPreDraw();
        check(child.redraws == 0, "Stationary owner redraws its children every frame");
        parent.removeView(owner);
        parent.addView(owner);
        parent.setTranslationY(38);
        child.redraws = 0;
        owner.getViewTreeObserver().dispatchOnPreDraw();
        check(child.redraws > 0, "Reattached depth owner lost its motion observer");
        owner.setScaleY(.8f);
        child.redraws = 0;
        owner.getViewTreeObserver().dispatchOnPreDraw();
        check(child.redraws > 0, "Scaling reused a stale cut");
        DepthEffects.media(owner, true);
        parent.setTranslationY(60);
        child.redraws = 0;
        owner.getViewTreeObserver().dispatchOnPreDraw();
        check(child.redraws == 0, "Settled media clock still rebuilds its wallpaper cut");
        DepthEffects.media(owner, false);
        DepthViewMotion.watch(owner, false);
        parent.setTranslationY(80);
        child.redraws = 0;
        owner.getViewTreeObserver().dispatchOnPreDraw();
        check(child.redraws == 0, "Disabled motion watcher remains installed");
        DepthEffects.apply(owner, false, null);
        child.redraws = 0;
        DepthEffects.setDozing(owner, true);
        check(DepthEffects.viewDozing(child), "Widget blur did not inherit ambient state");
        DepthEffects.setDozing(owner, false);
        check(!DepthEffects.viewDozing(child), "Widget retained ambient clipping after wake");
        check(child.redraws == 0, "A clock without depth rebuilt its tree on doze");
        DepthEffects.applyWidgetRoot(owner, true, bytes.toByteArray());
        DepthEffects.widgetDarkAmount(owner, .45f);
        check(DepthEffects.ambientWidgetDraw(child), "Widget missed the start of the ambient transition");
        Object progress = DepthEffects.subjectIdentity(child);
        DepthEffects.widgetDarkAmount(owner, .45f);
        check(progress == DepthEffects.subjectIdentity(child), "Repeated ambient progress redrew the cut");
        DepthEffects.widgetDarkAmount(owner, .7f);
        check(progress != DepthEffects.subjectIdentity(child), "Ambient widget cut was frozen");
        DepthEffects.setDozing(owner, true);
        check(DepthEffects.ambientWidgetDraw(child), "Doze discarded the live widget cut");
        DepthEffects.setDozing(owner, false);
        check(!DepthEffects.ambientWidgetDraw(child), "Wake did not restore widget outlines");
        DepthEffects.applyWidgetRoot(owner, false, null);
        System.out.println("Live depth view motion: " + checks + " checks passed");
    }
}
