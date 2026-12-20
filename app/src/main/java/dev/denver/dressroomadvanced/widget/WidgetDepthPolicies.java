package dev.denver.dressroomadvanced;

import android.os.Bundle;
import java.util.HashMap;
import java.util.Map;

/** Latest shared policy for each screen; orientation drafts can be older than the policy. */
final class WidgetDepthPolicies {
    private record Policy(int layouts, int depth, boolean offAod, Bundle depthData) {}
    private final Map<Integer, Policy> screens = new HashMap<>();
    void clear() { screens.clear(); }
    boolean contains(int screen) { return screens.containsKey(screen); }
    void adopt(Bundle profile) {
        Bundle data = null;
        if (profile.getInt("depth") == 1) {
            Bundle copy = new Bundle();
            byte[] mask = profile.getByteArray("depthMask");
            if (mask != null && mask.length > 0) copy.putByteArray("depthMask", mask.clone());
            String ref = profile.getString("depthMaskRef");
            if (ref != null && !ref.isEmpty()) copy.putString("depthMaskRef", ref);
            DepthMetadata.copy(profile, copy);
            if (!copy.isEmpty()) data = copy;
        }
        screens.put(
                ScreenIdentity.value(profile),
                new Policy(
                        profile.getInt("depthLayouts"),
                        profile.getInt("depth"),
                        profile.getBoolean("depthOffAod"),
                        data));
    }
    void overlay(Bundle profile) {
        Policy policy = screens.get(ScreenIdentity.value(profile));
        if (policy == null) return;
        profile.putInt("depthLayouts", policy.layouts);
        if (policy.layouts != 0) {
            profile.putInt("depth", policy.depth);
            profile.putBoolean("depthOffAod", policy.offAod);
            if (policy.depth == 1 && policy.depthData != null) {
                DepthSafety.clearMask(profile);
                byte[] mask = policy.depthData.getByteArray("depthMask");
                if (mask != null && mask.length > 0) profile.putByteArray("depthMask", mask.clone());
                String ref = policy.depthData.getString("depthMaskRef");
                if (ref != null && !ref.isEmpty()) profile.putString("depthMaskRef", ref);
                DepthMetadata.replace(policy.depthData, profile);
            }
        }
    }
    void clearDepth(int screen) {
        Policy policy = screens.get(screen);
        if (policy != null && policy.depth == 1)
            screens.put(screen, new Policy(policy.layouts, 2, policy.offAod, null));
    }
}
