package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Real attached views: resume observations must not manufacture frames or retain old windows. */
public final class GraphicalDepthVisibilityProbe {
    private static int checks;
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        checks = 0;
        try { visibility(context, scene); client(context, scene, complete); }
        catch (Throwable failure) { complete.accept(failure); }
    }

    private static void visibility(Context context, AndroidProbeActivity.Scene scene) {
        int[] changed = {0};
        FrameLayout parent = new FrameLayout(context);
        View first = new View(context), second = new View(context);
        parent.addView(first, new FrameLayout.LayoutParams(30, 30));
        parent.addView(second, new FrameLayout.LayoutParams(30, 30));
        scene.attach(parent, 100, 100);
        GraphicalDepthVisibility watch = new GraphicalDepthVisibility(
                view -> view.isAttachedToWindow() && view.isShown() && view.getWindowVisibility() == View.VISIBLE,
                () -> changed[0]++);
        try {
            watch.sync(List.of(first, second));
            var tree = scene.root.getViewTreeObserver();
            tree.dispatchOnPreDraw();
            check(changed[0] == 0, "Stationary traversal wakes reader");
            first.setVisibility(View.INVISIBLE); tree.dispatchOnPreDraw();
            check(changed[0] == 1, "Hidden target not observed");
            tree.dispatchOnPreDraw(); tree.dispatchOnGlobalLayout();
            check(changed[0] == 1, "Repeated hidden observations wake reader");
            parent.setVisibility(View.INVISIBLE); tree.dispatchOnGlobalLayout();
            check(changed[0] == 2, "Ancestor visibility change missed");
            first.setVisibility(View.VISIBLE); tree.dispatchOnPreDraw();
            check(changed[0] == 2, "Child visibility overrides hidden ancestor");
            parent.setVisibility(View.VISIBLE); tree.dispatchOnPreDraw();
            check(changed[0] == 3, "Visible return cannot wake sleeping reader");
            watch.sync(List.of(first, second)); watch.sync(List.of(first, second));
            parent.setVisibility(View.GONE); tree.dispatchOnGlobalLayout();
            check(changed[0] == 4, "Rebinding duplicates root listeners");
            watch.sync(List.of(second)); first.setVisibility(View.GONE);
            parent.setVisibility(View.VISIBLE); tree.dispatchOnPreDraw();
            check(changed[0] == 5, "Remaining owner did not resume");
            watch.clear(); watch.clear();
            parent.setVisibility(View.GONE); tree.dispatchOnGlobalLayout(); tree.dispatchOnPreDraw();
            check(changed[0] == 5, "Removed owners retain traversal listeners");
            parent.setVisibility(View.VISIBLE); watch.sync(List.of(second));
            scene.root.removeView(parent); tree.dispatchOnPreDraw();
            check(changed[0] > 5, "Detached target not observed");
            watch.clear(); int before = changed[0]; tree.dispatchOnPreDraw();
            check(changed[0] == before, "Detached root listener survives cleanup");
        } finally { watch.clear(); scene.root.removeView(parent); }
    }

    private static void client(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        FrameLayout owner = new FrameLayout(context); scene.attach(owner, 100, 100);
        Bitmap mask = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888); mask.eraseColor(Color.WHITE);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); mask.compress(Bitmap.CompressFormat.PNG, 100, bytes); mask.recycle();
        DepthEffects.apply(owner, true, bytes.toByteArray());
        Bundle profile = new Bundle(); profile.putString(DepthMetadata.GRAPHICAL, "dev.denver.test.graphical.no.channel");
        owner.setVisibility(View.INVISIBLE);
        GraphicalDepthClient.bind(owner, profile, true);
        Consumer<Throwable> finish = failure -> {
            DepthEffects.media(owner, false);
            GraphicalDepthClient.bind(owner, null, false); DepthEffects.apply(owner, false, null);
            scene.root.removeView(owner);
            complete.accept(failure);
        };
        later(finish, () -> {
            check(requestsEmpty() && !polling(), "Hidden owner starts a reader");
            check(!scheduled(), "Hidden owner keeps a UI timer");
            owner.setVisibility(View.VISIBLE); scene.root.getViewTreeObserver().dispatchOnPreDraw();
            later(finish, () -> {
                check(!requestsEmpty() && polling(), "Window return does not restart the actual consumer");
                // This source is intentionally nonexistent. Only descriptor reads occur;
                // no wallpaper, channel registration or saved settings are changed.
                DepthEffects.media(owner, true);
                later(finish, () -> {
                    check(requestsEmpty() && !polling() && !scheduled(), "Media suspension leaves a polling chain");
                    DepthEffects.media(owner, false);
                    later(finish, () -> {
                        check(!requestsEmpty() && polling(), "Media return cannot resume a stopped reader");
                        GraphicalDepthClient.bind(owner, null, false);
                        later(finish, () -> {
                            check(requestsEmpty() && !polling() && !scheduled(), "Last owner retains work");
                            check(field("ambientSubscription") == null, "Last owner retains ambient registration");
                            System.out.println("Graphical visibility and consumer lifecycle: " + checks + " checks passed");
                            finish.accept(null);
                        });
                    });
                });
            });
        });
    }

    private interface Step { void run() throws Exception; }
    private static void later(Consumer<Throwable> complete, Step step) {
        main.postDelayed(() -> { try { step.run(); } catch (Throwable failure) { complete.accept(failure); } }, 350);
    }
    private static Object field(String name) throws Exception {
        var field = GraphicalDepthClient.class.getDeclaredField(name); field.setAccessible(true); return field.get(null);
    }
    private static boolean requestsEmpty() throws Exception {
        Object work = field("work"); var requests = work.getClass().getDeclaredMethod("requests"); requests.setAccessible(true);
        return ((List<?>) requests.invoke(work)).isEmpty();
    }
    private static boolean polling() throws Exception { return ((AtomicBoolean) field("polling")).get(); }
    private static boolean scheduled() throws Exception { return (Boolean) field("scheduled"); }
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
}
