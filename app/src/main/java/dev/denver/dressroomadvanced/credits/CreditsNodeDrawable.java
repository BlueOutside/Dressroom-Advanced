package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Native Canvas rendering of the My Devices dark orb and blue/purple inner light.
 * Colors follow Inner_Circle_Gradient; the light completes two turns per ten-second loop. */
final class CreditsNodeDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final Shader blue = new RadialGradient(.75f, .8f, 1.3f,
            new int[] {0xff387aff, 0x80387aff, 0x00387aff},
            new float[] {0, .35f, 1}, Shader.TileMode.CLAMP);
    private final Shader violet = new RadialGradient(.7f, -.55f, .95f,
            new int[] {0xaa8a66ff, 0x008a66ff}, null, Shader.TileMode.CLAMP);
    private final int kind;
    private float time;
    private boolean selected;
    private boolean glass;
    private int alpha = 255;

    CreditsNodeDrawable(int kind) {
        this.kind = kind;

    }
    void frame(float seconds) {
        if (time != seconds && (kind == 0 || selected)) { time = seconds; invalidateSelf(); }
    }
    void selected(boolean value) { selected = value; invalidateSelf(); }
    void glass(boolean value) { glass = value; invalidateSelf(); }
    boolean usesGlass() { return glass; }
    @Override protected void onBoundsChange(Rect bounds) {
        clip.reset();
        clip.addCircle(0, 0, 1, Path.Direction.CW);
    }
    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        canvas.save();
        if (alpha != 255) canvas.saveLayerAlpha(b.left, b.top, b.right, b.bottom, alpha);
        canvas.translate(b.exactCenterX(), b.exactCenterY());
        canvas.scale(b.width() / 2f, b.height() / 2f);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setColor(glass ? Color.TRANSPARENT
                : kind == 0 ? 0xff010102 : 0xcc252528);
        canvas.drawCircle(0, 0, 1, paint);
        if (!glass && (kind == 0 || selected)) {
            canvas.save();
            canvas.clipPath(clip);
            canvas.rotate(time * 72);
            paint.setColor(Color.WHITE);
            paint.setShader(blue); canvas.drawCircle(0, 0, 1, paint);
            paint.setShader(violet); canvas.drawCircle(0, 0, 1, paint);
            paint.setShader(null);
            canvas.restore();
        }
        paint.setColor(0x0fccccce);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.012f);
        canvas.drawCircle(0, 0, .994f, paint);
        if (alpha != 255) canvas.restore();
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
    }
    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @SuppressWarnings("deprecation")
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
