package dev.denver.dressroomadvanced;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.opengl.GLES20;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.SharedMemory;
import android.os.SystemClock;
import android.service.wallpaper.WallpaperService;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read native rigid-body geometry; never changes GL state or runs another game frame. */
final class GraphicalDepthPublisher {
    private static final Set<ClassLoader> installed = Collections.newSetFromMap(new WeakHashMap<>());
    private final GraphicalDepthBinding binding;
    private final Map<Object, Source> sources = Collections.synchronizedMap(new WeakHashMap<>());
    private final LinkedHashMap<String, Sink> clients = new LinkedHashMap<>();
    private final Set<Method> endpoints = new java.util.HashSet<>();
    private final ThreadLocal<Pass> drawing = new ThreadLocal<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Dressroom-native-mesh-mask");
        thread.setDaemon(true); return thread;
    });
    private long serial;
    private static final class Pass {
        final Object renderer; final Source source;
        Object camera;
        Pass(Object renderer, Source source) { this.renderer = renderer; this.source = source; }
    }
    private static final class Source {
        final int which; final boolean editor; final long serial;
        long lastFrame, lastError;
        boolean queued;
        GraphicalDepthBinding.Frame pending;
        Source(int which, boolean editor, long serial) { this.which = which; this.editor = editor; this.serial = serial; }
    }
    private GraphicalDepthPublisher(GraphicalDepthBinding binding) { this.binding = binding; }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        try {
            GraphicalDepthPublisher publisher = new GraphicalDepthPublisher(new GraphicalDepthBinding(loader));
            try (HookTransaction hooks = new HookTransaction()) {
                hooks.add(module.hook(publisher.binding.constructor).setId("dressroom-advanced.graphical-source")
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            int which = ((Number) chain.getArg(publisher.binding.whichArgument)).intValue();
                            boolean editor = chain.getArg(publisher.binding.callbackArgument) != null;
                            publisher.sources.put(chain.getThisObject(), new Source(which, editor, ++publisher.serial));
                            return result;
                        })::unhook);
                hooks.add(module.hook(publisher.binding.render).setId("dressroom-advanced.graphical-pose")
                        .intercept(chain -> {
                            Object renderer = chain.getThisObject();
                            Source source = publisher.sources.get(renderer);
                            if (source == null || !publisher.wanted(source)) return chain.proceed();
                            Pass previous = publisher.drawing.get();
                            publisher.drawing.set(new Pass(renderer, source));
                            try { return chain.proceed(); }
                            finally {
                                if (previous == null) publisher.drawing.remove();
                                else publisher.drawing.set(previous);
                            }
                        })::unhook);
                hooks.add(module.hook(publisher.binding.begin).setId("dressroom-advanced.graphical-camera")
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            Pass pass = publisher.drawing.get();
                            if (pass != null) pass.camera = chain.getArg(0);
                            return result;
                        })::unhook);
                hooks.add(module.hook(publisher.binding.end).setId("dressroom-advanced.graphical-matte")
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            Pass pass = publisher.drawing.get();
                            if (pass != null && pass.camera != null) publisher.capture(pass);
                            return result;
                        })::unhook);
                Class<?> service = Class.forName("com.samsung.android.wallpaper.live.graphical.GraphicalWallpaperService", false, loader);
                for (Method method : service.getDeclaredMethods()) {
                    if (!method.getName().equals("onCreateEngine")
                            || !WallpaperService.Engine.class.isAssignableFrom(method.getReturnType())) continue;
                    hooks.add(module.hook(method).setId("dressroom-advanced.graphical-endpoint-" + method.getParameterCount())
                            .intercept(chain -> {
                                Object engine = chain.proceed();
                                if (engine != null) publisher.endpoint(module, engine.getClass(), (Context) chain.getThisObject());
                                return engine;
                            })::unhook);
                }
                module.deoptimize(publisher.binding.render);
                module.deoptimize(publisher.binding.begin);
                module.deoptimize(publisher.binding.end);
                hooks.commit();
            }
            installed.add(loader);
            android.util.Log.i(DressroomModule.TAG, "Native graphical mesh depth hooks ready");
        } catch (Exception | LinkageError error) {
            module.report("Optional native graphical mesh depth unavailable", error);
        }
    }

    private synchronized void endpoint(DressroomModule module, Class<?> engine, Context context) {
        try {
            Method method = engine.getMethod("onCommand", String.class, int.class, int.class, int.class, Bundle.class, boolean.class);
            if (endpoints.contains(method)) return;
            module.hook(method).setId("dressroom-advanced.graphical-depth-channel").intercept(chain -> {
                if (!GraphicalDepthClient.COMMAND.equals(chain.getArg(0))) return chain.proceed();
                try { accept(context, (Bundle) chain.getArg(4)); }
                catch (Exception | LinkageError error) { module.report("Native depth channel rejected", error); }
                return Bundle.EMPTY;
            });
            endpoints.add(method);
        } catch (Exception | LinkageError error) { module.report("Native depth command endpoint unavailable", error); }
    }

    private synchronized void accept(Context context, Bundle data) throws Exception {
        if (data == null) return;
        Sink sink = new Sink(data);
        if (!sink.editor) {
            int actual = WallpaperManager.getInstance(context).getWallpaperId(sink.which);
            if (actual < 0 || actual != sink.wallpaper) { sink.close(); return; }
        }
        Sink old = clients.remove(sink.key);
        if (old != null) old.close();
        if (clients.size() >= 6) clients.remove(clients.keySet().iterator().next()).close();
        clients.put(sink.key, sink);
    }
    private boolean matches(Source source, Sink sink) {
        return source.editor == sink.editor && (source.which & 2) != 0
                && (source.which & 60) == (sink.which & 60);
    }
    private synchronized boolean wanted(Source source) {
        long now = SystemClock.uptimeMillis();
        if (now - source.lastFrame < 33L) return false;
        for (Sink sink : clients.values()) if (matches(source, sink) && sink.leased(now)) {
            synchronized (sources) {
                for (Source newer : sources.values())
                    if (newer.serial > source.serial && matches(newer, sink)) return false;
            }
            return true;
        }
        return false;
    }
    private void capture(Pass pass) {
        Source source = pass.source;
        source.lastFrame = SystemClock.uptimeMillis();
        try {
            int[] viewport = new int[4];
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0);
            GraphicalDepthBinding.Frame frame = viewport[0] == 0 && viewport[1] == 0
                    ? binding.capture(pass.renderer, pass.camera, viewport[2], viewport[3]) : null;
            if (frame == null) frame = new GraphicalDepthBinding.Frame(1, 1, null);
            synchronized (source) {
                source.pending = frame;
                if (source.queued) return;
                source.queued = true;
            }
            worker.execute(() -> drain(source));
        } catch (Exception | LinkageError error) {
            if (SystemClock.uptimeMillis() - source.lastError > 10_000L) {
                source.lastError = SystemClock.uptimeMillis();
                android.util.Log.w(DressroomModule.TAG, "Native mesh pose unavailable", error);
            }
        }
    }
    private void drain(Source source) {
        while (true) {
            GraphicalDepthBinding.Frame frame;
            synchronized (source) {
                frame = source.pending; source.pending = null;
                if (frame == null) { source.queued = false; return; }
            }
            Bitmap bitmap = null;
            try {
                int[] size = VideoDepthBaker.scaledViewport(frame.width(), frame.height(), GraphicalDepthPacket.MAX_SIDE);
                bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); paint.setColor(Color.WHITE);
                if (frame.parts() != null) for (GraphicalDepthBinding.Part part : frame.parts()) {
                    if (part.opacity() <= 0) continue;
                    Path path = new Path();
                    MeshProjection.triangles(part.geometry().positions(), part.geometry().indices(),
                            part.offset(), part.count(), part.transform(), size[0], size[1], (xy, points) -> {
                                float area = 0;
                                for (int i = 0, j = points - 1; i < points; j = i++)
                                    area += xy[j * 2] * xy[i * 2 + 1] - xy[i * 2] * xy[j * 2 + 1];
                                int start = area >= 0 ? 0 : points - 1;
                                path.moveTo(xy[start * 2], xy[start * 2 + 1]);
                                for (int i = 1; i < points; i++) {
                                    int index = area >= 0 ? i : points - 1 - i;
                                    path.lineTo(xy[index * 2], xy[index * 2 + 1]);
                                }
                                path.close();
                            });
                    paint.setAlpha(Math.round(255 * part.opacity()));
                    canvas.drawPath(path, paint);
                }
                int[] pixels = new int[size[0] * size[1]];
                bitmap.getPixels(pixels, 0, size[0], 0, 0, size[0], size[1]);
                byte[] alpha = new byte[pixels.length];
                for (int i = 0; i < pixels.length; i++) alpha[i] = (byte) (pixels[i] >>> 24);
                List<Sink> sinks;
                synchronized (this) { sinks = new ArrayList<>(clients.values()); }
                for (Sink sink : sinks) if (matches(source, sink))
                    sink.publish(size[0], size[1], frame.parts() != null, alpha);
            } catch (RuntimeException | OutOfMemoryError error) {
                android.util.Log.w(DressroomModule.TAG, "Native mesh matte failed", error);
            } finally { if (bitmap != null) bitmap.recycle(); }
        }
    }

    private static final class Sink implements AutoCloseable {
        final String key;
        final int which, wallpaper;
        final boolean editor;
        final SharedMemory memory;
        final ByteBuffer buffer;
        final ResultReceiver receiver;
        boolean closed;
        Sink(Bundle data) throws Exception {
            key = data.getString("key", ""); which = data.getInt("which"); wallpaper = data.getInt("wallpaper", -1);
            editor = data.getBoolean("editor");
            memory = data.getParcelable("memory", SharedMemory.class);
            receiver = data.getParcelable("receiver", ResultReceiver.class);
            if (key.isEmpty() || key.length() > 80 || memory == null || receiver == null
                    || memory.getSize() != GraphicalDepthPacket.SIZE || wallpaper < 0
                    || (which & 3) != 2 || (which & ~63) != 0 || Integer.bitCount(which & 60) > 1) {
                if (memory != null) memory.close();
                throw new IllegalArgumentException("Invalid graphical depth channel");
            }
            buffer = memory.mapReadWrite().order(ByteOrder.nativeOrder());
        }
        synchronized boolean leased(long now) {
            return !closed && GraphicalDepthPacket.leased(buffer, now);
        }
        synchronized void publish(int width, int height, boolean supported, byte[] alpha) {
            if (!leased(SystemClock.uptimeMillis())) return;
            if (GraphicalDepthPacket.write(buffer, wallpaper, which, width, height, supported, alpha)) receiver.send(0, Bundle.EMPTY);
        }
        @Override public synchronized void close() {
            if (closed) return;
            closed = true; SharedMemory.unmap(buffer); memory.close();
        }
    }
}
