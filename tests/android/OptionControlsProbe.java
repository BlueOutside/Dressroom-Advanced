package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.Switch;

/** Dependency input state, rejection rollback and failed-depth draft isolation. */
public final class OptionControlsProbe {
    public static void run(Context context) {
        FrameLayout root = new FrameLayout(context), nested = new FrameLayout(context);
        FrameLayout inner = new FrameLayout(context);
        SeekBar slider = new SeekBar(context);
        slider.setProgress(37);
        Switch toggle = new Switch(context);
        root.addView(nested); nested.addView(inner); inner.addView(slider); inner.addView(toggle);
        PanelRows.enabled(root, false);
        check(!root.isEnabled() && !nested.isEnabled() && !inner.isEnabled()
                && !slider.isEnabled() && !toggle.isEnabled(), "Disabled group left a nested input enabled");
        check(root.getAlpha() < .5f && nested.getAlpha() == 1f && slider.getAlpha() == 1f,
                "Disabled group compounded opacity at every child");
        PanelRows.enabled(root, true);
        check(slider.isEnabled() && toggle.isEnabled() && root.getAlpha() == 1f && slider.getProgress() == 37,
                "Turning on the parent did not restore its inputs");
        int[] calls = {0}, errors = {0};
        boolean[] reject = {true}, ready = {true};
        PanelRows.onToggle(toggle, () -> ready[0], checked -> {
            calls[0]++;
            if (reject[0]) throw new IllegalStateException("cannot enable");
        }, error -> errors[0]++);
        toggle.setChecked(true);
        check(!toggle.isChecked() && calls[0] == 1 && errors[0] == 1,
                "Rejected enable stayed on or recursively edited again");
        reject[0] = false;
        toggle.setChecked(true);
        check(toggle.isChecked() && calls[0] == 2, "Successful enable was rolled back");
        reject[0] = true;
        toggle.setChecked(false);
        check(toggle.isChecked() && calls[0] == 3 && errors[0] == 2,
                "Rejected disable did not restore the accepted state");
        ready[0] = false;
        toggle.setChecked(false);
        check(!toggle.isChecked() && calls[0] == 3, "A programmatic status sync triggered an edit");

        Bundle main = depth(ScreenIdentity.MAIN, true), sub = depth(ScreenIdentity.SUB, true),
                manual = depth(ScreenIdentity.MAIN, false);
        EditorDepthSources.forScreen(java.util.List.of(main, sub, manual), ScreenIdentity.MAIN, DepthSafety::disable);
        check(!main.getBoolean("depthEnabled") && !main.containsKey("depthMask")
                && !main.getBoolean("manual"), "Failed depth retained enabled state or owned stretch");
        check(manual.getBoolean("manual") && manual.getInt("columns") == 6
                && manual.getBoolean("shadow"), "Depth rollback damaged independent adjustments");
        check(sub.getBoolean("depthEnabled") && sub.containsKey("depthMask")
                && sub.getBoolean("manual"), "Depth rollback crossed to the other screen");
        DepthEffects.requireSaveReady(main);
        Bundle widget = new Bundle(); widget.putInt("depth", 1); widget.putInt("columns", 6);
        widget.putByteArray("depthMask", new byte[] {1});
        DepthSafety.disableWidget(widget);
        check(widget.getInt("depth") == 2 && !widget.containsKey("depthMask") && widget.getInt("columns") == 6,
                "Failed widget depth retained On or changed the grid");
        DepthEffects.requireSaveReady(widget);
        android.util.Log.i("OptionControlsProbe", "PASS: nested dependencies, rejected switches and depth draft isolation");
    }

    private static Bundle depth(int screen, boolean owned) {
        Bundle data = new Bundle(); data.putInt(ScreenIdentity.FIELD, screen);
        data.putBoolean("depthEnabled", true); data.putByteArray("depthMask", new byte[] {1});
        data.putBoolean("manual", true); data.putBoolean("depthOwnsManual", owned);
        data.putInt("columns", 6); data.putBoolean("shadow", true);
        return data;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
