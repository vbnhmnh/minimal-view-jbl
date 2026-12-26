package local.loaspotify;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keeps Soloist running, plays audio, syncs volume and reports the current track to the launcher. */
public class PlayerService extends Service implements AudioManager.OnAudioFocusChangeListener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private Engine engine;
    private Screen screen;
    private AirPlay airplay;
    private boolean airConnected, airPlaying, wasPlaying;
    private AudioPipe pipe;
    private AudioManager audio;
    private MediaSession session;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private WifiManager.MulticastLock multicast;
    private Thread supervisor;
    private volatile boolean quit;
    private volatile Process process;
    private volatile Socket socket;

    // Main thread only.
    private JSONObject item;
    private String status = "idle";
    private long position, positionAt;
    private float speed = 1f;
    private String quality = "";
    private boolean active, focused, pausedByFocus;
    private int appliedIndex = -1, remoteVolume = -1;
    private BootVolume bootVolume;
    private BluetoothSpeaker bluetooth;
    private boolean blueConnected, bluePlaying;
    private final long startedAt = SystemClock.elapsedRealtime();

    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return;
            int index = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (bootVolume.inBluetooth()) { // not a Spotify or AirPlay level: do not pass it on
                bootVolume.rememberBluetooth(index);
                screen.touch();
                return;
            }
            if (index == appliedIndex || airplay.setByPhone(index)) bootVolume.remember(index);
            else if (bootVolume.changed(index)) return;
            if (index == appliedIndex) return; // we just set this to follow the phone
            appliedIndex = index;
            if (!airplay.setByPhone(index)) screen.touch(); // leave the screen alone when a phone changes it
            airplay.volumeKey(index);
            remoteVolume = percent(index);
            command("set_volume", "volume", remoteVolume);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
        startForeground(1, new Notification.Builder(this).setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Spotify speaker is ready").setContentIntent(open)
                .setPriority(Notification.PRIORITY_MIN).setShowWhen(false).build());
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        bootVolume = new BootVolume(this, audio); // before Soloist picks up the initial volume
        engine = new Engine(this);
        screen = new Screen(this);
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "loaspotify:run");
        wake.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "loaspotify");
        wifi.acquire();
        multicast = wm.createMulticastLock("loaspotify"); // so phones can find the speaker
        multicast.acquire();
        session = new MediaSession(this, "LoaSpotify");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setSessionActivity(open);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { command("play", null, 0); }
            @Override public void onPause() { command("pause", null, 0); }
            @Override public void onStop() { command("pause", null, 0); }
            @Override public void onSkipToNext() { command("skip_next", null, 0); }
            @Override public void onSkipToPrevious() { command("skip_prev", null, 0); }
            @Override public void onSeekTo(long ms) { command("seek", "position_ms", ms); }
        });
        airplay = new AirPlay(this, engine, new AirPlay.Listener() {
            @Override public void onAirPlay(boolean connected, boolean playing) {
                if (playing && !airPlaying) bootVolume.leaveBluetooth();
                airConnected = connected;
                airPlaying = playing;
                screen.update(active || airConnected || blueConnected, playingNow || airPlaying || bluePlaying);
            }
        });
        bluetooth = new BluetoothSpeaker(this, new BluetoothSpeaker.Listener() {
            @Override public void onBluetooth(boolean connected, boolean playing) {
                // Not right after our own start: music that is already playing must not suddenly get louder.
                if (playing && !bluePlaying && SystemClock.elapsedRealtime() - startedAt > 8000) bootVolume.enterBluetooth();
                if (!connected) bootVolume.leaveBluetooth();
                blueConnected = connected;
                bluePlaying = playing;
                screen.update(active || airConnected || blueConnected, playingNow || airPlaying || bluePlaying);
            }
        });
        registerReceiver(volumeReceiver, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
        supervisor = new Thread("supervisor") { @Override public void run() { supervise(); } };
        supervisor.start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) { return START_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        quit = true;
        supervisor.interrupt();
        Process p = process;
        if (p != null) p.destroy();
        if (pipe != null) pipe.quit();
        sender.shutdownNow();
        unregisterReceiver(volumeReceiver);
        audio.abandonAudioFocus(this);
        session.release();
        airplay.close();
        bluetooth.close();
        screen.close();
        multicast.release();
        wifi.release();
        wake.release();
        super.onDestroy();
    }

    // ---------- Keep Soloist running ----------

    private void supervise() {
        int failures = 0;
        try {
            engine.prepareRuntime();
            airplay.begin();
            pipe = new AudioPipe(engine.fifo);
            pipe.prepare();
            pipe.start();
        } catch (Exception e) {
            Status.set("Setup failed: " + e.getMessage());
            return;
        }
        while (!quit) {
            try {
                while (!engine.writeDns()) {
                    Status.title = "Waiting for Wi-Fi…";
                    Thread.sleep(3000);
                }
                if (!engine.clockReady()) {
                    Status.log("Waiting for the correct time.");
                    Status.title = "Waiting for the correct time. If this stays, turn on automatic date and time in Settings.";
                    while (!engine.clockReady()) Thread.sleep(1000);
                    Status.log("Clock is ready.");
                }
                if (engine.updateDue()) {
                    if (!engine.binary.exists()) Status.set("Downloading Soloist from Spotify…");
                    try {
                        engine.download();
                    } catch (IOException e) {
                        Status.log("Couldn't download the update: " + e.getMessage());
                        if (!engine.binary.exists()) { Thread.sleep(15000); continue; }
                    }
                }
                engine.importKey();
                if (!engine.hasKey()) {
                    Status.title = "No API key. Run the installer on your computer.";
                    Thread.sleep(3000);
                    continue;
                }
                long began = SystemClock.elapsedRealtime();
                int code = runOnce();
                if (quit) return;
                Status.log("Soloist stopped (code " + code + ")");
                if (code == 10) engine.binary.delete(); // past the 90-day expiry: download a new build
                failures = SystemClock.elapsedRealtime() - began > 120000 ? 0 : Math.min(failures + 1, 6);
                Status.set("Restarting…");
                Thread.sleep(2000L << failures);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                Status.set("Error: " + e.getMessage());
                try { Thread.sleep(10000); } catch (InterruptedException stop) { return; }
            }
        }
    }

    private int runOnce() throws IOException, InterruptedException {
        final Process p = engine.start(percent(audio.getStreamVolume(AudioManager.STREAM_MUSIC)));
        process = p;
        p.getOutputStream().close();
        final String address = engine.address();
        Thread log = new Thread("soloist-log") {
            @Override public void run() {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    for (String s; (s = r.readLine()) != null; ) Status.log(s.replaceAll("\u001B\\[[0-9;]*m", ""));
                } catch (IOException ignored) { }
            }
        };
        log.start();
        Thread api = new Thread("soloist-api") { @Override public void run() { talk(p); } };
        api.start();
        Thread watch = new Thread("watch") {
            @Override public void run() {
                try {
                    while (alive(p)) {
                        Thread.sleep(10000);
                        engine.writeDns();
                        String now = engine.address();
                        boolean moved = now != null && !now.equals(address);
                        boolean idle = !isPlaying();
                        // Announce again after a network change; for a new build or key, wait until nothing is playing.
                        if (moved || (idle && (engine.updateDue() || newKey()))) { p.destroy(); return; }
                    }
                } catch (InterruptedException | IOException ignored) { }
            }
        };
        watch.start();
        int code = p.waitFor();
        process = null;
        watch.interrupt();
        Socket s = socket;
        if (s != null) s.close();
        main.post(new Runnable() { @Override public void run() { active = false; publish(); } });
        return code;
    }

    private boolean newKey() {
        java.io.File d = getExternalFilesDir(null);
        return d != null && new java.io.File(d, "api-key").exists();
    }

    private volatile boolean playingNow;
    private boolean isPlaying() { return playingNow; }

    private static boolean alive(Process p) {
        try { p.exitValue(); return false; } catch (IllegalThreadStateException e) { return true; }
    }

    // ---------- Talking to Soloist ----------

    private void talk(Process p) {
        while (!quit && alive(p)) {
            int port = engine.port();
            if (port > 0) {
                try (Socket s = new Socket(port)) {
                    socket = s;
                    Status.set("Ready. On your phone, choose “" + engine.name + "”.");
                    main.post(new Runnable() {
                        @Override public void run() {
                            appliedIndex = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                            remoteVolume = percent(appliedIndex);
                            command("set_volume", "volume", remoteVolume);
                        }
                    });
                    while (!quit) {
                        final JSONObject m = new JSONObject(s.receive());
                        main.post(new Runnable() { @Override public void run() { event(m); } });
                    }
                } catch (IOException | JSONException e) {
                    // Soloist is restarting or briefly disconnected: retried below.
                }
                socket = null;
            }
            SystemClock.sleep(700);
        }
    }

    private void command(String name, String field, long value) {
        final JSONObject o = new JSONObject();
        try {
            o.put("type", "command").put("command", name);
            if (field != null) o.put(field, value);
        } catch (JSONException e) {
            return;
        }
        if (sender.isShutdown()) return;
        sender.execute(new Runnable() {
            @Override public void run() {
                Socket s = socket;
                try { if (s != null) s.send(o.toString()); } catch (IOException ignored) { }
            }
        });
    }

    private void event(JSONObject m) {
        if (quit) return;
        switch (m.optString("type")) {
            case "auth_state":
                active = m.optBoolean("is_active");
                Status.log(m.optBoolean("logged_in") ? "Signed in to Spotify." : "Waiting for a phone to choose this speaker.");
                if (m.optBoolean("logged_in")) command("get_state", null, 0);
                break;
            case "playback_state":
                active = m.optBoolean("is_active", active);
                item = m.optJSONObject("item");
                JSONObject aq = m.optJSONObject("audio_quality");
                String q = aq == null ? "" : aq.optString("tier");
                if (!q.isEmpty() && !q.equals("unknown") && !q.equals(quality)) {
                    quality = q;
                    Status.log("Quality: " + ("very_high".equals(q) ? "320 kbps" : q));
                }
                status = m.optString("status", status);
                position(m.optJSONObject("position"));
                if (active && m.has("volume")) volume(m.optInt("volume", -1));
                break;
            case "track_changed":
                item = m.optJSONObject("item");
                position = 0;
                positionAt = SystemClock.elapsedRealtime();
                break;
            case "playback_changed":
                freeze();
                status = m.optString("status", status);
                break;
            case "position_sync":
                position(m.optJSONObject("position"));
                break;
            case "volume_changed":
                volume(m.optInt("volume", -1));
                return;
            case "device_changed":
                active = m.optBoolean("is_active");
                if (active) command("get_state", null, 0);
                break;
            case "error":
                Status.log("Soloist: " + m.optString("message"));
                return;
            default:
                return;
        }
        publish();
    }

    private void position(JSONObject p) {
        if (p == null) return;
        speed = (float) p.optDouble("speed", 1);
        long late = Math.max(0, Math.min(10000, System.currentTimeMillis() - p.optLong("timestamp_ms", System.currentTimeMillis())));
        position = p.optLong("position_ms");
        positionAt = SystemClock.elapsedRealtime() - late;
    }

    private void freeze() {
        long now = SystemClock.elapsedRealtime();
        if ("playing".equals(status)) position += (long) ((now - positionAt) * (speed > 0 ? speed : 1));
        positionAt = now;
    }

    private void volume(int v) {
        if (v < 0 || v > 100 || v == remoteVolume) return;
        bootVolume.leaveBluetooth();
        remoteVolume = v;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int index = Math.round(v * max / 100f);
        if (v > 0 && index == 0) index = 1;
        appliedIndex = index;
        if (index != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0);
    }

    private int percent(int index) {
        return Math.round(index * 100f / Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
    }

    // ---------- Report to the launcher ----------

    private void publish() {
        boolean show = active && item != null && !"idle".equals(status);
        boolean playing = show && ("playing".equals(status) || "buffering".equals(status));
        playingNow = playing;
        screen.update(active || airConnected || blueConnected, playing || airPlaying || bluePlaying);
        boolean began = playing && !wasPlaying;
        wasPlaying = playing;
        if (began) bootVolume.leaveBluetooth();
        if (began && !focused) { // only ask when playback begins, so as not to take the speaker back from AirPlay while pausing
            focused = audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            pausedByFocus = false;
        }
        if (!show) {
            session.setActive(false);
            session.setMetadata(null);
            session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0, 0).build());
            return;
        }
        JSONObject d = item.optJSONObject("decorations");
        if (d == null) d = new JSONObject();
        JSONObject play = d.optJSONObject("playback"), parent = d.optJSONObject("parent");
        MediaMetadata.Builder b = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, name(item))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, creators(d.optJSONArray("creators")))
                .putString(MediaMetadata.METADATA_KEY_ALBUM, parent == null ? "" : name(parent.optJSONObject("entity")))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, play == null ? 0 : play.optLong("duration_ms"));
        String cover = cover(d.optJSONObject("visual_identity"));
        if (cover != null) b.putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, cover);
        session.setMetadata(b.build());
        int state = "buffering".equals(status) ? PlaybackState.STATE_BUFFERING : playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(state, position, state == PlaybackState.STATE_PLAYING ? (speed > 0 ? speed : 1) : 0, positionAt).build());
        session.setActive(true);
    }

    private static String name(JSONObject entity) {
        JSONObject d = entity == null ? null : entity.optJSONObject("decorations");
        JSONObject id = d == null ? null : d.optJSONObject("identity");
        return id == null ? "" : id.optString("name");
    }

    private static String creators(JSONArray list) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c == null) continue;
            String n = name(c.has("entity") ? c.optJSONObject("entity") : c);
            if (!n.isEmpty()) b.append(b.length() > 0 ? ", " : "").append(n);
        }
        return b.toString();
    }

    private static String cover(JSONObject visual) {
        JSONArray list = visual == null ? null : visual.optJSONArray("cover");
        String best = null;
        int rank = -1;
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject c = list.optJSONObject(i);
            if (c == null) continue;
            String size = c.optString("size");
            int r = "large".equals(size) ? 3 : "default".equals(size) ? 2 : "xlarge".equals(size) ? 1 : 0;
            if (r > rank) { rank = r; best = c.optString("url", null); }
        }
        return best;
    }

    // ---------- Yield the speaker to other apps ----------

    @Override public void onAudioFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (change == AudioManager.AUDIOFOCUS_LOSS) focused = false;
            if (playingNow) {
                pausedByFocus = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
                command("pause", null, 0);
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN && pausedByFocus) {
            pausedByFocus = false;
            command("play", null, 0);
        }
    }
}
