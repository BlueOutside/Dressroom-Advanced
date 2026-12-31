package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RenderNode;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.function.Supplier;

/** A wallpaper-only strip at the native pill's position, not at the panel's screen position. */
final class EditorNowBarPreview extends FrameLayout implements ViewTreeObserver.OnPreDrawListener {
    private final Supplier<View> scene;
    private final View paper;
    private final Pill pill;
    private final TextView message;
    private final Matrix mapping = new Matrix(), previousMapping = new Matrix();
    private WeakReference<ViewTreeObserver> observer = new WeakReference<>(null);
    private WeakReference<View> wallpaper = new WeakReference<>(null);
    private Bundle source, settings;
    private boolean ready, dirty = true, blurred;
    private int generation;
    private final Matrix inverseFrame = new Matrix();
    private final android.graphics.Rect visibleArea = new android.graphics.Rect();
    private boolean showingUnavailable;
    private long retryDrawAt;

    EditorNowBarPreview(android.content.Context context, Supplier<View> scene, Bundle settings) {
        super(context);
        this.scene = scene; this.settings = new Bundle(settings);
        setClipToOutline(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
            }
        });
        paper = new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                View image = wallpaper.get();
                if (!ready || image == null || !canvas.isHardwareAccelerated()) return;
                try {
                    RenderNode node = EditorLiveBlur.displayList(image);
                    if (node == null || !node.hasDisplayList()) return;
                    int saved = canvas.save();
                    try { canvas.concat(mapping); canvas.drawRenderNode(node); }
                    finally { canvas.restoreToCount(saved); }
                } catch (ReflectiveOperationException | RuntimeException unavailable) { drawFailed(); }
            }
        };
        addView(paper, new LayoutParams(-1, -1));
        pill = new Pill(context, this);
        pill.setText(ModuleStrings.get(context, R.string.common_now_bar));
        pill.setTextSize(15); pill.setGravity(Gravity.CENTER);
        pill.setTextColor(Color.WHITE); pill.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.setVisibility(INVISIBLE); addView(pill, new LayoutParams(0, 0));
        message = new TextView(context);
        message.setText(ModuleStrings.get(context, R.string.extras_blur_now_bar_preview_wait));
        message.setGravity(Gravity.CENTER); message.setTextSize(13);
        message.setPadding(dp(16), dp(12), dp(16), dp(12));
        addView(message, new LayoutParams(-1, -1));
        setContentDescription(ModuleStrings.get(context, R.string.extras_blur_now_bar_preview));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, dp(96));
        layout.setMarginStart(dp(24)); layout.setMarginEnd(dp(24));
        layout.topMargin = dp(8); layout.bottomMargin = dp(12); setLayoutParams(layout);
    }

    private int dp(int value) { return PanelRows.dp(getContext(), value); }

    static void refresh(View view, Bundle settings) {
        if (view instanceof EditorNowBarPreview preview) {
            preview.settings = new Bundle(settings); preview.dirty = true; preview.invalidate();
        } else if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) refresh(group.getChildAt(i), settings);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        View scope = scene.get();
        ViewTreeObserver tree = scope == null ? getViewTreeObserver() : scope.getViewTreeObserver();
        observer = new WeakReference<>(tree); tree.addOnPreDrawListener(this);
        source = null;
        retryDrawAt = 0;
        showingUnavailable = false;
        pill.setVisibility(INVISIBLE);
        message.setVisibility(VISIBLE);
        message.setText(ModuleStrings.get(getContext(), R.string.extras_blur_now_bar_preview_wait));
        int token = ++generation;
        Bundle screen = new Bundle(); ScreenIdentity.stamp(screen);
        LayoutOrientation.stamp(getContext(), screen);
        WeakReference<EditorNowBarPreview> weak = new WeakReference<>(this);
        android.content.Context context = getContext().getApplicationContext();
        NowBarBlurPreviewState.WORKER.execute(() -> {
            Bundle value = null;
            try { value = context.getContentResolver().call(SettingsProvider.URI, NowBarBlurPreviewState.READ, null, screen); }
            catch (RuntimeException unavailable) { /* The empty state stays readable. */ }
            Bundle result = value;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                EditorNowBarPreview preview = weak.get();
                if (preview == null || !preview.isAttachedToWindow() || preview.generation != token) return;
                preview.source = NowBarBlurPreviewState.valid(result) ? result : null;
                preview.dirty = true; preview.invalidate();
            });
        });
    }

    @Override protected void onDetachedFromWindow() {
        generation++;
        ViewTreeObserver tree = observer.get();
        if (tree != null && tree.isAlive()) tree.removeOnPreDrawListener(this);
        observer.clear(); wallpaper.clear(); clearBlur(); ready = false;
        super.onDetachedFromWindow();
    }

    @Override public boolean onPreDraw() {
        if (source == null || getWidth() <= 0) return true;
        if (!isShown() || getWindowVisibility() != VISIBLE || !getLocalVisibleRect(visibleArea)) {
            clearBlur();
            dirty = true;
            return true;
        }
        if (android.os.SystemClock.uptimeMillis() < retryDrawAt) return true;
        View scope = scene.get();
        View image = wallpaper.get();
        if (image == null || !image.isAttachedToWindow() || !image.isShown()
                || scope == null || image.getRootView() != scope.getRootView())
            image = EditorWallpaperSource.findCanvasBlurTarget(scope);
        View frame = frame(image);
        if (image == null || frame == null || !(image.getParent() instanceof View parent)
                || !EditorLiveBlur.available() || !EditorBlurCapture.available()
                || !BlurAppearance.liveWindowBlurAllowed(getContext())) {
            unavailable(); return true;
        }
        // A portrait observation cannot be reused for a different display aspect ratio.
        float aspect = source.getInt("width") / (float) source.getInt("height");
        if (Math.abs(frame.getWidth() / (float) Math.max(1, frame.getHeight()) - aspect) > .08f) {
            unavailable(); return true;
        }
        if (!map(mapping, inverseFrame, parent, frame, getWidth(), getHeight(),
                (source.getFloat("top") + source.getFloat("bottom")) / 2)) return true;
        boolean changed = dirty || !ready || image != wallpaper.get() || !mapping.equals(previousMapping);
        boolean redraw = changed || image.isDirty() || parent.isDirty()
                || image instanceof android.view.TextureView;
        if (image != wallpaper.get()) wallpaper = new WeakReference<>(image);
        previousMapping.set(mapping);
        ready = true;
        int left = Math.round(source.getFloat("left") * getWidth());
        int width = Math.round((source.getFloat("right") - source.getFloat("left")) * getWidth());
        float scale = getWidth() / (float) source.getInt("width");
        int height = Math.round((source.getFloat("bottom") - source.getFloat("top")) * source.getInt("height") * scale);
        height = Math.max(1, Math.min(getHeight() - dp(16), height));
        LayoutParams layout = (LayoutParams) pill.getLayoutParams();
        int top = (getHeight() - height) / 2;
        if (layout.width != width || layout.height != height || layout.leftMargin != left || layout.topMargin != top) {
            layout.width = width; layout.height = height; layout.leftMargin = left; layout.topMargin = top;
            pill.setLayoutParams(layout); changed = true;
        }
        if (changed || !blurred) {
            try {
                Object info = BlurAppearance.nowBarPreviewInfo(source, settings, height / 2f, scale);
                if (info == null) { drawFailed(); return true; }
                pill.tint.setColor(BlurAppearance.nowBarPreviewTint(info));
                BlurAppearance.submitNowBarPreview(pill, BlurAppearance.nowBarPreviewCanvas(info));
                blurred = true;
                int tint = settings.getBoolean("nowBarBlurCustom") ? settings.getInt("nowBarBlurTint") : 0;
                pill.setTextColor(tint == 2 ? Color.BLACK : Color.WHITE);
                dirty = false;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                drawFailed();
                return true;
            }
        }
        message.setVisibility(GONE);
        pill.setVisibility(VISIBLE);
        if (redraw) { paper.invalidate(); pill.invalidate(); }
        return true;
    }

    static boolean map(Matrix result, View wallpaperParent, View frame, int width, int height, float centerY) {
        return map(result, new Matrix(), wallpaperParent, frame, width, height, centerY);
    }

    private static boolean map(Matrix result, Matrix inverse, View wallpaperParent, View frame,
            int width, int height, float centerY) {
        if (frame.getWidth() <= 0 || frame.getHeight() <= 0 || width <= 0) return false;
        inverse.reset();
        frame.transformMatrixToGlobal(inverse);
        if (!inverse.invert(inverse)) return false;
        result.reset(); wallpaperParent.transformMatrixToGlobal(result); result.postConcat(inverse);
        float scale = width / (float) frame.getWidth();
        result.postScale(scale, scale);
        result.postTranslate(0, height / 2f - centerY * frame.getHeight() * scale);
        return true;
    }

    private static View frame(View image) {
        for (View current = image; current != null;
                current = current.getParent() instanceof View parent ? parent : null) {
            try {
                if (current.getId() != NO_ID && "preview_single_view_root".equals(
                        current.getResources().getResourceEntryName(current.getId()))) return current;
            } catch (android.content.res.Resources.NotFoundException ignored) {}
        }
        return null;
    }

    private void drawFailed() {
        // Avoid alternating the pill and the fallback on every failed render.
        retryDrawAt = android.os.SystemClock.uptimeMillis() + 1000;
        unavailable();
        postInvalidateDelayed(1000);
    }

    private void unavailable() {
        if (ready) paper.invalidate();
        ready = false; clearBlur(); pill.setVisibility(INVISIBLE); message.setVisibility(VISIBLE);
        if (!showingUnavailable) {
            showingUnavailable = true;
            message.setText(ModuleStrings.get(getContext(), R.string.extras_blur_now_bar_preview_unavailable));
        }
    }

    private void clearBlur() {
        if (!blurred) return;
        try { BlurAppearance.submitNowBarPreview(pill, null); }
        catch (ReflectiveOperationException | RuntimeException ignored) {}
        blurred = false;
    }

    static final class Pill extends TextView {
        final EditorNowBarPreview preview;
        final EditorLiveBlur blur = new EditorLiveBlur();
        final Matrix mapping = new Matrix();
        final Path clip = new Path();
        final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Pill(android.content.Context context, EditorNowBarPreview preview) {
            super(context); this.preview = preview;
        }
        void drawWallpaperBlur(Canvas canvas) {
            View image = preview.wallpaper.get();
            if (!preview.ready || image == null) return;
            mapping.set(preview.mapping); mapping.postTranslate(-getLeft(), -getTop());
            clip.reset(); clip.addRoundRect(0, 0, getWidth(), getHeight(), getHeight() / 2f,
                    getHeight() / 2f, Path.Direction.CW);
            int saved = canvas.save();
            try {
                canvas.clipPath(clip);
                blur.drawMapped(this, image, canvas, mapping);
            } catch (ReflectiveOperationException | RuntimeException unavailable) { preview.drawFailed(); }
            finally { canvas.restoreToCount(saved); }
        }
        @Override protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(0, 0, getWidth(), getHeight(), getHeight() / 2f, getHeight() / 2f, tint);
            super.onDraw(canvas);
        }
        @Override protected void onDetachedFromWindow() { blur.release(); super.onDetachedFromWindow(); }
    }
}
