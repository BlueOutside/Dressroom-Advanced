package dev.denver.dressroomadvanced;

import android.opengl.GLES20;
import android.opengl.GLES30;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/** Coverage-only pass in the owning GL context. Never invokes a Samsung shader/animation twice. */
final class GraphicalDepthGpu implements AutoCloseable {
    private final ClassLoader loader;
    private final GraphicalDepthScene scene;
    private final Map<Key, Boolean> parts = new HashMap<>();
    private final Map<Key, float[]> partBounds = new HashMap<>();
    private final Map<Object, Boolean> opaqueTextures = new IdentityHashMap<>();
    private final Map<String, Field> fields = new HashMap<>();
    private final Map<String, Method> methods = new HashMap<>();
    private final java.util.Set<String> absentDefaults = new java.util.HashSet<>();
    private final Class<?> shaderType, matrixType;
    private final long diffuse, blending, depthTest, cullFace, textureDiffuse;
    private Object shader;
    private int fbo, texture, depth, width, height;
    private record Key(String id, Object material) {
        @Override public int hashCode() { return 31 * id.hashCode() + System.identityHashCode(material); }
        @Override public boolean equals(Object other) { return other instanceof Key key && id.equals(key.id) && material == key.material; }
    }

    GraphicalDepthGpu(ClassLoader loader, GraphicalDepthScene scene, Object instance) throws Exception {
        this.loader = loader; this.scene = scene;
        shaderType = Class.forName("com.badlogic.gdx.graphics.glutils.ShaderProgram", false, loader);
        matrixType = Class.forName("com.badlogic.gdx.math.Matrix4", false, loader);
        diffuse = constant("ColorAttribute", "Diffuse"); blending = constant("BlendingAttribute", "Type");
        depthTest = constant("DepthTestAttribute", "Type"); cullFace = constant("IntAttribute", "CullFace");
        textureDiffuse = constant("TextureAttribute", "Diffuse");
        for (Object node : iterable(get(instance, "nodes"))) collect(node, false);
        if (!parts.containsValue(true)) throw new IllegalArgumentException("No classified graphical subject parts");
    }
    private long constant(String type, String field) throws Exception {
        return Class.forName("com.badlogic.gdx.graphics.g3d.attributes." + type, false, loader).getField(field).getLong(null);
    }
    private void collect(Object node, boolean parentSubject) throws Exception {
        String id = (String) get(node, "id");
        boolean subject = (parentSubject || scene.subjects.contains(id)) && !scene.excluded.contains(id);
        for (Object part : iterable(get(node, "parts"))) {
            Object material = get(part, "material"), mesh = get(part, "meshPart");
            call(mesh, "update");
            String materialId = (String) get(material, "id");
            boolean foreground = subject && !scene.shaders.contains(materialId);
            Key key = new Key((String) get(mesh, "id"), material);
            Object center = get(mesh, "center"), half = get(mesh, "halfExtents");
            partBounds.put(key, new float[]{(float)get(center,"x"),(float)get(center,"y"),(float)get(center,"z"),
                    (float)get(half,"x"),(float)get(half,"y"),(float)get(half,"z")});
            Boolean previous = parts.putIfAbsent(key, foreground);
            if (previous != null && previous != foreground) throw new IllegalArgumentException("Ambiguous shared graphical part");
            if (foreground) {
                if (get(part, "bones") != null) throw new IllegalArgumentException("Skinned graphical subject not supported");
                validateTexture(material);
            }
        }
        for (Object child : iterable(call(node, "getChildren"))) collect(child, subject);
    }
    private void validateTexture(Object material) throws Exception {
        Object attribute = attribute(material, textureDiffuse);
        if (attribute == null) return;
        Object texture = get(get(attribute, "textureDescription"), "texture");
        if (opaqueTextures.containsKey(texture)) return;
        Object data = call(texture, "getTextureData");
        Object file = call(data, "getFileHandle");
        String path = (String) call(file, "path");
        // All audited foreground textures are opaque RGB PNGs. Preserve this guard for modified packs.
        try (java.io.InputStream input = new java.io.FileInputStream(path)) {
            byte[] header = input.readNBytes(26);
            if (header.length != 26 || header[0] != (byte) 137 || header[1] != 'P'
                    || header[25] != 2) throw new IllegalArgumentException("Graphical subject texture alpha not supported");
        }
        opaqueTextures.put(texture, true);
    }
    GraphicalDepthBounds.Box capture(Object batch, int w, int h, ByteBuffer destination) throws Exception {
        GraphicalDepthBounds.Box bounds = bounds(batch, w, h);
        if (bounds.empty()) bounds = new GraphicalDepthBounds.Box(0,0,0,0);
        captureRegion(batch,w,h,destination,bounds);
        return bounds;
    }
    void captureRegion(Object batch, int w, int h, ByteBuffer destination, GraphicalDepthBounds.Box bounds) throws Exception {
        if (bounds.left()<0 || bounds.bottom()<0 || bounds.right()>w || bounds.top()>h)
            throw new IllegalArgumentException("Coverage region outside viewport");
        String version = GLES20.glGetString(GLES20.GL_VERSION);
        if (version == null || !version.startsWith("OpenGL ES 3")) throw new IllegalStateException("Graphical coverage needs the native GLES3 context");
        State state = new State();
        try {
            if (bounds.empty()) return;
            ensure(w, h);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glViewport(0, 0, w, h);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            GLES20.glScissor(bounds.left(), bounds.bottom(), bounds.width(), bounds.height());
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glColorMask(true, true, true, true); GLES20.glDepthMask(true);
            GLES20.glClearColor(0, 0, 0, 0); GLES20.glClearDepthf(1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
            call(shader, "bind");
            Object camera = call(batch, "getCamera");
            uniform("u_projViewTrans", get(camera, "combined"));
            Object renderables = get(batch, "renderables");
            Object sorter = call(batch, "getRenderableSorter");
            sorter.getClass().getMethod("sort", Class.forName("com.badlogic.gdx.graphics.Camera", false, loader),
                    Class.forName("com.badlogic.gdx.utils.Array", false, loader)).invoke(sorter, camera, renderables);
            int count = 0;
            for (Object renderable : iterable(renderables)) {
                if (++count > 2048) throw new IllegalArgumentException("Too many graphical parts");
                Object material = get(renderable, "material"), mesh = get(renderable, "meshPart");
                Boolean subject = parts.get(new Key((String) get(mesh, "id"), material));
                if (subject == null) throw new IllegalArgumentException("Unclassified runtime graphical part");
                Object test = attribute(material, depthTest);
                boolean depthWrite = test == null || (boolean) get(test, "depthMask");
                if (!subject && !depthWrite) continue;
                Object nativeShader = get(renderable, "shader");
                int func = test == null ? shaderDefault(nativeShader, "getDefaultDepthFunc", GLES20.GL_LEQUAL) : (int) get(test, "depthFunc");
                toggle(GLES20.GL_DEPTH_TEST, func != 0); GLES20.glDepthFunc(func == 0 ? GLES20.GL_LEQUAL : func);
                GLES20.glDepthMask(depthWrite);
                GLES20.glDepthRangef(test == null ? 0 : (float) get(test, "depthRangeNear"),
                        test == null ? 1 : (float) get(test, "depthRangeFar"));
                Object cull = attribute(material, cullFace);
                int face = cull == null ? shaderDefault(nativeShader, "getDefaultCullFace", GLES20.GL_BACK) : (int) get(cull, "value");
                toggle(GLES20.GL_CULL_FACE, face != 0); if (face != 0) GLES20.glCullFace(face);
                float alpha = subject ? 1 : 0;
                if (subject) {
                    Object color = attribute(material, diffuse), blend = attribute(material, blending);
                    if (color != null) alpha *= (float) get(get(color, "color"), "a");
                    if (blend != null) alpha *= (float) get(blend, "opacity");
                }
                uniform("u_worldTrans", get(renderable, "worldTransform"));
                shaderType.getMethod("setUniformf", String.class, float.class).invoke(shader, "u_alpha", Math.max(0, Math.min(1, alpha)));
                // MeshPart.render binds/unbinds libGDX's own VBO/VAO; no CPU vertex copying per frame.
                mesh.getClass().getMethod("render", shaderType).invoke(mesh, shader);
            }
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1);
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0);
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0);
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0);
            GLES20.glReadPixels(bounds.left(), bounds.bottom(), bounds.width(), bounds.height(), GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, destination);
        } finally { state.restore(); }
    }
    private GraphicalDepthBounds.Box bounds(Object batch, int w, int h) throws Exception {
        GraphicalDepthBounds.Box result = new GraphicalDepthBounds.Box(0,0,0,0);
        float[] projection = (float[]) get(get(call(batch,"getCamera"),"combined"),"val");
        for (Object renderable : iterable(get(batch,"renderables"))) {
            Object material=get(renderable,"material"),mesh=get(renderable,"meshPart");
            if (!Boolean.TRUE.equals(parts.get(new Key((String)get(mesh,"id"),material)))) continue;
            Object color=attribute(material,diffuse),blend=attribute(material,blending);
            if ((color!=null && (float)get(get(color,"color"),"a")<=0) || (blend!=null && (float)get(blend,"opacity")<=0)) continue;
            float[] box = partBounds.get(new Key((String)get(mesh,"id"),material));
            if (box == null) return GraphicalDepthBounds.full(w,h);
            result=result.union(GraphicalDepthBounds.project(projection,(float[])get(get(renderable,"worldTransform"),"val"),
                    box[0],box[1],box[2],box[3],box[4],box[5],w,h));
        }
        return result;
    }
    private void ensure(int w, int h) throws Exception {
        if (shader == null) {
            shader = shaderType.getConstructor(String.class, String.class).newInstance(
                    "attribute vec3 a_position; uniform mat4 u_projViewTrans; uniform mat4 u_worldTrans; void main(){gl_Position=u_projViewTrans*u_worldTrans*vec4(a_position,1.0);}",
                    "#ifdef GL_ES\nprecision mediump float;\n#endif\nuniform float u_alpha; void main(){gl_FragColor=vec4(1.0,1.0,1.0,u_alpha);}");
            if (!(boolean) call(shader, "isCompiled")) throw new IllegalStateException("Graphical coverage shader compilation failed: " + call(shader, "getLog"));
        }
        if (fbo != 0 && w == width && h == height) return;
        releaseBuffers(); width = w; height = h;
        int[] id = new int[1];
        GLES20.glGenFramebuffers(1, id, 0); fbo = id[0];
        GLES20.glGenTextures(1, id, 0); texture = id[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0);
        GLES20.glGenRenderbuffers(1, id, 0); depth = id[0];
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, depth);
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, w, h);
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, depth);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Graphical coverage framebuffer incomplete");
    }
    private void uniform(String name, Object matrix) throws Exception { shaderType.getMethod("setUniformMatrix", String.class, matrixType).invoke(shader, name, matrix); }
    private Object attribute(Object material, long type) throws Exception { return material.getClass().getMethod("get", long.class).invoke(material, type); }
    private int shaderDefault(Object nativeShader, String method, int fallback) throws Exception {
        String key = nativeShader.getClass().getName() + ":" + method;
        if (absentDefaults.contains(key)) return fallback;
        try { return (int) call(nativeShader, method); }
        catch (NoSuchMethodException unavailable) { absentDefaults.add(key); return fallback; }
    }
    private Object get(Object target, String name) throws Exception {
        String key = target.getClass().getName() + ":" + name;
        Field field = fields.get(key);
        if (field == null) {
            for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
                try { field = type.getDeclaredField(name); field.setAccessible(true); break; } catch (NoSuchFieldException ignored) {}
            }
            if (field == null) throw new NoSuchFieldException(key);
            fields.put(key, field);
        }
        return field.get(target);
    }
    private Object call(Object target, String name) throws Exception {
        String key = target.getClass().getName() + ":" + name;
        Method method = methods.get(key);
        if (method == null) { method = target.getClass().getMethod(name); methods.put(key, method); }
        return method.invoke(target);
    }
    private static Iterable<?> iterable(Object object) { return (Iterable<?>) object; }
    private static void toggle(int cap, boolean enabled) { if (enabled) GLES20.glEnable(cap); else GLES20.glDisable(cap); }
    private void releaseBuffers() {
        if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
        if (texture != 0) GLES20.glDeleteTextures(1, new int[]{texture}, 0);
        if (depth != 0) GLES20.glDeleteRenderbuffers(1, new int[]{depth}, 0);
        fbo = texture = depth = 0;
    }
    public void close() {
        releaseBuffers();
        if (shader != null) { try { call(shader, "dispose"); } catch (Exception ignored) {} shader = null; }
    }
    /** Restore actual GL state too: Samsung's RenderContext may retain a state cache between passes. */
    private static final class State {
        final int program = integer(GLES20.GL_CURRENT_PROGRAM), framebuffer = integer(GLES30.GL_DRAW_FRAMEBUFFER_BINDING),
                readFramebuffer = integer(GLES30.GL_READ_FRAMEBUFFER_BINDING), pixelPack = integer(GLES30.GL_PIXEL_PACK_BUFFER_BINDING),
                rowLength = integer(GLES30.GL_PACK_ROW_LENGTH), skipRows = integer(GLES30.GL_PACK_SKIP_ROWS), skipPixels = integer(GLES30.GL_PACK_SKIP_PIXELS),
                renderbuffer = integer(GLES20.GL_RENDERBUFFER_BINDING), activeTexture = integer(GLES20.GL_ACTIVE_TEXTURE),
                texture = integer(GLES20.GL_TEXTURE_BINDING_2D), array = integer(GLES20.GL_ARRAY_BUFFER_BINDING),
                element = integer(GLES20.GL_ELEMENT_ARRAY_BUFFER_BINDING), vao = integer(GLES30.GL_VERTEX_ARRAY_BINDING),
                depthFunc = integer(GLES20.GL_DEPTH_FUNC), cullMode = integer(GLES20.GL_CULL_FACE_MODE),
                pack = integer(GLES20.GL_PACK_ALIGNMENT);
        final int[] viewport = integers(GLES20.GL_VIEWPORT, 4), colors = integers(GLES20.GL_COLOR_WRITEMASK, 4), scissorBox = integers(GLES20.GL_SCISSOR_BOX, 4);
        final float[] clear = floats(GLES20.GL_COLOR_CLEAR_VALUE, 4), range = floats(GLES20.GL_DEPTH_RANGE, 2), clearDepth = floats(GLES20.GL_DEPTH_CLEAR_VALUE, 1);
        final boolean blend = GLES20.glIsEnabled(GLES20.GL_BLEND), cull = GLES20.glIsEnabled(GLES20.GL_CULL_FACE),
                test = GLES20.glIsEnabled(GLES20.GL_DEPTH_TEST), scissor = GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST),
                write = integer(GLES20.GL_DEPTH_WRITEMASK) != 0;
        void restore() {
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, framebuffer); GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, readFramebuffer);
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, renderbuffer);
            GLES20.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]); GLES20.glUseProgram(program);
            GLES30.glBindVertexArray(vao); GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, array); GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, element);
            GLES20.glActiveTexture(activeTexture); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
            toggle(GLES20.GL_BLEND, blend); toggle(GLES20.GL_CULL_FACE, cull); toggle(GLES20.GL_DEPTH_TEST, test); toggle(GLES20.GL_SCISSOR_TEST, scissor);
            GLES20.glScissor(scissorBox[0],scissorBox[1],scissorBox[2],scissorBox[3]);
            GLES20.glDepthFunc(depthFunc); GLES20.glDepthMask(write); GLES20.glDepthRangef(range[0], range[1]); GLES20.glCullFace(cullMode);
            GLES20.glColorMask(colors[0] != 0, colors[1] != 0, colors[2] != 0, colors[3] != 0);
            GLES20.glClearColor(clear[0], clear[1], clear[2], clear[3]); GLES20.glClearDepthf(clearDepth[0]); GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, pack);
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pixelPack);
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, rowLength); GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, skipRows); GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, skipPixels);
        }
        static int integer(int name) { return integers(name, 1)[0]; }
        static int[] integers(int name, int count) { int[] values = new int[count]; GLES20.glGetIntegerv(name, values, 0); return values; }
        static float[] floats(int name, int count) { float[] values = new float[count]; GLES20.glGetFloatv(name, values, 0); return values; }
    }
}
