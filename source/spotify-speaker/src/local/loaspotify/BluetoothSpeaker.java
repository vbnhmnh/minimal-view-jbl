package local.loaspotify;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/** Android itself receives Bluetooth audio; this keeps the Bluetooth name in step and reports when a phone plays. */
final class BluetoothSpeaker {
    interface Listener { void onBluetooth(boolean connected, boolean playing); }

    // Hidden constants of BluetoothA2dpSink and BluetoothAvrcpController in Android 7. The A2DP "playing" broadcast
    // never arrives on this speaker, so the playback state comes from the track events, sent every 2 seconds.
    private static final String CONNECTION = "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED";
    private static final String TRACK = "android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT";
    private static final String PLAYBACK = "android.bluetooth.avrcp-controller.profile.extra.PLAYBACK";
    private static final String STATE = "android.bluetooth.profile.extra.STATE";
    private static final int CONNECTED = 2;

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean connected, playing;
    private long lastReport;
    private int beats;

    /** After a pause from the speaker, Android stops reporting instead of saying "paused". */
    private final Runnable silent = new Runnable() {
        @Override public void run() { change(connected, false); }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String action = i.getAction();
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) { rename(); return; }
            if (TRACK.equals(action)) {
                PlaybackState state = i.getParcelableExtra(PLAYBACK);
                if (state == null) return; // only new track details
                boolean on = state.getState() == PlaybackState.STATE_PLAYING;
                long now = SystemClock.elapsedRealtime();
                beats = now - lastReport < 4000 ? beats + 1 : 0;
                lastReport = now;
                main.removeCallbacks(silent);
                if (on && beats >= 3) main.postDelayed(silent, 6000); // only for phones that report regularly
                change(on || connected, on);
            } else {
                boolean on = i.getIntExtra(STATE, -1) == CONNECTED;
                if (!on) main.removeCallbacks(silent);
                change(on, on && playing);
            }
        }
    };

    private void change(boolean nowConnected, boolean nowPlaying) {
        if (connected == nowConnected && playing == nowPlaying) return;
        connected = nowConnected;
        playing = nowPlaying;
        Status.log("Bluetooth: " + (playing ? "playing" : connected ? "connected" : "not connected"));
        listener.onBluetooth(connected, playing);
    }

    BluetoothSpeaker(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(CONNECTION);
        f.addAction(TRACK);
        context.registerReceiver(receiver, f);
        rename();
    }

    /** Only possible while Bluetooth is on; Android remembers the name afterwards. */
    private void rename() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || adapter.getState() != BluetoothAdapter.STATE_ON) return;
        String name = SpeakerName.get(context);
        if (!name.equals(adapter.getName())) Status.log("Bluetooth name: " + name + (adapter.setName(name) ? "" : " (refused)"));
    }

    void close() {
        main.removeCallbacks(silent);
        context.unregisterReceiver(receiver);
    }
}
