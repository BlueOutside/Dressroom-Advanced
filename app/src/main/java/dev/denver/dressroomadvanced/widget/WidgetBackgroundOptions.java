package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

final class WidgetBackgroundOptions {
    static final String CAMERA = "cameraWidgetBlur";
    static final String PICTURE_FRAME = "clearPictureFrameDim";
    private static final String CAMERA_COMPONENT =
            "com.sec.android.app.camera/com.sec.android.app.camera.setting.launcherwidget.CameraWidget";
    private static final String PICTURE_FRAME_PACKAGE = "com.samsung.android.widget.pictureframe";
    private static final Set<Class<?>> installed =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static volatile Context lastContext;
    private static Boolean lastCamera;
    private static Boolean lastPictureFrame;
    private static boolean observing;

    record Targets(
            Class<?> decorator,
            Field context,
            Field exclusionContext,
            Method excluded,
            Method component,
            Method dim) {}

    private WidgetBackgroundOptions() {}

    static Targets resolveTargets(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> decorator =
                Class.forName(
                        "com.samsung.android.app.facewidget.complication.ComplicationWidgetBackgroundDecorator",
                        false,
                        loader);
        Field context = NativeContract.field(decorator, "context", Context.class);
        Field exclusionContext = context;
        Method excluded = null;
        Method component = null;
        try {
            Class<?> widget =
                    Class.forName(
                            "com.samsung.android.clockpack.plugins.appwidget.SharedWidgetInfo",
                            false,
                            loader);
            try {
                excluded = NativeContract.method(decorator, "notSupportBlurBg", boolean.class, widget);
            } catch (NoSuchMethodException older) {
                // 8.0 decides whether to wrap the host before calling the decorator.
                Class<?> grid = Class.forName(WidgetEngine.GRID, false, loader);
                exclusionContext = NativeContract.field(grid, "context", Context.class);
                excluded = NativeContract.method(grid, "notSupportBlurBg", boolean.class, widget);
            }
            component = NativeContract.method(widget, "getComponentName", String.class);
        } catch (ReflectiveOperationException ignored) {
            excluded = null;
            component = null;
        }
        Method dim = null;
        try {
            dim = NativeContract.method(decorator, "getAODDimColor", Integer.class, String.class);
        } catch (NoSuchMethodException ignored) {
        }
        if (excluded == null && dim == null) {
            throw new NoSuchMethodException(
                    "Neither notSupportBlurBg nor getAODDimColor found on "
                            + decorator.getName());
        }
        return new Targets(decorator, context, exclusionContext, excluded, component, dim);
    }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        boolean editor = module.inEditorProcess();
        try (HookTransaction hooks = new HookTransaction()) {
            Targets targets = resolveTargets(loader);
            Class<?> decorator = targets.decorator();
            if (installed.contains(decorator)) return;
            Field context = targets.context();
            Method excluded = targets.excluded();
            Method component = targets.component();
            Method dim = targets.dim();
            if (excluded != null && component != null) {
                hooks.add(module.hook(excluded).setId("dressroom-advanced.camera-widget-background")
                        .intercept(chain -> {
                            Object nativeResult = chain.proceed();
                            if (!Boolean.TRUE.equals(nativeResult)) return nativeResult;
                            try {
                                Context owner = (Context) targets.exclusionContext().get(chain.getThisObject());
                                observe(owner, editor);
                                if (owner != null
                                        && CAMERA_COMPONENT.equals(component.invoke(chain.getArg(0)))
                                        && RuntimeExtras.enabled(owner, CAMERA)
                                        && BlurAppearance.liveWindowBlurAllowed(owner)) {
                                    return false;
                                }
                            } catch (ReflectiveOperationException | RuntimeException ignored) {
                            }
                            return nativeResult;
                        })::unhook);
                module.deoptimize(excluded);
                if (excluded.getDeclaringClass() != decorator)
                    for (Method caller : excluded.getDeclaringClass().getDeclaredMethods())
                        if (caller.getName().equals("addModuleInfo")) module.deoptimize(caller);
            }
            if (dim != null) {
                hooks.add(module.hook(dim).setId("dressroom-advanced.picture-frame-widget-dim")
                        .intercept(chain -> {
                            if (chain.getArg(0) instanceof String name
                                    && (name.equals(PICTURE_FRAME_PACKAGE)
                                        || name.startsWith(PICTURE_FRAME_PACKAGE + "/"))) {
                                try {
                                    Context owner = (Context) context.get(chain.getThisObject());
                                    observe(owner, editor);
                                    if (owner != null && RuntimeExtras.enabled(owner, PICTURE_FRAME)) {
                                        return null;
                                    }
                                } catch (ReflectiveOperationException | RuntimeException ignored) {
                                }
                            }
                            return chain.proceed();
                        })::unhook);
                module.deoptimize(dim);
            }
            for (Method caller : decorator.getDeclaredMethods())
                if (caller.getName().equals("applyBackground") || caller.getName().equals("getWidgetContainer"))
                    module.deoptimize(caller);
            hooks.commit();
            installed.add(decorator);
            if (!editor && !observing) {
                observing = true;
                RuntimeExtras.listen(WidgetBackgroundOptions::onExtrasChanged);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            module.report("Optional camera and picture frame widget controls unavailable", unavailable);
        }
    }

    private static synchronized void observe(Context owner, boolean editor) {
        if (editor || owner == null) return;
        Context app = owner.getApplicationContext();
        lastContext = app != null ? app : owner;
        if (lastCamera == null || lastPictureFrame == null) {
            Bundle extras = RuntimeExtras.get(lastContext);
            lastCamera = extras.getBoolean(CAMERA);
            lastPictureFrame = extras.getBoolean(PICTURE_FRAME);
        }
    }

    private static void onExtrasChanged() {
        Context ctx = lastContext;
        if (ctx == null) return;
        Bundle extras = RuntimeExtras.get(ctx);
        boolean cam = extras.getBoolean(CAMERA);
        boolean pf = extras.getBoolean(PICTURE_FRAME);
        boolean changed;
        synchronized (WidgetBackgroundOptions.class) {
            changed = (lastCamera != null && lastCamera != cam)
                    || (lastPictureFrame != null && lastPictureFrame != pf);
            lastCamera = cam;
            lastPictureFrame = pf;
        }
        if (changed) RuntimeWidgetHooks.rebuildAllWidgets();
    }
}
