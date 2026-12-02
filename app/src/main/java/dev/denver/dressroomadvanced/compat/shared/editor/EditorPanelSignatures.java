package dev.denver.dressroomadvanced;

import java.io.IOException;
import java.util.Set;

/** Native panel entry shared by the 8.0 and 9.5 adapters. Not an OS-version test. */
final class EditorPanelSignatures {
    private EditorPanelSignatures() {}

    static DexSignatures.Body openBody(ClassLoader loader, String controller)
            throws IOException, ReflectiveOperationException {
        return ContractChecks.unique(DexSignatures.find(loader, Set.of("onClick", "getRoot(...)")).stream()
                .filter(body -> (controller == null || body.owner().equals(controller))
                        && body.parameters().isEmpty() && body.result().equals("Z")
                        && (body.access() & 8) == 0 && body.anchors().containsKey("onClick")
                        && body.anchors().containsKey("getRoot(...)")
                        && body.calls().stream().anyMatch(call ->
                                call.owner().equals("Lcom/google/android/material/tabs/TabLayout;")
                                        && call.name().equals("setTabTextColors"))).toList(),
                "clock panel opener");
    }
}
