package dev.denver.dressroomadvanced;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Direct and provider-backed Samsung dependencies, shared across all supported APK ABIs. */
final class NativeDependency {
    private NativeDependency() {}
    private record Names(String direct,String provider) {}
    private record Access(Field field,boolean supplied) {}
    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<Names,Access>> accessors=new ClassValue<>() {
        protected java.util.concurrent.ConcurrentHashMap<Names,Access> computeValue(Class<?> owner) {
            return new java.util.concurrent.ConcurrentHashMap<>();
        }
    };

    private static Access accessor(Class<?> owner,String direct,String provider) throws NoSuchFieldException {
        Names key=new Names(direct,provider);
        var cache=accessors.get(owner);Access cached=cache.get(key);
        if(cached!=null)return cached;
        Field field;boolean supplied=false;
        try {field=Reflect.findField(owner,direct);}
        catch(NoSuchFieldException missing) {field=Reflect.findField(owner,provider);supplied=true;}
        if(java.lang.reflect.Modifier.isStatic(field.getModifiers()))
            throw new NoSuchFieldException("Expected instance dependency: "+field);
        Access found=new Access(field,supplied);Access raced=cache.putIfAbsent(key,found);
        return raced==null?found:raced;
    }

    static Object member(Object owner,String directName,String providerName) throws ReflectiveOperationException {
        Access access=accessor(owner.getClass(),directName,providerName);
        // The alternate member is explicitly the provider in this native contract.
        if(!access.supplied)return read(owner,access.field);
        Object value=access.field.get(owner);
        return value==null?null:Reflect.call(value,"get");
    }

    static Object member(Object owner,String name) throws ReflectiveOperationException {
        return read(owner,Reflect.findField(owner.getClass(),name));
    }

    private static Object read(Object owner,Field field) throws ReflectiveOperationException {
        if(java.lang.reflect.Modifier.isStatic(field.getModifiers()))
            throw new NoSuchFieldException("Expected instance dependency: "+field);
        Object value=field.get(owner);
        Method provider=providers.get(field.getType()).orElse(null);
        return value==null || provider==null?value:provider.invoke(value);
    }

    private static final ClassValue<java.util.Optional<Method>> providers=new ClassValue<>() {
        protected java.util.Optional<Method> computeValue(Class<?> type) {
            if(type.getName().equals("javax.inject.Provider")) {
                try {return java.util.Optional.of(type.getMethod("get"));}
                catch(NoSuchMethodException absent){return java.util.Optional.empty();}
            }
            for(Class<?> parent:type.getInterfaces()) {
                var method=get(parent);if(method.isPresent())return method;
            }
            Class<?> parent=type.getSuperclass();
            return parent==null?java.util.Optional.empty():get(parent);
        }
    };

    /** The named field is already known to be a supplier in this native contract. */
    static Object provided(Object owner,String directName,String providerName) throws ReflectiveOperationException {
        Object value=accessor(owner.getClass(),directName,providerName).field.get(owner);
        return value==null?null:Reflect.call(value,"get");
    }

    static boolean isZeroArgSupplier(Class<?> type) {
        if (type == null || !type.isInterface()) return false;
        Method[] methods = type.getMethods();
        if (methods.length != 1) return false;
        Method m = methods[0];
        return m.getName().equals("get")
                && m.getParameterCount() == 0
                && m.getReturnType() == Object.class;
    }

    static Object unwrapSupplier(Object owner, String preferredField, Class<?> expectedValue)
            throws ReflectiveOperationException {
        Field inspected = null;
        if (preferredField != null) {
            try {
                java.lang.reflect.Field f = owner.getClass().getDeclaredField(preferredField);
                inspected = f;
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    Object raw = f.get(owner);
                    if (raw != null) {
                        if (expectedValue.isInstance(raw)) return raw;
                        if (isZeroArgSupplier(f.getType())) {
                            Object supplied = Reflect.call(raw, "get");
                            if (expectedValue.isInstance(supplied)) return supplied;
                        }
                    }
                }
            } catch (ReflectiveOperationException ignored) {
                // The preferred name is a hint, not proof of this supplier's role.
            }
        }
        Object matched = null;
        for (java.lang.reflect.Field f : owner.getClass().getDeclaredFields()) {
            // A replaceable supplier is sampled once per lookup, including null/failure.
            if (f.equals(inspected)) continue;
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive())
                continue;
            f.setAccessible(true);
            Object raw = f.get(owner);
            if (raw == null) continue;
            Object candidate = null;
            if (expectedValue.isInstance(raw)) {
                candidate = raw;
            } else if (isZeroArgSupplier(f.getType())) {
                try {
                    Object supplied = Reflect.call(raw, "get");
                    if (expectedValue.isInstance(supplied)) candidate = supplied;
                } catch (ReflectiveOperationException ignored) {
                }
            }
            if (candidate != null) {
                if (matched != null && matched != candidate) {
                    throw new NoSuchFieldException(
                            "Ambiguous supplier for "
                                    + expectedValue.getName()
                                    + " on "
                                    + owner.getClass().getName());
                }
                matched = candidate;
            }
        }
        if (matched == null) {
            throw new NoSuchFieldException(
                    "Missing supplier for "
                            + expectedValue.getName()
                            + " on "
                            + owner.getClass().getName());
        }
        return matched;
    }

}
