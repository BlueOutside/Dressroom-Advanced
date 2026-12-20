package dev.denver.dressroomadvanced;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Optional native dream-session ownership; the AOD visibility result is independent. */
final class AodDreamSessionBinding {
    static final String ALREADY_STARTED = "!@AlwaysOnDisplayEx: onStart: already started";
    private static final List<String> PARAMETERS = List.of("Landroid/view/ViewGroup;",
            "Lcom/android/systemui/plugins/aod/PluginAODSystemUIConfiguration;");
    record Contract(DexSignatures.Member owner, DexSignatures.Member started) {}

    private final Field owner, started;

    private AodDreamSessionBinding(Contract contract, ClassLoader loader)
            throws ReflectiveOperationException {
        owner = contract.owner().field(loader);
        started = contract.started().field(loader);
    }

    static AodDreamSessionBinding resolve(Method pluginStart) throws ReflectiveOperationException {
        ClassLoader loader = pluginStart.getDeclaringClass().getClassLoader();
        try {
            var pluginBody = DexSignatures.body(pluginStart);
            var candidates = new ArrayList<Contract>();
            for (var call : pluginBody.calls()) {
                if (call.isStatic() || !call.result().equals("Z")
                        || !call.parameters().equals(PARAMETERS)) continue;
                var nativeBody = DexSignatures.body(call.method(loader), Set.of(ALREADY_STARTED));
                if (nativeBody.anchors().containsKey(ALREADY_STARTED))
                    candidates.add(select(pluginBody, nativeBody));
            }
            return new AodDreamSessionBinding(
                    ContractChecks.unique(candidates, "Native dream-session boundary"), loader);
        } catch (java.io.IOException error) {
            throw new ReflectiveOperationException("Could not inspect native dream-session boundary", error);
        }
    }

    static Contract select(DexSignatures.Body pluginBody, DexSignatures.Body nativeBody)
            throws ReflectiveOperationException {
        if ((pluginBody.access() & 8) != 0 || !pluginBody.name().equals("onDreamingStarted")
                || !pluginBody.result().equals("Z") || !pluginBody.parameters().equals(PARAMETERS)
                || (nativeBody.access() & 8) != 0 || !nativeBody.result().equals("Z")
                || !nativeBody.parameters().equals(PARAMETERS)
                || !nativeBody.anchors().containsKey(ALREADY_STARTED))
            throw new NoSuchMethodException("Unverified native dream-session boundary");
        ContractChecks.unique(pluginBody.calls().stream().filter(call -> !call.isStatic()
                && call.owner().equals(nativeBody.owner()) && call.name().equals(nativeBody.name())
                && call.result().equals(nativeBody.result())
                && call.parameters().equals(nativeBody.parameters())).toList(), "Plugin dream-session call");
        return new Contract(pluginBody.uniqueRead(pluginBody.owner(), nativeBody.owner(), null),
                nativeBody.uniqueRead(nativeBody.owner(), "Z", ALREADY_STARTED));
    }

    /** Null owner is an unavailable observation, not a confirmed stopped session. */
    Boolean started(Object plugin) throws IllegalAccessException {
        Object nativeOwner = owner.get(plugin);
        return nativeOwner == null ? null : started.getBoolean(nativeOwner);
    }

    static boolean shouldObserveStart(boolean result, Boolean before, Boolean after) {
        return result || Boolean.FALSE.equals(before) && Boolean.TRUE.equals(after);
    }
}
