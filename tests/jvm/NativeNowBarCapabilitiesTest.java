package dev.denver.dressroomadvanced;

import java.util.HashSet;
import java.util.Set;

public final class NativeNowBarCapabilitiesTest {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        Set<String> hooks = new HashSet<>();
        String prefix = "dressroom-advanced.labs-";
        check(!NativeNowBarCapabilities.hookSupport(hooks, NativeNowBarCapabilities.FINANCE),
                "Missing hooks hide the finance control");
        for (String id : new String[]{"ongoing-list", "google-search-gate", "finance-enabled",
                "commute-enabled", "commute-policy", "filtered-ongoing-list", "naver-sports-support"}) {
            hooks.add(prefix + id);
        }
        for (String feature : new String[]{NativeNowBarCapabilities.FINANCE,
                NativeNowBarCapabilities.COMMUTE, NativeNowBarCapabilities.SPORTS,
                NativeNowBarCapabilities.NAVER}) {
            check(NativeNowBarCapabilities.hookSupport(hooks, feature),
                    "Installed hooks remain available without live AppSearch documents: " + feature);
        }
        hooks.remove(prefix + "commute-policy");
        check(!NativeNowBarCapabilities.hookSupport(hooks, NativeNowBarCapabilities.COMMUTE),
                "Incomplete commute bypass stays hidden");
        hooks.remove(prefix + "google-search-gate");
        check(!NativeNowBarCapabilities.hookSupport(hooks, NativeNowBarCapabilities.FINANCE),
                "Finance needs its search gate path");
        check(NativeNowBarCapabilities.hookSupport(hooks, NativeNowBarCapabilities.NAVER),
                "Naver does not depend on Google search gate");
        check(NativeNowBarCapabilities.current("3 (3)", 66, 37, "3 (3)", 66, 37),
                "Current installed module and Samsung packages accept the observation");
        check(!NativeNowBarCapabilities.current("2 (2)", 66, 37, "3 (3)", 66, 37),
                "Stale module observations are hidden");
        check(!NativeNowBarCapabilities.current("3 (3)", 65, 37, "3 (3)", 66, 37),
                "Updated AOD requires a fresh observation");
        check(!NativeNowBarCapabilities.current("3 (3)", 66, 36, "3 (3)", 66, 37),
                "Updated SystemUI requires a fresh observation");
        check(!NativeNowBarCapabilities.current("Unknown", 66, 37, "Unknown", 66, 37),
                "Unknown builds never advertise confirmed support");
        check(NativeNowBarCapabilities.current("3 (3)", 0, 60, 36, "3 (3)", 0, 60, 36),
                "Clock Style provider works without an AOD package");
        check(!NativeNowBarCapabilities.current("3 (3)", 0, 59, 36, "3 (3)", 0, 60, 36),
                "Clock Style updates invalidate capability observations");
        System.out.println("Native Now Bar capabilities: " + checks + " checks passed");
    }
}
