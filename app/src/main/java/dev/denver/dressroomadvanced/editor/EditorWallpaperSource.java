package dev.denver.dressroomadvanced;

import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

final class EditorWallpaperSource {
    private static final String CROP_CLASS =
            "com.samsung.android.app.dressroom.presentation.preview.widget.CropImageView";
    private static final String WEATHER_SURFACE_CLASS =
            "com.samsung.android.app.dressroom.editorcomponent.component.wallpaper.image.effects.weather.WeatherSurfaceView";
    private static final String EFFECT_PREFIX = "Effect_";
    private static final String PREVIEW_CONTAINER_TAG = "WallpaperPreviewContainer";
    private static final String PREVIEW_CONTAINER_ID = "wallpaper_preview_container";
    private static final Map<View, WeakReference<View>> weather = new WeakHashMap<>();

    static boolean isCropView(View view) {
        return view != null && CROP_CLASS.equals(view.getClass().getName());
    }

    static boolean isStillCrop(View view) {
        return isCropView(view) && !isEffectOverlay(view);
    }

    static boolean isWeatherSurface(View view) {
        return view != null && WEATHER_SURFACE_CLASS.equals(view.getClass().getName());
    }

    static boolean isLiveSurface(View view) {
        return view instanceof SurfaceView && !isWeatherSurface(view);
    }

    static boolean preferWindowBlurForPreview(boolean hasVisibleLiveSurface) {
        return hasVisibleLiveSurface;
    }

    static boolean isPreviewContainer(View view) {
        if (view == null) return false;
        if (PREVIEW_CONTAINER_TAG.equals(view.getTag())) return true;
        if (view.getId() == View.NO_ID) return false;
        try {
            return PREVIEW_CONTAINER_ID.equals(
                    view.getResources().getResourceEntryName(view.getId()));
        } catch (android.content.res.Resources.NotFoundException ignored) {
            return false;
        }
    }

    static View findPreviewContainer(View root) {
        if (root == null) return null;
        if (isPreviewContainer(root)) return root;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findPreviewContainer(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    static boolean hasVisibleLiveSurface(View root) {
        if (root == null) return false;
        View scope = isPreviewContainer(root) ? root : findPreviewContainer(root);
        return findLargestLiveSurface(scope != null ? scope : root) != null;
    }

    static View findWallpaperView(View root) {
        if (root == null) return null;
        View crop = findLargestStillCrop(root, true);
        if (crop != null) return crop;
        View container = isPreviewContainer(root) ? root : findPreviewContainer(root);
        View scope = container != null ? container : root;
        View texture = findLargestTextureView(scope);
        if (texture != null) return texture;
        View surface = findLargestLiveSurface(scope);
        if (surface != null) return surface;
        if (container != null) return findFallbackPreviewView(container);
        return null;
    }

    static View findCanvasBlurTarget(View root) {
        if (root == null) return null;
        View container = isPreviewContainer(root) ? root : findPreviewContainer(root);
        View scope = container != null ? container : root;
        if (preferWindowBlurForPreview(findLargestLiveSurface(scope) != null)) return null;
        View crop = findLargestStillCrop(scope, true);
        if (crop != null) return crop;
        View texture = findLargestTextureView(scope);
        if (texture != null) return texture;
        if (container != null) return findFallbackPreviewView(container);
        return null;
    }

    private static View findLargestStillCrop(View root, boolean visible) {
        if (root == null) return null;
        View largest =
                isStillCrop(root) && (!visible || available(root)) ? root : null;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findLargestStillCrop(group.getChildAt(i), visible);
                largest = pickLarger(largest, found);
            }
        }
        return largest;
    }

    private static View findLargestTextureView(View root) {
        if (root == null) return null;
        View largest =
                root instanceof TextureView && isVisibleMeasured(root) ? root : null;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                largest = pickLarger(largest, findLargestTextureView(group.getChildAt(i)));
            }
        }
        return largest;
    }

    private static View findLargestLiveSurface(View root) {
        if (root == null) return null;
        View largest =
                isLiveSurface(root) && isVisibleMeasured(root) ? root : null;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                largest = pickLarger(largest, findLargestLiveSurface(group.getChildAt(i)));
            }
        }
        return largest;
    }

    private static View findFallbackPreviewView(View container) {
        if (!isVisibleMeasured(container)) return null;
        View bestImage = findLargestPreviewImage(container);
        if (bestImage != null) return bestImage;
        View bestChild = null;
        if (container instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (!isVisibleMeasured(child)
                        || isEffectOverlay(child)
                        || child instanceof SurfaceView) {
                    continue;
                }
                bestChild = pickLarger(bestChild, child);
            }
        }
        return bestChild != null ? bestChild : container;
    }

    private static View findLargestPreviewImage(View root) {
        if (root == null) return null;
        View largest = null;
        if (root instanceof ImageView iv
                && isVisibleMeasured(iv)
                && !isEffectOverlay(iv)
                && iv.getDrawable() != null) {
            largest = iv;
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                largest = pickLarger(largest, findLargestPreviewImage(group.getChildAt(i)));
            }
        }
        return largest;
    }

    private static boolean isVisibleMeasured(View view) {
        return view != null
                && view.isAttachedToWindow()
                && view.isShown()
                && view.getWidth() > 0
                && view.getHeight() > 0;
    }

    private static View pickLarger(View first, View second) {
        if (second == null) return first;
        if (first == null) return second;
        return (long) second.getWidth() * second.getHeight()
                        > (long) first.getWidth() * first.getHeight()
                ? second
                : first;
    }

    static boolean isEffectOverlay(View view) {
        return view != null
                && view.getTag() instanceof CharSequence tag
                && tag.toString().startsWith(EFFECT_PREFIX);
    }

    static View primaryCropView(View view) {
        if (view == null) return null;
        if (isCropView(view) && !isEffectOverlay(view)) return view;
        if (isEffectOverlay(view) && view.getParent() instanceof android.view.ViewGroup parent) {
            View best = null;
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                if (!isCropView(child) || isEffectOverlay(child)) continue;
                if (best == null
                        || (long) child.getWidth() * child.getHeight()
                                > (long) best.getWidth() * best.getHeight()) {
                    best = child;
                }
            }
            return best;
        }
        return null;
    }

    static boolean hasVisibleEffectOverlay(View crop) {
        if (crop == null || !(crop.getParent() instanceof android.view.ViewGroup parent)) {
            return false;
        }
        if (!parent.isShown()) return false;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child != crop
                    && isEffectOverlay(child)
                    && child.isShown()
                    && (child.getWidth() > 0 || child.getHeight() > 0)) {
                return true;
            }
        }
        return false;
    }

    static void bind(View crop, View surface) {
        View primary = primaryCropView(crop);
        View target = primary != null ? primary : crop;
        if (target != null && surface != null) weather.put(target, new WeakReference<>(surface));
    }

    static boolean available(View crop) {
        if (crop == null) return false;
        if (crop.isShown()) return true;
        if (!crop.isAttachedToWindow()) return false;
        WeakReference<View> reference = weather.get(crop);
        View surface = reference == null ? null : reference.get();
        if (surface != null
                && surface.isShown()
                && crop.getWindowToken() == surface.getWindowToken()) {
            return true;
        }
        return hasVisibleEffectOverlay(crop);
    }

    static void reset() {
        weather.clear();
    }
}
