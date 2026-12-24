package local.minimalview.launcher;

import android.content.Context;
import android.provider.Settings;

/**
 * Tên loa hiện trên điện thoại. Công cụ cài ghi vào Settings.Global; cả hai app cùng đọc (file này có ở cả hai app,
 * sửa thì sửa cả hai). Chưa đặt hoặc đặt sai thì dùng tên mặc định.
 */
final class SpeakerName {
    static final String KEY = "local_speaker_name", DEFAULT = "JBL Link View";
    private static final int MAX_BYTES = 40; // tên mDNS tối đa 63 byte, AirPlay thêm 13 byte ở đầu

    static String get(Context context) {
        return clean(Settings.Global.getString(context.getContentResolver(), KEY));
    }

    /** Không nhận dấu ngoặc kép, gạch chéo ngược, phần trăm: tên được ghi vào file cấu hình AirPlay. */
    static String clean(String name) {
        if (name == null) return DEFAULT;
        name = name.trim();
        boolean ok = name.matches("[\\p{L}\\p{M}\\p{N} '’._&()+-]+")
                && name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_BYTES;
        return ok ? name : DEFAULT;
    }
}
