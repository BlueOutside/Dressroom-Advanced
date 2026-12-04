package dev.denver.dressroomadvanced;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.Random;
import java.util.function.IntConsumer;

/** Adapted from My Devices' radial particles, glowing owner orb and connection reveal.
 * Preallocated paints/shaders and real child buttons keep the scene cheap and accessible. */
final class CreditsGalaxyView extends FrameLayout {
    private final java.util.List<CreditsCatalog.Entry> entries;
    private final android.view.ScaleGestureDetector scaleDetector;
    private final CreditsGraph graph;
    private final android.graphics.Path connection = new android.graphics.Path();
    private int touchedNode = -1;
    private float dragOffsetX, dragOffsetY;
    private android.view.VelocityTracker velocity;
    private CreditsSemBlur semBlur;
    private final View[] blurHosts;
    private android.graphics.Bitmap wallpaper;
    private final android.graphics.Bitmap[] crops;
    private final Canvas[] cropCanvases;
    private final float[] cropX, cropY, cropSize;
    private final android.graphics.Matrix cropMatrix = new android.graphics.Matrix();
    private final Paint cropPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private long lastCropFrame;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final View[] nodes;
    private final CreditsNodeDrawable[] orbs;
    private final String[] labels;
    private final float[] starAngle = new float[100], starLife = new float[100], starSize = new float[100];
    private final float[] starOffsetX = new float[100], starOffsetY = new float[100];
    private final float[] starVelocityX = new float[100], starVelocityY = new float[100];
    private final float[] xs, ys;
    private final IntConsumer listener;
    private Shader halo;
    private float elapsed, downX, downY, lastX, lastY;
    private float zoom = 1, panX, panY, anchorX, anchorY;
    private ValueAnimator cameraAnimator;
    private long previousFrame;
    private boolean running, dragging, animations;
    private int selected;
    private float sceneLeft, sceneTop, sceneRight, sceneBottom;

    void setSceneBounds(float l, float t, float r, float b) {
        sceneLeft = l; sceneTop = t; sceneRight = r; sceneBottom = b;
        placeNodes(); invalidate();
    }

    CreditsGalaxyView(Context context, java.util.List<CreditsCatalog.Entry> entries, IntConsumer listener) {
        super(context);
        this.listener = listener;
        this.entries = entries;
        graph = new CreditsGraph(entries.size());
        nodes = new View[entries.size()];
        blurHosts = new View[entries.size()];
        crops = new android.graphics.Bitmap[entries.size()];
        cropCanvases = new Canvas[entries.size()];
        cropX = new float[entries.size()]; cropY = new float[entries.size()]; cropSize = new float[entries.size()];
        orbs = new CreditsNodeDrawable[entries.size()];
        labels = new String[entries.size()];
        xs = new float[entries.size()]; ys = new float[entries.size()];
        scaleDetector = new android.view.ScaleGestureDetector(context,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScaleBegin(android.view.ScaleGestureDetector detector) {
                        dragging = true;
                        return true;
                    }
                    @Override public boolean onScale(android.view.ScaleGestureDetector detector) {
                        zoomAt(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                        return true;
                    }
                });
        setWillNotDraw(false);
        setClipChildren(false);
        Random random = new Random(17);
        for (int i = 0; i < starAngle.length; i++) {
            starAngle[i] = i * (float) (Math.PI * 2 / starAngle.length);
            starLife[i] = random.nextFloat();
            starSize[i] = 0.3f + random.nextFloat() * 1.7f;
        }
        int maximum = entries.stream().mapToInt(CreditsCatalog.Entry::commits).max().orElse(1);
        for (int i = 0; i < nodes.length; i++) {
            final int index = i;
            TextView text = new TextView(context);
            text.setText(entries.get(i).initials());
            text.setTextSize(i == 0 ? 32 : 24);
            text.setTextColor(Color.WHITE);
            text.setGravity(android.view.Gravity.CENTER);
            orbs[i] = new CreditsNodeDrawable(i);
            FrameLayout node = new FrameLayout(context);
            blurHosts[i] = new View(context);
            blurHosts[i].setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            blurHosts[i].setClipToOutline(true);
            node.addView(blurHosts[i], new LayoutParams(-1, -1));
            View light = new View(context);
            light.setBackground(orbs[i]);
            light.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            node.addView(light, new LayoutParams(-1, -1));
            text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            node.addView(text, new LayoutParams(-1, -1));
            nodes[i] = node;
            labels[i] = entries.get(i).name();
            nodes[i].setContentDescription(labels[i]);
            nodes[i].setFocusable(true);
            nodes[i].setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                listener.accept(index);
            });
            nodes[i].setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host,
                        android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(android.widget.Button.class.getName());
                }
            });
            int diameter = dp(i == 0 ? 128 : CreditsCatalog.diameter(entries.get(i).commits(), maximum));
            addView(nodes[i], new LayoutParams(diameter, diameter));
            graph.radius[i] = diameter / 2f;
        }
        select(0);
    }

    private boolean readMotionPreference() {
        return ValueAnimator.areAnimatorsEnabled()
                && Settings.Global.getInt(getContext().getContentResolver(), "remove_animations", 0) == 0;
    }
    boolean motionEnabled() { return animations; }
    void setRunning(boolean value) {
        animations = readMotionPreference();
        if (!value) {
            if (cameraAnimator != null) cameraAnimator.cancel();
            graph.release();
        }
        running = value; previousFrame = 0; if (value) invalidate();
    }
    void select(int index) {
        selected = index;
        for (int i = 0; i < nodes.length; i++) {
            orbs[i].selected(i == index);
            nodes[i].setSelected(i == index);
        }
        invalidate();
    }
    void setSemBlur(CreditsSemBlur blur) {
        for (int i = 0; i < nodes.length; i++) {
            if (semBlur != null) semBlur.clear(blurHosts[i]);
            orbs[i].glass(false);
            cropSize[i] = 0;
        }
        semBlur = blur;
        lastCropFrame = 0;
        invalidate();
    }
    void setWallpaper(android.graphics.Bitmap bitmap) {
        wallpaper = bitmap;
        java.util.Arrays.fill(cropSize, 0);
        lastCropFrame = 0;
        invalidate();
    }
    private void refreshBubbleBlur(long now) {
        if (semBlur == null || wallpaper == null || now - lastCropFrame < 16 || getWidth() == 0) return;
        lastCropFrame = now;
        float wallpaperScale = Math.max(getWidth() / (float) wallpaper.getWidth(),
                getHeight() / (float) wallpaper.getHeight());
        float offsetX = (getWidth() - wallpaper.getWidth() * wallpaperScale) / 2;
        float offsetY = (getHeight() - wallpaper.getHeight() * wallpaperScale) / 2;
        for (int i = 0; i < nodes.length; i++) {
            float size = nodes[i].getMeasuredWidth() * zoom;
            float left = xs[i] - size / 2, top = ys[i] - size / 2;
            if (size <= 0 || (Math.abs(left - cropX[i]) < 2 && Math.abs(top - cropY[i]) < 2
                    && Math.abs(size - cropSize[i]) < 1)) continue;
            if (crops[i] == null) {
                crops[i] = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888);
                cropCanvases[i] = new Canvas(crops[i]);
            }
            cropCanvases[i].drawColor(Color.BLACK, android.graphics.PorterDuff.Mode.SRC);
            float scale = 96 / size;
            cropMatrix.setScale(wallpaperScale * scale, wallpaperScale * scale);
            cropMatrix.postTranslate((offsetX - left) * scale, (offsetY - top) * scale);
            cropCanvases[i].drawBitmap(wallpaper, cropMatrix, cropPaint);
            orbs[i].glass(semBlur.applyCaptured(blurHosts[i], crops[i], dp(28), false));
            cropX[i] = left; cropY[i] = top; cropSize[i] = size;
        }
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        halo = new RadialGradient(0, 0, 1, new int[] {0x706095ff, 0x006095ff}, null, Shader.TileMode.CLAMP);
        placeNodes();
    }
    private void placeNodes() {
        if (getWidth() == 0 || getHeight() == 0) return;
        float width = sceneRight > sceneLeft ? sceneRight - sceneLeft : getWidth();
        float height = sceneBottom > sceneTop ? sceneBottom - sceneTop : getHeight();
        float cx = sceneLeft + width * .5f, cy = sceneTop + height * .5f;
        anchorX = cx; anchorY = cy;
        float rx = Math.min(width * .36f, dp(155));
        float ry = Math.min(Math.max(0, height / 2 - dp(62)), rx);
        graph.layout(rx, ry, panX, panY, false);
        if (!animations) graph.snap();
        updateNodes();
    }
    private void updateNodes() {
        for (int i = 0; i < nodes.length; i++) {
            xs[i] = anchorX + graph.x[i] * zoom;
            ys[i] = anchorY + graph.y[i] * zoom;
            nodes[i].setScaleX(zoom); nodes[i].setScaleY(zoom);
            nodes[i].setTranslationX(xs[i] - nodes[i].getMeasuredWidth() / 2f);
            nodes[i].setTranslationY(ys[i] - nodes[i].getMeasuredHeight() / 2f);
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        for (View node : nodes) node.layout(0, 0, node.getMeasuredWidth(), node.getMeasuredHeight());
        placeNodes();
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (halo == null) return;
        boolean animate = running && motionEnabled();
        long now = android.os.SystemClock.uptimeMillis();
        float dt = previousFrame == 0 ? 1f / 60 : Math.min(48, now - previousFrame) / 1000f;
        if (animate) {
            elapsed += dt;
            graph.step(dt);
        } else graph.snap();
        updateNodes();
        refreshBubbleBlur(now);
        previousFrame = animate ? now : 0;
        paint.setAlpha(255);
        paint.setShader(null);
        paint.setColor(Color.WHITE);
        float cx = xs[0], cy = ys[0];
        for (int i = 0; i < starAngle.length; i++) {
            float phase = (starLife[i] + elapsed / (10 - starSize[i] * 2)) % 1;
            double angle = starAngle[i] + elapsed * .013;
            float radius = .22f + (1 - phase) * .55f;
            // Each star has its own inertial center. Near particles follow more closely;
            // distant particles drift, instead of translating a rigid starfield rectangle.
            float influence = .3f + .65f * phase;
            float targetX = (cx - anchorX) * influence;
            float targetY = (cy - anchorY) * influence;
            if (animate) {
                float frequency = 4 + starSize[i];
                int steps = Math.max(1, (int) Math.ceil(dt * 120));
                float step = dt / steps;
                for (int j = 0; j < steps; j++) {
                    starVelocityX[i] += ((targetX - starOffsetX[i]) * frequency * frequency
                            - 2 * frequency * starVelocityX[i]) * step;
                    starVelocityY[i] += ((targetY - starOffsetY[i]) * frequency * frequency
                            - 2 * frequency * starVelocityY[i]) * step;
                    starOffsetX[i] += starVelocityX[i] * step;
                    starOffsetY[i] += starVelocityY[i] * step;
                }
            } else {
                starOffsetX[i] = targetX; starOffsetY[i] = targetY;
                starVelocityX[i] = starVelocityY[i] = 0;
            }
            paint.setAlpha((int) (200 * Math.min(1, Math.min(phase, 1 - phase) * 8)));
            canvas.drawCircle(anchorX + starOffsetX[i] + (float) Math.cos(angle) * getWidth() * radius,
                    anchorY + starOffsetY[i] + (float) Math.sin(angle) * getHeight() * radius, dp(starSize[i]), paint);
        }
        paint.setAlpha(255);
        float reveal = animate ? Math.min(1, elapsed / .333f) : 1;
        paint.setStrokeWidth(dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 1; i < nodes.length; i++) {
            paint.setColor(i == selected ? 0xbbe8e8ee : 0x80e8e8ee);
            float dx = xs[i] - cx, dy = ys[i] - cy;
            float distance = (float) Math.hypot(dx, dy);
            float startRadius = nodes[0].getMeasuredWidth() * zoom / 2f;
            float gap = distance - startRadius - nodes[i].getMeasuredWidth() * zoom / 2f;
            if (distance > 0 && gap > 0) {
                float sx = cx + dx / distance * startRadius;
                float sy = cy + dy / distance * startRadius;
                float ex = sx + dx / distance * gap * reveal;
                float ey = sy + dy / distance * gap * reveal;
                float transverse = (graph.x[i] - graph.homeX[i]) * (-dy / distance)
                        + (graph.y[i] - graph.homeY[i]) * (dx / distance);
                float bend = Math.max(-gap * .3f, Math.min(gap * .3f, transverse * zoom * .35f));
                connection.rewind();
                connection.moveTo(sx, sy);
                connection.quadTo((sx + ex) / 2 - dy / distance * bend,
                        (sy + ey) / 2 + dx / distance * bend, ex, ey);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawPath(connection, paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }
        paint.setColor(Color.WHITE);
        paint.setShader(halo);
        for (int i = 0; i < nodes.length; i++) {
            if (i != 0 && i != selected) continue;
            if (orbs[i].usesGlass()) continue;
            canvas.save();
            canvas.translate(xs[i], ys[i]);
            float size = nodes[i].getMeasuredWidth() * zoom * .75f;
            canvas.scale(size, size);
            canvas.drawCircle(0, 0, 1, paint);
            canvas.restore();
        }
        paint.setShader(null);
        paint.setColor(Color.WHITE);
        paint.setTextSize(dp(12) * zoom);
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < nodes.length; i++) {
            orbs[i].frame(elapsed);
            canvas.drawText(labels[i], xs[i], ys[i] + nodes[i].getMeasuredHeight() * zoom / 2f + dp(22) * zoom, paint);
            if (animate && (i == 0 || i == selected)) nodes[i].invalidate();
        }
        if (animate && isShown() && hasWindowFocus()) postInvalidateOnAnimation();
    }
    float[] viewport() { return new float[] {zoom, panX, panY}; }
    void restoreViewport(float[] state) {
        if (state == null || state.length != 3) return;
        for (float value : state) if (!Float.isFinite(value)) return;
        zoom = Math.max(.5f, Math.min(3, state[0]));
        panX = state[1]; panY = state[2];
        placeNodes(); invalidate();
    }
    void resetView() {
        graph.release();
        animateCamera(1, 0, 0, true);
    }
    void zoomBy(float factor) { animateCamera(Math.max(.5f, Math.min(3, zoom * factor)), panX, panY, false); }
    private void animateCamera(float targetZoom, float targetX, float targetY, boolean reset) {
        if (cameraAnimator != null) cameraAnimator.cancel();
        if (!animations) {
            graph.translate(targetX - panX, targetY - panY);
            zoom = targetZoom; panX = targetX; panY = targetY;
            if (reset) placeNodes(); else updateNodes();
            invalidate();
            return;
        }
        final float startZoom = zoom, startX = panX, startY = panY;
        cameraAnimator = ValueAnimator.ofFloat(0, 1);
        cameraAnimator.setDuration(reset ? 420 : 260);
        cameraAnimator.setInterpolator(new android.view.animation.PathInterpolator(.22f, 1, .36f, 1));
        cameraAnimator.addUpdateListener(value -> {
            float fraction = (float) value.getAnimatedValue();
            float nextX = startX + (targetX - startX) * fraction;
            float nextY = startY + (targetY - startY) * fraction;
            graph.translate(nextX - panX, nextY - panY);
            zoom = startZoom + (targetZoom - startZoom) * fraction;
            panX = nextX; panY = nextY;
            if (reset) placeNodes(); else updateNodes();
            invalidate();
        });
        cameraAnimator.start();
    }
    private void zoomAt(float factor, float focusX, float focusY) {
        float next = Math.max(.5f, Math.min(3, zoom * factor));
        float dx = (focusX - anchorX) * (1 / next - 1 / zoom);
        float dy = (focusY - anchorY) * (1 / next - 1 / zoom);
        graph.translate(dx, dy);
        panX += dx; panY += dy;
        zoom = next;
        updateNodes(); invalidate();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (cameraAnimator != null) cameraAnimator.cancel();
            if (velocity != null) velocity.recycle();
            velocity = android.view.VelocityTracker.obtain();
        }
        if (velocity != null) velocity.addMovement(event);
        scaleDetector.onTouchEvent(event);
        boolean handled = super.dispatchTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            if (velocity != null) { velocity.recycle(); velocity = null; }
        }
        return handled;
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = lastX = event.getX(); downY = lastY = event.getY(); dragging = false;
            touchedNode = hitNode(downX, downY);
            if (touchedNode >= 0) {
                dragOffsetX = graph.x[touchedNode] - (downX - anchorX) / zoom;
                dragOffsetY = graph.y[touchedNode] - (downY - anchorY) / zoom;
            }
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            dragging |= Math.hypot(event.getX() - downX, event.getY() - downY)
                    > ViewConfiguration.get(getContext()).getScaledTouchSlop();
        } else if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            graph.release(); touchedNode = -1; dragging = true;
        }
        return dragging || scaleDetector.isInProgress();
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = lastX = event.getX(); downY = lastY = event.getY();
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                if (touchedNode >= 0) {
                    graph.dragTo(touchedNode, (event.getX() - anchorX) / zoom + dragOffsetX,
                            (event.getY() - anchorY) / zoom + dragOffsetY);
                    updateNodes();
                } else {
                    float nextX = Math.max(-getWidth(), Math.min(getWidth(), panX + (event.getX() - lastX) / zoom));
                    float nextY = Math.max(-getHeight(), Math.min(getHeight(), panY + (event.getY() - lastY) / zoom));
                    graph.pan(nextX - panX, nextY - panY);
                    panX = nextX; panY = nextY;
                    updateNodes();
                }
                invalidate();
            }
            lastX = event.getX(); lastY = event.getY();
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            int remaining = event.getActionIndex() == 0 ? 1 : 0;
            lastX = event.getX(remaining); lastY = event.getY(remaining);
        } else if (action == MotionEvent.ACTION_UP) {
            if (!dragging) performClick();
            if (dragging && touchedNode >= 0 && velocity != null && animations) {
                velocity.computeCurrentVelocity(1000);
                graph.fling(touchedNode, velocity.getXVelocity() / zoom, velocity.getYVelocity() / zoom);
            }
            graph.release(); touchedNode = -1; dragging = false; invalidate();
        } else if (action == MotionEvent.ACTION_CANCEL) {
            graph.release(); touchedNode = -1; dragging = false; invalidate();
        }
        return true;
    }
    private int hitNode(float px, float py) {
        for (int i = nodes.length - 1; i >= 0; i--) {
            if (Math.hypot(px - xs[i], py - ys[i]) <= nodes[i].getMeasuredWidth() * zoom / 2) return i;
        }
        return -1;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus); previousFrame = 0; if (focus) invalidate();
    }
    @Override protected void onDetachedFromWindow() {
        running = false; previousFrame = 0;
        if (cameraAnimator != null) cameraAnimator.cancel();
        if (velocity != null) { velocity.recycle(); velocity = null; }
        if (semBlur != null) for (View host : blurHosts) semBlur.clear(host);
        super.onDetachedFromWindow();
    }
}
