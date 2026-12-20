package dev.denver.dressroomadvanced;

import android.os.Bundle;

import org.json.JSONObject;

final class DepthMetadata {
    static final String SOURCE = "depthSourceMask", FINGERPRINT = "depthSourceFingerprint";
    static final String VIDEO_TRACK = "depthVideoTrack", DYNAMIC = "depthDynamic";
    static final String VIDEO_SOURCE = "depthVideoSourceStamp";
    static final String GRAPHICAL = "depthGraphicalSource";
    static void clearVideo(Bundle data) {
        data.remove(VIDEO_TRACK); data.remove(VIDEO_TRACK + "Ref");
        data.remove(DYNAMIC); data.remove(VIDEO_SOURCE);
    }
    static final String[] BLOBS = {"depthMask", SOURCE, VIDEO_TRACK};

    /** A new mask source replaces its metadata; absent fields cannot retain the old source. */
    static void replace(Bundle from, Bundle to) {
        if (from == to) return;
        for (String field : new String[] {SOURCE, SOURCE + "Ref", VIDEO_TRACK,
                VIDEO_TRACK + "Ref", VIDEO_SOURCE, GRAPHICAL, FINGERPRINT,
                "depthImageKey", DYNAMIC, "depthSourceVersion"}) to.remove(field);
        copy(from, to);
    }

    static void copy(Bundle from, Bundle to) {
        if (from == null) return;
        for (String field : new String[] {SOURCE, VIDEO_TRACK}) {
            byte[] bytes = from.getByteArray(field);
            if (bytes != null)
                to.putByteArray(field, field.equals(VIDEO_TRACK) ? bytes : bytes.clone());
        }
        for (String field :
                new String[] {
                    SOURCE + "Ref",
                    VIDEO_TRACK + "Ref",
                    VIDEO_SOURCE,
                    GRAPHICAL,
                    FINGERPRINT,
                    "depthImageKey"
                }) {
            String text = from.getString(field);
            if (text != null) to.putString(field, text);
        }
        if (from.containsKey(DYNAMIC)) to.putBoolean(DYNAMIC, from.getBoolean(DYNAMIC));
        if (from.containsKey("depthSourceVersion"))
            to.putInt("depthSourceVersion", from.getInt("depthSourceVersion"));
    }

    static void write(JSONObject json, Bundle data) throws org.json.JSONException {
        if (data.getBoolean(DYNAMIC)) json.put(DYNAMIC, true);
        if (data.containsKey(GRAPHICAL)) json.put(GRAPHICAL, data.getString(GRAPHICAL));
        if (data.containsKey(VIDEO_SOURCE)) json.put(VIDEO_SOURCE, data.getString(VIDEO_SOURCE));
        if (data.containsKey("depthImageKey"))
            json.put("depthImageKey", data.getString("depthImageKey", ""));
        for (String field : BLOBS) {
            String reference = data.getString(field + "Ref");
            byte[] bytes = data.getByteArray(field);
            if (reference != null) json.put(field + "Ref", reference);
            else if (bytes != null && bytes.length > 0)
                json.put(
                        field,
                        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP));
        }
        if (data.getInt("depthSourceVersion") == 2) {
            json.put("depthSourceVersion", 2);
            json.put(FINGERPRINT, data.getString(FINGERPRINT, ""));
        }
    }

    static void read(JSONObject json, Bundle data) throws org.json.JSONException {
        if (json.optBoolean(DYNAMIC)) data.putBoolean(DYNAMIC, true);
        if (json.has(GRAPHICAL)) data.putString(GRAPHICAL, json.getString(GRAPHICAL));
        if (json.has(VIDEO_SOURCE)) data.putString(VIDEO_SOURCE, json.getString(VIDEO_SOURCE));
        if (json.has("depthImageKey"))
            data.putString("depthImageKey", json.getString("depthImageKey"));
        for (String field : BLOBS) {
            String reference = json.optString(field + "Ref", "");
            if (!reference.isEmpty()) data.putString(field + "Ref", reference);
            else {
                String encoded = json.optString(field, "");
                if (!encoded.isEmpty())
                    data.putByteArray(
                            field,
                            android.util.Base64.decode(encoded, android.util.Base64.DEFAULT));
            }
        }
        if (json.optInt("depthSourceVersion") == 2) {
            data.putInt("depthSourceVersion", 2);
            data.putString(FINGERPRINT, json.optString(FINGERPRINT, ""));
        }
    }
}
