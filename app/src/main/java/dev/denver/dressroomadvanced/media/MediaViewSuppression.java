package dev.denver.dressroomadvanced;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.ref.WeakReference;

/** Saves native pixels and background ownership while fullscreen artwork replaces them. */
final class MediaViewSuppression {
    final View view;
    final WeakReference<ViewGroup> root;
    final float alpha;
    final int imageAlpha;
    final Drawable foreground;
    final int foregroundAlpha;
    EmptyBackground empty;
    boolean hidePixels, hideView, clearBackground, muteBlurHost;

    MediaViewSuppression(View v, ViewGroup owner) {
        view = v;
        root = new WeakReference<>(owner);
        alpha = v.getAlpha();
        imageAlpha = v instanceof ImageView image ? image.getImageAlpha() : 255;
        foreground = v.getForeground();
        foregroundAlpha = foreground == null ? 255 : foreground.getAlpha();
    }

    void apply() {
        if (muteBlurHost) MediaBlurHost.holdForArtwork(view, root.get());
        if (hidePixels && view instanceof ImageView image && image.getImageAlpha() != 0)
            image.setImageAlpha(0);
        if (hideView) MediaBlurHost.hold(view);
        if (clearBackground
                && view.getBackground() != null
                && !(view.getBackground() instanceof EmptyBackground)) {
            empty = new EmptyBackground(view.getBackground());
            view.setBackground(empty);
        }
        if (hidePixels && foreground != null && foreground.getAlpha() != 0)
            foreground.setAlpha(0);
    }

    boolean drifted() {
        if (hidePixels && view instanceof ImageView image && image.getImageAlpha() != 0)
            return true;
        if (clearBackground
                && view.getBackground() != null
                && !(view.getBackground() instanceof EmptyBackground))
            return true;
        return hidePixels && foreground != null && foreground.getAlpha() != 0;
    }

    void restore() {
        if (muteBlurHost) MediaBlurHost.release(view);
        if (hidePixels && view instanceof ImageView image) image.setImageAlpha(imageAlpha);
        if (hideView) MediaBlurHost.release(view);
        if (empty != null && view.getBackground() == empty) view.setBackground(empty.original);
        if (hidePixels && foreground != null) foreground.setAlpha(foregroundAlpha);
    }

    /** Stops painting the background while preserving Samsung's alpha/filter updates. */
    static final class EmptyBackground extends Drawable {
        final Drawable original;

        EmptyBackground(Drawable original) {
            this.original = original;
        }

        @Override
        public void draw(Canvas canvas) {}

        @Override
        public void setAlpha(int alpha) {
            original.setAlpha(alpha);
        }

        @Override
        public int getAlpha() {
            return original.getAlpha();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            original.setColorFilter(filter);
        }

        @SuppressWarnings("deprecation") // Required abstract override on android.graphics.drawable.Drawable.
        @Override
        public int getOpacity() {
            return PixelFormat.TRANSPARENT;
        }
    }
}
