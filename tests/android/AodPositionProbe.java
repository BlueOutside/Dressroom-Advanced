package dev.denver.dressroomadvanced;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.function.Consumer;

/** Actual view/window geometry and posted native-event routing. No Samsung hooks are installed. */
public final class AodPositionProbe {
    private static int checks;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final class Marker {}
    private static final Marker mainPlugin = new Marker(), otherPlugin = new Marker();
    private static Presentation presentation;
    private static VirtualDisplay virtual;
    private static ImageReader reader;
    private static FrameLayout owner, parent;
    private static final class Child extends View {
        int redraws;
        Child(Context context) { super(context); }
        @Override public void invalidate() { redraws++; super.invalidate(); }
    }
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    private static void later(Consumer<Throwable> complete, Runnable step) {
        main.post(() -> main.post(() -> {
            try { step.run(); } catch (Throwable failure) { finish(complete, failure); }
        }));
    }
    private static void finish(Consumer<Throwable> complete, Throwable failure) {
        AodCoordinatorHooks.stopped(mainPlugin); AodCoordinatorHooks.stopped(otherPlugin);
        if (owner != null) DepthEffects.apply(owner, false, null);
        if (presentation != null) presentation.dismiss();
        if (virtual != null) virtual.release();
        if (reader != null) reader.close();
        complete.accept(failure);
    }

    private static void verifyTextOwnership(FrameLayout other) {
        try {
            var method = DepthEffects.class.getDeclaredMethod("textDrawEntry", View.class);
            method.setAccessible(true);
            var lookup = java.lang.invoke.MethodHandles.lookup().unreflect(method)
                    .asType(java.lang.invoke.MethodType.methodType(Object.class, View.class));
            FrameLayout branch = new FrameLayout(owner.getContext());
            FrameLayout leaf = branch;
            for (int i = 0; i < 10; i++) {
                FrameLayout next = new FrameLayout(owner.getContext());
                leaf.addView(next);
                leaf = next;
            }
            View text = new android.widget.TextView(owner.getContext());
            leaf.addView(text);
            owner.addView(branch);
            Object initial = (Object) lookup.invokeExact(text);
            check(initial != null, "Nested clock text missed its depth owner");
            owner.removeView(branch);
            parent.addView(branch);
            check((Object) lookup.invokeExact(text) == null, "Moved subtree retained clock depth");
            parent.removeView(branch);
            other.addView(branch);
            check(text.getDisplay().getDisplayId() == other.getDisplay().getDisplayId(),
                    "Subtree did not move to the second display");
            check((Object) lookup.invokeExact(text) == null, "Secondary display reused clock depth");
            int misses = HookHealth.misses, steps = HookHealth.steps;
            long start = System.nanoTime();
            int unexpected = 0;
            for (int i = 0; i < 16384; i++)
                if ((Object) lookup.invokeExact(text) != null) unexpected++;
            long elapsed = System.nanoTime() - start;
            check(unexpected == 0 && HookHealth.misses - misses == 128, "Miss sampling drifted");
            System.out.println("Unrelated text with method-handle overhead: " + elapsed / 16384
                    + " ns/lookup, " + (HookHealth.steps - steps) / 128 + " parent steps");
            leaf.removeView(text);
            other.removeView(branch);
            owner.addView(text);
            check((Object) lookup.invokeExact(text) == initial, "Recycled text missed its new owner");
            owner.removeView(text);
            check((Object) lookup.invokeExact(text) == null, "Detached text retained a mask");
        } catch (Throwable failure) {
            throw new AssertionError("Text ownership probe failed", failure);
        }
    }

    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) throws Exception {
        AodCoordinator.snapshot(scene.root, ScreenIdentity.MAIN);
        ClassLoader scope = Marker.class.getClassLoader();
        check(AodCoordinatorHooks.positionTargets(scope, null).isEmpty(), "Invented a native window before a session");
        parent = new FrameLayout(context); owner = new FrameLayout(context); Child child = new Child(context);
        parent.addView(owner, new FrameLayout.LayoutParams(100, 160)); owner.addView(child, new FrameLayout.LayoutParams(80, 120));
        scene.attach(parent, 200, 400);
        Bitmap mask = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888); mask.eraseColor(Color.WHITE);
        var bytes = new ByteArrayOutputStream(); mask.compress(Bitmap.CompressFormat.PNG, 100, bytes); mask.recycle();
        DepthEffects.apply(owner, true, bytes.toByteArray());
        // This fixture owns no real wallpaper/channel. Mark only its isolated depth entry
        // as a runtime observation, as if supplied by the actual provider context.
        var entries = DepthEffects.class.getDeclaredField("entries"); entries.setAccessible(true);
        Object entry = ((Map<?, ?>) entries.get(null)).get(owner);
        var runtime = entry.getClass().getDeclaredField("runtimeMotion"); runtime.setAccessible(true); runtime.setBoolean(entry, true);
        AodCoordinatorHooks.started(mainPlugin, scene.root);
        later(complete, () -> {
            check(DepthEffects.nativePositionChanged(scene.root.getRootView()) == 1, "Initial native geometry was not sampled");
            check(DepthEffects.nativePositionChanged(scene.root.getRootView()) == 0, "Stationary depth repeatedly refreshes");
            parent.setTranslationY(23); child.redraws = 0;
            AodPositionUpdates.changed(scope, null); AodPositionUpdates.changed(scope, null);
            later(complete, () -> {
                check(child.redraws > 0, "Native parent motion reused child display lists");
                child.redraws = 0; AodPositionUpdates.changed(scope, null);
                later(complete, () -> {
                    check(child.redraws == 0, "Repeated stationary callbacks redraw children");
                    DepthEffects.media(owner, true); parent.setTranslationY(37); child.redraws = 0;
                    AodPositionUpdates.changed(scope, null);
                    later(complete, () -> {
                        check(child.redraws == 0, "Native event reintroduced depth over media artwork");
                        DepthEffects.media(owner, false);
                        parent.setTranslationY(51); child.redraws = 0;
                        AodPositionUpdates.changed(scope, null);
                        AodCoordinatorHooks.stopped(mainPlugin); AodCoordinatorHooks.started(mainPlugin, scene.root);
                        later(complete, () -> {
                            check(child.redraws == 0, "Queued old-session geometry reached its replacement");
                            AodPositionUpdates.changed(scope, null);
                            later(complete, () -> {
                                check(child.redraws > 0, "Replacement session did not recover native updates");
                                reader = ImageReader.newInstance(200, 400, PixelFormat.RGBA_8888, 2);
                                virtual = context.getSystemService(DisplayManager.class).createVirtualDisplay("Isolated AOD positions", 200, 400, 160,
                                        reader.getSurface(), DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
                                check(virtual != null, "Cannot create isolated second display");
                                presentation = new Presentation(context, virtual.getDisplay());
                                FrameLayout other = new FrameLayout(presentation.getContext()); presentation.setContentView(other); presentation.show();
                                later(complete, () -> {
                                    AodCoordinatorHooks.started(otherPlugin, other);
                                    int otherId = other.getDisplay().getDisplayId();
                                    int mainId = scene.root.getDisplay().getDisplayId();
                                    verifyTextOwnership(other);
                                    check(AodCoordinatorHooks.positionTargets(scope, null).isEmpty(), "Unknown display selected among two native windows");
                                    check(AodCoordinatorHooks.positionTargets(scope, mainId).size() == 1, "Main window selection failed");
                                    check(AodCoordinatorHooks.positionTargets(scope, otherId).size() == 1, "Secondary window selection failed");
                                    check(AodCoordinatorHooks.positionTargets(ClassLoader.getSystemClassLoader().getParent(), mainId).isEmpty(), "Another provider received the event");
                                    parent.setTranslationY(75); child.redraws = 0;
                                    AodPositionUpdates.changed(scope, otherId);
                                    later(complete, () -> {
                                        check(child.redraws == 0, "Secondary display invalidated main depth");
                                        AodPositionUpdates.changed(scope, mainId);
                                        later(complete, () -> {
                                            check(child.redraws > 0, "Main display failed to refresh after isolation");
                                            var retired = AodCoordinatorHooks.positionTargets(scope, otherId).get(0);
                                            presentation.dismiss();
                                            check(!retired.valid(), "Detached native window retained its event ticket");
                                            DepthEffects.apply(owner, false, null); parent.setTranslationY(90); child.redraws = 0;
                                            AodPositionUpdates.changed(scope, mainId);
                                            later(complete, () -> {
                                                check(child.redraws == 0, "Disabled depth still handles native movement");
                                                System.out.println("Native AOD position routing, geometry, teardown and display isolation: " + checks + " checks passed");
                                                finish(complete, null);
                                            });
                                        });
                                    });
                                });
                            });
                        });
                    });
                });
            });
        });
    }
}
