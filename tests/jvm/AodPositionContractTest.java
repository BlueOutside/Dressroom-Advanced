package dev.denver.dressroomadvanced;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AodPositionContractTest {
    private static int checks;
    private static final String OWNER = "Lfixture/PositionManager;", LISTENER = "Lfixture/Listener;", COMPONENT = "Lfixture/Component;";
    private static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); checks++; }
    private static DexSignatures.Call call(int offset, String owner, String name) {
        return new DexSignatures.Call(offset, owner, name, List.of(), "V", false);
    }
    private static DexSignatures.Body body(String name, String anchor, String result, List<String> parameters, List<DexSignatures.Call> calls) {
        return new DexSignatures.Body(OWNER, name, parameters, result, 1, Map.of(anchor, 1), List.of(), List.of(), calls);
    }
    private static ArrayList<DexSignatures.Body> fixture() {
        return new ArrayList<>(List.of(
                body("batchDispatch", AodPositionContract.ALL, "V", List.of(), List.of(
                        call(10, "Lfixture/Controller;", "updatePosition"), call(30, LISTENER, "onPositionUpdated"))),
                body("componentDispatch", AodPositionContract.ONE, "V", List.of(COMPONENT), List.of(call(10, LISTENER, "onPositionUpdated"))),
                body("register", AodPositionContract.REGISTER, "V", List.of(COMPONENT, LISTENER), List.of()),
                body("position", AodPositionContract.POSITION, "Landroid/graphics/Point;", List.of(COMPONENT, "Z"), List.of())));
    }
    private static DexSignatures.Body replace(DexSignatures.Body b, String owner, int access, String result, List<DexSignatures.Call> calls) {
        return new DexSignatures.Body(owner, b.name(), b.parameters(), result, access, b.anchors(), b.reads(), b.writes(), calls);
    }
    private static void rejected(List<DexSignatures.Body> bodies, String reason) throws Exception {
        try { AodPositionContract.select(bodies); throw new AssertionError(reason); }
        catch (NoSuchMethodException expected) { checks++; }
    }
    public static void main(String[] args) throws Exception {
        var fixture = fixture(); var found = AodPositionContract.select(fixture);
        check(found.all() == fixture.get(0) && found.one() == fixture.get(1), "Wrong native dispatch roles");
        for (int missing = 0; missing < 4; missing++) {
            var bad = fixture(); bad.remove(missing); rejected(bad, "Partial contract accepted");
        }
        var bad = fixture(); bad.add(bad.get(0)); rejected(bad, "Ambiguous batch selected");
        bad = fixture(); bad.add(bad.get(1)); rejected(bad, "Ambiguous component selected");
        bad = fixture(); bad.set(0, replace(bad.get(0), OWNER, 9, "V", bad.get(0).calls())); rejected(bad, "Static batch accepted");
        bad = fixture(); bad.set(0, replace(bad.get(0), OWNER, 1, "Z", bad.get(0).calls())); rejected(bad, "Wrong result accepted");
        bad = fixture(); bad.set(0, replace(bad.get(0), OWNER, 1, "V", List.of(
                call(50, "Lfixture/Controller;", "updatePosition"), call(30, LISTENER, "onPositionUpdated"))));
        rejected(bad, "Listener before controller update accepted");
        bad = fixture(); bad.set(0, replace(bad.get(0), OWNER, 1, "V", List.of(call(30, LISTENER, "onPositionUpdated"))));
        rejected(bad, "Batch without controller update accepted");
        bad = fixture(); bad.set(1, replace(bad.get(1), "Lfixture/Unrelated;", 1, "V", bad.get(1).calls()));
        rejected(bad, "Component from another manager accepted");
        bad = fixture(); bad.set(1, replace(bad.get(1), OWNER, 1, "V", List.of(call(10, "Lfixture/WrongListener;", "onPositionUpdated"))));
        rejected(bad, "Different callback interface accepted");
        bad = fixture(); bad.set(2, body("register", AodPositionContract.REGISTER, "V", List.of(COMPONENT, "Ljava/lang/Object;"), List.of()));
        rejected(bad, "Wrong registration callback type accepted");
        bad = fixture(); bad.set(3, body("position", AodPositionContract.POSITION, "Landroid/graphics/Point;", List.of("I", "Z"), List.of()));
        rejected(bad, "Wrong component descriptor accepted");
        var single = fixture();
        single.set(3, body("position", AodPositionContract.POSITION, "Landroid/graphics/Point;", List.of(COMPONENT), List.of()));
        check(AodPositionContract.select(single).all() == single.get(0), "Single-component Clock Style getter rejected");
        bad = fixture(); bad.add(single.get(3)); rejected(bad, "Ambiguous position getter accepted");
        bad = fixture(); bad.set(3, body("position", AodPositionContract.POSITION, "Landroid/graphics/Point;", List.of(COMPONENT, "I"), List.of()));
        rejected(bad, "Unverified position getter variant accepted");
        fixture.add(body("unrelated", "unrelated", "V", List.of(), List.of()));
        check(AodPositionContract.select(fixture).all() == fixture.get(0), "Unrelated method changes discovery");
        System.out.println("Native AOD position body/signature/order contracts: " + checks + " checks passed");
    }
}
