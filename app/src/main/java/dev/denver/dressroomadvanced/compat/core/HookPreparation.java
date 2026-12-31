package dev.denver.dressroomadvanced;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Remember successful ART preparation across temporary hook lifetimes and provider reloads. */
final class HookPreparation {
    private static final ClassValue<Set<Method>> prepared = new ClassValue<>() {
        @Override
        protected Set<Method> computeValue(Class<?> owner) {
            return ConcurrentHashMap.newKeySet();
        }
    };

    private HookPreparation() {}

    static void deoptimize(Method method, Predicate<Method> attempt) {
        Set<Method> methods = prepared.get(method.getDeclaringClass());
        // Best effort. Never cache a refusal or exception, or hold a lock across the bridge.
        if (!methods.contains(method) && attempt.test(method)) methods.add(method);
    }
}
