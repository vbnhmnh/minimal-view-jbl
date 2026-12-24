package local.loaspotify;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Nhớ âm lượng nhạc và đặt lại sau khi loa khởi động. Mỗi lần bật, Assistant Core (không tắt được, nút âm lượng cần nó)
 * tự đặt âm lượng nhạc lên 70, thường trước khi app này chạy nhưng cũng có thể sau.
 */
final class BootVolume {
    private static final int DEFAULT_PERCENT = 20, JUMP_PERCENT = 25;
    private static final long GUARD_MS = 45000;

    private final AudioManager audio;
    private final SharedPreferences prefs;
    private int target = -1;
    private long guardUntil;

    BootVolume(Context context, AudioManager audio) {
        this.audio = audio;
        prefs = context.getSharedPreferences("volume", Context.MODE_PRIVATE);
        int boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        // App chạy lại giữa chừng (cập nhật, lỗi) thì giữ nguyên âm lượng đang dùng.
        // Lần đầu có tính năng này mà loa đã bật từ lâu cũng vậy.
        boolean fresh = boot >= 0 && prefs.contains("boot") ? boot != prefs.getInt("boot", -1)
                : SystemClock.elapsedRealtime() < 180000;
        prefs.edit().putInt("boot", boot).apply();
        if (!fresh) { remember(audio.getStreamVolume(AudioManager.STREAM_MUSIC)); return; }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        target = Math.min(max, prefs.getInt("music", Math.round(max * DEFAULT_PERCENT / 100f)));
        guardUntil = SystemClock.elapsedRealtime() + GUARD_MS;
        restore();
    }

    void remember(int index) { prefs.edit().putInt("music", index).apply(); }

    /** Gọi khi âm lượng nhạc đổi mà không phải do điện thoại. Trả về true nếu đó là cú nhảy lúc khởi động và đã được đặt lại. */
    boolean changed(int index) {
        if (target >= 0 && SystemClock.elapsedRealtime() < guardUntil
                && (index - target) * 100 >= JUMP_PERCENT * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) {
            restore();
            target = -1; // chỉ chặn một lần, để không giành với người đang chỉnh
            return true;
        }
        remember(index);
        return false;
    }

    private void restore() {
        int now = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (now != target) audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        Status.log("Start volume: " + now + " -> " + target);
    }
}
