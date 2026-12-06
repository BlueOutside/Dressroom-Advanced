package dev.denver.dressroomadvanced;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Resolves erased observable repositories by their data role, never a short field name. */
final class ObservableRepository {
    private ObservableRepository() {}

    private static final ClassValue<List<Field>> fields = new ClassValue<>() {
        protected List<Field> computeValue(Class<?> owner) {
            var result = new ArrayList<Field>();
            for (Class<?> type = owner; type != null && type != Object.class;
                    type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                    result.add(field);
                }
            }
            return List.copyOf(result);
        }
    };

    private static final ClassValue<List<Method>> getters = new ClassValue<>() {
        protected List<Method> computeValue(Class<?> owner) {
            try {
                Method getter = owner.getMethod("getData");
                if (Modifier.isStatic(getter.getModifiers()) || getter.getReturnType() == void.class)
                    return List.of();
                getter.setAccessible(true);
                return List.of(getter);
            } catch (NoSuchMethodException absent) {
                return List.of();
            }
        }
    };

    static Object find(Object owner, Class<?> dataType) throws ReflectiveOperationException {
        Set<Object> matches = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(owner, dataType, matches, Collections.newSetFromMap(new IdentityHashMap<>()));
        return unique(owner, dataType, matches);
    }

    static Object findNested(Object owner, Class<?> dataType) throws ReflectiveOperationException {
        Set<Object> matches = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> repositories = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Field field : fields.get(owner.getClass())) {
            field.setAccessible(true);
            Object useCase = field.get(owner);
            if (useCase != null && visited.add(useCase)) collect(useCase, dataType, matches, repositories);
        }
        return unique(owner, dataType, matches);
    }

    private static void collect(Object owner, Class<?> dataType, Set<Object> matches, Set<Object> visited)
            throws ReflectiveOperationException {
        for (Field field : fields.get(owner.getClass())) {
            // Do not open unrelated framework/JDK object internals while scanning a use case.
            if (field.getType() != Object.class && getters.get(field.getType()).isEmpty()) continue;
            field.setAccessible(true);
            Object repo = field.get(owner);
            if (repo == null || !visited.add(repo)) continue;
            for (Method getter : getters.get(repo.getClass())) {
                Class<?> result = getter.getReturnType();
                if (result.isPrimitive() || (!result.isAssignableFrom(dataType)
                        && !dataType.isAssignableFrom(result))) continue;
                if (dataType.isInstance(getter.invoke(repo))) matches.add(repo);
            }
        }
    }

    private static Object unique(Object owner, Class<?> dataType, Set<Object> matches)
            throws NoSuchFieldException {
        if (matches.size() != 1)
            throw new NoSuchFieldException("Expected one observable repo for " + dataType.getName()
                    + " on " + owner.getClass().getName() + ", found " + matches.size());
        return matches.iterator().next();
    }
}
