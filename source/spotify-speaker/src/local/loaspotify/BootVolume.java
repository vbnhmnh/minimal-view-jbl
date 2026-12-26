package local.loaspotify;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Remembers the music volume and restores it after the speaker boots. On every boot, Assistant Core (which the volume keys
 * need, so it cannot be disabled) sets the music volume to 70, usually before this app starts but possibly after.
 */
final class BootVolume {
    private static final int DEFAULT_PERCENT = 20, JUMP_PERCENT = 25;
    private static final long GUARD_MS = 45000;
    private static final int BLUETOOTH_PERCENT = 35;

    private final AudioManager audio;
    private final SharedPreferences prefs;
    private int target = -1;
    private long guardUntil;
    private boolean bluetooth;

    BootVolume(Context context, AudioManager audio) {
        this.audio = audio;
        prefs = context.getSharedPreferences("volume", Context.MODE_PRIVATE);
        int boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        // If the app merely restarted (update, crash), keep the current volume.
        // Same when this feature first arrives on a speaker that has been on for a while.
        boolean fresh = boot >= 0 && prefs.contains("boot") ? boot != prefs.getInt("boot", -1)
                : SystemClock.elapsedRealtime() < 180000;
        prefs.edit().putInt("boot", boot).apply();
        boolean interrupted = prefs.getBoolean("bluetooth_on", false);
        prefs.edit().putBoolean("bluetooth_on", false).apply();
        if (!fresh && interrupted) { // the app stopped in Bluetooth mode: go back to the normal level
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, prefs.getInt("music", audio.getStreamVolume(AudioManager.STREAM_MUSIC)), 0);
            return;
        }
        if (!fresh) { remember(audio.getStreamVolume(AudioManager.STREAM_MUSIC)); return; }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        target = Math.min(max, prefs.getInt("music", Math.round(max * DEFAULT_PERCENT / 100f)));
        guardUntil = SystemClock.elapsedRealtime() + GUARD_MS;
        restore();
    }

    void remember(int index) { prefs.edit().putInt("music", index).apply(); }

    /** Call when the music volume changes other than from a phone. Returns true if it was the boot-time jump and was undone. */
    boolean changed(int index) {
        if (target >= 0 && SystemClock.elapsedRealtime() < guardUntil
                && (index - target) * 100 >= JUMP_PERCENT * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) {
            restore();
            target = -1; // block only once, so as not to fight someone adjusting it
            return true;
        }
        remember(index);
        return false;
    }

    // ---------- Bluetooth ----------
    // Phones that do not sync their volume only scale the signal, so a low speaker level keeps even the phone's
    // maximum quiet. Bluetooth therefore gets its own remembered level, and the normal one comes back afterwards.

    boolean inBluetooth() { return bluetooth; }

    void enterBluetooth() {
        if (bluetooth) return;
        bluetooth = true;
        target = -1;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), now = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        int level = Math.min(max, prefs.getInt("bluetooth", Math.round(max * BLUETOOTH_PERCENT / 100f)));
        prefs.edit().putInt("music", now).putBoolean("bluetooth_on", true).apply();
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
        Status.log("Bluetooth volume: " + now + " -> " + level);
    }

    void rememberBluetooth(int index) { prefs.edit().putInt("bluetooth", index).apply(); }

    void leaveBluetooth() {
        if (!bluetooth) return;
        bluetooth = false;
        int level = prefs.getInt("music", audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        prefs.edit().putBoolean("bluetooth_on", false).apply();
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
        Status.log("Normal volume: " + level);
    }

    private void restore() {
        int now = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (now != target) audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        Status.log("Start volume: " + now + " -> " + target);
    }
}
