package dev.denver.dressroomadvanced.lyrics;

/** Presentation timing traced from Apple Music's instrumental-row animators. */
public final class InterludeMotion {
    private static final float[] BREATH = {0.0f, 5.0E-4f, 0.002f, 0.004f, 0.007f, 0.01f, 0.0138f, 0.02f, 0.026f, 0.032f, 0.039f, 0.048f, 0.058f, 0.071f, 0.086f, 0.102f, 0.119f, 0.135f, 0.153f, 0.172f, 0.194f, 0.215f, 0.234f, 0.257f, 0.279f, 0.299f, 0.32f, 0.34f, 0.358f, 0.373f, 0.389f, 0.404f, 0.418f, 0.43f, 0.44f, 0.45f, 0.458f, 0.466f, 0.473f, 0.479f, 0.483f, 0.4875f, 0.491f, 0.494f, 0.496f, 0.498f, 0.499f, 0.4995f, 0.5f, 0.5005f, 0.502f, 0.504f, 0.507f, 0.51f, 0.5138f, 0.52f, 0.526f, 0.532f, 0.539f, 0.548f, 0.558f, 0.571f, 0.586f, 0.602f, 0.619f, 0.635f, 0.653f, 0.672f, 0.694f, 0.715f, 0.734f, 0.757f, 0.779f, 0.799f, 0.82f, 0.84f, 0.858f, 0.873f, 0.889f, 0.904f, 0.918f, 0.93f, 0.94f, 0.95f, 0.958f, 0.966f, 0.973f, 0.979f, 0.983f, 0.9875f, 0.991f, 0.994f, 0.996f, 0.998f, 0.999f, 0.9995f, 1.0f};
    private InterludeMotion() {}

    public static float entryAlpha(float elapsedMs, int dot) {
        float progress = Math.max(0f, Math.min(1f, (elapsedMs - dot * 50f) / 750f));
        return progress * progress; // AccelerateInterpolator's default factor.
    }

    public static float breathScale(float elapsedMs, long availableMs) {
        int cycles = (int) (Math.max(0L, availableMs) / 4000L);
        if (cycles == 0 || elapsedMs >= availableMs) return 1f;
        float period = availableMs / (float) cycles;
        float phase = (elapsedMs % period) / period;
        float index = phase * (BREATH.length - 1);
        int lower = Math.min((int) index, BREATH.length - 2);
        float progress = BREATH[lower] + (BREATH[lower + 1] - BREATH[lower]) * (index - lower);
        return 1f + .2f * (progress <= .5f ? 2f * progress : 2f * (1f - progress));
    }
}
