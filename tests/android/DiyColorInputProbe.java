package dev.denver.dressroomadvanced;

import android.content.Context;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.List;

/** Real text-change events must reach the card draft before the main Save serializes it. */
public final class DiyColorInputProbe {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static DiyNowBarCard reload(DiyNowBarCard card) {
        return DiyNowBarStore.fromJson(DiyNowBarStore.toJson(List.of(card.copy()))).get(0);
    }

    static void run(Context context, AndroidProbeActivity.Scene scene) {
        checks = 0;
        DiyNowBarCard draft = DiyNowBarCard.defaultForType(DiyNowBarCard.TYPE_NOTIFICATIONS, 1000L);
        DiyStudioUi ui = new DiyStudioUi(context);
        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText accent = ui.colorInput(draft.accentColor, color -> draft.accentColor = color);
        EditText primary = ui.colorInput(draft.effectColor1, color -> draft.effectColor1 = color);
        EditText secondary = ui.colorInput(draft.effectColor2, color -> draft.effectColor2 = color);
        form.addView(accent);
        form.addView(primary);
        form.addView(secondary);
        scene.attach(form, 280, 280);

        accent.setText("#125abc");
        check(draft.accentColor == 0xFF125ABC, "Valid typed hex reaches the draft without Apply");
        check(reload(draft).accentColor == 0xFF125ABC,
                "Notifications card Save/reload retains a typed custom accent without Apply");
        check(accent.getParent() == form && "#125abc".contentEquals(accent.getText()),
                "Updating the color keeps the active input mounted and preserves typed text");

        accent.setText("#12");
        check(draft.accentColor == 0xFF125ABC, "Incomplete editing retains the last valid color");
        accent.setText("#GG1122");
        check(draft.accentColor == 0xFF125ABC, "Invalid hex never overwrites the draft");
        accent.setText("#000000");
        check(reload(draft).accentColor == 0xFF000000, "Custom black survives sanitization and reload");

        primary.setText("#112233");
        secondary.setText("#abcdef");
        DiyNowBarCard saved = reload(draft);
        check(saved.effectColor1 == 0xFF112233 && saved.effectColor2 == 0xFFABCDEF,
                "Both typed shader colors save independently without local Apply taps");
        primary.setText("#80123456");
        check(reload(draft).effectColor1 == 0xFF123456,
                "Accepted ARGB input retains its RGB through opaque-card sanitization");
        System.out.println("DIY color input: " + checks + " checks passed");
    }
}
