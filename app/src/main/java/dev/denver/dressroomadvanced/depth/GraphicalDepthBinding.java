package dev.denver.dressroomadvanced;

import android.content.Context;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Resolve the native physical scene from semantic types and the renderer log contract. */
final class GraphicalDepthBinding {
    record Geometry(float[] positions, short[] indices) {}
    record Part(Geometry geometry, int offset, int count, float[] transform, float opacity) {}
    record Frame(int width, int height, List<Part> parts) {}
    final Constructor<?> constructor;
    final Method render, begin, end;
    final int whichArgument, callbackArgument;
    private final Field state, model, physics, bodies, shaders, combined, matrixValues;
    private final Class<?> nodeType, rigidBodyType;
    private final Method getNode, inverseMass, materialGet;
    private final long blendingType, diffuseType, textureType;
    private final Map<Object, Geometry> geometry = new WeakHashMap<>();
    private final Map<Class<?>, Field> bodyFields = new HashMap<>();

    GraphicalDepthBinding(ClassLoader loader) throws Exception {
        Set<Class<?>> renderers = new LinkedHashSet<>();
        for (DexSignatures.Body body : DexSignatures.find(loader, Set.of("GraphicalRenderer_"))) {
            Class<?> candidate = body.loadOwner(loader);
            try {
                Method method = candidate.getDeclaredMethod("render");
                if (method.getReturnType() != void.class) continue;
                renderers.add(candidate);
            } catch (NoSuchMethodException ignored) { }
        }
        if (renderers.size() != 1) throw new ClassNotFoundException("Expected one graphical renderer: " + renderers.size());
        Class<?> renderer = renderers.iterator().next();
        render = renderer.getDeclaredMethod("render");
        Set<DexSignatures.Member> modelReads = new LinkedHashSet<>();
        for (DexSignatures.Read read : DexSignatures.body(render).reads())
            if (read.field().type().equals("Lcom/badlogic/gdx/graphics/g3d/ModelInstance;"))
                modelReads.add(read.field());
        if (modelReads.size() != 1) throw new NoSuchFieldException("Ambiguous graphical model instance");
        model = modelReads.iterator().next().field(loader);
        state = field(renderer, type -> type == model.getDeclaringClass());
        Class<?> world = Class.forName("com.badlogic.gdx.physics.bullet.dynamics.btDiscreteDynamicsWorld", false, loader);
        physics = field(state.getType(), type -> hasField(type, world));
        bodies = field(physics.getType(), type -> type == LinkedHashMap.class);
        shaders = field(state.getType(), type -> type == HashMap.class);
        Class<?> camera = Class.forName("com.badlogic.gdx.graphics.Camera", false, loader);
        combined = camera.getField("combined");
        matrixValues = combined.getType().getField("val");
        Class<?> batch = Class.forName("com.badlogic.gdx.graphics.g3d.ModelBatch", false, loader);
        begin = batch.getMethod("begin", camera); end = batch.getMethod("end");
        nodeType = Class.forName("com.badlogic.gdx.graphics.g3d.model.Node", false, loader);
        getNode = model.getType().getMethod("getNode", String.class, boolean.class);
        rigidBodyType = Class.forName("com.badlogic.gdx.physics.bullet.dynamics.btRigidBody", false, loader);
        inverseMass = rigidBodyType.getMethod("getInvMass");
        Class<?> material = Class.forName("com.badlogic.gdx.graphics.g3d.Material", false, loader);
        materialGet = material.getMethod("get", long.class);
        blendingType = Class.forName("com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute", false, loader).getField("Type").getLong(null);
        diffuseType = Class.forName("com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute", false, loader).getField("Diffuse").getLong(null);
        textureType = Class.forName("com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute", false, loader).getField("Diffuse").getLong(null);
        Constructor<?> selected = null;
        int which = -1, callback = -1;
        for (Constructor<?> candidate : renderer.getDeclaredConstructors()) {
            Class<?>[] types = candidate.getParameterTypes();
            if (types.length == 0 || types[0] != Context.class) continue;
            int ints = 0, intAt = -1, callbackAt = -1;
            for (int i = 0; i < types.length; i++) {
                if (types[i] == int.class) { ints++; intAt = i; }
                if (types[i].getName().equals("com.samsung.android.wallpaper.live.editor.sdk.interfaces.graphical.callback.IGraphicalCallback")) callbackAt = i;
            }
            if (ints != 1 || callbackAt < 0) continue;
            if (selected != null) throw new NoSuchMethodException("Ambiguous graphical constructor");
            selected = candidate; which = intAt; callback = callbackAt;
        }
        if (selected == null) throw new NoSuchMethodException("Graphical renderer identity unavailable");
        constructor = selected; constructor.setAccessible(true);
        whichArgument = which; callbackArgument = callback;
    }

    Frame capture(Object renderer, Object camera, int width, int height) throws Exception {
        Object holder = state.get(renderer);
        if (holder == null || camera == null || width <= 0 || height <= 0) return null;
        // Custom vertex programs can deform geometry. Never guess their silhouette.
        Object custom = shaders.get(holder);
        if (!(custom instanceof Map<?, ?> customShaders) || !customShaders.isEmpty()) return null;
        Object scene = model.get(holder), world = physics.get(holder);
        if (scene == null || world == null) return null;
        Object rawBodies = bodies.get(world);
        if (!(rawBodies instanceof Map<?, ?> entries)) return null;
        float[] viewProjection = values(combined.get(camera));
        float[] instanceTransform = values(Reflect.field(scene, "transform"));
        List<Part> parts = new ArrayList<>();
        boolean physical = false;
        for (var entry : entries.entrySet()) {
            if (!(entry.getKey() instanceof String id) || entry.getValue() == null) continue;
            Object value = entry.getValue();
            Field bodyField = bodyFields.get(value.getClass());
            if (bodyField == null) {
                bodyField = field(value.getClass(), type -> type == rigidBodyType);
                bodyFields.put(value.getClass(), bodyField);
            }
            Object body = bodyField.get(value);
            if (body == null) continue;
            float mass = ((Number) inverseMass.invoke(body)).floatValue();
            if (!(mass > 0f) || !Float.isFinite(mass)) continue;
            physical = true;
            Object node = getNode.invoke(scene, id, true);
            if (node == null || !nodeType.isInstance(node)) return null;
            if (!collect(node, instanceTransform, viewProjection, parts, 0)) return null;
        }
        if (!physical) return null;
        return new Frame(width, height, List.copyOf(parts));
    }

    private boolean collect(Object node, float[] instance, float[] camera, List<Part> parts, int depth)
            throws Exception {
        if (depth > 32 || parts.size() > 64) return false;
        float[] world = MeshProjection.multiply(instance, values(Reflect.field(node, "globalTransform")));
        float[] transform = MeshProjection.multiply(camera, world);
        for (Object part : (Iterable<?>) Reflect.field(node, "parts")) {
            if (!Boolean.TRUE.equals(Reflect.field(part, "enabled"))) continue;
            if (Reflect.field(part, "bones") != null) return false;
            Object material = Reflect.field(part, "material");
            if (materialGet.invoke(material, textureType) != null) return false;
            float opacity = 1f;
            Object blend = materialGet.invoke(material, blendingType);
            if (blend != null) opacity *= ((Number) Reflect.field(blend, "opacity")).floatValue();
            Object color = materialGet.invoke(material, diffuseType);
            if (color != null) opacity *= ((Number) Reflect.field(Reflect.field(color, "color"), "a")).floatValue();
            Object meshPart = Reflect.field(part, "meshPart");
            if (((Number) Reflect.field(meshPart, "primitiveType")).intValue() != 4) return false;
            Object mesh = Reflect.field(meshPart, "mesh");
            Geometry cached = geometry.get(mesh);
            if (cached == null) { cached = readMesh(mesh); geometry.put(mesh, cached); }
            parts.add(new Part(cached, ((Number) Reflect.field(meshPart, "offset")).intValue(),
                    ((Number) Reflect.field(meshPart, "size")).intValue(), transform,
                    Math.max(0f, Math.min(1f, opacity))));
        }
        for (Object child : (Iterable<?>) Reflect.call(node, "getChildren"))
            if (!collect(child, instance, camera, parts, depth + 1)) return false;
        return true;
    }

    private Geometry readMesh(Object mesh) throws Exception {
        int count = ((Number) Reflect.call(mesh, "getNumVertices")).intValue();
        int indexCount = ((Number) Reflect.call(mesh, "getNumIndices")).intValue();
        int stride = ((Number) Reflect.call(mesh, "getVertexSize")).intValue() / 4;
        if (count <= 0 || count > 100_000 || indexCount <= 0 || indexCount > 300_000
                || stride < 3 || stride > 64) throw new IllegalArgumentException("Graphical mesh exceeds budget");
        Object position = Reflect.call(Reflect.call(mesh, "getVertexAttributes"), "findByUsage", 1);
        if (position == null) throw new IllegalArgumentException("Mesh has no position attribute");
        int offset = ((Number) Reflect.field(position, "offset")).intValue() / 4;
        if (offset < 0 || offset + 3 > stride) throw new IllegalArgumentException("Bad position layout");
        float[] raw = new float[count * stride], xyz = new float[count * 3];
        short[] indices = new short[indexCount];
        mesh.getClass().getMethod("getVertices", float[].class).invoke(mesh, (Object) raw);
        mesh.getClass().getMethod("getIndices", short[].class).invoke(mesh, (Object) indices);
        for (int i = 0; i < count; i++) System.arraycopy(raw, i * stride + offset, xyz, i * 3, 3);
        return new Geometry(xyz, indices);
    }

    private float[] values(Object matrix) throws IllegalAccessException {
        float[] result = ((float[]) matrixValues.get(matrix)).clone();
        if (result.length != 16) throw new IllegalArgumentException("Bad native transform");
        return result;
    }
    private static boolean hasField(Class<?> type, Class<?> expected) {
        if (type.getName().startsWith("java.") || type.isPrimitive()) return false;
        for (Field field : type.getDeclaredFields()) if (field.getType() == expected) return true;
        return false;
    }
    private static Field field(Class<?> owner, java.util.function.Predicate<Class<?>> accepts)
            throws NoSuchFieldException {
        Field result = null;
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !accepts.test(field.getType())) continue;
                if (result != null) throw new NoSuchFieldException("Ambiguous graphical field contract");
                result = field;
            }
        }
        if (result == null) throw new NoSuchFieldException("Missing graphical field contract");
        result.setAccessible(true); return result;
    }
}
