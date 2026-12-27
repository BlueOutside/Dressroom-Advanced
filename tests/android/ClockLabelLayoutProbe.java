package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Set;

public final class ClockLabelLayoutProbe {
    private static final int DATE = 1001;
    private static final int WEATHER = 1002;
    private static final int DATE_ROW = 1003;
    private static final int DATE_IMAGE = 1004;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static int checks;

    private static void check(boolean expected, String message) {
        if (!expected) throw new AssertionError(message);
        checks++;
    }

    private static void layout(View view, int width) {
        int mode = width == 0 ? View.MeasureSpec.UNSPECIFIED : View.MeasureSpec.EXACTLY;
        view.measure(View.MeasureSpec.makeMeasureSpec(width, mode),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private static TextView label(Context context, String value, int size) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        text.setSingleLine();
        return text;
    }

    @SuppressWarnings("unchecked")
    static void run(Context base, AndroidProbeActivity.Scene scene) throws Exception {
        checks=0;
        Resources nativeResources = base.getResources();
        Resources resources = new Resources(nativeResources.getAssets(),
                nativeResources.getDisplayMetrics(), nativeResources.getConfiguration()) {
            @Override
            public String getResourceEntryName(int id) {
                if (id == DATE) return "common_date";
                if (id == WEATHER) return "common_weather_container";
                if (id == 1005) return "common_weather_icon";
                if (id == 1006) return "common_weather_temperature";
                if (id == DATE_ROW) return "common_date_container";
                if (id == DATE_IMAGE)
                    return "common_analog_clock_watchface_endangered_animals_date_image_view";
                return super.getResourceEntryName(id);
            }
        };
        Context context = new ContextWrapper(base) {
            @Override
            public Resources getResources() {
                return resources;
            }
        };
        LinearLayout clock = new LinearLayout(context);
        clock.setPadding(4, 0, 4, 0);
        TextView date = label(context, "Saturday, 21 November", 20);
        date.setId(DATE);
        clock.addView(date, WRAP, WRAP);
        LinearLayout weather = new LinearLayout(context);
        weather.setId(WEATHER);
        ImageView icon = new ImageView(context);
        weather.addView(icon, 16, 16);
        TextView degrees = label(context, "26°", 20);
        weather.addView(degrees, WRAP, WRAP);
        clock.addView(weather, WRAP, WRAP);
        View time = new View(context);
        clock.addView(time, 120, 20);

        ClockLabelLayout sizing = new ClockLabelLayout();
        layout(clock, 0);
        int stockWidth = clock.getWidth();
        sizing.apply(clock, 200, 50, 1, 700, 600);
        layout(clock, 0);
        check(clock.getWidth() > stockWidth && clock.getWidth() < 700, "The box grows into free space");
        int expandedWidth = clock.getWidth();
        check(date.getTextSize() == 40 && degrees.getTextSize() == 10, "Independent scaling");
        check(icon.getLayoutParams().width == 8, "Weather icon follows weather text");
        check(!sizing.nativeSizesChanged(), "Stable labels request another layout");
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20);
        icon.getLayoutParams().width = 16;
        icon.getLayoutParams().height = 16;
        check(sizing.nativeSizesChanged(), "Same-bounds native label reset missed");
        sizing.apply(clock, 200, 50, 1, 700, 600);
        check(!sizing.nativeSizesChanged() && date.getTextSize() == 40
                && icon.getLayoutParams().width == 8, "Ambient label repair drifted");
        sizing.apply(clock, 50, 200, 1, 700, 600);
        layout(clock, 0);
        check(clock.getWidth() < expandedWidth, "The box shrinks with the date");
        check(date.getTextSize() == 10 && degrees.getTextSize() == 40, "Reverse drag");
        check(icon.getLayoutParams().width == 32, "Icon scales from stock dimensions");

        layout(clock, 490);
        sizing.apply(clock, 200, 200, 1, 490, 600);
        layout(clock, 0);
        float fitted = date.getTextSize();
        check(fitted > 20 && fitted < 40, "The longer date gets a width cap");
        check(date.getLayout().getLineWidth(0) <= date.getWidth(), "The date fits");
        check(clock.getWidth() <= 490 && time.getWidth() == 120
                && time.getLeft() >= weather.getRight(), "Time keeps its slot at the wall: box="
                +clock.getWidth()+", time="+time.getWidth()+", left="+time.getLeft()+", weatherRight="+weather.getRight());
        sizing.apply(clock, 200, 200, 1, 490, 600);
        check(Math.abs(date.getTextSize() - fitted) < .1f, "Repeated layout preserves the same fitted text size");

        sizing.apply(clock, 100, 100, .5f, 700, 600);
        check(date.getTextSize() == 10 && degrees.getTextSize() == 10, "Independent clock zoom");

        sizing.restore();
        check(date.getTextSize() == 20 && degrees.getTextSize() == 20, "Native text sizes restored");
        check(icon.getLayoutParams().width == 16, "Native icon size restored");

        sizing.apply(clock, 100, 200, 1, 700, 600);
        float previewDate = date.getTextSize(), previewWeather = degrees.getTextSize();
        int previewIcon = icon.getLayoutParams().width;
        sizing.restore();
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, date.getTextSize() * 1.5f);
        degrees.setTextSize(TypedValue.COMPLEX_UNIT_PX, degrees.getTextSize() * 1.5f);
        icon.setLayoutParams(new LinearLayout.LayoutParams(24, 24));
        sizing.apply(clock, 100, 200, ClockLabelScale.labelFactor(1, 1, 1.5f), 700, 600);
        check(Math.abs(date.getTextSize() - previewDate) < .1f, "Applied date matches preview");
        check(Math.abs(degrees.getTextSize() - previewWeather) < .1f, "Applied temperature matches preview");
        check(icon.getLayoutParams().width == previewIcon, "Applied weather icon matches preview");
        sizing.restore();
        check(date.getTextSize() == 30 && degrees.getTextSize() == 30, "Scaled native text sizes restored");
        check(icon.getLayoutParams().width == 24, "Scaled native icon size restored");

        clock.setOrientation(LinearLayout.VERTICAL);
        layout(clock, 0);
        int nativeHeight = clock.getMeasuredHeight();
        clock.setTranslationY(37f);
        Bundle defaults = new Bundle();
        defaults.putInt(ClockLabelScale.DATE, 100);
        defaults.putInt(ClockLabelScale.WEATHER, 100);
        DateEffects.bindSettings(clock, defaults);
        layout(clock, 0);
        check(DateEffects.stockSize(clock) == null, "Default settings do not create a label layout");
        check(clock.getMeasuredHeight() == nativeHeight, "Default settings preserve native height");
        check(clock.getTranslationY() == 37f, "Label binding does not own clock position");
        var measured = DateEffects.class.getDeclaredField("measured");
        measured.setAccessible(true);
        ((Set<View>) measured.get(null)).add(clock);
        DateEffects.editorBounds(clock, new Rect(0, 0, 700, 600), 1f, 600);
        Bundle settings = new Bundle();
        settings.putInt(ClockLabelScale.DATE, 200);
        settings.putInt(ClockLabelScale.WEATHER, 150);
        DateEffects.bindSettings(clock, settings);
        layout(clock, 0);
        check(!clock.isAttachedToWindow(), "Fixture is detached");
        check(date.getTextSize() == 60 && degrees.getTextSize() == 45,
                "Detached measurements use both custom label sizes");
        check(clock.getMeasuredHeight() > nativeHeight, "Detached height includes larger labels");
        DateEffects.bindSettings(clock, null);
        layout(clock, 0);
        check(clock.getMeasuredHeight() == nativeHeight, "Detached height restores without custom sizes");

        LinearLayout parent = new LinearLayout(context);
        parent.setOrientation(LinearLayout.VERTICAL);
        parent.setGravity(Gravity.CENTER);
        LinearLayout row = new LinearLayout(context);
        row.setId(DATE_ROW);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(500, 80);
        parent.addView(row, rowParams);
        TextView singleDate = label(context, "Monday", 20);
        singleDate.setId(DATE);
        row.addView(singleDate, WRAP, WRAP);
        TextView singleWeather = label(context, "26 degrees", 20);
        singleWeather.setId(WEATHER);
        row.addView(singleWeather, WRAP, WRAP);
        // LinearLayout adds its default horizontal gravity to CENTER_VERTICAL.
        int nativeRowGravity = row.getGravity(), nativeLayoutGravity = rowParams.gravity;
        DateEffects.preview(parent, true, 100, 100, 0f);
        check(singleDate.getVisibility() == View.GONE, "Hidden date occupies no layout space");
        check((rowParams.gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.CENTER_VERTICAL,
                "Single-label centering preserves inherited vertical gravity");
        check((row.getGravity() & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.CENTER_VERTICAL,
                "Single-label content preserves vertical alignment");
        DateEffects.preview(parent, false, 100, 100, 0f);
        check(singleDate.getVisibility() == View.VISIBLE, "Showing date restores native visibility");
        check(rowParams.gravity == nativeLayoutGravity && row.getGravity() == nativeRowGravity,
                "Showing date restores inherited and content gravity");

        for (int nativeVisibility : new int[] {View.GONE, View.INVISIBLE, View.VISIBLE}) {
            singleDate.setVisibility(View.VISIBLE);
            DateEffects.preview(parent, true, 100, 100, 0f);
            DateEffects.beforeNativeDateVisibility(parent);
            check(singleDate.getVisibility() == View.VISIBLE,
                    "Native date setter received the module's hidden baseline");
            // Samsung's setter writes its requested date state directly to these children.
            singleDate.setVisibility(nativeVisibility);
            DateEffects.apply(parent);
            check(singleDate.getVisibility() == View.GONE,
                    "Native date update escaped the enabled hide-date option");
            DateEffects.preview(parent, false, 100, 100, 0f);
            check(singleDate.getVisibility() == nativeVisibility,
                    "Disabling hide-date restored stale visibility after a native date update");
        }

        LinearLayout nativeImageContainer = new LinearLayout(context);
        ImageView graphicalDate = new ImageView(context);
        graphicalDate.setId(DATE_IMAGE);
        nativeImageContainer.addView(graphicalDate, 20, 20);
        parent.addView(nativeImageContainer, WRAP, WRAP);
        DateEffects.preview(parent, true, 100, 100, 0f);
        check(graphicalDate.getVisibility() == View.GONE,
                "Hide-date left the Endangered Animals date drawable visible");
        check(!DateEffects.isDate(resources.getResourceEntryName(DATE_IMAGE)),
                "Drawable date was classified as a resizable text label");
        nativeImageContainer.setVisibility(View.INVISIBLE);
        DateEffects.preview(parent, false, 100, 100, 0f);
        check(graphicalDate.getVisibility() == View.VISIBLE
                        && nativeImageContainer.getVisibility() == View.INVISIBLE,
                "Restoring the drawable date overwrote native animation-container visibility");
        graphicalDate.setVisibility(View.INVISIBLE);
        DateEffects.preview(parent, true, 100, 100, 0f);
        DateEffects.preview(parent, false, 100, 100, 0f);
        check(graphicalDate.getVisibility() == View.INVISIBLE,
                "Restoring drawable date lost its native invisible state");

        LinearLayout preview = new LinearLayout(context);
        TextView day = label(context, "Mon", 20);
        day.setId(DATE);
        LinearLayout conditions = new LinearLayout(context);
        conditions.setId(WEATHER);
        ImageView symbol = new ImageView(context);
        symbol.setId(1005);
        TextView temp = label(context, "3°", 18);
        temp.setId(1006);
        conditions.addView(symbol, 20, 20);
        conditions.addView(temp, WRAP, WRAP);
        preview.addView(day, WRAP, WRAP);
        preview.addView(conditions, WRAP, WRAP);
        scene.attach(preview, 700, 300);
        ClockLabelSizing.editorBounds(preview, new Rect(0, 0, 700, 300), 1, 300);
        ClockLabelSizing.bind(preview, 150, 125, 1);
        Bundle saved = new Bundle();
        saved.putInt(ClockLabelScale.DATE, 150);
        saved.putInt(ClockLabelScale.WEATHER, 125);
        saved.putFloat(ClockLabelScale.REFERENCE, 1);
        ClockLabelSizing.capture(preview, saved);
        check(saved.containsKey(ClockLabelLayout.DATE_DP) && saved.containsKey(ClockLabelLayout.ICON_DP),
                "Preview failed to capture its label sizes");
        ClockLabelSizing.clear(preview);
        day.setTextSize(TypedValue.COMPLEX_UNIT_PX, 36);
        temp.setTextSize(TypedValue.COMPLEX_UNIT_PX, 32);
        symbol.setLayoutParams(new LinearLayout.LayoutParams(36, 36));
        DateEffects.bindSettings(preview, saved);
        check(Math.abs(day.getTextSize() - 30) < .1f && Math.abs(temp.getTextSize() - 22.5f) < .1f
                && symbol.getLayoutParams().width == 25, "Runtime inherited a different native baseline");
        ClockLabelSizing.clear(preview);
        check(day.getTextSize() == 36 && symbol.getLayoutParams().width == 36,
                "Native metrics were overwritten by preview dimensions");
        System.out.println("Clock label layout: " + checks + " checks passed");
    }
}
