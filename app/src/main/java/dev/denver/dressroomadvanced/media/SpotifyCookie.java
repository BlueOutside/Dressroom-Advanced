package dev.denver.dressroomadvanced;

import android.content.Context;
import android.os.Bundle;

/**
 * Client side of {@link SettingsProvider} cookie storage: the settings app and SystemUI both reach
 * the {@code sp_dc} value through the same provider calls.
 */
final class SpotifyCookie {
    static final String READ_METHOD = "readSpotifyCookie";
    static final String COMMIT_METHOD = "commitSpotifyCookie";
    static final String FIELD = "value";

    private SpotifyCookie() {}

    static String read(Context context) {
        try {
            Bundle result =
                    context.getContentResolver().call(SettingsProvider.URI, READ_METHOD, null, null);
            return result == null
                    ? ""
                    : SpotifyCanvasResolver.sanitizeSessionCookie(
                            result.getString(FIELD, ""));
        } catch (RuntimeException error) {
            return "";
        }
    }

    /** Saves a pasted cookie value; returns false when it is not a plausible {@code sp_dc}. */
    static boolean save(Context context, String rawCookie) {
        String value = SpotifyCanvasResolver.sanitizeSessionCookie(rawCookie);
        if (value.isEmpty()) return false;
        Bundle input = new Bundle();
        input.putString(FIELD, value);
        return commit(context, input);
    }

    static boolean clear(Context context) {
        return commit(context, new Bundle());
    }

    private static boolean commit(Context context, Bundle input) {
        try {
            Bundle result =
                    context.getContentResolver()
                            .call(SettingsProvider.URI, COMMIT_METHOD, null, input);
            return result != null && result.getBoolean("saved");
        } catch (RuntimeException error) {
            return false;
        }
    }
}
