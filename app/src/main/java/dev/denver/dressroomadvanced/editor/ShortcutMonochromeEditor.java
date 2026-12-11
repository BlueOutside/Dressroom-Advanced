package dev.denver.dressroomadvanced;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Keeps Dressroom's lockscreen shortcut preview synced with {@link ShortcutMonochrome}, so live
 * glass circles, monochrome tinting, and custom icon pack bypass match SystemUI in the editor.
 */
final class ShortcutMonochromeEditor {
    private static final String SHORTCUT_DATA =
            "com.samsung.android.lockscreen.editor.item.domain.entity.item.shortcut.ShortcutData";
    private static final String UI_MODE =
            "com.samsung.android.lockscreen.editor.item.domain.entity.preview.UIMode";

    private static final Set<Object> themeRepos =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Object> refreshUseCases =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ThreadLocal<Boolean> READ_REAL_ICON_THEME = new ThreadLocal<>();

    private static boolean installed;
    private static volatile Integer draftMode;
    private static volatile Context capturedContext;
    private static volatile Method setThemeDataMethod;
    private static volatile Method refreshShortcutsMethod;

    private ShortcutMonochromeEditor() {}

    static int currentMode(Context context) {
        Integer draft = draftMode;
        if (draft != null) return ShortcutMonochrome.clampMode(draft);
        return ShortcutMonochrome.mode(context);
    }

    static synchronized void install(DressroomModule module, ClassLoader loader) {
        if (installed) return;
        try (HookTransaction hooks = new HookTransaction()) {
            Class<?> shortcutDataClass = Class.forName(SHORTCUT_DATA, false, loader);
            Class<?> uiModeClass = Class.forName(UI_MODE, false, loader);

            Class<?> themeRepoClass =
                    findUniqueOwner(
                            loader,
                            Set.of(
                                    "IsIconThemeAppliedSettingRepositoryImpl",
                                    ShortcutMonochrome.SETTING_ACTIVE_ICON_PACKAGE));
            Method readBooleanMethod =
                    findUniqueMethod(themeRepoClass, Boolean.class);
            Method getDataMethod = themeRepoClass.getMethod("getData");
            Method setDataMethod =
                    themeRepoClass.getMethod("setData", Object.class, boolean.class);
            setThemeDataMethod = setDataMethod;

            for (Constructor<?> ctor : themeRepoClass.getDeclaredConstructors()) {
                ctor.setAccessible(true);
                hooks.add(
                        module.hook(ctor)
                                .setId("dressroom-advanced.editor-shortcut-theme-ctor")
                                .intercept(
                                        chain -> {
                                            Object res = chain.proceed();
                                            Object self = chain.getThisObject();
                                            if (self != null) themeRepos.add(self);
                                            for (Object arg : chain.getArgs()) {
                                                if (arg instanceof Context c) {
                                                    capturedContext = c.getApplicationContext();
                                                    if (capturedContext == null) capturedContext = c;
                                                    break;
                                                }
                                            }
                                            return res;
                                        })
                                ::unhook);
            }

            hooks.add(
                    module.hook(readBooleanMethod)
                            .setId("dressroom-advanced.editor-shortcut-theme-read")
                            .intercept(
                                    chain -> {
                                        if (Boolean.TRUE.equals(READ_REAL_ICON_THEME.get())) {
                                            return chain.proceed();
                                        }
                                        Object self = chain.getThisObject();
                                        if (self != null) themeRepos.add(self);
                                        Context ctx = capturedContext;
                                        if (ctx != null
                                                && currentMode(ctx) != ShortcutMonochrome.MODE_OFF) {
                                            return Boolean.FALSE;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);

            hooks.add(
                    module.hook(getDataMethod)
                            .setId("dressroom-advanced.editor-shortcut-theme-data")
                            .intercept(
                                    chain -> {
                                        Object self = chain.getThisObject();
                                        if (!themeRepoClass.isInstance(self)) {
                                            return chain.proceed();
                                        }
                                        themeRepos.add(self);
                                        if (Boolean.TRUE.equals(READ_REAL_ICON_THEME.get())) {
                                            boolean active =
                                                    ShortcutMonochrome.isRealIconPackActive(
                                                            capturedContext);
                                            return capturedContext != null
                                                    ? Boolean.valueOf(active)
                                                    : chain.proceed();
                                        }
                                        Context ctx = capturedContext;
                                        if (ctx != null
                                                && currentMode(ctx) != ShortcutMonochrome.MODE_OFF) {
                                            return Boolean.FALSE;
                                        }
                                        return chain.proceed();
                                    })
                            ::unhook);

            Class<?> iconRepoClass =
                    findUniqueOwner(loader, Set.of("ShortcutIconRepositoryImpl"));
            Field iconRepoCtxField = findUniqueFieldByType(iconRepoClass, Context.class);
            Method loadIconMethod =
                    findUniqueMethod(iconRepoClass, void.class, shortcutDataClass);

            Method getPackageName =
                    NativeContract.method(shortcutDataClass, "getPackageName", String.class);
            Method getActivityName =
                    NativeContract.method(shortcutDataClass, "getActivityName", String.class);
            Method getShortcutType = shortcutDataClass.getMethod("getShortcutType");
            Method isMonotoneIcon =
                    NativeContract.method(shortcutDataClass, "isMonotoneIcon", boolean.class);
            Method setMonotoneIcon =
                    NativeContract.method(
                            shortcutDataClass, "setMonotoneIcon", void.class, boolean.class);
            Method setIcon =
                    NativeContract.method(
                            shortcutDataClass, "setIcon", void.class, Drawable.class);

            hooks.add(
                    module.hook(loadIconMethod)
                            .setId("dressroom-advanced.editor-shortcut-icon-load")
                            .intercept(
                                    chain -> {
                                        Object self = chain.getThisObject();
                                        Context ctx = (Context) iconRepoCtxField.get(self);
                                        if (ctx != null) capturedContext = ctx;
                                        Object data = chain.getArg(0);

                                        Boolean prev = READ_REAL_ICON_THEME.get();
                                        READ_REAL_ICON_THEME.set(Boolean.TRUE);
                                        Object res;
                                        try {
                                            res = chain.proceed();
                                        } finally {
                                            if (prev == null) READ_REAL_ICON_THEME.remove();
                                            else READ_REAL_ICON_THEME.set(prev);
                                        }

                                        int mode = currentMode(ctx);
                                        if (mode == ShortcutMonochrome.MODE_OFF || data == null) {
                                            return res;
                                        }
                                        Object type = getShortcutType.invoke(data);
                                        if (type != null && "Task".equals(type.toString())) {
                                            return res;
                                        }
                                        String pkg = (String) getPackageName.invoke(data);
                                        String act = (String) getActivityName.invoke(data);
                                        ComponentName cn =
                                                ShortcutMonochrome.resolveLaunchComponent(
                                                        ctx, pkg, act);
                                        if (cn == null) return res;
                                        boolean hasPack =
                                                ShortcutMonochrome.isRealIconPackActive(ctx);
                                        ShortcutMonochrome.ResolvedGlyph resolved =
                                                ShortcutMonochrome.resolveForComponent(
                                                        ctx, cn, -1, mode, hasPack);
                                        if (resolved == null) return res;
                                        Drawable replacement =
                                                resolved.toDrawable(
                                                        ctx != null ? ctx.getResources() : null);
                                        if (replacement == null) return res;
                                        setMonotoneIcon.invoke(data, Boolean.TRUE);
                                        setIcon.invoke(data, replacement);
                                        return res;
                                    })
                            ::unhook);

            Class<?> decoRepoClass =
                    findUniqueOwner(loader, Set.of("ShortcutIconDecoRepositoryImpl"));
            Field decoCtxField = findUniqueFieldByType(decoRepoClass, Context.class);
            Method decoMethod =
                    findUniqueMethod(
                            decoRepoClass,
                            void.class,
                            shortcutDataClass,
                            uiModeClass,
                            boolean.class);
            hooks.add(
                    module.hook(decoMethod)
                            .setId("dressroom-advanced.editor-shortcut-icon-deco")
                            .intercept(
                                    chain -> {
                                        Object self = chain.getThisObject();
                                        Context ctx = (Context) decoCtxField.get(self);
                                        if (ctx != null) capturedContext = ctx;
                                        int mode = currentMode(ctx);
                                        Object data = chain.getArg(0);
                                        if (mode == ShortcutMonochrome.MODE_OFF || data == null) {
                                            return chain.proceed();
                                        }
                                        boolean isMono =
                                                Boolean.TRUE.equals(isMonotoneIcon.invoke(data));
                                        boolean iconThemeArg =
                                                !isMono
                                                        && ShortcutMonochrome.isRealIconPackActive(
                                                                ctx);
                                        return chain.proceed(
                                                new Object[] {
                                                    data,
                                                    chain.getArg(1),
                                                    Boolean.valueOf(iconThemeArg)
                                                });
                                    })
                            ::unhook);

            try {
                Class<?> refreshClass =
                        findUniqueOwner(loader, Set.of("RefreshShortcutUseCase"));
                Method refreshMethod = findUniqueMethod(refreshClass, void.class);
                refreshShortcutsMethod = refreshMethod;
                for (Constructor<?> ctor : refreshClass.getDeclaredConstructors()) {
                    ctor.setAccessible(true);
                    hooks.add(
                            module.hook(ctor)
                                    .setId("dressroom-advanced.editor-shortcut-refresh-ctor")
                                    .intercept(
                                            chain -> {
                                                Object res = chain.proceed();
                                                Object self = chain.getThisObject();
                                                if (self != null) refreshUseCases.add(self);
                                                return res;
                                            })
                                    ::unhook);
                }
                hooks.add(
                        module.hook(refreshMethod)
                                .setId("dressroom-advanced.editor-shortcut-refresh-capture")
                                .intercept(
                                        chain -> {
                                            Object self = chain.getThisObject();
                                            if (self != null) refreshUseCases.add(self);
                                            return chain.proceed();
                                        })
                                ::unhook);
            } catch (ReflectiveOperationException | java.io.IOException ignored) {
            }

            hooks.commit();
            installed = true;
        } catch (ReflectiveOperationException
                | java.io.IOException
                | RuntimeException
                | LinkageError unavailable) {
            module.report("Optional editor shortcut monochrome preview unavailable", unavailable);
        }
    }

    static void onDraftChanged(Context context, Bundle draft) {
        if (context != null) {
            Context app = context.getApplicationContext();
            capturedContext = app != null ? app : context;
        }
        Integer next = draft == null ? null : ShortcutMonochrome.mode(draft);
        if (Objects.equals(draftMode, next)) return;
        draftMode = next;
        if (!installed) return;

        Context ctx = capturedContext;
        int effectiveMode =
                next != null ? next : (ctx != null ? ShortcutMonochrome.mode(ctx) : ShortcutMonochrome.MODE_OFF);
        boolean themeFlagForVm =
                effectiveMode == ShortcutMonochrome.MODE_OFF
                        && ShortcutMonochrome.isRealIconPackActive(ctx);
        ShortcutMonochrome.clearGlyphCache();

        new Handler(Looper.getMainLooper())
                .post(
                        () -> {
                            Method setData = setThemeDataMethod;
                            if (setData != null) {
                                List<Object> repos;
                                synchronized (themeRepos) {
                                    repos = new java.util.ArrayList<>(themeRepos);
                                }
                                for (Object repo : repos) {
                                    if (repo == null) continue;
                                    try {
                                        setData.invoke(
                                                repo,
                                                Boolean.valueOf(themeFlagForVm),
                                                Boolean.TRUE);
                                    } catch (ReflectiveOperationException
                                            | RuntimeException ignored) {
                                    }
                                }
                            }
                            Method refresh = refreshShortcutsMethod;
                            if (refresh != null) {
                                List<Object> useCases;
                                synchronized (refreshUseCases) {
                                    useCases = new java.util.ArrayList<>(refreshUseCases);
                                }
                                for (Object uc : useCases) {
                                    if (uc == null) continue;
                                    try {
                                        refresh.invoke(uc);
                                    } catch (ReflectiveOperationException
                                            | RuntimeException ignored) {
                                    }
                                }
                            }
                        });
    }

    private static Class<?> findUniqueOwner(ClassLoader loader, Set<String> anchors)
            throws ReflectiveOperationException, java.io.IOException {
        List<DexSignatures.Body> bodies = DexSignatures.find(loader, anchors);
        java.util.Map<String, Set<String>> byOwner = new java.util.LinkedHashMap<>();
        for (DexSignatures.Body body : bodies) {
            byOwner.computeIfAbsent(body.owner(), k -> new LinkedHashSet<>())
                    .addAll(body.anchors().keySet());
        }
        Class<?> matched = null;
        for (var entry : byOwner.entrySet()) {
            if (!entry.getValue().containsAll(anchors)) continue;
            String className = descriptorToClassName(entry.getKey());
            Class<?> cls = Class.forName(className, false, loader);
            if (!cls.isInterface() && !Modifier.isAbstract(cls.getModifiers())) {
                if (matched != null && matched != cls) {
                    throw new NoSuchMethodException("Ambiguous owner for " + anchors);
                }
                matched = cls;
            }
        }
        if (matched == null) throw new NoSuchMethodException("Missing owner for " + anchors);
        return matched;
    }

    private static String descriptorToClassName(String desc) {
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return desc;
    }

    private static Field findUniqueFieldByType(Class<?> owner, Class<?> type)
            throws NoSuchFieldException {
        Field matched = null;
        for (Field f : owner.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != type) continue;
            if (matched != null) {
                throw new NoSuchFieldException(
                        "Multiple " + type.getSimpleName() + " fields on " + owner.getName());
            }
            matched = f;
        }
        if (matched == null) {
            throw new NoSuchFieldException(
                    "Missing " + type.getSimpleName() + " field on " + owner.getName());
        }
        matched.setAccessible(true);
        return matched;
    }

    private static Method findUniqueMethod(
            Class<?> owner, Class<?> returnType, Class<?>... params)
            throws NoSuchMethodException {
        Method matched = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || Modifier.isAbstract(m.getModifiers())
                    || m.isSynthetic()) continue;
            if (m.getReturnType() != returnType) continue;
            Class<?>[] actual = m.getParameterTypes();
            if (actual.length != params.length) continue;
            boolean same = true;
            for (int i = 0; i < params.length; i++) {
                if (actual[i] != params[i]) {
                    same = false;
                    break;
                }
            }
            if (!same) continue;
            if (matched != null) {
                throw new NoSuchMethodException(
                        "Ambiguous method on " + owner.getName() + " returning " + returnType);
            }
            matched = m;
        }
        if (matched == null) {
            throw new NoSuchMethodException(
                    "Missing method on " + owner.getName() + " returning " + returnType);
        }
        matched.setAccessible(true);
        return matched;
    }
}
