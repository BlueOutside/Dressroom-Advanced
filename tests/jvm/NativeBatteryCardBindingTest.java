package dev.denver.dressroomadvanced;

public final class NativeBatteryCardBindingTest {
    private static int checks;
    private static boolean cardInitialized;
    private interface Payload {}
    private static class Data implements Payload, Cloneable {
        int level;
        Data(int level) { this.level = level; }
        @Override public Data clone() { return new Data(level); }
    }
    private static final class SharedData extends Data {
        SharedData() { super(5); }
        @Override public Data clone() { return this; }
    }
    private static final class Manager { Data renamedData = new Data(73); }
    private static class Owner { Manager renamedDependency = new Manager(); }
    private static final class InheritedOwner extends Owner { Object unrelated; }
    public static final class Card {
        static { cardInitialized = true; }
        public Manager getBatteryManager() { throw new AssertionError("Never invoke a view getter while binding"); }
    }
    public static final class Item {
        Payload value;
        public Payload getObject() { return value; }
        public void setObject(Payload value) { this.value = value; }
    }
    public static final class LegacyItem {
        Object value;
        public Object getObject() { return value; }
        public void setObject(Object value) { this.value = value; }
    }
    private static final class AmbiguousOwner { Manager first, second; }
    private static final class MissingOwner { Object unrelated; }
    private static final class AmbiguousManager { Data first, second; }
    private static final class AmbiguousDataOwner { AmbiguousManager dependency; }
    public static final class AmbiguousCard { public AmbiguousManager getBatteryManager() { return null; } }
    public static final class StaticCard { public static Manager getBatteryManager() { return null; } }
    public static final class UntypedCard { public Object getBatteryManager() { return null; } }
    public static final class WrongItem {
        public String getObject() { return ""; }
        public void setObject(String value) {}
    }
    public static final class WrongSetter {
        public Payload getObject() { return null; }
        public Payload setObject(Payload value) { return value; }
    }
    public static final class StaticSetter {
        public Payload getObject() { return null; }
        public static void setObject(Payload value) {}
    }
    private interface Checked { void run() throws ReflectiveOperationException; }
    private static void check(boolean value, String reason) {
        checks++;
        if (!value) throw new AssertionError(reason);
    }
    private static void rejects(Checked task, String reason) throws Exception {
        try { task.run(); throw new AssertionError(reason); }
        catch (ReflectiveOperationException expected) { checks++; }
    }
    public static void main(String[] args) throws Exception {
        var binding = NativeBatteryCardBinding.resolve(Owner.class, Card.class, Data.class, Item.class);
        check(!cardInitialized, "Binding metadata must not initialize Samsung view classes");
        Owner owner = new Owner();
        Data copy = (Data) binding.snapshot(owner);
        check(copy != owner.renamedDependency.renamedData && copy.level == 73,
                "A manager with arbitrary class/field names yields an independent native data snapshot");
        copy.level = 12;
        check(owner.renamedDependency.renamedData.level == 73, "Modifying a card snapshot cannot mutate Samsung's live battery source");
        Item item = new Item(); binding.setPayload(item, copy);
        check(item.value == copy, "Typed NowBarItem payload setter works without any Object overload");
        owner.renamedDependency.renamedData.level = 84;
        check(((Data) binding.snapshot(owner)).level == 84, "Later snapshots follow fresh native battery values");
        owner.renamedDependency.renamedData = null;
        check(binding.snapshot(owner) == null, "Missing initial battery data waits rather than creating an empty card");
        owner.renamedDependency = null;
        check(binding.snapshot(owner) == null, "An unready native manager does not crash");
        var inherited = NativeBatteryCardBinding.resolve(InheritedOwner.class, Card.class, Data.class, Item.class);
        check(((Data) inherited.snapshot(new InheritedOwner())).level == 73, "Inherited native dependency fields are supported");
        var legacy = NativeBatteryCardBinding.resolve(Owner.class, Card.class, Data.class, LegacyItem.class);
        LegacyItem legacyItem = new LegacyItem(); legacy.setPayload(legacyItem, new Data(99));
        check(((Data) legacyItem.value).level == 99, "Older untyped payload APIs remain compatible");
        rejects(() -> NativeBatteryCardBinding.resolve(AmbiguousOwner.class, Card.class, Data.class, Item.class),
                "Never guess between multiple native battery managers");
        rejects(() -> NativeBatteryCardBinding.resolve(MissingOwner.class, Card.class, Data.class, Item.class),
                "A missing manager dependency must remain unavailable");
        rejects(() -> NativeBatteryCardBinding.resolve(AmbiguousDataOwner.class, AmbiguousCard.class, Data.class, Item.class),
                "Never guess between multiple native battery data fields");
        rejects(() -> NativeBatteryCardBinding.resolve(Owner.class, StaticCard.class, Data.class, Item.class),
                "A static method is not the native battery view getter");
        rejects(() -> NativeBatteryCardBinding.resolve(Owner.class, UntypedCard.class, Data.class, Item.class),
                "An untyped getter cannot authorize dependency scanning");
        rejects(() -> NativeBatteryCardBinding.resolve(Owner.class, Card.class, Data.class, WrongItem.class),
                "An incompatible payload type is not supported");
        rejects(() -> NativeBatteryCardBinding.resolve(Owner.class, Card.class, Data.class, WrongSetter.class),
                "A non-void setter is not the native payload contract");
        rejects(() -> NativeBatteryCardBinding.resolve(Owner.class, Card.class, Data.class, StaticSetter.class),
                "A static setter is not a native item instance API");
        Owner shared = new Owner(); shared.renamedDependency.renamedData = new SharedData();
        rejects(() -> binding.snapshot(shared), "Never share Samsung's mutable source when a copy returns itself");
        check(!cardInitialized, "No binding/read operation instantiated or initialized the native card");
        System.out.println("Native Battery card binding: " + checks + " checks passed");
    }
}
