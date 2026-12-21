package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Replays only the preview wallpaper's display list through Samsung's current image filter. */
final class EditorLiveBlur {
    private record Contract(Method displayList, Field radius, Field scale, Field clip,
            Field filter, Method size, Method effect) {}
    private static Contract contract;
    private static boolean resolved;
    private static boolean reportedReady;

    private final RenderNode node = new RenderNode("Dressroom live wallpaper blur");
    private final Matrix inverse = new Matrix(), transform = new Matrix();
    private final Path previewClip = new Path();
    private boolean ready;

    static synchronized boolean available() {
        if (resolved) return contract != null;
        resolved = true;
        try {
            Method displayList = View.class.getDeclaredMethod("updateDisplayListIfDirty");
            displayList.setAccessible(true);
            Field filter = field("mImageFilter");
            Method size = filter.getType().getDeclaredMethod("setSize",
                    int.class, int.class, int.class, int.class);
            Method effect = filter.getType().getDeclaredMethod("build");
            size.setAccessible(true);
            effect.setAccessible(true);
            contract = new Contract(displayList, field("mBlurRadius"),
                    field("mScaleDownCanvasBlurRatio"), field("mClipPath"), filter, size, effect);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            DressroomModule.note("Optional GPU editor wallpaper blur unavailable", unavailable);
        }
        return contract != null;
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = View.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    boolean ready() { return ready; }

    static RenderNode displayList(View view) throws ReflectiveOperationException {
        return available() ? (RenderNode) contract.displayList.invoke(view) : null;
    }

    boolean draw(View target, View wallpaper, View preview, Canvas destination)
            throws ReflectiveOperationException {
        if (!destination.isHardwareAccelerated() || !available()
                || !(wallpaper.getParent() instanceof View parent)
                || target.getWidth() <= 0 || target.getHeight() <= 0) return false;
        Contract api = contract;
        Object filter = api.filter.get(target);
        int radius = api.radius.getInt(target);
        if (filter == null || radius <= 0) return false;
        RenderNode source = (RenderNode) api.displayList.invoke(wallpaper);
        if (source == null || !source.hasDisplayList()) return false;

        double nativeScale = api.scale.getDouble(target);
        float scale = Double.isFinite(nativeScale) && nativeScale > 0 && nativeScale <= 1
                ? (float) nativeScale : 1f;
        int padding = (int) Math.ceil(radius / scale);
        if (!record(target, parent, source, scale, padding)) return false;
        api.size.invoke(filter, 0, 0, node.getWidth(), node.getHeight());
        composite(target, preview, destination, scale, padding, (Path) api.clip.get(target),
                (RenderEffect) api.effect.invoke(filter));
        if (!reportedReady) {
            reportedReady = true;
            android.util.Log.i(DressroomModule.TAG, "Editor wallpaper GPU blur active");
        }
        return true;
    }

    boolean record(View target, View wallpaperParent, RenderNode source, float scale, int padding) {
        inverse.reset();
        target.transformMatrixToGlobal(inverse);
        if (!inverse.invert(inverse)) return false;
        // A View's RenderNode already contains its position and transform in its parent.
        // Concatenating the wallpaper's own global matrix here applies the crop twice.
        transform.reset();
        wallpaperParent.transformMatrixToGlobal(transform);
        transform.postConcat(inverse);
        return recordMapped(target, source, transform, scale, padding);
    }

    boolean drawMapped(View target, View wallpaper, Canvas destination, Matrix mapping)
            throws ReflectiveOperationException {
        if (!destination.isHardwareAccelerated() || !available()
                || target.getWidth() <= 0 || target.getHeight() <= 0) return false;
        Contract api = contract;
        Object filter = api.filter.get(target);
        int radius = api.radius.getInt(target);
        if (filter == null || radius <= 0) return false;
        RenderNode source = displayList(wallpaper);
        if (source == null || !source.hasDisplayList()) return false;
        double nativeScale = api.scale.getDouble(target);
        float scale = Double.isFinite(nativeScale) && nativeScale > 0 && nativeScale <= 1
                ? (float) nativeScale : 1f;
        int padding = (int) Math.ceil(radius / scale);
        if (!recordMapped(target, source, mapping, scale, padding)) return false;
        api.size.invoke(filter, 0, 0, node.getWidth(), node.getHeight());
        composite(target, null, destination, scale, padding, null,
                (RenderEffect) api.effect.invoke(filter));
        return true;
    }

    boolean recordMapped(View target, RenderNode source, Matrix mapping, float scale, int padding) {
        int width = Math.max(1, (int) Math.ceil((target.getWidth() + 2f * padding) * scale));
        int height = Math.max(1, (int) Math.ceil((target.getHeight() + 2f * padding) * scale));
        node.setPosition(0, 0, width, height);
        Canvas recording = node.beginRecording(width, height);
        try {
            recording.scale(scale, scale);
            recording.translate(padding, padding);
            recording.concat(mapping);
            recording.drawRenderNode(source);
        } finally {
            node.endRecording();
        }
        return true;
    }

    void composite(View target, View preview, Canvas destination, float scale, int padding,
            Path clip, RenderEffect effect) {
        node.setRenderEffect(effect);
        int save = destination.save();
        try {
            if (clip != null) destination.clipPath(clip);
            if (preview != null) {
                transform.reset();
                preview.transformMatrixToGlobal(transform);
                transform.postConcat(inverse);
                previewClip.reset();
                previewClip.addRect(0, 0, preview.getWidth(), preview.getHeight(), Path.Direction.CW);
                previewClip.transform(transform);
                destination.clipPath(previewClip);
            }
            destination.translate(-padding, -padding);
            destination.scale(1f / scale, 1f / scale);
            destination.drawRenderNode(node);
            ready = true;
        } finally {
            destination.restoreToCount(save);
        }
    }

    void release() {
        node.discardDisplayList();
        ready = false;
    }
}
