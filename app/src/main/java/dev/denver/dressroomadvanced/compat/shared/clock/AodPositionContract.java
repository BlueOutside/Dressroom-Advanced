package dev.denver.dressroomadvanced;

import java.util.List;
import java.util.Set;

/** Body/descriptor contract shared by runtime discovery and the offline APK audit. */
final class AodPositionContract {
    static final String ALL = "updatePosition: ";
    static final String ONE = "notifyPositionUpdated: component=";
    static final String REGISTER = "registerListener: component=";
    static final String POSITION = "getAODFinalPosition: component=";
    static final Set<String> ANCHORS = Set.of(ALL, ONE, REGISTER, POSITION);
    record Binding(DexSignatures.Body all, DexSignatures.Body one) {}

    static Binding select(List<DexSignatures.Body> bodies) throws NoSuchMethodException {
        var all = ContractChecks.unique(bodies.stream()
                .filter(body -> body.matches(ALL) && body.calls().stream().anyMatch(AodPositionContract::callback))
                .toList(), "AOD position batch dispatch");
        var callback = ContractChecks.unique(all.calls().stream().filter(AodPositionContract::callback).toList(),
                "AOD position listener call");
        if (all.calls().stream().noneMatch(call -> !call.isStatic() && call.name().equals("updatePosition")
                && call.parameters().isEmpty() && call.result().equals("V") && call.offset() < callback.offset()))
            throw new NoSuchMethodException("AOD position listeners do not follow controller updates");
        var one = ContractChecks.unique(bodies.stream().filter(body -> body.owner().equals(all.owner())
                && (body.access() & 8) == 0 && body.result().equals("V") && body.anchors().containsKey(ONE)
                && body.parameters().size() == 1 && body.parameters().get(0).startsWith("L")
                && body.calls().stream().anyMatch(call -> callback(call) && call.owner().equals(callback.owner())))
                .toList(), "AOD component position dispatch");
        ContractChecks.unique(bodies.stream().filter(body -> body.owner().equals(all.owner())
                && (body.access() & 8) == 0 && body.result().equals("V") && body.anchors().containsKey(REGISTER)
                && body.parameters().equals(List.of(one.parameters().get(0), callback.owner())))
                .toList(), "AOD native listener registration");
        ContractChecks.unique(bodies.stream().filter(body -> body.owner().equals(all.owner())
                && (body.access() & 8) == 0 && body.anchors().containsKey(POSITION)
                && body.result().equals("Landroid/graphics/Point;")
                && (body.parameters().equals(List.of(one.parameters().get(0), "Z"))
                        || body.parameters().equals(List.of(one.parameters().get(0)))))
                .toList(), "AOD final component position");
        return new Binding(all, one);
    }

    private static boolean callback(DexSignatures.Call call) {
        return !call.isStatic() && call.name().equals("onPositionUpdated")
                && call.parameters().isEmpty() && call.result().equals("V");
    }
}
