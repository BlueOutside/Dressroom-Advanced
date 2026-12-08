package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.res.XmlResourceParser;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;

/** Native clock-panel rows. Draft state and edit completion stay with the panel. */
final class ClockPanelRows {
    interface SliderEvents {
        void start() throws Exception;
        void change(float value) throws Exception;
        void stop() throws Exception;
    }

    private final Context context;
    private final ClassLoader loader;
    private final EditorBinding binding;
    private final LinearLayout content;

    ClockPanelRows(Context context, ClassLoader loader, EditorBinding binding, LinearLayout content) {
        this.context = context;
        this.loader = loader;
        this.binding = binding;
        this.content = content;
    }

    TextView label(LinearLayout parent, String text, int size) {
        TextView view = (TextView) inflate(EditorBinding.Row.LABEL);
        view.setText(text);
        PanelRows.text(view, size <= 13);
        add(parent, view);
        return view;
    }

    View slider(
            LinearLayout parent, String name, float min, float max, float current, boolean percent, int precision,
            boolean nativeGesture, SliderEvents events) throws Exception {
        LinearLayout currentGroup = new LinearLayout(context);
        currentGroup.setOrientation(LinearLayout.VERTICAL);
        parent.addView(currentGroup, new LinearLayout.LayoutParams(-1, -2));
        TextView caption =
                label(currentGroup,
                        name
                                + "   "
                                + (precision > 0 ? axisValue(current) : format(current, percent)),
                        15);
        View slider = inflate(EditorBinding.Row.SLIDER);
        int steps =
                precision > 0
                        ? precision
                        : Math.max(
                                1, Math.min(1000, Math.round((max - min) * (percent ? 100 : 1))));
        Reflect.call(slider, "setMax", steps);
        int initial = max > min ? Math.round((current - min) * steps / (max - min)) : 0;
        Reflect.call(slider, "setProgress", Math.max(0, Math.min(steps, initial)));
        slider.setContentDescription(name);
        Class<?> listener =
                Class.forName(
                        "androidx.appcompat.widget.SeslSeekBar$OnSeekBarChangeListener",
                        false,
                        loader);
        Object callback =
                proxy(
                        listener,
                        (method, args) -> {
                            if (nativeGesture && method.getName().equals("onStartTrackingTouch"))
                                events.start();
                            else if (method.getName().equals("onProgressChanged")
                                    && Boolean.TRUE.equals(args[2])) {
                                float value =
                                        min + ((Number) args[1]).floatValue() * (max - min) / steps;
                                caption.setText(
                                        name
                                                + "   "
                                                + (precision > 0
                                                        ? axisValue(value)
                                                        : format(value, percent)));
                                events.change(value);
                            } else if (method.getName().equals("onStopTrackingTouch")) {
                                events.stop();
                            }
                            return null;
                        });
        Reflect.call(slider, "setOnSeekBarChangeListener", callback);
        currentGroup.addView(slider);
        PanelRows.slider(currentGroup, caption, slider);
        return (View) slider.getParent();
    }

    int resource(String name, String kind) {
        return context.getResources()
                .getIdentifier(name, kind, "com.samsung.android.app.dressroom");
    }

    View inflate(EditorBinding.Row row) {
        String tag = binding.rowTag(row);
        try (XmlResourceParser xml =
                context.getResources().getLayout(resource("clock_panel_layout", "layout"))) {
            while (xml.getEventType() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.getEventType() == org.xmlpull.v1.XmlPullParser.START_TAG
                        && tag.equals(
                                xml.getAttributeValue(
                                        "http://schemas.android.com/apk/res/android", "tag"))) {
                    android.util.AttributeSet attributes = android.util.Xml.asAttributeSet(xml);
                    View view =
                            LayoutInflater.from(context)
                                    .createView(context, xml.getName(), null, attributes);
                    view.setLayoutParams(content.generateLayoutParams(attributes));
                    view.setId(View.NO_ID);
                    view.setTag(null);
                    return view;
                }
                xml.next();
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot inflate Dressroom row " + tag, e);
        }
        throw new IllegalStateException("Dressroom row missing: " + tag);
    }

    void add(LinearLayout parent, View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(view.getLayoutParams());
        int inset =
                context.getResources()
                        .getDimensionPixelSize(
                                resource(
                                        "clock_panel_horizontal_clock_list_horizontal_padding_start",
                                        "dimen"));
        params.setMarginStart(inset);
        params.setMarginEnd(inset);
        parent.addView(view, params);
    }

    interface Invocation {
        Object invoke(Method method, Object[] args) throws Exception;
    }

    static Object proxy(Class<?> type, Invocation target) {
        return Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        if (method.getName().equals("hashCode"))
                            return System.identityHashCode(self);
                        if (method.getName().equals("equals")) return self == args[0];
                        return "Dressroom Advanced " + type.getSimpleName();
                    }
                    try {
                        return target.invoke(method, args);
                    } catch (Exception e) {
                        android.util.Log.e("DressroomAdvanced", "Native callback failed", e);
                        return null;
                    }
                });
    }

    private static String axisValue(float value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value).replaceAll("\\.?0+$", "");
    }

    static String format(float value, boolean percent) {
        return percent ? Math.round(value * 100) + "%" : String.format(Locale.ROOT, "%.0f", value);
    }

}
