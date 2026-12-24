package local.minimalview.launcher;

import android.content.Context;
import android.provider.Settings;

/**
 * The speaker name shown on phones. The installer writes it to Settings.Global and both apps read it (this file exists in
 * both apps: change both copies). A missing or invalid name falls back to the default.
 */
final class SpeakerName {
    static final String KEY = "local_speaker_name", DEFAULT = "JBL Link View";
    private static final int MAX_BYTES = 40; // mDNS names are limited to 63 bytes and AirPlay adds a 13-byte prefix

    static String get(Context context) {
        return clean(Settings.Global.getString(context.getContentResolver(), KEY));
    }

    /** No double quotes, backslashes or percent signs: the name is written to the AirPlay config file. */
    static String clean(String name) {
        if (name == null) return DEFAULT;
        name = name.trim();
        boolean ok = name.matches("[\\p{L}\\p{M}\\p{N} '’._&()+-]+")
                && name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_BYTES;
        return ok ? name : DEFAULT;
    }
}
