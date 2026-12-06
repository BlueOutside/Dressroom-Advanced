package dev.denver.dressroomadvanced;

import java.lang.reflect.Method;

final class NativeEdits {
    private NativeEdits() {}

    private static Object model(Object controller) throws Exception {
        return EditorBinding.of(controller).model(controller);
    }

    static Object toggle(Object controller, boolean value, boolean weather) throws Exception {
        EditorBinding binding = EditorBinding.of(controller);
        if (binding.early != null) {
            Object repo = binding.repo(controller);
            Object data = Reflect.call(repo, "getData");
            if (weather) {
                weather(binding, model(controller), value);
            } else {
                Reflect.call(data, "setShowDateInfoFirst", value);
                Reflect.call(repo, "setData", data, true);
            }
            return null;
        }
        Object model = model(controller);
        if (binding.beta != null) {
            if (weather) {
                OneUi95Editor.weather(binding.beta, model, value, true);
                OneUi95Editor.weather(binding.beta, model, value, false);
                return null;
            }
            Object repo = binding.repo(controller);
            Object data = Reflect.call(repo, "getData");
            Reflect.call(data, "setShowDataInfoFirst", data, value, true);
            Reflect.call(repo, "setData", data, false);
            return null;
        }
        if (binding.legacy) {
            if (weather) {
                weather(binding, model, value);
                return null;
            }
            return launch(controller, model, "Pa.L$b", value, false);
        }
        return launch(controller, model, "vo.g", value, weather);
    }

    private static Object launch(
            Object controller, Object model, String owner, boolean value, boolean weather)
            throws Exception {
        ClassLoader loader = controller.getClass().getClassLoader();
        Class<?> continuation = Class.forName("kotlin.coroutines.Continuation", false, loader);
        boolean modern = !EditorBinding.of(controller).legacy;
        Class<?> transactionType = NativeContract.findClass(loader,
                cls -> modern
                        ? NativeContract.hasConstructor(cls, model.getClass(), boolean.class, continuation, int.class)
                        : NativeContract.hasConstructor(cls, model.getClass(), boolean.class, continuation), owner);
        java.lang.reflect.Constructor<?> constructor = modern
                ? transactionType.getDeclaredConstructor(model.getClass(), boolean.class, continuation, int.class)
                : transactionType.getDeclaredConstructor(model.getClass(), boolean.class, continuation);
        constructor.setAccessible(true);
        Object transaction =
                modern
                        ? constructor.newInstance(model, value, null, weather ? 0 : 1)
                        : constructor.newInstance(model, value, null);
        Class<?> scope = Class.forName("kotlinx.coroutines.CoroutineScope", false, loader);
        Class<?> context = Class.forName("kotlin.coroutines.CoroutineContext", false, loader);
        Class<?> start = Class.forName("kotlinx.coroutines.CoroutineStart", false, loader);
        Class<?> function = Class.forName("kotlin.jvm.functions.Function2", false, loader);
        Method launch =
                Class.forName("kotlinx.coroutines.BuildersKt", false, loader)
                        .getMethod(
                                "launch$default",
                                scope,
                                context,
                                start,
                                function,
                                int.class,
                                Object.class);
        return launch.invoke(null, Reflect.field(model, "a"), null, null, transaction, 3, null);
    }

    static void changing(Object controller, boolean value) throws Exception {
        EditorBinding binding = EditorBinding.of(controller);
        if (binding.early != null) return;
        Object model = model(controller);
        if (binding.beta != null) {
            OneUi95Editor.editing(model, value);
            return;
        }
        if (binding.legacy) {
            Reflect.call(Reflect.field(model, "k"), "b", value, null, null, null, null);
            return;
        }
        OneUi95Editor.editing(model, value);
    }

    static void remeasure(Object controller, boolean weather) throws Exception {
        EditorBinding binding = EditorBinding.of(controller);
        if (binding.early != null) {
            toggle(controller, weather, true);
            return;
        }
        weather(binding, model(controller), weather);
    }

    private static void weather(EditorBinding binding, Object model, boolean value)
            throws ReflectiveOperationException {
        Method operation = binding.weather;
        Object useCase = NativeContract.findField(model.getClass(), null,
                operation.getDeclaringClass()).get(model);
        if (operation.getParameterCount() == 1) operation.invoke(useCase, value);
        else operation.invoke(useCase, value, true);
    }

    static void cancel(Object job) {
        if (job == null) return;
        try {
            Reflect.call(job, "cancel", (Object) null);
        } catch (Exception ignored) {
        }
    }
}
