package dev.denver.dressroomadvanced;

public final class EditorMenuEntriesTest {
    private record Entry(String tag) {}
    private static final class Toolbar {
        Entry[] items;
        android.content.Context context;
        void render() {}
    }
    private static int checks;
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    public static void main(String[] args) throws Exception {
        String marker = "module.advanced";
        Entry nativeFirst = new Entry("filters"), own = new Entry(marker), nativeLast = new Entry("weather"), blank = new Entry(null);
        Entry[] source = { nativeFirst, own, null, nativeLast, own, blank };
        Entry[] result = (Entry[]) EditorMenuEntries.without(source, marker, item -> ((Entry) item).tag());
        check(result.getClass() == Entry[].class, "Native component type changed");
        check(result.length == 4 && result[0] == nativeFirst && result[1] == null && result[2] == nativeLast && result[3] == blank,
                "Native menu content/order or untagged entries were changed");
        check(source.length == 6 && source[1] == own && source[4] == own, "Native source array was mutated");
        check(EditorMenuEntries.without(result, marker, item -> ((Entry) item).tag()) == result, "Unchanged toolbar replaced its array");
        Entry[] empty = (Entry[]) EditorMenuEntries.without(new Entry[] { own }, marker, item -> ((Entry) item).tag());
        check(empty.length == 0 && empty.getClass() == Entry[].class, "Module-only toolbar cannot return to empty");
        check(EditorMenuEntries.without(null, marker, item -> "") == null, "Missing native menu was manufactured");
        try {
            EditorMenuEntries.without(source, marker, item -> { throw new NoSuchMethodException("fixture"); });
            throw new AssertionError("Tag binding failure was swallowed");
        } catch (NoSuchMethodException expected) { checks++; }
        check(source[1] == own && source[3] == nativeLast, "Failed binding partially changed native menu");
        var items = Toolbar.class.getDeclaredField("items"); items.setAccessible(true);
        var tags = Entry.class.getDeclaredField("tag"); tags.setAccessible(true);
        var context = Toolbar.class.getDeclaredField("context"); context.setAccessible(true);
        var binding = new OneUi95Widgets.Toolbar(Toolbar.class.getDeclaredMethod("render"), items, tags, context,
                Entry.class.getDeclaredConstructor(String.class));
        Toolbar toolbar = new Toolbar(); toolbar.items = source;
        binding.add(toolbar, ignored -> { throw new AssertionError("Home-only toolbar initialized the module UI"); }, marker, false);
        check(toolbar.items.length == 4 && toolbar.items[0] == nativeFirst && toolbar.items[2] == nativeLast,
                "9.5 home-only toolbar retained Advanced");
        Entry[] stable = toolbar.items;
        binding.add(toolbar, ignored -> null, marker, false);
        check(toolbar.items == stable, "Repeated 9.5 exclusion changed the native array");
        System.out.println("Editor toolbar entry removal and native ownership: " + checks + " checks passed");
    }
}
