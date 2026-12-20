package dev.denver.dressroomadvanced;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import java.util.ArrayList;
import java.util.List;

/** World owns the profile; its City children own font drawing, not root effects. */
final class ClockProfileOwner {
    private enum Kind { OTHER, CLOCK, WORLD, CITY }
    private static final String PREFIX = "com.samsung.android.uniform.widget.clock.";
    private static final ClassValue<Kind> kinds = new ClassValue<>() {
        @Override protected Kind computeValue(Class<?> type) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                String name = current.getName();
                if (name.equals(PREFIX + "WorldClockView")) return Kind.WORLD;
                if (name.equals(PREFIX + "CityClockView")) return Kind.CITY;
                if (name.equals(PREFIX + "AbsClockView")) return Kind.CLOCK;
            }
            return Kind.OTHER;
        }
    };

    private ClockProfileOwner() {}

    static View resolve(View clock) {
        if (kinds.get(clock.getClass()) != Kind.CITY) return clock;
        for (ViewParent parent = clock.getParent(); parent instanceof View view;
                parent = view.getParent()) {
            Kind kind = kinds.get(view.getClass());
            if (kind == Kind.OTHER) continue;
            // A different native clock or provider is an ownership boundary.
            return kind == Kind.WORLD
                            && view.getClass().getClassLoader() == clock.getClass().getClassLoader()
                    ? view : clock;
        }
        return clock;
    }

    static boolean world(View clock) {
        return kinds.get(clock.getClass()) == Kind.WORLD;
    }

    static List<View> fontRenderers(View clock) {
        if (!world(clock)) return List.of(clock);
        List<View> result = new ArrayList<>();
        collect(clock, clock, result);
        return result;
    }

    private static void collect(View owner, View view, List<View> result) {
        if (view != owner && kinds.get(view.getClass()) != Kind.OTHER) {
            if (resolve(view) == owner) result.add(view);
            return;
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                collect(owner, group.getChildAt(i), result);
    }
}
