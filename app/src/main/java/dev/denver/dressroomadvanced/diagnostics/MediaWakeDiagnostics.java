package dev.denver.dressroomadvanced;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Optional, read-only media wake diagnostics. Never changes the player's presentation. */
final class MediaWakeDiagnostics {
    interface SnapshotSource {
        void writeWakeSnapshot(String stage);
    }

    private static Boolean traceBuild;
    private static String traceVersion = "";
    private static boolean wakeOcclusionInstalled;

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private final DressroomModule module;
    private final WeakReference<ViewGroup> root;
    private final WeakReference<SnapshotSource> snapshots;
    private final CaptureWindow window = new CaptureWindow();
    final boolean enabled;
    private long lastRecord;

    MediaWakeDiagnostics(DressroomModule module, ViewGroup root, SnapshotSource snapshots) {
        this.module = module;
        this.root = new WeakReference<>(root);
        this.snapshots = new WeakReference<>(snapshots);
        enabled = enabled(root.getContext(), module);
        if (enabled && module != null)
            module.mediaWakeTrace("ready version=" + traceVersion + " root=" + identity(root));
    }

    static boolean isTraceBuild(String version) {
        return version != null && version.endsWith("-media-wake-trace");
    }

    static boolean enabled() {
        return Boolean.TRUE.equals(traceBuild);
    }

    private static boolean enabled(Context context, DressroomModule module) {
        if (traceBuild != null) return traceBuild;
        traceBuild = false;
        if (module == null) return false;
        try {
            var info = context.getPackageManager().getPackageInfo(
                    module.getModuleApplicationInfo().packageName, 0);
            traceVersion = info.versionName;
            traceBuild = isTraceBuild(traceVersion);
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException unavailable) {
            DressroomModule.note("Media wake diagnostic version", unavailable);
        }
        return traceBuild;
    }

    void start(String phase, boolean checkpoints, boolean ownsExpandedArtwork) {
        if (!enabled || !window.beginRelevant(SystemClock.uptimeMillis(), !checkpoints,
                ownsExpandedArtwork)) return;
        snapshot(phase);
        if (!checkpoints) return;
        int generation = window.generation;
        WeakReference<MediaWakeDiagnostics> reference = new WeakReference<>(this);
        for (long delay : new long[]{16, 80, 200, 500, 1000, 1500, 2500, 4000}) {
            Main.HANDLER.postDelayed(() -> {
                MediaWakeDiagnostics trace = reference.get();
                if (trace != null && trace.window.generation == generation
                        && trace.window.active(SystemClock.uptimeMillis()))
                    trace.snapshot("checkpoint");
            }, delay);
        }
    }

    boolean decision(String stage, int signature) {
        if (!enabled || !window.allow(SystemClock.uptimeMillis(), stage, signature)) return false;
        snapshot(stage);
        return true;
    }

    private void snapshot(String stage) {
        try {
            SnapshotSource source = snapshots.get();
            if (source != null) source.writeWakeSnapshot(stage);
        } catch (RuntimeException | LinkageError error) {
            DressroomModule.note("Media wake diagnostic snapshot", error);
        }
    }

    String prefix(long now, String stage) {
        return "root=" + identity(root.get()) + " phase=" + window.generation
                + " +" + (now - window.start) + " " + stage;
    }

    long recordAge(long now) {
        return lastRecord == 0 ? -1 : now - lastRecord;
    }

    void record(int signature) {
        if (!enabled) return;
        lastRecord = SystemClock.uptimeMillis();
        decision("record", signature);
    }

    void reset(boolean immediateContrast) {
        if (!decision("reset=" + immediateContrast, immediateContrast ? 1 : 0)) return;
        StringBuilder callers = new StringBuilder();
        StackTraceElement[] stack = new Throwable().getStackTrace();
        // Skip the helper and resetWindow so callers match the original renderer trace.
        for (int i = 2; i < Math.min(8, stack.length); i++)
            callers.append(stack[i].getClassName()).append('.').append(stack[i].getMethodName()).append('>');
        module.mediaWakeTrace("reset-callers=" + callers);
    }

    boolean inspectOcclusion(long now, String stage) {
        return window.inspectOcclusion(now, stage);
    }

    void wallpaperBlur(View view, String request) {
        ViewGroup parent = root.get();
        long now = SystemClock.uptimeMillis();
        if (parent == null || !enabled || !window.active(now)
                || (view != null && view.getRootView() != parent)) return;
        if (window.allow(now, "wallpaper-blur", request.hashCode()))
            module.mediaWakeTrace(prefix(now, request));
    }

    void close() {
        window.close();
    }

    /** Read-only hooks, installed only by the explicitly named diagnostic APK. */
    void install(ClassLoader loader, BiConsumer<View, String> wallpaperTrace) {
        if (!enabled || wakeOcclusionInstalled || module == null) return;
        wakeOcclusionInstalled = true;
        try {
            Class<?> callbacks = Class.forName(
                    "com.android.systemui.facewidget.plugin.PluginFaceWidgetManager", false, loader);
            Method apply = NativeContract.method(callbacks, "applyBlur", void.class, int.class);
            module.hook(apply).setId("dressroom-advanced.media-wake-captured-blur-trace")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            wallpaperTrace.accept(null, "captured-blur=" + chain.getArg(0));
                        } catch (RuntimeException | LinkageError error) {
                            DressroomModule.note("Captured blur observer unavailable", error);
                        }
                        return result;
                    });
            module.deoptimize(apply);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            DressroomModule.note("Media wake captured blur trace", error);
        }
        try {
            Method apply = View.class.getDeclaredMethod("semSetBlurInfo",
                    Class.forName("android.view.SemBlurInfo"));
            module.hook(apply).setId("dressroom-advanced.media-wake-surface-blur-trace")
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        View view = (View) chain.getThisObject();
                        if (view.getClass().getName().equals(
                                "com.samsung.android.app.facewidget.SecKeyguardStatusView")) {
                            try {
                                wallpaperTrace.accept(view, "status-blur=" + chain.getArg(0));
                            } catch (RuntimeException | LinkageError error) {
                                DressroomModule.note("Surface blur observer unavailable", error);
                            }
                        }
                        return result;
                    });
            module.deoptimize(apply);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            DressroomModule.note("Media wake surface blur trace", error);
        }
    }

    /** Diagnostic APKs only. No UI invalidation, captures or frame polling. */
    static final class CaptureWindow {
        static final int MAX_EVENTS = 40;
        static final int MAX_PHASES = 8;
        int generation, phases, remaining, occlusionSamples;
        boolean armed, sleepingPhase;
        long start, until;
        final Map<String, Integer> last = new HashMap<>();

        boolean begin(long now) {
            if (phases >= MAX_PHASES) return false;
            phases++;
            generation++;
            start = now;
            until = now + 6000L;
            remaining = MAX_EVENTS;
            occlusionSamples = 0;
            last.clear();
            return true;
        }

        boolean beginRelevant(long now, boolean sleeping, boolean expanded) {
            // Startup/closed-player power cycles must not consume the failed-player trace.
            // Keep the sleep's arm through wake even if Samsung collapses its state in between.
            if (sleeping) armed = expanded;
            if (!armed || !begin(now)) return false;
            sleepingPhase = sleeping;
            return true;
        }

        boolean active(long now) {
            return until != 0L && now >= start && now <= until;
        }

        boolean inspectOcclusion(long now, String stage) {
            if (!active(now) || sleepingPhase || !stage.equals("checkpoint")) return false;
            long elapsed = now - start;
            long threshold = switch (occlusionSamples) {
                case 0 -> 200L;
                case 1 -> 1000L;
                case 2 -> 2500L;
                default -> Long.MAX_VALUE;
            };
            if (elapsed < threshold) return false;
            occlusionSamples++;
            return true;
        }

        boolean allow(long now, String stage, int signature) {
            if (!active(now) || remaining == 0) return false;
            Integer previous = last.get(stage);
            if (previous != null && previous == signature) return false;
            last.put(stage, signature);
            remaining--;
            return true;
        }

        void close() {
            generation++;
            until = 0L;
            remaining = 0;
            armed = false;
            last.clear();
        }
    }

    static String describeDrawable(Drawable drawable) {
        return drawable == null ? "null" : drawable.getClass().getName() + ":" + drawable.getAlpha();
    }

    void writeOcclusion(String prefix, View source) {
        ViewGroup parent = root.get();
        if (parent == null) return;
        StringBuilder stack = new StringBuilder();
        for (int i = 0; i < Math.min(20, parent.getChildCount()); i++) {
            View child = parent.getChildAt(i);
            stack.append(i).append('=').append(describeView(child, parent))
                    .append("/bg=").append(describeDrawable(child.getBackground()))
                    .append("/fg=").append(describeDrawable(child.getForeground())).append(';');
        }
        module.mediaWakeTrace(prefix + " root-stack=" + stack);
        StringBuilder ancestors = new StringBuilder();
        View child = source;
        for (int i = 0; child != null && i < 16; i++) {
            ancestors.append(describeView(child, parent))
                    .append("/bg=").append(describeDrawable(child.getBackground()))
                    .append("/fg=").append(describeDrawable(child.getForeground()))
                    .append("/clip=").append(child.getClipBounds()).append(';');
            child = child.getParent() instanceof View v ? v : null;
        }
        module.mediaWakeTrace(prefix + " source-path=" + ancestors);
        StringBuilder surfaces = new StringBuilder();
        traceLargeSurfaces(parent, parent, surfaces, new int[2]);
        module.mediaWakeTrace(prefix + " surfaces=" + surfaces);
    }

    private void traceLargeSurfaces(View view, ViewGroup parent, StringBuilder out, int[] budget) {
        if (view == snapshots.get() || ++budget[0] > 192 || budget[1] >= 24) return;
        if (view.isShown() && view.getAlpha() > 0f
                && view.getWidth() >= parent.getWidth() * .7f
                && view.getHeight() >= parent.getHeight() * .5f) {
            String id = name(view);
            if (view.getBackground() != null || view.getForeground() != null
                    || id.contains("blur") || id.contains("scrim")) {
                budget[1]++;
                out.append(describeView(view, parent)).append("/bg=")
                        .append(describeDrawable(view.getBackground())).append("/fg=")
                        .append(describeDrawable(view.getForeground()));
                if (view instanceof ImageView image)
                    out.append("/image=").append(describeDrawable(image.getDrawable()))
                            .append("/imageAlpha=").append(image.getImageAlpha());
                out.append(';');
            }
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount() && budget[0] < 192 && budget[1] < 24; i++)
                traceLargeSurfaces(group.getChildAt(i), parent, out, budget);
    }

    static String identity(Object object) {
        return object == null ? "null" : Integer.toHexString(System.identityHashCode(object));
    }

    static String describeBitmap(Bitmap bitmap) {
        return bitmap == null ? "null" : bitmap.isRecycled() ? identity(bitmap) + ":recycled"
                : identity(bitmap) + ":" + bitmap.getWidth() + "x" + bitmap.getHeight();
    }

    static String describeView(View view, ViewGroup parent) {
        if (view == null) return "null";
        return identity(view) + ":" + name(view) + "[a=" + view.isAttachedToWindow()
                + ",s=" + view.isShown() + ",v=" + view.getVisibility() + ",w=" + view.getWindowVisibility()
                + ",o=" + view.getAlpha() + ",wh=" + view.getWidth() + "x" + view.getHeight()
                + ",scale=" + view.getScaleX() + "/" + view.getScaleY()
                + ",xy=" + view.getX() + "/" + view.getY() + ",z=" + view.getZ()
                + ",same=" + (view.getWindowToken() == parent.getWindowToken()) + "]";
    }

    private static String name(View view) {
        if (view.getId() == View.NO_ID) return "";
        try {
            return view.getResources().getResourceEntryName(view.getId());
        } catch (android.content.res.Resources.NotFoundException unavailable) {
            return "";
        }
    }
}
