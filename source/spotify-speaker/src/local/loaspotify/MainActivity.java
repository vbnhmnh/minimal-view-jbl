package local.loaspotify;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Status only; normally there is no need to open it. */
public class MainActivity extends Activity {
    private TextView title, log;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = Math.round(32 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        title = new TextView(this);
        title.setTextSize(24);
        title.setTextColor(0xFFFFFFFF);
        box.addView(title);
        log = new TextView(this);
        log.setTextSize(12);
        log.setTextColor(0xFF9A9AA2);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setPadding(0, pad / 2, 0, 0);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(log);
        box.addView(scroll);
        setContentView(box);
        startService(new Intent(this, PlayerService.class));
    }

    @Override protected void onResume() {
        super.onResume();
        Status.changed = new Runnable() {
            @Override public void run() {
                runOnUiThread(new Runnable() { @Override public void run() { show(); } });
            }
        };
        show();
    }

    @Override protected void onPause() {
        Status.changed = null;
        super.onPause();
    }

    private void show() {
        title.setText(Status.title);
        log.setText(Status.text());
    }
}
