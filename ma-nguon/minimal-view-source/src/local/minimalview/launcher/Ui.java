package local.minimalview.launcher;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import android.view.WindowManager;

/** Tỉ lệ, phông chữ và màu dùng chung. Mọi kích thước thiết kế theo màn 1280x800. */
final class Ui {
    static float scale = 1f;
    static Typeface medium, semibold, bold;
    static boolean light;

    private Ui() {}

    static void init(Context context) {
        DisplayMetrics m = new DisplayMetrics();
        ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
        scale = Math.min(Math.max(m.widthPixels, m.heightPixels) / 1280f,
                Math.min(m.widthPixels, m.heightPixels) / 800f);
        if (medium == null) {
            medium = font(context, "Medium");
            semibold = font(context, "SemiBold");
            bold = font(context, "Bold");
        }
    }

    private static Typeface font(Context context, String weight) {
        try {
            return Typeface.createFromAsset(context.getAssets(), "fonts/Inter-" + weight + ".ttf");
        } catch (RuntimeException e) {
            return "Medium".equals(weight) ? Typeface.SANS_SERIF : Typeface.DEFAULT_BOLD;
        }
    }

    static int px(float v) { return Math.round(v * scale); }

    static int primary() { return light ? Color.rgb(20, 20, 24) : Color.WHITE; }
    static int secondary() { return alpha(primary(), light ? 150 : 165); }
    static int faint() { return alpha(primary(), light ? 30 : 38); }
    static int panel() { return light ? Color.rgb(242, 242, 247) : Color.rgb(28, 28, 32); }
    static int alpha(int color, int a) { return (color & 0xFFFFFF) | (a << 24); }
}
