package dev.denver.dressroomadvanced;

import android.app.WallpaperManager;
import android.content.Context;
import android.opengl.GLES20;
import android.os.Binder;
import android.os.Bundle;
import android.os.SharedMemory;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Observes the native scene pass. Binding failure leaves Samsung's wallpaper completely untouched. */
final class GraphicalDepthPublisher {
    private static final Set<ClassLoader> installed = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Object, Identity> identities = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, Session> sessions = new WeakHashMap<>(); // GL-thread owned
    private final ThreadLocal<Session> drawing = new ThreadLocal<>();
    private final ExecutorService exchange = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "graphical-depth-channel"); t.setDaemon(true); return t; });
    private Field sceneField, instanceField, rendererField;
    private Method batchGetter;
    private ClassLoader loader;
    private record Identity(Context context, boolean preview, int which, int wallpaper) {}

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed.contains(loader)) return;
        GraphicalDepthPublisher publisher = new GraphicalDepthPublisher(); publisher.loader = loader;
        try (HookTransaction hooks = new HookTransaction()) {
            Set<Class<?>> owners = new java.util.HashSet<>();
            for (DexSignatures.Body body : DexSignatures.find(loader, Set.of("create scene = ")))
                if (body.name().equals("create") && body.parameters().isEmpty()) owners.add(body.loadOwner(loader));
            if (owners.size() != 1) throw new NoSuchMethodException("Unique graphical renderer signature: " + owners.size());
            Class<?> renderer = owners.iterator().next();
            Class<?> instance = Class.forName("com.badlogic.gdx.graphics.g3d.ModelInstance", false, loader);
            for (Field field : renderer.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) continue;
                Field match = fieldByType(field.getType(), instance);
                if (match != null) {
                    if (publisher.sceneField != null) throw new NoSuchFieldException("Ambiguous graphical model owner");
                    publisher.sceneField = field; publisher.instanceField = match; field.setAccessible(true);
                }
            }
            if (publisher.sceneField == null) throw new NoSuchFieldException("Graphical model instance contract");
            Class<?> modelBatch = Class.forName("com.badlogic.gdx.graphics.g3d.ModelBatch", false, loader);
            for (Method method : publisher.sceneField.getType().getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 0 || method.getReturnType() != modelBatch) continue;
                if (publisher.batchGetter != null) throw new NoSuchMethodException("Ambiguous graphical model batch");
                publisher.batchGetter = method; method.setAccessible(true);
            }
            if (publisher.batchGetter == null) throw new NoSuchMethodException("Graphical model batch contract");
            Class<?> engine = Class.forName("com.samsung.android.wallpaper.live.graphical.GraphicalWallpaperService$onCreateEngine$engine$1", false, loader);
            publisher.rendererField = fieldByType(engine, renderer);
            if (publisher.rendererField == null) throw new NoSuchFieldException("Graphical engine renderer identity");
            for (Method method : engine.getDeclaredMethods()) {
                if (!Set.of("onSurfaceCreated", "onVisibilityChanged", "onReapply", "dispatchRendererUpdated").contains(method.getName())) continue;
                hooks.add(module.hook(method).setId("dressroom-advanced.graphical-source-" + method.getName()).intercept(chain -> {
                    Object result = chain.proceed();
                    try { publisher.identify(chain.getThisObject()); } catch (Exception error) { DressroomModule.note("Graphical source identity unavailable", error); }
                    return result;
                })::unhook);
            }
            Method render = renderer.getDeclaredMethod("render");
            hooks.add(module.hook(render).setId("dressroom-advanced.graphical-frame").intercept(chain -> {
                Object owner = chain.getThisObject(); Session previous = publisher.drawing.get();
                Session session = publisher.sessions.get(owner);
                try {
                    Identity identity = publisher.identities.get(owner);
                    Object model = publisher.sceneField.get(owner);
                    if (identity != null && model != null && (identity.preview || (identity.which & 2) != 0)) {
                        if (session == null || session.model != model || !session.identity.equals(identity)) {
                            if (session != null) session.close();
                            session = publisher.new Session(model, identity);
                            publisher.sessions.put(owner, session);
                        }
                    } else if (session != null) {
                        session.close();
                        publisher.sessions.remove(owner);
                        session = null;
                    }
                } catch (Exception error) { DressroomModule.note("Graphical depth session unavailable", error); }
                if (session == null) publisher.drawing.remove(); else publisher.drawing.set(session);
                try { return chain.proceed(); }
                finally { if (previous == null) publisher.drawing.remove(); else publisher.drawing.set(previous); }
            })::unhook);
            Method flush = Class.forName("com.badlogic.gdx.graphics.g3d.ModelBatch", false, loader).getDeclaredMethod("flush");
            hooks.add(module.hook(flush).setId("dressroom-advanced.graphical-coverage").intercept(chain -> {
                Session session = publisher.drawing.get();
                if (session != null) session.capture(chain.getThisObject());
                return chain.proceed();
            })::unhook);
            Method dispose = renderer.getDeclaredMethod("dispose");
            hooks.add(module.hook(dispose).setId("dressroom-advanced.graphical-dispose").intercept(chain -> {
                Session old = publisher.sessions.remove(chain.getThisObject());
                if (old != null) old.close();
                return chain.proceed();
            })::unhook);
            module.deoptimize(render); module.deoptimize(flush);
            hooks.commit(); installed.add(loader);
            android.util.Log.i(DressroomModule.TAG, "Native graphical depth hooks ready; foreground revision 2");
        } catch (Exception | LinkageError error) { module.report("Native graphical depth unavailable", error); }
    }
    private void identify(Object engine) throws Exception {
        Object renderer = rendererField.get(engine);
        if (renderer == null) return;
        Context context = (Context) fieldByType(renderer.getClass(), Context.class).get(renderer);
        boolean preview = (boolean) engine.getClass().getMethod("isPreview").invoke(engine);
        int source = (int) engine.getClass().getMethod("getSourceWhich").invoke(engine);
        WallpaperManager manager = WallpaperManager.getInstance(context);
        int lockWhich = (source & ~3) | 2;
        boolean servesLock = preview || (source & 2) != 0 || manager.getWallpaperId(lockWhich) < 0;
        int which = (source & 16) != 0 ? (servesLock ? 18 : 17) : (servesLock ? 2 : 1);
        int requested = (source & ~3) | ((source & 2) != 0 ? 2 : 1);
        int wallpaper = preview ? -1 : manager.getWallpaperId(requested);
        if (!preview && wallpaper < 0 && (requested & 2) != 0) wallpaper = manager.getWallpaperId((requested & ~3) | 1);
        identities.put(renderer, new Identity(context, preview, which, wallpaper));
    }
    private final class Session implements AutoCloseable {
        final Object model;
        final Identity identity;
        final Binder owner = new Binder();
        volatile boolean closed, registered;
        volatile long registerAt;
        volatile int bufferGeneration;
        GraphicalDepthScene scene;
        GraphicalDepthGpu gpu;
        SharedMemory memory;
        ByteBuffer data;
        int width, height;
        boolean failed, logged;
        String channelId;
        Session(Object model, Identity identity) { this.model = model; this.identity = identity; }
        void capture(Object batch) {
            if (closed || failed) return;
            long now = SystemClock.uptimeMillis();
            try {
                if (batchGetter.invoke(model) != batch) return;
                int[] viewport = new int[4]; GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0);
                int w = viewport[2], h = viewport[3];
                if (w <= 0 || h <= 0) return;
                if (scene == null) {
                    String path = modelPath(model, 0, new IdentityHashMap<>());
                    if (path == null) throw new IllegalArgumentException("Native graphical model path missing");
                    scene = GraphicalDepthScene.read(path, (identity.which & 16) != 0);
                }
                if (memory == null || w != width || h != height) {
                    if (memory != null) {
                        GraphicalDepthPacket.invalidate(data);
                        SharedMemory.unmap(data);
                        SharedMemory oldMemory = memory;
                        memory = null;
                        data = null;
                        // Close after any queued register() Binder call on the FIFO exchange thread finishes.
                        exchange.execute(oldMemory::close);
                    }
                    width = w; height = h; registered = false; registerAt = 0; bufferGeneration++;
                    memory = SharedMemory.create("Dressroom-graphical-coverage", GraphicalDepthPacket.bytes(w, h));
                    data = memory.mapReadWrite().order(ByteOrder.nativeOrder());
                    GraphicalDepthPacket.initialize(data, w, h);
                    channelId = java.util.UUID.randomUUID().toString();
                }
                if (now >= registerAt) register();
                if (!GraphicalDepthPacket.wanted(data, (int) now) && GraphicalDepthPacket.sequence(data) != 0) {
                    if (gpu != null) { gpu.close(); gpu = null; }
                    return;
                }
                if (gpu == null) gpu = new GraphicalDepthGpu(loader, scene, instanceField.get(model));
                int nowMs = (int) now;
                if (nowMs == 0) nowMs = 1;
                int sequence = GraphicalDepthPacket.begin(data, nowMs);
                if (sequence == 0) return; // Reader copying pixels: never wait on the wallpaper GL thread.
                ByteBuffer pixels = data.duplicate(); pixels.position(GraphicalDepthPacket.HEADER);
                GraphicalDepthBounds.Box region = gpu.capture(batch, w, h, pixels.slice());
                GraphicalDepthPacket.finish(data, sequence, w, h, region.left(), h-region.top(), region.width(), region.height());
                if (!logged) { logged = true; android.util.Log.i(DressroomModule.TAG, "Native graphical depth frame: " + scene.source + " " + w + "x" + h + " preview=" + identity.preview); }
            } catch (Exception | LinkageError error) {
                failed = true;
                close();
                android.util.Log.w(DressroomModule.TAG, "Native graphical depth suspended; wallpaper render preserved", error);
            }
        }
        private void register() {
            registerAt = SystemClock.uptimeMillis() + (registered ? 5000 : 2000);
            int generation = bufferGeneration;
            Bundle message = new Bundle(); message.putBinder("owner", owner); message.putParcelable("memory", memory);
            message.putString("source", scene.source); message.putBoolean("preview", identity.preview);
            message.putInt("which", identity.which); message.putInt("wallpaper", identity.wallpaper);
            message.putInt("width", width); message.putInt("height", height);
            message.putString("channel", channelId);
            exchange.execute(() -> {
                if (closed || generation != bufferGeneration) return;
                try {
                    Bundle result = identity.context.getContentResolver().call(SettingsProvider.URI, GraphicalDepthBroker.REGISTER, null, message);
                    if (generation == bufferGeneration && !closed) registered = result != null && result.getBoolean("ready");
                    if (registered) RuntimeDiagnostics.observe(identity.context,"wallpaper",false);
                } catch (Exception ignored) {}
            });
        }
        public void close() {
            closed = true;
            try { if (gpu != null) gpu.close(); } catch (RuntimeException ignored) {}
            SharedMemory oldMemory = memory;
            if (oldMemory != null) {
                GraphicalDepthPacket.invalidate(data);
                SharedMemory.unmap(data);
                memory = null;
                data = null;
            }
            exchange.execute(() -> {
                try { Bundle message = new Bundle(); message.putBinder("owner", owner);
                    identity.context.getContentResolver().call(SettingsProvider.URI, GraphicalDepthBroker.REMOVE, null, message);
                } catch (Exception ignored) {}
                if (oldMemory != null) oldMemory.close();
            });
        }
    }
    static Field fieldByType(Class<?> owner, Class<?> wanted) throws NoSuchFieldException {
        Field found = null;
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType() != wanted) continue;
            if (found != null) throw new NoSuchFieldException("Ambiguous native type " + wanted.getName());
            found = field; field.setAccessible(true);
        }
        return found;
    }
    private static String modelPath(Object value, int depth, IdentityHashMap<Object, Boolean> seen) throws Exception {
        if (value == null || depth > 6 || seen.size() > 200 || seen.put(value, true) != null) return null;
        if (value instanceof String text) return text.endsWith(".g3dj") && new java.io.File(text).isFile() ? text : null;
        Class<?> type = value.getClass();
        if (type.isArray() || value instanceof Map || value instanceof Iterable || type.isEnum()
                || type.getName().startsWith("java.") || type.getName().startsWith("android.")
                || type.getName().startsWith("com.badlogic.")) return null;
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
            field.setAccessible(true);
            String path = modelPath(field.get(value), depth + 1, seen);
            if (path != null) return path;
        }
        return null;
    }
}
