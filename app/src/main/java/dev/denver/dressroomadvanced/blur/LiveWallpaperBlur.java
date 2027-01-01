package dev.denver.dressroomadvanced;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Unlocks live window blur across non-static wallpapers:
 * 1. Dressroom editor palette and cover-profile save gate ({@code WallpaperSupportsBlurData} and
 *    {@code SubProfileData.setWallpaperSupportsBlur}).
 * 2. Cover-screen AOD runtime gate ({@code SubLauncherClockBlurController}).
 * 3. 3rd-party live wallpaper widget blur fallback when {@code BlurEffectManager.changeBlurType}
 *    receives {@code Integer.MIN_VALUE} from missing {@code SemWallpaperColors} HSV metrics.
 */
final class LiveWallpaperBlur {
    static final String WALLPAPER_SUPPORTS_BLUR_CLASS =
            "com.samsung.android.lockscreen.editor.item.domain.entity.item.clock.WallpaperSupportsBlurData";
    static final String SUB_PROFILE_DATA_CLASS =
            "com.samsung.android.lockscreen.editor.item.domain.entity.profile.sublauncher.SubProfileData";
    static final String WIDGET_BLUR_MANAGER_CLASS =
            "com.samsung.android.app.facewidget.complication.BlurEffectManager";
    static final String SUB_BLUR_ANCHOR =
            "calculateIsClockBlurEffectEnabled: wallpaper does not support blur, blur disabled";
    static final double FALLBACK_WIDGET_BRIGHTNESS = 50.0d;

    private static final Set<ClassLoader> editorInstalled =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<ClassLoader> runtimeInstalled =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ThreadLocal<Boolean> applyingWidgetFallback = new ThreadLocal<>();
    private static volatile Context appContext;

    @FunctionalInterface
    interface AnchorFinder {
        List<DexSignatures.Body> find(Set<String> anchors)
                throws ReflectiveOperationException, IOException;
    }

    record EditorContract(
            Method getSupportsBlur,
            Method component1,
            Method setSupportsBlur,
            Method setSubProfileSupportsBlur) {}

    record WidgetFallbackContract(
            Method changeBlurType,
            Method applyBlurTypeIfNeeded,
            Field context,
            Field musicExpanded,
            Field lastWidgetBlurType,
            Field lastClockColor,
            Field lastWallpaperBrightness) {}

    private LiveWallpaperBlur() {}

    static boolean effectiveWallpaperSupportsBlur(boolean nativeSupports, boolean liveBlurAllowed) {
        return nativeSupports || liveBlurAllowed;
    }

    static boolean shouldApplyWidgetFallback(
            boolean musicExpanded,
            Object lastWidgetBlurType,
            Object lastClockColor,
            boolean liveBlurAllowed) {
        return !musicExpanded
                && lastWidgetBlurType == null
                && lastClockColor == null
                && liveBlurAllowed;
    }

    static synchronized void installEditor(DressroomModule module, ClassLoader loader) {
        if (loader == null || !editorInstalled.add(loader)) return;
        try (HookTransaction hooks = new HookTransaction()) {
            EditorContract contract = resolveEditorGates(loader);
            if (contract == null) return;
            if (contract.getSupportsBlur() != null) {
                hooks.add(
                        module.hook(contract.getSupportsBlur())
                                .setId("dressroom-advanced.live-wallpaper-blur-get")
                                .intercept(
                                        chain -> {
                                            boolean nativeValue =
                                                    Boolean.TRUE.equals(chain.proceed());
                                            return effectiveWallpaperSupportsBlur(
                                                    nativeValue, liveBlurAllowed(null));
                                        })
                                ::unhook);
                module.deoptimize(contract.getSupportsBlur());
            }
            if (contract.component1() != null) {
                hooks.add(
                        module.hook(contract.component1())
                                .setId("dressroom-advanced.live-wallpaper-blur-component1")
                                .intercept(
                                        chain -> {
                                            boolean nativeValue =
                                                    Boolean.TRUE.equals(chain.proceed());
                                            return effectiveWallpaperSupportsBlur(
                                                    nativeValue, liveBlurAllowed(null));
                                        })
                                ::unhook);
                module.deoptimize(contract.component1());
            }
            if (contract.setSupportsBlur() != null) {
                hooks.add(
                        module.hook(contract.setSupportsBlur())
                                .setId("dressroom-advanced.live-wallpaper-blur-set")
                                .intercept(
                                        chain -> {
                                            boolean requested =
                                                    Boolean.TRUE.equals(chain.getArg(0));
                                            boolean effective =
                                                    effectiveWallpaperSupportsBlur(
                                                            requested, liveBlurAllowed(null));
                                            return effective == requested
                                                    ? chain.proceed()
                                                    : chain.proceed(new Object[] {effective});
                                        })
                                ::unhook);
                module.deoptimize(contract.setSupportsBlur());
            }
            if (contract.setSubProfileSupportsBlur() != null) {
                hooks.add(
                        module.hook(contract.setSubProfileSupportsBlur())
                                .setId("dressroom-advanced.live-wallpaper-subprofile-blur")
                                .intercept(
                                        chain -> {
                                            boolean requested =
                                                    Boolean.TRUE.equals(chain.getArg(0));
                                            boolean effective =
                                                    effectiveWallpaperSupportsBlur(
                                                            requested, liveBlurAllowed(null));
                                            return effective == requested
                                                    ? chain.proceed()
                                                    : chain.proceed(new Object[] {effective});
                                        })
                                ::unhook);
                module.deoptimize(contract.setSubProfileSupportsBlur());
            }
            hooks.commit();
            Log.i(DressroomModule.TAG, "Editor live wallpaper blur gate unlocked");
        } catch (Exception | LinkageError error) {
            editorInstalled.remove(loader);
            module.report("Optional editor live wallpaper blur unlock unavailable", error);
        }
    }

    static synchronized void installRuntime(DressroomModule module, ClassLoader loader) {
        if (module.inEditorProcess() || loader == null || !runtimeInstalled.add(loader)) return;
        installSubLauncherGate(module, loader);
        installWidgetFallback(module, loader);
    }

    private static void installSubLauncherGate(DressroomModule module, ClassLoader loader) {
        try (HookTransaction hooks = new HookTransaction()) {
            Method gate =
                    resolveSubLauncherGate(loader, anchors -> DexSignatures.find(loader, anchors));
            if (gate == null) return;
            hooks.add(
                    module.hook(gate)
                            .setId("dressroom-advanced.sublauncher-live-wallpaper-blur")
                            .intercept(
                                    chain -> {
                                        boolean nativeSupports =
                                                Boolean.TRUE.equals(chain.getArg(2));
                                        boolean effective =
                                                effectiveWallpaperSupportsBlur(
                                                        nativeSupports, liveBlurAllowed(null));
                                        if (effective == nativeSupports) return chain.proceed();
                                        return chain.proceed(
                                                new Object[] {
                                                    chain.getArg(0),
                                                    chain.getArg(1),
                                                    effective,
                                                    chain.getArg(3)
                                                });
                                    })
                            ::unhook);
            module.deoptimize(gate);
            hooks.commit();
            Log.i(DressroomModule.TAG, "Cover screen live wallpaper blur gate unlocked");
        } catch (Exception | LinkageError error) {
            module.report("Optional cover screen live wallpaper blur unlock unavailable", error);
        }
    }

    private static void installWidgetFallback(DressroomModule module, ClassLoader loader) {
        try (HookTransaction hooks = new HookTransaction()) {
            WidgetFallbackContract contract = resolveWidgetFallback(loader);
            if (contract == null) return;
            hooks.add(
                    module.hook(contract.changeBlurType())
                            .setId("dressroom-advanced.live-wallpaper-widget-blur-fallback")
                            .intercept(
                                    chain -> {
                                        Object result = chain.proceed();
                                        if (Boolean.TRUE.equals(applyingWidgetFallback.get())) {
                                            return result;
                                        }
                                        Object owner = chain.getThisObject();
                                        if (owner == null) return result;
                                        try {
                                            Context ctx =
                                                    contract.context() != null
                                                            ? (Context) contract.context().get(owner)
                                                            : null;
                                            boolean musicExpanded =
                                                    contract.musicExpanded().getBoolean(owner);
                                            Object lastType =
                                                    contract.lastWidgetBlurType().get(owner);
                                            Object lastClock =
                                                    contract.lastClockColor().get(owner);
                                            if (!shouldApplyWidgetFallback(
                                                    musicExpanded,
                                                    lastType,
                                                    lastClock,
                                                    liveBlurAllowed(ctx))) {
                                                return result;
                                            }
                                            int clockColor =
                                                    ((Number) chain.getArg(0)).intValue();
                                            applyingWidgetFallback.set(Boolean.TRUE);
                                            try {
                                                contract.lastWallpaperBrightness()
                                                        .setDouble(
                                                                owner, FALLBACK_WIDGET_BRIGHTNESS);
                                                contract.applyBlurTypeIfNeeded()
                                                        .invoke(
                                                                owner,
                                                                clockColor,
                                                                FALLBACK_WIDGET_BRIGHTNESS);
                                            } finally {
                                                applyingWidgetFallback.remove();
                                            }
                                        } catch (ReflectiveOperationException
                                                | RuntimeException ignored) {
                                        }
                                        return result;
                                    })
                            ::unhook);
            module.deoptimize(contract.changeBlurType());
            hooks.commit();
            Log.i(DressroomModule.TAG, "3rd-party live wallpaper widget blur fallback installed");
        } catch (Exception | LinkageError error) {
            module.report("Optional live wallpaper widget blur fallback unavailable", error);
        }
    }

    static EditorContract resolveEditorGates(ClassLoader loader) {
        Method getSupports = null;
        Method component1 = null;
        Method setSupports = null;
        Method setSubProfile = null;
        try {
            Class<?> supportsClass = Class.forName(WALLPAPER_SUPPORTS_BLUR_CLASS, false, loader);
            getSupports = optionalMethod(supportsClass, "getWallpaperSupportsBlur", boolean.class);
            component1 = optionalMethod(supportsClass, "component1", boolean.class);
            setSupports =
                    optionalMethod(
                            supportsClass, "setWallpaperSupportsBlur", void.class, boolean.class);
        } catch (ClassNotFoundException ignored) {
        }
        try {
            Class<?> subProfileClass = Class.forName(SUB_PROFILE_DATA_CLASS, false, loader);
            setSubProfile =
                    optionalMethod(
                            subProfileClass,
                            "setWallpaperSupportsBlur",
                            void.class,
                            boolean.class);
        } catch (ClassNotFoundException ignored) {
        }
        if (getSupports == null
                && component1 == null
                && setSupports == null
                && setSubProfile == null) {
            return null;
        }
        return new EditorContract(getSupports, component1, setSupports, setSubProfile);
    }

    static Method resolveSubLauncherGate(ClassLoader loader, AnchorFinder finder)
            throws ReflectiveOperationException, IOException {
        List<DexSignatures.Body> matches =
                finder.find(Set.of(SUB_BLUR_ANCHOR)).stream()
                        .filter(
                                body ->
                                        body.anchors().containsKey(SUB_BLUR_ANCHOR)
                                                && (body.access() & Modifier.STATIC) == 0
                                                && body.parameters()
                                                        .equals(List.of("I", "Z", "Z", "Z"))
                                                && "Z".equals(body.result()))
                        .toList();
        if (matches.isEmpty()) return null;
        if (matches.size() > 1) {
            throw new NoSuchMethodException("Ambiguous SubLauncherClockBlurController blur gate");
        }
        Method method = matches.get(0).method(loader);
        method.setAccessible(true);
        return method;
    }

    static WidgetFallbackContract resolveWidgetFallback(ClassLoader loader)
            throws ReflectiveOperationException {
        Class<?> manager;
        try {
            manager = Class.forName(WIDGET_BLUR_MANAGER_CLASS, false, loader);
        } catch (ClassNotFoundException absent) {
            return null;
        }
        Method change = NativeContract.method(manager, "changeBlurType", void.class, int.class);
        Method apply =
                NativeContract.method(
                        manager, "applyBlurTypeIfNeeded", void.class, int.class, double.class);
        Field context = OneUi95BlurEffectManager.resolveContextField(manager);
        Field musicExpanded = NativeContract.field(manager, "musicExpanded", boolean.class);
        Field lastType = manager.getDeclaredField("lastAppliedWidgetBlurType");
        Field lastClock = NativeContract.field(manager, "lastAppliedClockColor", Integer.class);
        Field lastBrightness =
                NativeContract.field(manager, "lastWallpaperBrightness", double.class);
        change.setAccessible(true);
        apply.setAccessible(true);
        if (context != null) context.setAccessible(true);
        musicExpanded.setAccessible(true);
        lastType.setAccessible(true);
        lastClock.setAccessible(true);
        lastBrightness.setAccessible(true);
        return new WidgetFallbackContract(
                change, apply, context, musicExpanded, lastType, lastClock, lastBrightness);
    }

    private static Method optionalMethod(
            Class<?> owner, String name, Class<?> returnType, Class<?>... params) {
        try {
            Method m = owner.getDeclaredMethod(name, params);
            if (m.getReturnType() != returnType || Modifier.isStatic(m.getModifiers())) return null;
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException absent) {
            return null;
        }
    }

    private static boolean liveBlurAllowed(Context candidate) {
        Context ctx = candidate != null ? candidate : resolveAppContext();
        if (ctx == null) return false;
        try {
            return BlurAppearance.liveWindowBlurAllowed(ctx)
                    && !BlurAppearance.minimalBatteryUse(ctx);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static Context resolveAppContext() {
        Context cached = appContext;
        if (cached != null) return cached;
        try {
            Context app =
                    (Context)
                            Class.forName("android.app.ActivityThread")
                                    .getMethod("currentApplication")
                                    .invoke(null);
            if (app != null) appContext = app;
            return app;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
