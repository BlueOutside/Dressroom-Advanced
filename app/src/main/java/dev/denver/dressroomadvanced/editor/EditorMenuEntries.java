package dev.denver.dressroomadvanced;

import java.lang.reflect.Array;
import java.util.ArrayList;

/** Remove only our tagged entry when a pooled native toolbar moves to a home-only target. */
final class EditorMenuEntries {
    interface Tag { String read(Object item) throws ReflectiveOperationException; }
    static Object without(Object current, String marker, Tag tag) throws ReflectiveOperationException {
        if (current == null) return null;
        int count = Array.getLength(current);
        ArrayList<Object> keep = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Object item = Array.get(current, i);
            if (item == null || !marker.equals(tag.read(item))) keep.add(item);
        }
        if (keep.size() == count) return current;
        Object result = Array.newInstance(current.getClass().getComponentType(), keep.size());
        for (int i = 0; i < keep.size(); i++) Array.set(result, i, keep.get(i));
        return result;
    }
}
