package local.loaspotify;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Receives AirPlay (version 1) through Shairport Sync: audio, track info, cover art, volume and controls. */
final class AirPlay implements AudioManager.OnAudioFocusChangeListener {
    interface Listener { void onAirPlay(boolean connected, boolean playing); }

    private static final int PORT = 5000, RATE = 44100;
    private final Context context;
    private final Engine engine;
    private final Listener listener;
    private final AudioManager audio;
    private final NsdManager nsd;
    private final MediaSession session;
    private final AudioPipe pipe;
    private final File meta, clock, config;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService remote = Executors.newSingleThreadExecutor();
    private volatile boolean quit;
    private volatile Process process;
    private Thread supervisor;

    // Main thread only.
    private String record = "";
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private boolean connected, playing, focused;
    private String title = "", artist = "", album = "", nextTitle, nextArtist, nextAlbum;
    private long lengthMs, nextLength;
    private Bitmap art;
    private long start = -1, end, frame = -1, frameNanos;
    private int volumeIndex = -1, phoneIndex = -1; // phoneIndex: last level reported by the iPhone
    private long settlingUntil;
    private String dacpId = "", activeRemote = "";
    private volatile InetAddress dacpHost;
    private volatile int dacpPort;

    AirPlay(Context context, Engine engine, Listener listener) {
        this.context = context;
        this.engine = engine;
        this.listener = listener;
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        meta = new File(engine.root, "airplay-meta.fifo");
        clock = new File(engine.root, "airplay-clock");
        config = new File(engine.root, "airplay.conf");
        pipe = new AudioPipe(new File(engine.root, "airplay-audio.fifo"), clock);
        session = new MediaSession(context, "LoaAirPlay");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { command("play"); }
            @Override public void onPause() { command("pause"); }
            @Override public void onStop() { command("pause"); }
            @Override public void onSkipToNext() { command("nextitem"); }
            @Override public void onSkipToPrevious() { command("previtem"); }
        });
    }

    /** Call after the bundled libraries have been unpacked. */
    void begin() {
        supervisor = new Thread("airplay") { @Override public void run() { supervise(); } };
        supervisor.start();
    }

    private void supervise() {
        int failures = 0;
        try {
            meta.delete();
            Os.mkfifo(meta.getAbsolutePath(), 0600);
            try (FileOutputStream o = new FileOutputStream(clock)) { o.write(new byte[4096]); }
            pipe.prepare();
            pipe.start();
            String text = "general = { name = \"" + engine.name + "\"; port = " + PORT + "; output_backend = \"pipe\"; mdns_backend = \"metadata\";"
                    + " ignore_volume_control = \"yes\"; audio_backend_buffer_desired_length_in_seconds = 0.25; };\n"
                    + "metadata = { enabled = \"yes\"; include_cover_art = \"yes\"; pipe_name = \"" + meta.getAbsolutePath() + "\"; progress_interval = 5.0; };\n"
                    + "sessioncontrol = { allow_session_interruption = \"yes\"; session_timeout = 60; };\n";
            try (FileOutputStream o = new FileOutputStream(config)) { o.write(text.getBytes("UTF-8")); }
        } catch (Exception e) {
            Status.log("AirPlay setup failed: " + e.getMessage());
            return;
        }
        new Thread("airplay-meta") { @Override public void run() { readMetadata(); } }.start();
        while (!quit) {
            long began = SystemClock.elapsedRealtime();
            try {
                ProcessBuilder b = engine.program("airplay", "-c", config.getAbsolutePath());
                Map<String, String> env = b.environment();
                env.put("LOA_AUDIO_FIFO", pipe.path.getAbsolutePath());
                env.put("LOA_AUDIO_CLOCK", clock.getAbsolutePath());
                Process p = b.start();
                process = p;
                p.getOutputStream().close();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    for (String s; (s = r.readLine()) != null; ) Status.log("AirPlay: " + s);
                } catch (IOException ignored) { }
                Status.log("AirPlay stopped (code " + p.waitFor() + ")");
            } catch (IOException e) {
                Status.log("AirPlay: " + e.getMessage());
            } catch (InterruptedException e) {
                return;
            }
            process = null;
            main.post(new Runnable() { @Override public void run() { ended(); } });
            failures = SystemClock.elapsedRealtime() - began > 60000 ? 0 : Math.min(failures + 1, 6);
            SystemClock.sleep(1000L << failures);
        }
    }

    // ---------- Metadata from Shairport Sync ----------

    private void readMetadata() {
        FileDescriptor fd = null;
        try {
            fd = Os.open(meta.getAbsolutePath(), android.system.OsConstants.O_RDWR, 0);
            InputStream in = new BufferedInputStream(new FileInputStream(fd), 16384);
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            String type = "", code = "";
            boolean data = false;
            while (!quit) {
                int c = in.read();
                if (c < 0) throw new EOFException();
                line.write(c);
                if (c != '>') { if (line.size() > 8 << 20) line.reset(); continue; }
                String s = line.toString("US-ASCII");
                if (!data) {
                    int t = s.indexOf("<type>"), k = s.indexOf("</code>");
                    if (s.endsWith("</type>") && t >= 0) { type = tag(s.substring(t + 6, s.length() - 7)); line.reset(); }
                    else if (k >= 0) { code = tag(s.substring(s.indexOf("<code>") + 6, k)); line.reset(); }
                    else if (s.endsWith("</length>")) line.reset();
                    else if (s.endsWith("<data encoding=\"base64\">")) { data = true; line.reset(); }
                    else if (s.endsWith("</item>")) { deliver(type, code, new byte[0]); line.reset(); }
                } else if (s.endsWith("</data>")) {
                    byte[] value;
                    try { value = Base64.decode(s.substring(0, s.length() - 7).trim(), Base64.DEFAULT); }
                    catch (IllegalArgumentException e) { value = new byte[0]; }
                    deliver(type, code, value);
                    type = code = "";
                    data = false;
                    line.reset();
                }
            }
        } catch (Exception e) {
            if (!quit) Status.log("AirPlay info: " + e);
        } finally {
            try { if (fd != null) Os.close(fd); } catch (Exception ignored) { }
        }
    }

    private static String tag(String hex) {
        try {
            long v = Long.parseLong(hex.trim(), 16);
            return "" + (char) (v >> 24 & 255) + (char) (v >> 16 & 255) + (char) (v >> 8 & 255) + (char) (v & 255);
        } catch (NumberFormatException e) {
            return "";
        }
    }

    private void deliver(final String type, final String code, final byte[] value) {
        if (type.isEmpty() || code.equals("arst") || code.equals("abrt")) return;
        final Bitmap picture = code.equals("PICT") ? decode(value) : null;
        main.post(new Runnable() { @Override public void run() { if (!quit) event(type, code, value, picture); } });
    }

    private static Bitmap decode(byte[] b) {
        if (b.length == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        o.inSampleSize = 1;
        while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 400) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(b, 0, b.length, o);
    }

    private final Runnable paused = new Runnable() { @Override public void run() { setPlaying(false); } };
    private final Runnable refresh = new Runnable() { @Override public void run() { publish(); } };

    private void event(String type, String code, byte[] value, Bitmap picture) {
        String text = new String(value, java.nio.charset.Charset.forName("UTF-8"));
        if (type.equals("core")) {
            switch (code) {
                case "minm": nextTitle = text; break;
                case "asar": nextArtist = text; break;
                case "asal": nextAlbum = text; break;
                case "astm": nextLength = number(value); break;
            }
            return;
        }
        switch (code) {
            case "svrg": advertise(text); return;
            case "daid": remoteFor(text); return;
            case "acre": activeRemote = text.trim(); return;
            case "pvol": volume(text); return;
            case "mdst": nextTitle = nextArtist = nextAlbum = null; nextLength = 0; return;
            case "mden":
                if (nextTitle == null) return;
                String a = nextArtist == null ? "" : nextArtist;
                if (!nextTitle.equals(title) || !a.equals(artist)) art = null;
                title = nextTitle;
                artist = a;
                album = nextAlbum == null ? "" : nextAlbum;
                lengthMs = nextLength;
                break;
            case "PICT": if (picture != null) art = picture; break;
            case "prgr": {
                String[] p = text.trim().split("/");
                if (p.length != 3) return;
                try { start = Long.parseLong(p[0]); end = Long.parseLong(p[2]); } catch (NumberFormatException e) { return; }
                break;
            }
            case "phb0": case "phbt": {
                String[] p = text.trim().split("/");
                try { frame = Long.parseLong(p[0]); frameNanos = Long.parseLong(p[1]); } catch (RuntimeException e) { return; }
                main.removeCallbacks(paused);
                setPlaying(true);
                break;
            }
            case "abeg": connected = true; break;
            case "aend": ended(); return;
            case "pend": main.removeCallbacks(paused); setPlaying(false); return;
            case "pfls": case "paus": main.removeCallbacks(paused); main.postDelayed(paused, 700); return; // seeking also causes a flush
            default: return;
        }
        publish();
    }

    private static long number(byte[] b) {
        long v = 0;
        for (byte x : b) v = v << 8 | x & 255;
        return v;
    }

    private void setPlaying(boolean on) {
        if (playing == on) return;
        playing = on;
        if (on) {
            connected = true;
            focused = audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            pipe.mute(false);
        }
        publish();
    }

    private void ended() {
        main.removeCallbacks(paused);
        connected = playing = false;
        title = artist = album = "";
        art = null;
        start = frame = -1;
        lengthMs = 0;
        if (focused) audio.abandonAudioFocus(this);
        focused = false;
        publish();
    }

    /** Position in the track in ms; negative means the new track has not reached the speaker yet. */
    private long position() {
        if (start < 0 || frame < 0) return 0;
        long frames = (int) (frame - start); // frame numbers are 32-bit and can wrap around
        return frames * 1000 / RATE + (playing ? (System.nanoTime() - frameNanos) / 1000000 : 0);
    }

    private void publish() {
        listener.onAirPlay(connected, playing);
        main.removeCallbacks(refresh);
        boolean show = connected && !title.isEmpty();
        if (!show) {
            session.setActive(false);
            session.setMetadata(null);
            session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0, 0).build());
            return;
        }
        long length = start >= 0 ? ((end - start) & 0xffffffffL) * 1000 / RATE : lengthMs;
        if (length > 12 * 3600 * 1000L) length = lengthMs;
        long at = position();
        if (at < 0) { main.postDelayed(refresh, -at); at = 0; }
        MediaMetadata.Builder b = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, length);
        if (art != null) b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(b.build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, at, playing ? 1 : 0).build());
        session.setActive(true);
    }

    // ---------- Volume: AirPlay uses -30..0 dB, -144 is mute ----------

    private void volume(String text) {
        float db;
        try { db = Float.parseFloat(text.split(",")[0]); } catch (NumberFormatException e) { return; }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int index = db < -30 ? 0 : Math.max(1, Math.round((Math.min(db, 0) + 30) / 30 * max));
        phoneIndex = index;
        main.removeCallbacks(applyPhone);
        // While stepping the iPhone, it reports every step: wait for the last one so the sound does not bounce.
        if (SystemClock.elapsedRealtime() < settlingUntil) main.postDelayed(applyPhone, 500);
        else applyPhone.run();
    }

    private final Runnable applyPhone = new Runnable() {
        @Override public void run() {
            volumeIndex = phoneIndex;
            if (phoneIndex != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, phoneIndex, 0);
        }
    };

    /** This level was just set by the iPhone, not by someone at the speaker. */
    boolean setByPhone(int index) { return playing && index == volumeIndex; }

    /** Volume changed on the speaker: tell the iPhone once the level stops moving. */
    void volumeKey(int index) {
        if (!playing || index == volumeIndex) return;
        volumeIndex = index;
        main.removeCallbacks(applyPhone);
        main.removeCallbacks(stepPhone);
        main.postDelayed(stepPhone, 250);
    }

    /** iPhones ignore an absolute level (dmcp.device-volume), so send volume key presses; each one is 1/16 of the range. */
    private final Runnable stepPhone = new Runnable() {
        @Override public void run() {
            if (!playing || phoneIndex < 0) return;
            float step = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) / 16f;
            int steps = Math.max(-16, Math.min(16, Math.round((volumeIndex - phoneIndex) / step)));
            if (steps == 0) return;
            settlingUntil = SystemClock.elapsedRealtime() + 1000 + 150 * Math.abs(steps);
            for (int i = Math.abs(steps); i > 0; i--) command(steps > 0 ? "volumeup" : "volumedown");
        }
    };

    // ---------- Announce the speaker name on Wi-Fi ----------

    private void advertise(String text) {
        if (text.equals(record) || !text.contains("service=_raop._tcp")) return;
        record = text;
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceType("_raop._tcp");
        info.setPort(PORT);
        for (String s : text.split("\n")) {
            if (s.startsWith("name=")) info.setServiceName(s.substring(5));
            else if (s.startsWith("port=")) info.setPort(Integer.parseInt(s.substring(5).trim()));
            else if (s.startsWith("txt=")) {
                String kv = s.substring(4);
                int e = kv.indexOf('=');
                if (e > 0) info.setAttribute(kv.substring(0, e), kv.substring(e + 1));
            }
        }
        stopAdvertising();
        registration = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo i) { Status.log("AirPlay ready: " + i.getServiceName()); }
            @Override public void onRegistrationFailed(NsdServiceInfo i, int error) {
                Status.log("AirPlay name not published (" + error + ")");
                main.postDelayed(new Runnable() { @Override public void run() { String r = record; record = ""; registration = null; if (!quit) advertise(r); } }, 15000);
            }
            @Override public void onServiceUnregistered(NsdServiceInfo i) { }
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int error) { }
        };
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
    }

    private void stopAdvertising() {
        if (registration != null) try { nsd.unregisterService(registration); } catch (IllegalArgumentException ignored) { }
        registration = null;
    }

    // ---------- Remote control back to the iPhone (DACP) ----------

    private void remoteFor(String id) {
        id = id.trim();
        if (id.isEmpty() || (id.equals(dacpId) && dacpPort != 0)) return;
        dacpId = id;
        dacpPort = 0;
        stopDiscovery();
        final String wanted = "iTunes_Ctrl_" + id;
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo i) {
                if (!i.getServiceName().equalsIgnoreCase(wanted)) return;
                nsd.resolveService(i, new NsdManager.ResolveListener() {
                    @Override public void onServiceResolved(NsdServiceInfo r) { dacpHost = r.getHost(); dacpPort = r.getPort(); }
                    @Override public void onResolveFailed(NsdServiceInfo r, int error) { }
                });
            }
            @Override public void onServiceLost(NsdServiceInfo i) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int error) { }
            @Override public void onStopDiscoveryFailed(String t, int error) { }
        };
        nsd.discoverServices("_dacp._tcp", NsdManager.PROTOCOL_DNS_SD, discovery);
    }

    private void stopDiscovery() {
        if (discovery != null) try { nsd.stopServiceDiscovery(discovery); } catch (IllegalArgumentException ignored) { }
        discovery = null;
    }

    private void command(final String what) {
        final InetAddress host = dacpHost;
        final int port = dacpPort;
        final String token = activeRemote;
        if (host == null || port == 0 || remote.isShutdown()) { Status.log("AirPlay: the phone doesn't offer remote control"); return; }
        remote.execute(new Runnable() {
            @Override public void run() {
                try (java.net.Socket s = new java.net.Socket()) {
                    s.connect(new InetSocketAddress(host, port), 3000);
                    s.setSoTimeout(3000);
                    s.getOutputStream().write(("GET /ctrl-int/1/" + what + " HTTP/1.1\r\nHost: " + host.getHostAddress() + ":" + port
                            + "\r\nActive-Remote: " + token + "\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
                    byte[] head = new byte[32];
                    int n = s.getInputStream().read(head);
                    if (what.startsWith("volume")) Status.log("AirPlay remote: " + what + " -> "
                            + (n < 0 ? "no answer" : new String(head, 0, n, "US-ASCII").split("\r")[0]));
                } catch (IOException e) {
                    Status.log("AirPlay remote: " + e.getMessage());
                }
            }
        });
    }

    // ---------- Yield the speaker ----------

    /** Spotify (or another app) starts playing: ask the iPhone to pause, and disconnect if it does not. */
    @Override public void onAudioFocusChange(int change) {
        if (change != AudioManager.AUDIOFOCUS_LOSS && change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) return;
        focused = false;
        if (!playing) return;
        pipe.mute(true);
        if (dacpPort != 0) command("pause");
        main.postDelayed(new Runnable() {
            @Override public void run() {
                Process p = process;
                if (playing && !focused && p != null) p.destroy();
            }
        }, dacpPort != 0 ? 2500 : 0);
    }

    void close() {
        quit = true;
        main.removeCallbacksAndMessages(null);
        if (supervisor != null) supervisor.interrupt();
        Process p = process;
        if (p != null) p.destroy();
        pipe.quit();
        stopAdvertising();
        stopDiscovery();
        remote.shutdownNow();
        audio.abandonAudioFocus(this);
        session.release();
    }
}
