package dev.denver.dressroomadvanced;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

/** Regression coverage for the native Now Bar auto-expand collapse policy. */
public final class NowBarAutoExpandPolicyTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    /** Collapses inside the wake transition window must never latch manual suppression. */
    private static void verifyWakeTransitionCollapsesAreNotManual() {
        NowBarAutoExpand.CollapseGuard guard = new NowBarAutoExpand.CollapseGuard();
        check(!guard.isManualCollapse(), "A fresh guard suppresses nothing");

        long wake = 5_000L;
        guard.onWake(wake);
        check(
                !guard.onNativeCollapse(wake + 1L),
                "A collapse right after startedWakingUp is the keyguard transition, not user input");
        check(
                !guard.onNativeCollapse(
                        wake + NowBarAutoExpand.CollapseGuard.WAKE_COLLAPSE_GRACE_MS - 1L),
                "Collapses inside the wake grace window must not latch manual suppression");
        check(!guard.isManualCollapse(), "Wake-transition collapses leave no suppression behind");

        check(
                guard.onNativeCollapse(wake + NowBarAutoExpand.CollapseGuard.WAKE_COLLAPSE_GRACE_MS),
                "A collapse at the end of the wake grace window is user input again");
        check(guard.isManualCollapse(), "Post-wake manual collapse latches suppression");

        // Without any recorded wake, a native collapse can only be deliberate.
        NowBarAutoExpand.CollapseGuard cold = new NowBarAutoExpand.CollapseGuard();
        check(cold.onNativeCollapse(123L), "Collapses without wake history latch immediately");
    }

    /** Manual suppression persists until screen-off and releases on the next screen-off. */
    private static void verifyManualCollapseLifecycle() {
        NowBarAutoExpand.CollapseGuard guard = new NowBarAutoExpand.CollapseGuard();
        long wake = 1_000L;
        guard.onWake(wake);
        check(!guard.onNativeCollapse(wake + 500L), "Early post-wake collapse is a transition");

        check(
                guard.onNativeCollapse(wake + 10_000L),
                "A deliberate later collapse is manual user input");
        check(guard.isManualCollapse(), "Manual collapse suppresses automatic expansion");

        // A later wake inside its own grace window must not release a real manual latch.
        guard.onWake(wake + 20_000L);
        check(!guard.onNativeCollapse(wake + 20_500L), "Another transition collapse is ignored");
        check(
                guard.isManualCollapse(),
                "A wake transition does not release a genuine manual suppression");

        guard.onScreenOff();
        check(!guard.isManualCollapse(), "Screen-off releases manual suppression");
        check(
                guard.onNativeCollapse(wake + 60_000L),
                "After screen-off, collapses can latch manual suppression again");
    }

    /** Auto-expand is an opt-in extra: toggleable but off by default. */
    private static void verifyAutoExpandIsOptIn() {
        check(
                Arrays.asList(ExtrasPreferences.FLAGS).contains(NowBarAutoExpand.KEY),
                "ExtrasPreferences.FLAGS missing NowBarAutoExpand.KEY");
        check(
                !Arrays.asList(ExtrasPreferences.DEFAULT_TRUE_FLAGS)
                        .contains(NowBarAutoExpand.KEY),
                "autoExpandNowBarMedia must default to off (not in DEFAULT_TRUE_FLAGS)");
    }

    /** Pins the obfuscation-resistant resolver OneUi9MediaAutoExpandBinding falls back to. */
    private static void verifyObfuscatedStateViewModelFallbackContract() throws Exception {
        Method viewModel =
                OneUi95MediaCollapse.class.getDeclaredMethod("viewModel", ClassLoader.class);
        check(Modifier.isStatic(viewModel.getModifiers()), "viewModel(loader) must be static");
        check(
                viewModel.getReturnType() == Class.class,
                "viewModel(loader) must resolve to a Class for the binding's wake hook");
    }

    /**
     * Pins the enable-after-attachment fix. Enabling the setting while a card is already
     * attached must arm the screen-off reset exactly like the attach path does, otherwise a
     * manual close latched before or after enabling could never be released. The live wiring
     * needs Android runtime hooks (covered by device probes and on-device verification), so
     * this contract locks the structural pieces that make the arm-once lifecycle possible:
     * every enable path funnels through startTracking(Context), which owns the single
     * screen-off receiver plus its registered flag.
     */
    private static void verifyEnableAfterAttachmentArmsReceiver() throws Exception {
        Class<?> stateClass =
                Class.forName("dev.denver.dressroomadvanced.NowBarAutoExpand$State");

        Method startTracking =
                stateClass.getDeclaredMethod("startTracking", android.content.Context.class);
        check(
                java.lang.reflect.Modifier.isPrivate(startTracking.getModifiers()),
                "startTracking(Context) is the single enable-path entry point");

        boolean hasRegisterRoutine = false;
        for (Method method : stateClass.getDeclaredMethods()) {
            if (!"registerScreenOffReceiver".equals(method.getName())) continue;
            if (!java.util.Arrays.equals(
                    method.getParameterTypes(), new Class<?>[] {android.content.Context.class})) {
                continue;
            }
            hasRegisterRoutine = true;
        }
        check(
                hasRegisterRoutine,
                "State must own a registerScreenOffReceiver(Context) arm routine");

        java.lang.reflect.Field armedFlag = stateClass.getDeclaredField("screenOffReceiverRegistered");
        check(armedFlag.getType() == boolean.class, "The arm flag must stay a primitive boolean");

        java.lang.reflect.Field receiverField = stateClass.getDeclaredField("screenOffReceiver");
        check(
                android.content.BroadcastReceiver.class.isAssignableFrom(receiverField.getType()),
                "State must keep the screen-off broadcast receiver as an instance field so one "
                        + "armed receiver serves every enable path");
    }

    public static void main(String[] args) throws Exception {
        verifyWakeTransitionCollapsesAreNotManual();
        verifyManualCollapseLifecycle();
        verifyAutoExpandIsOptIn();
        verifyObfuscatedStateViewModelFallbackContract();
        verifyEnableAfterAttachmentArmsReceiver();
        System.out.println("Now Bar auto-expand policy: " + checks + " checks passed");
    }
}