package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.ContextWrapper;
import android.opengl.*;
import dalvik.system.PathClassLoader;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Isolated EGL/real-libGDX probe. Does not connect to, apply, or restart a wallpaper engine. */
public final class GraphicalDepthGpuProbe {
    private static ClassLoader loader;
    private static Class<?> type(String name) throws Exception { return Class.forName("com.badlogic.gdx." + name, true, loader); }
    private static void set(Object value, String field, Object data) throws Exception { value.getClass().getField(field).set(value, data); }
    private static Object get(Object value, String field) throws Exception { return value.getClass().getField(field).get(value); }
    private static Object call(Object value, String method) throws Exception { return value.getClass().getMethod(method).invoke(value); }
    private static Object proxy(Class<?> type) {
        return Proxy.newProxyInstance(loader, new Class[]{type}, (object, method, args) -> {
            if (method.getName().equals("getType")) return Enum.valueOf((Class) method.getReturnType(), "Android");
            if (method.getName().equals("getWidth") || method.getName().equals("getBackBufferWidth")) return 1440;
            if (method.getName().equals("getHeight") || method.getName().equals("getBackBufferHeight")) return 3120;
            if (method.getName().equals("supportsExtension") || method.getName().equals("canRender")) return true;
            Class<?> result = method.getReturnType();
            if (result == boolean.class) return false;
            if (result == int.class) return 0;
            if (result == long.class) return 0L;
            if (result == float.class) return 0f;
            if (result == double.class) return 0d;
            return null;
        });
    }
    public static void main(String[] args) throws Exception {
        Context system = (Context) Class.forName("android.app.ActivityThread").getMethod("getSystemContext")
                .invoke(Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null));
        run(system, args[0]);
        System.exit(0);
    }
    public static void run(Context system, String directory) throws Exception {
        Context app = system.createPackageContext("com.samsung.android.wallpaper.live", Context.CONTEXT_IGNORE_SECURITY);
        String apk = app.getApplicationInfo().sourceDir;
        loader = new PathClassLoader(apk, apk + "!/lib/arm64-v8a", ClassLoader.getSystemClassLoader());
        Set<Class<?>> owners = new HashSet<>();
        for (DexSignatures.Body body : DexSignatures.find(loader, Set.of("create scene = ")))
            if (body.name().equals("create") && body.parameters().isEmpty()) owners.add(body.loadOwner(loader));
        if (owners.size() != 1) throw new AssertionError("Renderer signature: " + owners.size());
        Class<?> renderer = owners.iterator().next();
        Class<?> engine = Class.forName("com.samsung.android.wallpaper.live.graphical.GraphicalWallpaperService$onCreateEngine$engine$1", false, loader);
        if (GraphicalDepthPublisher.fieldByType(engine, renderer) == null) throw new AssertionError("Engine renderer binding");
        engine.getMethod("getSourceWhich"); engine.getMethod("isPreview");
        System.out.println("Graphical renderer/engine signature passes: " + renderer.getName());

        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (!EGL14.eglInitialize(display, new int[2], 0, new int[2], 0)) throw new AssertionError("EGL initialization");
        EGLConfig[] configs = new EGLConfig[1]; int[] count = new int[1];
        int[] attributes = {EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_NONE};
        EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0);
        if (count[0] == 0) throw new AssertionError("EGL3 configuration");
        EGLContext context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
        EGLSurface surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                new int[]{EGL14.EGL_WIDTH, 32, EGL14.EGL_HEIGHT, 32, EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw new AssertionError("EGL current");
        try {
            type("utils.GdxNativesLoader").getMethod("load").invoke(null);
            Class<?> gdx = type("Gdx");
            Object gl = type("backends.android.AndroidGL30").getConstructor().newInstance();
            gdx.getField("gl").set(null, gl); gdx.getField("gl20").set(null, gl); gdx.getField("gl30").set(null, gl);
            Object files = type("backends.android.DefaultAndroidFiles").getConstructor(android.content.res.AssetManager.class, ContextWrapper.class, boolean.class)
                    .newInstance(app.getAssets(), new ContextWrapper(system), false);
            gdx.getField("files").set(null, files);
            gdx.getField("app").set(null, proxy(type("Application")));
            gdx.getField("graphics").set(null, proxy(type("Graphics")));
            int inspected = 0;
            for (File pack : Objects.requireNonNull(new File(directory).listFiles(File::isDirectory)))
                if (pack.getName().startsWith("com.samsung.android.wallpaper.content.")) { inspect(pack); inspected++; }
            if (inspected != 8) throw new AssertionError("Expected eight packs, found " + inspected);
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) throw new AssertionError("Unexpected GL error");
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, context); EGL14.eglTerminate(display);
        }
        System.out.println("All graphical GPU coverage probes passed");
    }
    private static void inspect(File pack) throws Exception {
        File modelFile = Arrays.stream(Objects.requireNonNull(new File(pack, "models").listFiles()))
                .filter(f -> f.getName().endsWith(".g3dj")).findFirst().orElseThrow();
        GraphicalDepthScene scene = GraphicalDepthScene.read(modelFile.getPath(), false);
        Object json = type("utils.JsonReader").getConstructor().newInstance();
        Object loaderObject = type("graphics.g3d.loader.G3dModelLoader").getConstructor(type("utils.BaseJsonReader")).newInstance(json);
        Object file = type("files.FileHandle").getConstructor(File.class).newInstance(modelFile);
        Object textureProvider = Proxy.newProxyInstance(loader, new Class[]{type("graphics.g3d.utils.TextureProvider")}, (o,m,a) -> {
            Object textureFile = type("files.FileHandle").getConstructor(File.class).newInstance(new File((String) a[0]));
            return type("graphics.Texture").getConstructor(type("files.FileHandle")).newInstance(textureFile);
        });
        Object model = loaderObject.getClass().getMethod("loadModel", type("files.FileHandle"), type("graphics.g3d.utils.TextureProvider")).invoke(loaderObject, file, textureProvider);
        Object instance = type("graphics.g3d.ModelInstance").getConstructor(type("graphics.g3d.Model")).newInstance(model);
        // These balls spawn outside the frustum and roll into it. Test a visible physics pose.
        if (scene.source.endsWith("basketball85") || scene.source.endsWith("tennis85")) {
            for (String id : scene.subjects) {
                Object node = instance.getClass().getMethod("getNode", String.class, boolean.class).invoke(instance, id, true);
                set(get(node, "translation"), "x", 0f);
            }
            call(instance, "calculateTransforms");
        }
        Object camera = camera(new File(pack, "wallpaper.xml"));
        Object batch = type("graphics.g3d.ModelBatch").getConstructor(type("graphics.g3d.utils.ShaderProvider"))
                .newInstance(Proxy.newProxyInstance(loader, new Class[]{type("graphics.g3d.utils.ShaderProvider")}, (o,m,a) ->
                        m.getName().equals("getShader") ? proxy(type("graphics.g3d.Shader")) : null));
        batch.getClass().getMethod("begin", type("graphics.Camera")).invoke(batch, camera);
        batch.getClass().getMethod("render", type("graphics.g3d.RenderableProvider")).invoke(batch, instance);
        try (GraphicalDepthGpu gpu = new GraphicalDepthGpu(loader, scene, instance)) {
            ByteBuffer pixels = ByteBuffer.allocateDirect(1440 * 3120 * 4);
            GLES20.glViewport(2, 3, 32, 30); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glColorMask(true, false, true, false);
            GraphicalDepthBounds.Box tile = gpu.capture(batch, 1440, 3120, pixels);
            int visible = alphaCount(pixels,tile.width()*tile.height());
            if (visible == 0) {
                int rgb = 0; for (int i=0;i<pixels.capacity();i+=4) if (pixels.get(i)!=0) rgb++;
                System.out.println("Coverage diagnostic: rgb="+rgb+" GL="+GLES20.glGetError()+" camera="+get(camera,"position")+" projection="+get(camera,"combined"));
                for (Object material : (Iterable<?>) get(instance,"materials")) System.out.println("Material "+material);
            }
            if (visible == 0) throw new AssertionError(scene.source + " has no coverage");
            ByteBuffer full = ByteBuffer.allocateDirect(pixels.capacity());
            gpu.captureRegion(batch,1440,3120,full,GraphicalDepthBounds.full(1440,3120));
            for(int y=0;y<3120;y++) for(int x=0;x<1440;x++) {
                int expected=full.get((y*1440+x)*4+3)&255;
                int actual=x>=tile.left()&&x<tile.right()&&y>=tile.bottom()&&y<tile.top()
                        ? pixels.get(((y-tile.bottom())*tile.width()+x-tile.left())*4+3)&255:0;
                if(expected!=actual) throw new AssertionError("Projected region lost coverage at "+x+","+y+" for "+scene.source);
            }
            System.out.println(scene.source+" region="+tile.width()+"x"+tile.height()+" matches full-resolution coverage");
            long total = 0, slowest = 0;
            for (int i=0;i<4;i++) {
                pixels.clear(); long start = System.nanoTime(); gpu.capture(batch,1440,3120,pixels);
                long elapsed = System.nanoTime()-start; total += elapsed; slowest=Math.max(slowest,elapsed);
            }
            System.out.println(scene.source + " warmed coverage meanUs=" + total/4000 + " maxUs="+slowest/1000);
            int[] viewport = new int[4], colors = new int[4]; GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0); GLES20.glGetIntegerv(GLES20.GL_COLOR_WRITEMASK, colors, 0);
            if (!Arrays.equals(viewport, new int[]{2,3,32,30}) || !Arrays.equals(colors,new int[]{1,0,1,0}) || !GLES20.glIsEnabled(GLES20.GL_BLEND)) throw new AssertionError("Native GL state was changed");
            if (scene.source.endsWith("geometry85")) {
                int before = 31*alphaHash(pixels,tile.width()*tile.height())+tile.hashCode();
                camera.getClass().getMethod("translate",float.class,float.class,float.class).invoke(camera,100f,0f,0f);
                call(camera,"update"); pixels.clear(); GraphicalDepthBounds.Box changed=gpu.capture(batch,1440,3120,pixels);
                if (before == 31*alphaHash(pixels,changed.width()*changed.height())+changed.hashCode()) throw new AssertionError("Camera tilt pose was ignored");
            }
            // Material alpha changes must keep the same node classification and clear the cut.
            for (Object material : (Iterable<?>) get(instance, "materials")) {
                long diffuse = type("graphics.g3d.attributes.ColorAttribute").getField("Diffuse").getLong(null);
                Object color = material.getClass().getMethod("get", long.class).invoke(material, diffuse);
                if (color != null) set(get(color,"color"), "a", 0f);
            }
            pixels.clear(); GraphicalDepthBounds.Box empty=gpu.capture(batch, 1440, 3120, pixels);
            if (!empty.empty() && alphaCount(pixels,empty.width()*empty.height()) != 0) throw new AssertionError("AOD opacity left stale subject coverage");
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) throw new AssertionError("Coverage GL error: " + scene.source);
            System.out.println(scene.source + " coverage=" + visible + "; opacity and GL restore pass");
        } finally { call(batch, "dispose"); call(model, "dispose"); }
    }
    private static int alphaCount(ByteBuffer pixels,int countPixels) { int count=0; for (int i=3;i<countPixels*4;i+=4) if ((pixels.get(i)&255)>0) count++; return count; }
    private static int alphaHash(ByteBuffer pixels,int countPixels) { int hash=1; for (int i=3;i<countPixels*4;i+=4) hash=31*hash+pixels.get(i); return hash; }
    private static Object camera(File xml) throws Exception {
        Map<String,String> values = new HashMap<>(); boolean phone=false;
        try (FileInputStream input = new FileInputStream(xml)) {
            org.xmlpull.v1.XmlPullParser parser = android.util.Xml.newPullParser(); parser.setInput(input, "UTF-8");
            for (int e=parser.next();e!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT;e=parser.next()) {
                if(e!=org.xmlpull.v1.XmlPullParser.START_TAG) continue;
                if(parser.getName().equals("formfactor")) phone="phone".equals(parser.getAttributeValue(null,"type"));
                if(phone && parser.getName().equals("camera")) { for(int i=0;i<parser.getAttributeCount();i++) values.put(parser.getAttributeName(i),parser.getAttributeValue(i)); break; }
            }
        }
        Object camera = type("graphics." + (values.get("type").equals("perspective") ? "PerspectiveCamera" : "OrthographicCamera")).getConstructor().newInstance();
        float scale=Float.parseFloat(values.getOrDefault("orthographicScale","1"));
        set(camera,"viewportWidth",1440f*scale); set(camera,"viewportHeight",3120f*scale);
        set(camera,"near",Float.parseFloat(values.get("near"))); set(camera,"far",Float.parseFloat(values.get("far")));
        if(values.containsKey("fov")) set(camera,"fieldOfView",Float.parseFloat(values.get("fov")));
        for(String name : new String[]{"position","direction","up"}) {
            String[] parts=values.get(name).replace("(","").replace(")","").split(",");
            get(camera,name).getClass().getMethod("set",float.class,float.class,float.class).invoke(get(camera,name),Float.parseFloat(parts[0].trim()),Float.parseFloat(parts[1].trim()),Float.parseFloat(parts[2].trim()));
        }
        call(camera,"update"); return camera;
    }
}
