package dev.denver.dressroomadvanced;

/** Platform-exempt SemBlurInfo checks; attached crop checks run in the test Activity. */
public final class NowBarBlurAppearanceProbe {
    public static void main(String[] args) {
        try {
            android.os.Looper.prepareMainLooper();
            NowBarBlurPreviewProbe.appearance();
            System.exit(0);
        } catch (Throwable failure) {
            failure.printStackTrace(System.out); System.exit(1);
        }
    }
}
