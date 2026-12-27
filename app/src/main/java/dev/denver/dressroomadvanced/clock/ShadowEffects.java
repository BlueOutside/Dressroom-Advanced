package dev.denver.dressroomadvanced;

import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

final class ShadowEffects {
    private record Shadow(float radius, float dx, float dy, int color, float scale) {}

    // Glass clocks can have completely transparent text. Their visible glyphs
    // belong to a separate window-blur host, outside the clock's RenderEffect.
    private static final Map<View, GlassShadow> glass = new WeakHashMap<>();

    private static final class GlassShadow extends Drawable {
        final WeakReference<View> clock;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF bounds = new RectF();
        RenderNode node;
        float blurRadius;
        boolean dirty;
        boolean attached;

        GlassShadow(View clock) { this.clock = new WeakReference<>(clock); }

        void update(View host, Shadow style) {
            if (style == null || path.isEmpty() || (style.color >>> 24) == 0) {
                if (attached) host.getOverlay().remove(this);
                attached = false;
                node = null;
                blurRadius = 0;
                return;
            }
            setBounds(0, 0, host.getWidth(), host.getHeight());
            paint.setColor(style.color);
            dirty = true;
            if (!attached) host.getOverlay().add(this);
            attached = true;
            invalidateSelf();
        }

        // Use the ordinary clock's blur kernel on just the glass silhouette.
        // This path is already in host pixels, independent of clock zoom.
        private void drawSoft(Canvas canvas, Shadow style) {
            if (node == null) node = new RenderNode("Clock glass shadow");
            if (blurRadius != style.radius) {
                node.setRenderEffect(RenderEffect.createBlurEffect(
                        style.radius, style.radius, Shader.TileMode.DECAL));
                blurRadius = style.radius;
            }
            if (dirty || !node.hasDisplayList()) {
                path.computeBounds(bounds);
                float pad = (float) Math.ceil(3 * style.radius);
                bounds.inset(-pad, -pad);
                if (!bounds.intersect(getBounds().left - style.dx, getBounds().top - style.dy,
                        getBounds().right - style.dx, getBounds().bottom - style.dy)) return;
                int left = (int) Math.floor(bounds.left), top = (int) Math.floor(bounds.top);
                node.setPosition(left, top, (int) Math.ceil(bounds.right), (int) Math.ceil(bounds.bottom));
                Canvas recording = node.beginRecording();
                try {
                    recording.translate(-left, -top);
                    recording.drawPath(path, paint);
                } finally { node.endRecording(); }
                dirty = false;
            }
            canvas.translate(style.dx, style.dy);
            canvas.drawRenderNode(node);
        }

        @Override public void draw(Canvas canvas) {
            Shadow style = shadows.get(clock.get());
            if (style == null || path.isEmpty()) return;
            int save = canvas.save();
            try {
                canvas.clipOutPath(path);
                if (style.radius > 0 && canvas.isHardwareAccelerated()) {
                    drawSoft(canvas, style);
                } else if (style.radius > 0) {
                    Paint fallback = new Paint(paint);
                    fallback.setColor(android.graphics.Color.BLACK);
                    fallback.setShadowLayer(style.radius, style.dx, style.dy, paint.getColor());
                    canvas.drawPath(path, fallback);
                } else {
                    canvas.translate(style.dx, style.dy);
                    canvas.drawPath(path, paint);
                }
            } finally { canvas.restoreToCount(save); }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); dirty = true; invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {
            paint.setColorFilter(filter);
            dirty = true;
            invalidateSelf();
        }
        @SuppressWarnings("deprecation")
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static void submitted(View host, View clock, Path path) {
        GlassShadow layer = glass.get(host);
        if (layer != null && (path == null || clock != null && layer.clock.get() != clock)) {
            layer.update(host, null);
            glass.remove(host);
            layer = null;
        }
        if (path == null) return;
        if (layer == null) {
            if (clock == null) return;
            layer = new GlassShadow(clock);
            glass.put(host, layer);
        }
        layer.path.set(path);
        layer.update(host, shadows.get(layer.clock.get()));
    }

    private static final Map<View, Shadow> shadows =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, RenderEffect> nativeEffects =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, ShadowEffectCache> compositions =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Boolean> applying = ThreadLocal.withInitial(() -> false);
    private static final ClassValue<Boolean> clockTypes =
            new ClassValue<>() {
                @Override
                protected Boolean computeValue(Class<?> type) {
                    for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                        if ("com.samsung.android.uniform.widget.clock.AbsClockView"
                                .equals(c.getName())) return true;
                    }
                    return false;
                }
            };
    private static volatile boolean hasShadows;
    private static boolean installed;

    private ShadowEffects() {}

    static synchronized void install(DressroomModule module) throws ReflectiveOperationException {
        if (installed || android.os.Build.VERSION.SDK_INT < 31) return;
        module.hook(View.class.getDeclaredMethod("setRenderEffect", RenderEffect.class))
                .setId("dressroom-advanced.compose-shadow")
                .intercept(
                        chain -> {
                            if (applying.get()) return chain.proceed();
                            View view = (View) chain.getThisObject();
                            if (!hasShadows && !clockTypes.get(view.getClass()))
                                return chain.proceed();
                            RenderEffect effect = (RenderEffect) chain.getArg(0);
                            Shadow shadow = shadows.get(view);
                            if (shadow != null || clockTypes.get(view.getClass())) {
                                if (effect == null) nativeEffects.remove(view);
                                else nativeEffects.put(view, effect);
                            }
                            return shadow == null
                                    ? chain.proceed()
                                    : chain.proceed(new Object[] {compose(view, shadow, effect)});
                        });
        installed = true;
    }

    static void apply(View view, boolean enabled, float radius, float dx, float dy, int color) {
        apply(view, enabled, radius, dx, dy, color, 1f);
    }

    static boolean hasShadow(View view) {
        return hasShadows && shadows.containsKey(view);
    }

    static void rescale(View view, float scale) {
        Shadow old = shadows.get(view);
        if (old != null && scale != old.scale && scale > 0 && Float.isFinite(scale))
            apply(view, true, old.radius, old.dx, old.dy, old.color, scale);
    }

    static void apply(View view, boolean enabled, float radius, float dx, float dy, int color,
            float scale) {
        if (android.os.Build.VERSION.SDK_INT < 31) return;
        Shadow old = shadows.get(view);
        if (!enabled && old == null) return;
        if (!Float.isFinite(scale) || scale <= 0) scale = 1f;
        Shadow shadow = enabled ? new Shadow(radius, dx, dy, color, scale) : null;
        if (shadow != null && shadow.equals(old)) return;
        boolean previous = applying.get();
        applying.set(true);
        try {
            view.setRenderEffect(
                    shadow == null
                            ? nativeEffects.get(view)
                            : compose(view, shadow, nativeEffects.get(view)));
            if (shadow == null) {
                shadows.remove(view);
                compositions.remove(view);
            } else shadows.put(view, shadow);
            hasShadows = !shadows.isEmpty();
            glass.forEach((host, layer) -> {
                if (layer.clock.get() == view) layer.update(host, shadow);
            });
        } finally {
            applying.set(previous);
        }
    }

    private static RenderEffect compose(View view, Shadow value, RenderEffect nativeEffect) {
        return compositions
                .computeIfAbsent(view, key -> new ShadowEffectCache())
                .get(value.radius / value.scale, value.dx / value.scale, value.dy / value.scale,
                        value.color, nativeEffect);
    }
}
