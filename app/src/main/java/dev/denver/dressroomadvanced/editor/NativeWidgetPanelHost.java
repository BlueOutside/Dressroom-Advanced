package dev.denver.dressroomadvanced;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** Native sheet attachment and scrolling; widget settings stay with WidgetPanel. */
final class NativeWidgetPanelHost {
    private final Context context;
    private final ClassLoader loader;
    private final EditorWidgets editor;
    private final LinearLayout content;

    NativeWidgetPanelHost(Context context, ClassLoader loader,
            EditorWidgets editor, LinearLayout content) {
        this.context = context;
        this.loader = loader;
        this.editor = editor;
        this.content = content;
    }

    void show(Object ui, View tabs) throws Exception {
        java.lang.reflect.Method earlyShow = editor.earlyPanelShow();
        if (earlyShow != null) {
            LinearLayout panel = new LinearLayout(context);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.addView(tabs);
            panel.addView(content, new LinearLayout.LayoutParams(-1, -2));
            earlyShow.invoke(ui, panel, null, null, dp(376), dp(376), null, false, null);
            return;
        }
        Object nativePanel = findNativePanel(ui);
        java.lang.reflect.Field nestedScrollField =
                resolveNestedScrollField(nativePanel.getClass(), loader, editor.legacy());
        nestedScrollField.setBoolean(nativePanel, true);
        NativeContract.method(
                        nativePanel.getClass(), "setAnchorStateSupported", void.class, boolean.class)
                .invoke(nativePanel, false);
        java.lang.reflect.Method showMethod = findShowMethod(ui.getClass());
        Class<?> menuType = showMethod.getParameterTypes()[6];
        Object type = WidgetEngine.enumValue(menuType, "WIDGET");
        Integer initialHeight = dp(376);
        Integer maxHeight = dp(376);
        if (android.os.Build.VERSION.SDK_INT >= 37) {
            Integer[] nativeHeights = editor.nativePanelHeightLimits();
            if (nativeHeights == null) {
                initialHeight = null;
                maxHeight = null;
            } else {
                // Keep the Advanced sheet within the same cap as earlier One UI panels.
                maxHeight = Math.min(nativeHeights[1], dp(376));
                initialHeight = Math.min(nativeHeights[0], maxHeight);
            }
        }
        showMethod.invoke(
                ui,
                content,
                tabs,
                null,
                initialHeight,
                maxHeight,
                null,
                type,
                null,
                false,
                null);
    }

    static java.lang.reflect.Method findShowMethod(Class<?> uiClass)
            throws NoSuchMethodException {
        java.lang.reflect.Method found = null;
        for (java.lang.reflect.Method m : uiClass.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())
                    && !m.isBridge()
                    && m.getReturnType() == void.class
                    && params.length == 10
                    && params[6].isEnum()
                    && params[7] == android.graphics.Rect.class
                    && params[8] == boolean.class) {
                if (found != null) {
                    throw new NoSuchMethodException(
                            "Ambiguous panel show methods on " + uiClass.getName());
                }
                found = m;
            }
        }
        if (found == null) {
            throw new NoSuchMethodException("Missing panel show method on " + uiClass.getName());
        }
        found.setAccessible(true);
        return found;
    }

    private static Object findNativePanel(Object ui) throws ReflectiveOperationException {
        Object found = null;
        try {
            found = panelFromMediator(Reflect.field(ui, "a"), "c");
        } catch (ReflectiveOperationException ignored) {
        }
        if (found != null) return found;
        for (java.lang.reflect.Field f : ui.getClass().getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                    || f.getType().isPrimitive()) continue;
            f.setAccessible(true);
            Object mediator = f.get(ui);
            if (mediator == null || mediator instanceof Context) continue;
            Object candidate = panelFromMediator(mediator, null);
            if (candidate != null) {
                if (found != null && found != candidate) {
                    throw new NoSuchFieldException(
                            "Ambiguous panel views on " + ui.getClass().getName());
                }
                found = candidate;
            }
        }
        if (found == null) {
            throw new NoSuchFieldException("Missing panel view on " + ui.getClass().getName());
        }
        return found;
    }

    private static Object panelFromMediator(Object mediator, String preferredField)
            throws ReflectiveOperationException {
        if (mediator == null) return null;
        if (preferredField != null) {
            try {
                java.lang.reflect.Field f = mediator.getClass().getDeclaredField(preferredField);
                f.setAccessible(true);
                Object v = f.get(mediator);
                if (isNativePanel(v)) return v;
            } catch (NoSuchFieldException ignored) {
            }
        }
        Object found = null;
        for (java.lang.reflect.Field f : mediator.getClass().getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            if (!android.view.ViewGroup.class.isAssignableFrom(f.getType())) continue;
            f.setAccessible(true);
            Object v = f.get(mediator);
            if (isNativePanel(v)) {
                if (found != null && found != v) {
                    throw new NoSuchFieldException(
                            "Ambiguous panel fields on " + mediator.getClass().getName());
                }
                found = v;
            }
        }
        return found;
    }

    private static boolean isNativePanel(Object view) {
        if (!(view instanceof android.view.ViewGroup)) return false;
        Class<?> type = view.getClass();
        return hasDeclaredMethod(type, "setAnchorStateSupported", boolean.class)
                && hasDeclaredMethod(type, "setInnerFooterView", View.class);
    }

    private static boolean hasDeclaredMethod(Class<?> owner, String name, Class<?>... params) {
        try {
            owner.getDeclaredMethod(name, params);
            return true;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    static java.lang.reflect.Field resolveNestedScrollField(
            Class<?> panelClass, ClassLoader loader, boolean legacy) throws NoSuchFieldException {
        String panelDesc = "L" + panelClass.getName().replace('.', '/') + ";";
        try {
            java.lang.reflect.Method footer =
                    NativeContract.method(panelClass, "setInnerFooterView", void.class, View.class);
            DexSignatures.Member field =
                    DexSignatures.body(footer).uniqueRead(panelDesc, "Z", null);
            return field.field(loader);
        } catch (ReflectiveOperationException | java.io.IOException | LinkageError ignored) {
        }
        try {
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            for (DexSignatures.Body body :
                    DexSignatures.find(loader, java.util.Set.of("allowNestedScroll: false"))) {
                for (DexSignatures.Write write : body.writes()) {
                    if (write.field().owner().equals(panelDesc)
                            && write.field().type().equals("Z")) {
                        names.add(write.field().name());
                    }
                }
            }
            if (names.size() == 1) {
                return NativeContract.field(panelClass, names.iterator().next(), boolean.class);
            }
        } catch (ReflectiveOperationException | java.io.IOException | LinkageError ignored) {
        }
        String[] candidates = legacy ? new String[] {"j", "h", "k"} : new String[] {"h", "k", "j"};
        for (String name : candidates) {
            try {
                return NativeContract.field(panelClass, name, boolean.class);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException("Missing nested scroll field on " + panelClass.getName());
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
