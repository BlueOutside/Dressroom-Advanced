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
        verifyDreamSession();
        System.out.println("Native AOD position body/signature/order contracts: " + checks + " checks passed");
    }

    private static void rejectedDream(DexSignatures.Body plugin, DexSignatures.Body nativeBody,
            String reason) throws Exception {
        try { AodDreamSessionBinding.select(plugin, nativeBody); throw new AssertionError(reason); }
        catch (ReflectiveOperationException expected) { checks++; }
    }

    private static DexSignatures.Body dreamBody(DexSignatures.Body original, int access,
            Map<String, Integer> anchors, List<DexSignatures.Read> reads, List<DexSignatures.Call> calls) {
        return new DexSignatures.Body(original.owner(), original.name(), original.parameters(),
                original.result(), access, anchors, reads, original.writes(), calls);
    }

    private static void verifyDreamSession() throws Exception {
        String pluginType = "Lfixture/Plugin;", nativeType = "Lfixture/NativeDream;";
        var parameters = List.of("Landroid/view/ViewGroup;",
                "Lcom/android/systemui/plugins/aod/PluginAODSystemUIConfiguration;");
        var owner = new DexSignatures.Member(pluginType, "renamedOwner", nativeType);
        var started = new DexSignatures.Member(nativeType, "renamedFlag", "Z");
        var later = new DexSignatures.Member(nativeType, "unrelatedVisibility", "Z");
        var call = new DexSignatures.Call(20, nativeType, "renamedStart", parameters, "Z", false);
        var plugin = new DexSignatures.Body(pluginType, "onDreamingStarted", parameters, "Z", 1,
                Map.of(), List.of(new DexSignatures.Read(10, owner)), List.of(), List.of(call));
        var nativeBody = new DexSignatures.Body(nativeType, "renamedStart", parameters, "Z", 1,
                Map.of(AodDreamSessionBinding.ALREADY_STARTED, 30),
                List.of(new DexSignatures.Read(10, started), new DexSignatures.Read(50, later)),
                List.of(new DexSignatures.Write(40, started)), List.of());
        var contract = AodDreamSessionBinding.select(plugin, nativeBody);
        check(contract.owner().equals(owner) && contract.started().equals(started),
                "Dream ownership must follow the actual called ABI, including renamed fields/method");
        rejectedDream(plugin, dreamBody(nativeBody, 9, nativeBody.anchors(), nativeBody.reads(), List.of()),
                "Static native dream start accepted");
        rejectedDream(plugin, dreamBody(nativeBody, 1, Map.of(), nativeBody.reads(), List.of()),
                "Missing dream boundary log accepted");
        rejectedDream(plugin, dreamBody(nativeBody, 1, nativeBody.anchors(),
                List.of(new DexSignatures.Read(30, started)), List.of()), "Flag at/after log accepted");
        rejectedDream(plugin, dreamBody(nativeBody, 1, nativeBody.anchors(),
                List.of(new DexSignatures.Read(10, started), new DexSignatures.Read(15, later)), List.of()),
                "Ambiguous early native flags accepted");
        rejectedDream(dreamBody(plugin, 1, Map.of(), List.of(), List.of(call)), nativeBody,
                "Missing native owner read accepted");
        rejectedDream(dreamBody(plugin, 1, Map.of(), List.of(new DexSignatures.Read(10, owner),
                new DexSignatures.Read(15, new DexSignatures.Member(pluginType, "otherOwner", nativeType))),
                List.of(call)), nativeBody, "Ambiguous native owner accepted");
        rejectedDream(dreamBody(plugin, 1, Map.of(), plugin.reads(), List.of()), nativeBody,
                "Native body not called by plugin accepted");
        rejectedDream(dreamBody(plugin, 1, Map.of(), plugin.reads(), List.of(new DexSignatures.Call(
                20, nativeType, "renamedStart", parameters, "Z", true))), nativeBody,
                "Static native start call accepted");
        rejectedDream(dreamBody(plugin, 9, Map.of(), plugin.reads(), plugin.calls()), nativeBody,
                "Static plugin entry accepted");
        rejectedDream(new DexSignatures.Body(pluginType, "onDreamingStarted", List.of("I"), "Z", 1,
                Map.of(), plugin.reads(), List.of(), plugin.calls()), nativeBody,
                "Wrong plugin signature accepted");
        check(AodDreamSessionBinding.shouldObserveStart(false, false, true),
                "Tap-to-show/suppressed AOD still creates a native dream session");
        check(!AodDreamSessionBinding.shouldObserveStart(false, true, true),
                "An already-started false return must not replace the root");
        check(!AodDreamSessionBinding.shouldObserveStart(false, false, false),
                "A failed native start must not create a session");
        check(!AodDreamSessionBinding.shouldObserveStart(false, null, true)
                        && !AodDreamSessionBinding.shouldObserveStart(false, false, null),
                "Unknown native observations cannot establish a transition");
        check(AodDreamSessionBinding.shouldObserveStart(true, null, null),
                "Unavailable optional binding must preserve the native result fallback");
    }
}
