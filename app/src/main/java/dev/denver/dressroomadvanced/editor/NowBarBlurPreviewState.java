package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.Display;
import android.view.View;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Observes settled native pill geometry, including Samsung's fingerprint clearance. */
final class NowBarBlurPreviewState {
    static final String READ = "readNowBarBlurPreview", WRITE = "reportNowBarBlurPreview";
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "nowbar-blur-preview"); thread.setDaemon(true); return thread;
    });
    private static final String[] NUMBERS = {"left", "top", "right", "bottom"};
    private static final Map<View, Watch> watched = new WeakHashMap<>();

    private NowBarBlurPreviewState() {}

    static boolean valid(Bundle value) {
        if (value == null || value.getInt("width") <= 0 || value.getInt("height") <= 0) return false;
        for (String key : NUMBERS) if (!Float.isFinite(value.getFloat(key))) return false;
        float left = value.getFloat("left"), top = value.getFloat("top");
        float right = value.getFloat("right"), bottom = value.getFloat("bottom");
        float[] curve = value.getFloatArray("curve");
        if (curve != null) {
            if (curve.length != 6) return false;
            for (float number : curve) if (!Float.isFinite(number)) return false;
        }
        return left >= 0 && right <= 1 && right - left > .2f
                && top > .5f && bottom <= 1 && bottom > top && bottom - top < .2f
                && value.getInt("radius") > 0 && value.getInt("radius") <= 1000;
    }

    static String encode(Bundle value) {
        if (!valid(value)) return null;
        try {
            JSONObject json = new JSONObject();
            for (String key : NUMBERS) json.put(key, value.getFloat(key));
            for (String key : new String[]{"width", "height", "radius", "color"}) json.put(key, value.getInt(key));
            float[] curve = value.getFloatArray("curve");
            if (curve != null) {
                org.json.JSONArray array = new org.json.JSONArray();
                for (float number : curve) array.put(number);
                json.put("curve", array);
            }
            return json.toString();
        } catch (org.json.JSONException invalid) { return null; }
    }

    static Bundle store(Context context, Bundle value) {
        String encoded = encode(value);
        if (encoded == null) throw new IllegalArgumentException("Invalid native pill preview");
        context.getSharedPreferences("nowbar_blur_preview", Context.MODE_PRIVATE).edit()
                .putString(ScreenIdentity.draft(value), encoded).apply();
        return new Bundle();
    }

    static Bundle read(Context context, Bundle screen) {
        Bundle value = new Bundle();
        ScreenIdentity.copy(screen, value);
        value.putInt(LayoutOrientation.FIELD, screen.getInt(LayoutOrientation.FIELD));
        try {
            String saved = context.getSharedPreferences("nowbar_blur_preview", Context.MODE_PRIVATE)
                    .getString(ScreenIdentity.draft(screen), "");
            JSONObject json = new JSONObject(saved);
            for (String key : NUMBERS) value.putFloat(key, (float) json.getDouble(key));
            for (String key : new String[]{"width", "height", "radius", "color"}) value.putInt(key, json.getInt(key));
            var array = json.optJSONArray("curve");
            if (array != null) {
                float[] curve = new float[array.length()];
                for (int i = 0; i < curve.length; i++) curve[i] = (float) array.getDouble(i);
                value.putFloatArray("curve", curve);
            }
        } catch (org.json.JSONException | RuntimeException unavailable) { return new Bundle(); }
        return valid(value) ? value : new Bundle();
    }

    static void observe(View view) {
        Watch watch = watched.get(view);
        if (watch == null) {
            watch = new Watch(view); watched.put(view, watch);
            view.addOnLayoutChangeListener(watch); view.addOnAttachStateChangeListener(watch);
        }
        watch.schedule();
    }

    private static final class Watch implements Runnable, View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
        final WeakReference<View> target;
        boolean pending;
        volatile String last;
        Watch(View view) { target = new WeakReference<>(view); }
        void schedule() {
            View view = target.get();
            if (pending || view == null || !view.isAttachedToWindow()) return;
            pending = true; view.postDelayed(this, 200);
        }
        @Override public void run() {
            pending = false;
            View view = target.get();
            if (view == null || !view.isShown() || view.getDisplay() == null
                    || view.getDisplay().getState() != Display.STATE_ON) return;
            View root = view.getRootView();
            for (View current = view; current != root;
                    current = current.getParent() instanceof View parent ? parent : null) {
                if (current == null || current.getAlpha() < .99f || Math.abs(current.getTranslationY()) > .5f
                        || Math.abs(current.getScaleX() - 1) > .01f || Math.abs(current.getScaleY() - 1) > .01f) return;
            }
            Rect bounds = new Rect();
            if (!view.getGlobalVisibleRect(bounds) || bounds.width() < view.getWidth() - 1
                    || bounds.height() < view.getHeight() - 1) return;
            int[] origin = new int[2], position = new int[2];
            root.getLocationOnScreen(origin); view.getLocationOnScreen(position);
            bounds.offsetTo(position[0] - origin[0], position[1] - origin[1]);
            Bundle value = BlurAppearance.nativeNowBarPreview(view);
            if (value == null || root.getWidth() <= 0 || root.getHeight() <= 0) return;
            value.putInt("width", root.getWidth()); value.putInt("height", root.getHeight());
            value.putFloat("left", bounds.left / (float) root.getWidth());
            value.putFloat("right", bounds.right / (float) root.getWidth());
            value.putFloat("top", bounds.top / (float) root.getHeight());
            value.putFloat("bottom", bounds.bottom / (float) root.getHeight());
            ScreenIdentity.stamp(value); LayoutOrientation.stamp(view.getContext(), value);
            String encoded = encode(value);
            if (encoded == null) return;
            // The same native view can move between display profiles on a Fold.
            String identity = ScreenIdentity.draft(value) + ":" + encoded;
            if (identity.equals(last)) return;
            Context context = view.getContext().getApplicationContext();
            WORKER.execute(() -> {
                try {
                    if (context.getContentResolver().call(SettingsProvider.URI, WRITE, null, value) != null)
                        last = identity;
                } catch (RuntimeException unavailable) { /* Retry on the next settled layout. */ }
            });
        }
        @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) { schedule(); }
        @Override public void onViewAttachedToWindow(View view) { schedule(); }
        @Override public void onViewDetachedFromWindow(View view) {
            view.removeCallbacks(this); pending = false;
            view.removeOnLayoutChangeListener(this); view.removeOnAttachStateChangeListener(this);
            watched.remove(view);
        }
    }
}
