package dev.denver.dressroomadvanced;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Owns the pasted Spotify {@code sp_dc} cookie inside the module's own preferences. The value is a
 * full account session, so it is AES-GCM encrypted with a non-exportable Android Keystore key; the
 * plaintext marker is only used on devices where the keystore refuses to mint a key.
 */
final class SpotifyCookieStore {
    private static final String PREFS = "spotify_canvas_session";
    private static final String KEY_VALUE = "spDc";
    private static final String KEY_ALIAS = "dressroom_spotify_cookie";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String ENCRYPTED_PREFIX = "aes1:";
    private static final String PLAIN_PREFIX = "raw1:";
    private static final int GCM_TAG_BITS = 128;

    private SpotifyCookieStore() {}

    static String read(Context context) {
        String stored;
        try {
            stored = prefs(context).getString(KEY_VALUE, "");
        } catch (RuntimeException error) {
            return "";
        }
        if (stored == null || stored.isEmpty()) return "";
        if (stored.startsWith(PLAIN_PREFIX)) {
            return SpotifyCanvasResolver.sanitizeSessionCookie(
                    stored.substring(PLAIN_PREFIX.length()));
        }
        if (!stored.startsWith(ENCRYPTED_PREFIX)) return "";
        try {
            String plain = decrypt(stored.substring(ENCRYPTED_PREFIX.length()));
            return SpotifyCanvasResolver.sanitizeSessionCookie(plain);
        } catch (Exception error) {
            if (error instanceof android.security.keystore.KeyPermanentlyInvalidatedException
                    || error instanceof java.security.UnrecoverableKeyException) {
                deleteKey();
            }
            Log.w(
                    DressroomModule.TAG,
                    "Stored Spotify cookie cannot be opened; ask for it again" + ": "
                            + error.getClass().getSimpleName());
            return "";
        }
    }

    /** Stores the cookie, or clears the stored one for an empty value. */
    static boolean save(Context context, String rawCookie) {
        String value = SpotifyCanvasResolver.sanitizeSessionCookie(rawCookie);
        SharedPreferences prefs = prefs(context);
        if (value.isEmpty()) return prefs.edit().remove(KEY_VALUE).commit();
        String payload;
        try {
            payload = ENCRYPTED_PREFIX + encrypt(value);
        } catch (Exception firstError) {
            // An invalidated alias throws until deleted and regenerated.
            deleteKey();
            try {
                payload = ENCRYPTED_PREFIX + encrypt(value);
            } catch (Exception error) {
                Log.w(
                        DressroomModule.TAG,
                        "Keystore unavailable for the Spotify cookie; falling back to app-private storage"
                                + ": "
                                + error.getClass().getSimpleName());
                payload = PLAIN_PREFIX + value;
            }
        }
        return prefs.edit().putString(KEY_VALUE, payload).commit();
    }

    private static void deleteKey() {
        try {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS);
        } catch (Exception ignored) {
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] cipherText =
                cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return encode(cipher.getIV()) + ":" + encode(cipherText);
    }

    private static String decrypt(String payload) throws Exception {
        int split = payload.indexOf(':');
        if (split <= 0) throw new IllegalArgumentException("Malformed encrypted cookie");
        byte[] iv = decode(payload.substring(0, split));
        byte[] cipherText = decode(payload.substring(split + 1));
        SecretKey secret = (SecretKey) key(false);
        if (secret == null) throw new IllegalStateException("Cookie key is missing");
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, secret, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
    }

    private static Key key(boolean create) throws Exception {
        KeyStore keyStore = KeyStore.getInstance(KEYSTORE);
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) return keyStore.getKey(KEY_ALIAS, null);
        if (!create) return null;
        KeyGenerator generator = KeyGenerator.getInstance("AES", KEYSTORE);
        generator.init(
                new android.security.keystore.KeyGenParameterSpec.Builder(
                                KEY_ALIAS,
                                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(
                                android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build());
        return generator.generateKey();
    }

    private static String encode(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    private static byte[] decode(String text) {
        return Base64.decode(text, Base64.NO_WRAP);
    }
}
