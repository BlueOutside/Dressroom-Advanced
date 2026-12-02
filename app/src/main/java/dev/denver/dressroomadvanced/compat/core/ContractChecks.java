package dev.denver.dressroomadvanced;

import java.util.List;

/** Version-independent checks. Ambiguity is a failed contract, never a tie-breaker. */
final class ContractChecks {
    private ContractChecks() {}

    static <T> T unique(List<T> matches, String role) throws NoSuchMethodException {
        if (matches.size() != 1)
            throw new NoSuchMethodException("Expected one " + role + ", found " + matches.size());
        return matches.get(0);
    }

    /** Intentionally ordered: callers use the first occurrence as a bytecode boundary. */
    static DexSignatures.Call firstCall(DexSignatures.Body body, String owner, String name)
            throws NoSuchMethodException {
        return body.calls().stream().filter(call -> call.owner().equals(owner)
                && call.name().equals(name)).findFirst()
                .orElseThrow(() -> new NoSuchMethodException(owner + "." + name));
    }
}
