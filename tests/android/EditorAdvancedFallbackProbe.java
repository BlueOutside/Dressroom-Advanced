package dev.denver.dressroomadvanced;

import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;
import java.util.function.Consumer;

/** Real editor-style sibling panel/window ownership and passive animation/lifecycle updates. */
public final class EditorAdvancedFallbackProbe {
    public static final class WallpaperTarget {
        int which = 6;
        public int getWhich() { return which; }
    }
    private static int checks;
    private static final Handler main = new Handler(Looper.getMainLooper());
    static void run(Context context, AndroidProbeActivity.Scene scene, Consumer<Throwable> complete) {
        RelativeLayout root = new RelativeLayout(context);
        FrameLayout preview = new FrameLayout(context), home = new FrameLayout(context), menu = new FrameLayout(context);
        FrameLayout panel = new FrameLayout(context), progress = new FrameLayout(context), style = new FrameLayout(context);
        View homeContent = new View(context), menuItem = new View(context);
        Button button = new Button(context);
        root.addView(preview, new RelativeLayout.LayoutParams(100, 100));
        root.addView(home, new RelativeLayout.LayoutParams(100, 100));
        root.addView(menu, new RelativeLayout.LayoutParams(100, 30));
        root.addView(button, new RelativeLayout.LayoutParams(80, 30));
        scene.attach(root, 150, 200); scene.attach(panel, 150, 200); scene.attach(progress, 150, 200);
        scene.attach(style, 150, 200); style.setVisibility(View.GONE);
        panel.setVisibility(View.GONE); progress.setVisibility(View.GONE);
        panel.setId(12345); int[] opens = {0}, lookups = {0};
        View window = scene.root.getRootView();
        WallpaperTarget target = new WallpaperTarget();
        var surface = new EditorAdvancedFallback.Surface(window, preview, home, panel, progress, menu, null, style,
                () -> EditorAdvancedFallback.lockTarget(target));
        var controller = new EditorAdvancedFallback.Controller(root, button, () -> { lookups[0]++; return surface; }, () -> opens[0]++);
        Runnable draw = () -> {
            window.getViewTreeObserver().dispatchOnPreDraw();
            controller.revealIfStable();
        };
        Consumer<Throwable> finish = failure -> {
            scene.root.removeView(root); scene.root.removeView(panel); scene.root.removeView(progress); scene.root.removeView(style); complete.accept(failure);
        };
        try {
            check(root.findViewById(12345) == null && window.findViewById(12345) == panel, "Fixture panel is not outside editor_root");
            window.getViewTreeObserver().dispatchOnPreDraw();
            check(button.getVisibility() == View.INVISIBLE, "Transient toolbar gap exposed fallback");
            panel.setVisibility(View.VISIBLE); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Stale reveal covered a panel");
            panel.setVisibility(View.GONE);
            draw.run(); check(button.getVisibility() == View.VISIBLE, "Hidden-toolbar main editor lost Advanced");
            button.performClick(); check(opens[0] == 1, "Eligible shortcut cannot open Extras");
            panel.setAlpha(0f); panel.setVisibility(View.VISIBLE); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Alpha-zero sibling filter panel exposes fallback");
            button.performClick(); check(opens[0] == 1, "Hidden button can open over native panel");
            panel.setAlpha(1f); draw.run(); check(button.getVisibility() == View.INVISIBLE, "Open native panel exposes fallback");
            panel.setVisibility(View.GONE); draw.run(); check(button.getVisibility() == View.VISIBLE, "Closing panel does not restore main editor shortcut");
            style.setVisibility(View.VISIBLE); draw.run();
            check(panel.getVisibility() == View.GONE && button.getVisibility() == View.INVISIBLE, "Fullscreen filter styles expose fallback without a sliding panel");
            style.setAlpha(0f); draw.run(); check(button.getVisibility() == View.INVISIBLE, "Style-preview fade exposes fallback");
            style.setVisibility(View.GONE); draw.run(); check(button.getVisibility() == View.VISIBLE, "Leaving fullscreen styles does not restore shortcut");
            target.which = 5; draw.run(); check(button.getVisibility() == View.INVISIBLE, "Home-only target exposes Advanced through lock-preview placeholder");
            target.which = 17; draw.run(); check(button.getVisibility() == View.INVISIBLE, "Cover home target exposes Advanced");
            target.which = 0; draw.run(); check(button.getVisibility() == View.INVISIBLE, "Unknown wallpaper target was guessed as lockscreen");
            check(!EditorAdvancedFallback.lockTarget(new Object()), "Missing native target getter was guessed as lockscreen");
            target.which = 7; draw.run(); check(button.getVisibility() == View.VISIBLE, "Combined HOME/LOCK target lost lockscreen entry");
            target.which = 6;
            menu.addView(menuItem, new FrameLayout.LayoutParams(60, 30)); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Native toolbar duplicates Advanced");
            menu.setAlpha(0f); draw.run(); check(button.getVisibility() == View.INVISIBLE, "Native toolbar fade exposes fallback");
            menu.setAlpha(1f); menu.setVisibility(View.GONE); draw.run(); check(button.getVisibility() == View.VISIBLE, "Wallpaper hides toolbar but fallback remains suppressed");
            menuItem.setVisibility(View.GONE); menu.setVisibility(View.VISIBLE); draw.run();
            check(button.getVisibility() == View.VISIBLE, "Empty native menu suppresses fallback");
            home.addView(homeContent, new FrameLayout.LayoutParams(100, 100)); home.layout(0, 0, 100, 100); homeContent.layout(0, 0, 100, 100); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Home preview exposes lockscreen shortcut");
            homeContent.setAlpha(0f); draw.run(); check(button.getVisibility() == View.VISIBLE, "Invisible home contents suppress lockscreen fallback");
            home.setVisibility(View.GONE); progress.setVisibility(View.VISIBLE); progress.setAlpha(0f); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Loading overlay exposes shortcut");
            progress.setVisibility(View.GONE); preview.setAlpha(0f); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Invisible preview exposes shortcut");
            preview.setAlpha(1f); preview.setTranslationX(100000); draw.run();
            check(button.getVisibility() == View.INVISIBLE, "Offscreen lock preview exposes shortcut");
            preview.setTranslationX(0); draw.run(); check(button.getVisibility() == View.VISIBLE, "Preview return fails to restore shortcut");
            check(!surface.eligible(true), "IME state leaves shortcut available");
            int resolved = lookups[0]; for (int i = 0; i < 10; i++) draw.run();
            check(lookups[0] == resolved, "Steady native frames repeat resource/tree discovery");
            scene.root.removeView(root); draw.run(); check(button.getVisibility() == View.INVISIBLE, "Detached editor retains shortcut");
            scene.attach(root, 150, 200); draw.run();
            check(button.getVisibility() == View.VISIBLE, "Reattached editor lost observers");
            Dialog dialog = new Dialog(context); dialog.setContentView(new Button(context)); dialog.show();
            main.postDelayed(() -> {
                try {
                    check(!window.hasWindowFocus() && button.getVisibility() == View.INVISIBLE, "Dialog focus did not suppress fallback");
                    dialog.dismiss();
                    main.postDelayed(() -> {
                        try {
                            check(window.hasWindowFocus() && button.getVisibility() == View.VISIBLE, "Dialog dismissal did not restore fallback");
                            System.out.println("Editor Advanced scene/window/lifecycle gating: " + checks + " checks passed"); finish.accept(null);
                        } catch (Throwable failure) { finish.accept(failure); }
                    }, 300);
                } catch (Throwable failure) { dialog.dismiss(); finish.accept(failure); }
            }, 300);
        } catch (Throwable failure) { finish.accept(failure); }
    }
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
}
