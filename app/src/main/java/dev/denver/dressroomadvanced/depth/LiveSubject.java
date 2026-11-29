package dev.denver.dressroomadvanced;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;

final class LiveSubject {
    interface CaptureCallback {
        void ready(Capture capture);

        void failed(Exception error);
    }

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static volatile Handler copyHandler;

    private static final ClassValue<java.lang.reflect.Method> innerGetter =
            new ClassValue<>() {
                @Override
                protected java.lang.reflect.Method computeValue(Class<?> type) {
                    for (Class<?> owner = type; owner != null; owner = owner.getSuperclass())
                        try {
                            var method = owner.getDeclaredMethod("getDrawableInner");
                            method.setAccessible(true);
                            return method;
                        } catch (NoSuchMethodException ignored) {
                        }
                    for (Class<?> owner = type; owner != null; owner = owner.getSuperclass())
                        try {
                            return OneUi80Depth.cropDrawable(owner);
                        } catch (NoSuchMethodException ignored) {
                        }
                    throw new IllegalArgumentException(
                            "Wallpaper drawable accessor unavailable: " + type.getName());
                }
            };

    private static Drawable inner(View view) throws Exception {
        return (Drawable) innerGetter.get(view.getClass()).invoke(view);
    }

    private static synchronized Handler copyHandler() {
        if (copyHandler == null) {
            HandlerThread thread = new HandlerThread("Dressroom-pixel-copy");
            thread.setDaemon(true);
            thread.start();
            copyHandler = new Handler(thread.getLooper());
        }
        return copyHandler;
    }

    final WeakReference<View> image;
    private final Drawable drawable;
    private final Object source;
    private final Matrix capturedToView;
    private final int capturedWidth, capturedHeight;
    private final boolean capturedFrame;
    final int width, height;
    final String fingerprint;
    byte[] png, baked;
    private Matrix lastGlobal;
    private android.view.ViewTreeObserver observer;
    private android.view.ViewTreeObserver.OnPreDrawListener listener;

    volatile String sourceKey = DepthEffects.currentSourceKey();
    private volatile Object acceptedStamp;

    boolean isCapturedFrame() {
        return capturedFrame;
    }

    void adoptSourceKey(String key) {
        if ((sourceKey == null || sourceKey.isEmpty()) && key != null && !key.isEmpty()) {
            sourceKey = key;
        }
    }

    static boolean isSameWallpaper(Object s1, Object s2) {
        if (java.util.Objects.equals(s1, s2)) return true;
        if (s1 instanceof Stamp stamp1 && s2 instanceof Stamp stamp2) {
            if (stamp1.original != null
                    && java.util.Objects.equals(stamp1.original, stamp2.original)) return true;
        }
        if (s1 instanceof CapturedStamp a && s2 instanceof CapturedStamp b) {
            return a.view == b.view
                    && a.width == b.width
                    && a.height == b.height
                    && (a.sourceKey.equals(b.sourceKey)
                            || a.sourceKey.isEmpty()
                            || b.sourceKey.isEmpty());
        }
        return false;
    }

    static boolean samePhotoGeometry(Object s1, Object s2) {
        if (s1 instanceof CapturedStamp a && s2 instanceof CapturedStamp b) {
            return a.width > 0
                    && a.height > 0
                    && b.width > 0
                    && b.height > 0
                    && !a.sourceKey.isEmpty()
                    && a.sourceKey.equals(b.sourceKey);
        }
        if (!(s1 instanceof Stamp a) || !(s2 instanceof Stamp b)) return false;
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return false;
        if (Math.max(a.width, a.height) < 128 || Math.max(b.width, b.height) < 128) return false;
        long lhs = (long) a.width * b.height;
        long rhs = (long) b.width * a.height;
        return Math.abs(lhs - rhs) * 20L <= Math.max(lhs, rhs);
    }

    private record Stamp(
            Drawable drawable,
            Bitmap bitmap,
            int generation,
            Object original,
            int width,
            int height) {}

    private record CapturedStamp(View view, int width, int height, String sourceKey) {}

    private LiveSubject(View image, Drawable drawable, int width, int height, String fingerprint)
            throws Exception {
        this.image = new WeakReference<>(image);
        this.drawable = drawable;
        this.width = width;
        this.height = height;
        this.fingerprint = fingerprint;
        this.capturedFrame = false;
        source = stamp(image);
        capturedWidth = image.getWidth();
        capturedHeight = image.getHeight();
        capturedToView =
                compose(
                        width,
                        height,
                        new RectF(drawable.getBounds()),
                        ((ImageView) image).getImageMatrix(),
                        new Matrix());
    }

    private LiveSubject(View view, int width, int height, String fingerprint) {
        this.image = new WeakReference<>(view);
        this.drawable = null;
        this.width = width;
        this.height = height;
        this.fingerprint = fingerprint;
        this.capturedFrame = true;
        this.source = capturedStamp(view);
        this.capturedWidth = view.getWidth();
        this.capturedHeight = view.getHeight();
        this.capturedToView =
                composeViewport(width, height, capturedWidth, capturedHeight, new Matrix());
    }

    private static CapturedStamp capturedStamp(View view) {
        return new CapturedStamp(
                view, view.getWidth(), view.getHeight(), DepthEffects.currentSourceKey());
    }

    static Object stamp(View image) throws Exception {
        if (!EditorWallpaperSource.isStillCrop(image)) {
            return capturedStamp(image);
        }
        Drawable inner = inner(image);
        Drawable plain = ((ImageView) image).getDrawable();
        Bitmap bitmap =
                plain instanceof BitmapDrawable b
                        ? b.getBitmap()
                        : (inner instanceof BitmapDrawable b ? b.getBitmap() : null);
        Object original = null;
        try {
            original = image.getClass().getMethod("getOriginalDrawable").invoke(image);
        } catch (NoSuchMethodException ignored) {
        }
        int width =
                bitmap != null
                        ? bitmap.getWidth()
                        : (inner != null ? inner.getIntrinsicWidth() : 0);
        int height =
                bitmap != null
                        ? bitmap.getHeight()
                        : (inner != null ? inner.getIntrinsicHeight() : 0);
        return new Stamp(
                inner,
                bitmap,
                bitmap == null ? 0 : bitmap.getGenerationId(),
                original,
                width,
                height);
    }

    static record Capture(LiveSubject subject, Bitmap bitmap) {}

    static record Detail(Bitmap bitmap, Matrix toSource) {}

    Matrix sourceToViewport(int width, int height) {
        if (Math.abs(((double) width * capturedHeight) / ((double) height * capturedWidth) - 1)
                > .01) return null;
        Matrix mapping = new Matrix(capturedToView);
        mapping.postScale((float) width / capturedWidth, (float) height / capturedHeight);
        return mapping;
    }

    Detail detail(Bitmap full) {
        int capW = Math.max(1, capturedWidth), capH = Math.max(1, capturedHeight);
        float ratio = Math.min(1f, Math.min(1440f / capW, 4096f / capH));
        int width = Math.max(1, Math.round(capW * ratio)),
                height = Math.max(1, Math.round(capH * ratio));
        Matrix scale = new Matrix();
        scale.setScale((float) width / capW, (float) height / capH);
        Matrix toDetail = new Matrix();
        toDetail.setConcat(scale, capturedToView);
        Matrix inverse = new Matrix();
        if (!toDetail.invert(inverse)) throw new IllegalStateException("Invalid detail crop");
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(bitmap)
                .drawBitmap(
                        full,
                        toDetail,
                        new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        return new Detail(bitmap, inverse);
    }

    static void captureAsync(View view, Object editorData, CaptureCallback callback) {
        if (EditorWallpaperSource.isStillCrop(view)) {
            try {
                callback.ready(capture(view));
            } catch (Exception error) {
                callback.failed(error);
            }
            return;
        }
        try {
            if (view == null || view.getWidth() <= 0 || view.getHeight() <= 0) {
                throw new IllegalStateException("Wallpaper preview has not been measured");
            }
            int[] size = capturedFrameSize(view.getWidth(), view.getHeight());
            int targetW = size[0];
            int targetH = size[1];
            String fp = fingerprint(view);
            LiveSubject subject = new LiveSubject(view, targetW, targetH, fp);
            if (view instanceof TextureView tv) {
                Bitmap frame = tv.isAvailable() ? tv.getBitmap(targetW, targetH) : null;
                if (frame != null && !isBlankBitmap(frame)) {
                    callback.ready(new Capture(subject, frame));
                    return;
                }
                if (frame != null && !frame.isRecycled()) frame.recycle();
                Bitmap fake = snapshotSiblingFakeImage(view, targetW, targetH);
                captureFallbackAsync(subject, editorData, fake, targetW, targetH, callback);
                return;
            }
            if (view instanceof SurfaceView sv) {
                Bitmap fake = snapshotSiblingFakeImage(view, targetW, targetH);
                SurfaceHolder holder = sv.getHolder();
                Surface surface = holder == null ? null : holder.getSurface();
                float sx = sv.getScaleX();
                float sy = sv.getScaleY();
                float pxRatio = sv.getPivotX() / Math.max(1f, sv.getWidth());
                float pyRatio = sv.getPivotY() / Math.max(1f, sv.getHeight());
                boolean aspectScaled =
                        Float.isFinite(sx) && Float.isFinite(sy) && (sx > 1.01f || sy > 1.01f);
                if (surface != null && surface.isValid()) {
                    Bitmap target = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
                    try {
                        PixelCopy.request(
                                sv,
                                target,
                                copyResult -> {
                                    if (copyResult == PixelCopy.SUCCESS && !isBlankBitmap(target)) {
                                        if (fake != null && !fake.isRecycled()) fake.recycle();
                                        Bitmap readyBitmap = target;
                                        if (aspectScaled) {
                                            Bitmap unscaled =
                                                    unscaleSurfaceCopy(
                                                            target, sx, sy, pxRatio, pyRatio);
                                            if (unscaled != null) {
                                                target.recycle();
                                                readyBitmap = unscaled;
                                            }
                                        }
                                        final Bitmap finalBitmap = readyBitmap;
                                        Main.HANDLER.post(
                                                () ->
                                                        callback.ready(
                                                                new Capture(subject, finalBitmap)));
                                    } else {
                                        target.recycle();
                                        Bitmap fallback =
                                                captureFallbackBitmap(
                                                        editorData, fake, targetW, targetH);
                                        if (fallback != null) {
                                            Main.HANDLER.post(
                                                    () ->
                                                            callback.ready(
                                                                    new Capture(
                                                                            subject, fallback)));
                                        } else {
                                            Main.HANDLER.post(
                                                    () ->
                                                            callback.failed(
                                                                    new IllegalStateException(
                                                                            "Wallpaper preview is"
                                                                                    + " not ready")));
                                        }
                                    }
                                },
                                copyHandler());
                        return;
                    } catch (RuntimeException copyError) {
                        target.recycle();
                    }
                }
                captureFallbackAsync(subject, editorData, fake, targetW, targetH, callback);
                return;
            }
            Bitmap rendered = renderView(view, targetW, targetH);
            if (rendered != null && !isBlankBitmap(rendered)) {
                callback.ready(new Capture(subject, rendered));
                return;
            }
            if (rendered != null && !rendered.isRecycled()) rendered.recycle();
            Bitmap fake = snapshotSiblingFakeImage(view, targetW, targetH);
            captureFallbackAsync(subject, editorData, fake, targetW, targetH, callback);
        } catch (Exception | OutOfMemoryError error) {
            callback.failed(
                    error instanceof Exception ex
                            ? ex
                            : new IllegalStateException("Could not capture wallpaper frame", error));
        }
    }

    static int[] capturedFrameSize(int viewWidth, int viewHeight) {
        int safeW = Math.max(1, viewWidth);
        int safeH = Math.max(1, viewHeight);
        double ratio =
                Math.min(
                        1d,
                        Math.min(
                                1440d / Math.max(safeW, safeH),
                                Math.sqrt(2_500_000d / ((double) safeW * safeH))));
        return new int[] {
            Math.max(1, (int) Math.round(safeW * ratio)),
            Math.max(1, (int) Math.round(safeH * ratio))
        };
    }

    private static void captureFallbackAsync(
            LiveSubject subject,
            Object editorData,
            Bitmap fakeCopy,
            int targetW,
            int targetH,
            CaptureCallback callback) {
        copyHandler()
                .post(
                        () -> {
                            Bitmap fallback =
                                    captureFallbackBitmap(editorData, fakeCopy, targetW, targetH);
                            if (fallback != null) {
                                Main.HANDLER.post(
                                        () -> callback.ready(new Capture(subject, fallback)));
                            } else {
                                Main.HANDLER.post(
                                        () ->
                                                callback.failed(
                                                        new IllegalStateException(
                                                                "Wallpaper preview is not ready")));
                            }
                        });
    }

    private static Bitmap captureFallbackBitmap(
            Object editorData, Bitmap fakeCopy, int targetW, int targetH) {
        try {
            if (editorData != null) {
                Bitmap videoFrame = extractVideoFrame(editorData, targetW, targetH);
                if (videoFrame != null) {
                    if (fakeCopy != null && !fakeCopy.isRecycled()) fakeCopy.recycle();
                    return videoFrame;
                }
                Bitmap thumb = extractLiveThumbnail(editorData, targetW, targetH);
                if (thumb != null) {
                    if (fakeCopy != null && !fakeCopy.isRecycled()) fakeCopy.recycle();
                    return thumb;
                }
            }
            if (fakeCopy != null && !fakeCopy.isRecycled() && !isBlankBitmap(fakeCopy)) {
                return fakeCopy;
            }
            if (fakeCopy != null && !fakeCopy.isRecycled()) fakeCopy.recycle();
            return null;
        } catch (RuntimeException | OutOfMemoryError error) {
            if (fakeCopy != null && !fakeCopy.isRecycled()) fakeCopy.recycle();
            return null;
        }
    }

    private static Bitmap extractVideoFrame(Object editorData, int targetW, int targetH) {
        for (String getter :
                new String[] {
                    "getVideoEditingPath",
                    "getVideoOriginalFilePath",
                    "getVideoOriginGifFilePath"
                }) {
            String path = optionalString(editorData, getter);
            if (path.isEmpty() || !new java.io.File(path).isFile()) continue;
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(path);
                Bitmap raw =
                        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (raw == null) raw = retriever.getFrameAtTime();
                if (raw != null && !raw.isRecycled()) {
                    try {
                        Bitmap scaled = renderCenterCrop(raw, targetW, targetH);
                        if (!isBlankBitmap(scaled)) return scaled;
                        scaled.recycle();
                    } finally {
                        raw.recycle();
                    }
                }
            } catch (RuntimeException ignored) {
            } finally {
                try {
                    retriever.release();
                } catch (RuntimeException | java.io.IOException ignored) {
                }
            }
        }
        return null;
    }

    private static Bitmap extractLiveThumbnail(Object editorData, int targetW, int targetH) {
        try {
            Object raw = Reflect.call(editorData, "getLiveThumbnailBitmap");
            if (raw instanceof Bitmap bmp && !bmp.isRecycled()) {
                Bitmap scaled = renderCenterCrop(bmp, targetW, targetH);
                if (!isBlankBitmap(scaled)) return scaled;
                scaled.recycle();
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return null;
    }

    private static Bitmap snapshotSiblingFakeImage(View view, int targetW, int targetH) {
        if (!(view.getParent() instanceof ViewGroup parent)) return null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View sibling = parent.getChildAt(i);
            if (sibling == view || !(sibling instanceof ImageView iv)) continue;
            Drawable d = iv.getDrawable();
            if (d == null) continue;
            try {
                if (d instanceof BitmapDrawable bd) {
                    Bitmap bmp = bd.getBitmap();
                    if (bmp != null && !bmp.isRecycled()) {
                        Bitmap scaled = renderCenterCrop(bmp, targetW, targetH);
                        if (!isBlankBitmap(scaled)) return scaled;
                        scaled.recycle();
                    }
                } else if (iv.getWidth() > 0 && iv.getHeight() > 0) {
                    Bitmap rendered = renderView(iv, targetW, targetH);
                    if (rendered != null && !isBlankBitmap(rendered)) return rendered;
                    if (rendered != null) rendered.recycle();
                }
            } catch (RuntimeException | OutOfMemoryError ignored) {
            }
        }
        return null;
    }

    private static Bitmap renderView(View view, int targetW, int targetH) {
        int w = view.getWidth();
        int h = view.getHeight();
        if (w <= 0 || h <= 0) return null;
        Bitmap output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(output);
            canvas.scale((float) targetW / w, (float) targetH / h);
            view.draw(canvas);
            return output;
        } catch (RuntimeException error) {
            output.recycle();
            throw error;
        }
    }

    private static Bitmap renderCenterCrop(Bitmap source, int targetW, int targetH) {
        Bitmap output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
        try {
            int srcW = Math.max(1, source.getWidth());
            int srcH = Math.max(1, source.getHeight());
            float scale = Math.max((float) targetW / srcW, (float) targetH / srcH);
            float dx = (targetW - srcW * scale) * 0.5f;
            float dy = (targetH - srcH * scale) * 0.5f;
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            new Canvas(output).drawBitmap(source, matrix, new Paint(Paint.FILTER_BITMAP_FLAG));
            return output;
        } catch (RuntimeException error) {
            output.recycle();
            throw error;
        }
    }

    private static boolean isBlankBitmap(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return true;
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) return true;
        int stepsX = Math.min(16, w);
        int stepsY = Math.min(16, h);
        for (int yi = 0; yi < stepsY; yi++) {
            int y = (int) ((yi + 0.5f) * h / stepsY);
            if (y >= h) y = h - 1;
            for (int xi = 0; xi < stepsX; xi++) {
                int x = (int) ((xi + 0.5f) * w / stepsX);
                if (x >= w) x = w - 1;
                int px = bitmap.getPixel(x, y);
                int a = (px >>> 24) & 0xff;
                int r = (px >>> 16) & 0xff;
                int g = (px >>> 8) & 0xff;
                int b = px & 0xff;
                if (a > 8 && (r > 4 || g > 4 || b > 4)) return false;
            }
        }
        return true;
    }

    private static String optionalString(Object target, String getter) {
        try {
            Object value = Reflect.call(target, getter);
            return value == null ? "" : value.toString();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return "";
        }
    }

    static Capture capture(View image) throws Exception {
        Drawable drawable = ready(image);
        Bitmap base = alignedOriginal(image, drawable);
        int sourceWidth = Math.max(1, drawable.getIntrinsicWidth()),
                sourceHeight = Math.max(1, drawable.getIntrinsicHeight());
        Drawable plain = ((ImageView) image).getDrawable();
        if (base != null) {
            sourceWidth = base.getWidth();
            sourceHeight = base.getHeight();
        } else if (plain instanceof BitmapDrawable bitmap) {
            sourceWidth = bitmap.getBitmap().getWidth();
            sourceHeight = bitmap.getBitmap().getHeight();
        }
        if (sourceWidth <= 1 || sourceHeight <= 1) {
            sourceWidth = drawable.getBounds().width();
            sourceHeight = drawable.getBounds().height();
        }
        double ratio =
                Math.min(
                        1,
                        Math.min(
                                4096d / Math.max(sourceWidth, sourceHeight),
                                Math.sqrt(4_500_000d / ((double) sourceWidth * sourceHeight))));
        int width = Math.max(1, (int) Math.round(sourceWidth * ratio)),
                height = Math.max(1, (int) Math.round(sourceHeight * ratio));
        String fingerprint = fingerprint(image);
        LiveSubject subject = new LiveSubject(image, drawable, width, height, fingerprint);
        Bitmap owned = base == null ? render(drawable, width, height) : render(base, width, height);
        return new Capture(subject, owned);
    }

    private static Bitmap alignedOriginal(View image, Drawable drawable) {
        if (!(drawable instanceof android.graphics.drawable.LayerDrawable layers)
                || layers.getNumberOfLayers() < 2) return null;
        Drawable base = layers.getDrawable(0);
        if (base == null || !base.getBounds().equals(drawable.getBounds())) return null;
        try {
            Object original = Reflect.call(image, "getOriginalDrawable");
            if (!(original instanceof BitmapDrawable source)) return null;
            Bitmap bitmap = source.getBitmap();
            if (bitmap == null || bitmap.isRecycled()
                    || base.getIntrinsicWidth() <= 0 || base.getIntrinsicHeight() <= 0) return null;
            double originalRatio = bitmap.getWidth() / (double) bitmap.getHeight();
            double layerRatio = base.getIntrinsicWidth() / (double) base.getIntrinsicHeight();
            // The live matte uses the composite bounds. Only substitute the original
            // when the wallpaper layer covers those bounds at the same source aspect.
            return Math.abs(originalRatio / layerRatio - 1) <= .01 ? bitmap : null;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    private static Bitmap render(Bitmap bitmap, int width, int height) {
        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            new Canvas(output).drawBitmap(bitmap, null, new RectF(0, 0, width, height),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            return output;
        } catch (RuntimeException error) {
            output.recycle();
            throw error;
        }
    }

    static LiveSubject bind(View image, byte[] png, String fingerprint, byte[] baked)
            throws Exception {
        android.graphics.BitmapFactory.Options options =
                new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length, options);
        if (options.outWidth <= 0
                || options.outHeight <= 0
                || (long) options.outWidth * options.outHeight > 17_000_000)
            throw new IllegalArgumentException("Invalid source matte");
        LiveSubject subject;
        if (EditorWallpaperSource.isStillCrop(image)) {
            subject =
                    new LiveSubject(
                            image, ready(image), options.outWidth, options.outHeight, fingerprint);
        } else {
            if (image.getWidth() <= 0 || image.getHeight() <= 0) {
                throw new IllegalStateException("Wallpaper preview has not been measured");
            }
            subject = new LiveSubject(image, options.outWidth, options.outHeight, fingerprint);
        }
        subject.png = png;
        subject.baked = baked;
        return subject;
    }

    private static Drawable ready(View image) throws Exception {
        if (image.getWidth() <= 0 || image.getHeight() <= 0)
            throw new IllegalStateException("Wallpaper preview has not been measured");
        Drawable drawable = inner(image);
        if (drawable == null || drawable.getBounds().isEmpty())
            throw new IllegalStateException("Wallpaper image is not ready");
        return drawable;
    }

    static String fingerprint(View image) throws Exception {
        if (!EditorWallpaperSource.isStillCrop(image)) {
            if (image.getWidth() <= 0 || image.getHeight() <= 0) {
                throw new IllegalStateException("Wallpaper preview has not been measured");
            }
            String key = DepthEffects.currentSourceKey();
            String seed =
                    "frame:"
                            + (key.isEmpty()
                                    ? Integer.toHexString(System.identityHashCode(image))
                                    : key)
                            + ":"
                            + image.getClass().getName();
            return DepthStorage.hash(seed.getBytes(StandardCharsets.UTF_8));
        }
        Bitmap sample;
        Bitmap original = null;
        try {
            Object drawable = image.getClass().getMethod("getOriginalDrawable").invoke(image);
            if (drawable instanceof BitmapDrawable bitmap) original = bitmap.getBitmap();
        } catch (NoSuchMethodException ignored) {
        }
        if (original != null && !original.isRecycled()) {
            sample = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            new Canvas(sample)
                    .drawBitmap(
                            original,
                            null,
                            new RectF(0, 0, 64, 64),
                            new Paint(Paint.FILTER_BITMAP_FLAG));
        } else sample = render(ready(image), 64, 64);
        try {
            int[] pixels = new int[4096];
            sample.getPixels(pixels, 0, 64, 0, 0, 64, 64);
            java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(pixels.length * 4);
            bytes.asIntBuffer().put(pixels);
            return DepthStorage.hash(bytes.array());
        } finally {
            sample.recycle();
        }
    }

    private static Bitmap render(Drawable drawable, int width, int height) {
        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Matrix matrix = new Matrix();
            matrix.setRectToRect(
                    new RectF(drawable.getBounds()),
                    new RectF(0, 0, width, height),
                    Matrix.ScaleToFit.FILL);
            Canvas canvas = new Canvas(output);
            canvas.concat(matrix);
            drawable.draw(canvas);
            return output;
        } catch (RuntimeException error) {
            output.recycle();
            throw error;
        }
    }

    static Matrix compose(int width, int height, RectF bounds, Matrix crop, Matrix global) {
        Matrix source = new Matrix();
        source.setRectToRect(new RectF(0, 0, width, height), bounds, Matrix.ScaleToFit.FILL);
        Matrix local = new Matrix();
        local.setConcat(crop, source);
        Matrix result = new Matrix();
        result.setConcat(global, local);
        return result;
    }

    static Matrix composeViewport(
            int width, int height, int viewWidth, int viewHeight, Matrix global) {
        Matrix source = new Matrix();
        source.setRectToRect(
                new RectF(0, 0, Math.max(1, width), Math.max(1, height)),
                new RectF(0, 0, Math.max(1, viewWidth), Math.max(1, viewHeight)),
                Matrix.ScaleToFit.FILL);
        Matrix result = new Matrix();
        result.setConcat(global, source);
        return result;
    }

    boolean isSameWallpaper(View view) {
        if (view == null) return false;
        if (image.get() == view) {
            try {
                Object current = stamp(view);
                if (source.equals(current)) return true;
                Object accepted = acceptedStamp;
                if (accepted != null && accepted.equals(current)) return true;
                if (isSameWallpaper(source, current)) {
                    acceptedStamp = current;
                    return true;
                }
                String currentKey = DepthEffects.currentSourceKey();
                if (sourceKey != null
                        && !sourceKey.isEmpty()
                        && sourceKey.equals(currentKey)
                        && samePhotoGeometry(source, current)) {
                    acceptedStamp = current;
                    return true;
                }
                String fp = fingerprint(view);
                if (fp != null && fp.equals(this.fingerprint)) {
                    acceptedStamp = current;
                    return true;
                }
                return false;
            } catch (Exception ignored) {
                return false;
            }
        }
        try {
            return source.equals(stamp(view));
        } catch (Exception e) {
            return false;
        }
    }

    private static Bitmap unscaleSurfaceCopy(
            Bitmap squished, float scaleX, float scaleY, float pivotRatioX, float pivotRatioY) {
        int w = squished.getWidth();
        int h = squished.getHeight();
        if (w <= 0 || h <= 0) return null;
        Bitmap output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Matrix matrix = new Matrix();
            matrix.setScale(scaleX, scaleY, w * pivotRatioX, h * pivotRatioY);
            new Canvas(output)
                    .drawBitmap(squished, matrix, new Paint(Paint.FILTER_BITMAP_FLAG));
            return output;
        } catch (RuntimeException | OutOfMemoryError error) {
            output.recycle();
            return null;
        }
    }

    /**
     * Strips a {@link SurfaceView}'s own center-crop aspect scale ({@code scaleX/scaleY > 1})
     * around its pivot while preserving all ancestor preview-card transforms.
     */
    static void unscaleAspectCrop(View view, Matrix global) {
        if (!(view instanceof SurfaceView) || global == null) return;
        float sx = view.getScaleX();
        float sy = view.getScaleY();
        if (!Float.isFinite(sx) || !Float.isFinite(sy) || sx <= 0f || sy <= 0f) return;
        if (sx > 1.01f || sy > 1.01f) {
            global.preScale(1f / sx, 1f / sy, view.getPivotX(), view.getPivotY());
        }
    }

    Matrix global() {
        View view = image.get();
        if (!EditorWallpaperSource.available(view)) return null;
        try {
            if (!isSameWallpaper(view)) return null;
            Matrix global = new Matrix();
            view.transformMatrixToGlobal(global);
            if (capturedFrame) {
                if (view.getWidth() <= 0 || view.getHeight() <= 0) return null;
                unscaleAspectCrop(view, global);
                return composeViewport(width, height, view.getWidth(), view.getHeight(), global);
            }
            return compose(
                    width,
                    height,
                    new RectF(ready(view).getBounds()),
                    ((ImageView) view).getImageMatrix(),
                    global);
        } catch (Exception error) {
            return null;
        }
    }

    boolean matches(byte[] bytes) {
        return bytes != null
                && (java.util.Arrays.equals(png, bytes)
                        || (baked != null && java.util.Arrays.equals(baked, bytes)));
    }

    boolean changed() {
        Matrix current = global();
        if (java.util.Objects.equals(current, lastGlobal)) return false;
        // Draw/blur callers also query global(). Only this observer advances its snapshot.
        lastGlobal = current == null ? null : new Matrix(current);
        return true;
    }

    void watch(Runnable changed) {
        stop();
        View view = image.get();
        if (view == null) return;
        observer = view.getViewTreeObserver();
        listener =
                () -> {
                    changed.run();
                    return true;
                };
        observer.addOnPreDrawListener(listener);
    }

    void stop() {
        if (observer != null && observer.isAlive() && listener != null)
            observer.removeOnPreDrawListener(listener);
        observer = null;
        listener = null;
    }

    byte[] bake(Bitmap mask) throws Exception {
        View view = image.get();
        Matrix matrix = global();
        if (view == null || matrix == null || mask == null || mask.isRecycled())
            throw new IllegalStateException("Wallpaper source changed during detection");
        int outWidth = Math.min(1440, view.getWidth()),
                outHeight =
                        Math.max(
                                1,
                                Math.round(view.getHeight() * (float) outWidth / view.getWidth()));
        Bitmap output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        try {
            Matrix map;
            if (capturedFrame) {
                map = composeViewport(this.width, this.height, outWidth, outHeight, new Matrix());
            } else {
                Matrix scale = new Matrix();
                scale.setScale(
                        (float) outWidth / view.getWidth(), (float) outHeight / view.getHeight());
                map =
                        compose(
                                this.width,
                                this.height,
                                new RectF(ready(view).getBounds()),
                                ((ImageView) view).getImageMatrix(),
                                scale);
            }
            new Canvas(output)
                    .drawBitmap(
                            mask, map, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            output.compress(Bitmap.CompressFormat.PNG, 100, bytes);
            baked = bytes.toByteArray();
            return baked;
        } finally {
            output.recycle();
        }
    }
}
