package dev.denver.dressroomadvanced;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Native Battery card contract, anchored to its public getter rather than R8 class names. */
final class NativeBatteryCardBinding {
    private final Field manager;
    private final Field data;
    private final Method copy;
    private final Method setter;

    private NativeBatteryCardBinding(Field manager, Field data, Method copy, Method setter) {
        this.manager = manager;
        this.data = data;
        this.copy = copy;
        this.setter = setter;
    }

    static NativeBatteryCardBinding resolve(Class<?> owner, Class<?> card, Class<?> dataType,
            Class<?> item) throws ReflectiveOperationException {
        Method getter = card.getMethod("getBatteryManager");
        Class<?> managerType = getter.getReturnType();
        if (Modifier.isStatic(getter.getModifiers()) || getter.getParameterCount() != 0
                || managerType.isPrimitive() || managerType == Object.class) {
            throw new NoSuchMethodException("Invalid native Battery manager getter");
        }
        Field manager = uniqueField(owner, managerType);
        Field data = uniqueField(managerType, dataType);
        Method copy = null;
        for (Method method : dataType.getDeclaredMethods()) {
            if (!method.getName().equals("clone") || method.getParameterCount() != 0
                    || Modifier.isStatic(method.getModifiers()) || method.isBridge()
                    || !dataType.isAssignableFrom(method.getReturnType())) continue;
            if (copy != null) throw new NoSuchMethodException("Ambiguous native Battery data copy");
            method.setAccessible(true);
            copy = method;
        }
        if (copy == null) throw new NoSuchMethodException("Missing native Battery data copy");
        return new NativeBatteryCardBinding(manager, data, copy, payloadSetter(item, dataType));
    }

    private static Method payloadSetter(Class<?> item, Class<?> dataType)
            throws ReflectiveOperationException {
        Method getter = item.getMethod("getObject");
        Class<?> payload = getter.getReturnType();
        if (Modifier.isStatic(getter.getModifiers()) || !payload.isAssignableFrom(dataType)) {
            throw new NoSuchMethodException("Native Battery payload is incompatible with NowBarItem");
        }
        Method setter = item.getMethod("setObject", payload);
        if (Modifier.isStatic(setter.getModifiers()) || setter.getReturnType() != void.class) {
            throw new NoSuchMethodException("Invalid native NowBarItem payload setter");
        }
        setter.setAccessible(true);
        return setter;
    }

    private static Field uniqueField(Class<?> owner, Class<?> type) throws NoSuchFieldException {
        Field found = null;
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != type) continue;
                if (found != null) throw new NoSuchFieldException("Ambiguous native Battery dependency on " + owner.getName());
                field.setAccessible(true);
                found = field;
            }
        }
        if (found == null) throw new NoSuchFieldException("Missing native Battery dependency on " + owner.getName());
        return found;
    }

    Object snapshot(Object owner) throws ReflectiveOperationException {
        Object source = manager.get(owner);
        if (source == null) return null;
        Object value = data.get(source);
        if (value == null) return null;
        Object snapshot = copy.invoke(value);
        if (snapshot == value || !data.getType().isInstance(snapshot)) {
            throw new ReflectiveOperationException("Native Battery copy must return independent data");
        }
        return snapshot;
    }

    void setPayload(Object item, Object snapshot) throws ReflectiveOperationException {
        setter.invoke(item, snapshot);
    }
}
