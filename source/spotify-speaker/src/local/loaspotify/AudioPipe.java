package local.loaspotify;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;

/** Reads PCM from the libpulse stand-in (native/pulse_shim.c) and plays it. */
final class AudioPipe extends Thread {
    static final int LATENCY_MS = 250;
    final File path;
    private final File clockFile; // null: no need to report the playback position
    private java.nio.ByteBuffer clock;
    private int epoch, seq;
    private volatile boolean muted;
    private final android.media.AudioTimestamp stamp = new android.media.AudioTimestamp();
    private volatile boolean quit;
    private AudioTrack track;
    private boolean paused;
    private final ByteArrayOutputStream held = new ByteArrayOutputStream();

    AudioPipe(File path) { this(path, null); }

    AudioPipe(File path, File clockFile) {
        super("audio");
        this.path = path;
        this.clockFile = clockFile;
    }

    void mute(boolean on) { muted = on; }

    void prepare() throws ErrnoException {
        path.delete();
        Os.mkfifo(path.getAbsolutePath(), 0600);
    }

    void quit() {
        quit = true;
        interrupt();
    }

    @Override public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        FileDescriptor fd = null;
        try {
            // Open for both reading and writing so the FIFO does not hit EOF whenever Soloist restarts.
            fd = Os.open(path.getAbsolutePath(), OsConstants.O_RDWR, 0);
            if (clockFile != null) try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(clockFile, "rw")) {
                clock = f.getChannel().map(java.nio.channels.FileChannel.MapMode.READ_WRITE, 0, 4096).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            }
            FileInputStream in = new FileInputStream(fd);
            byte[] head = new byte[8];
            byte[] data = new byte[8192];
            StructPollfd[] wait = {new StructPollfd()};
            wait[0].fd = fd;
            wait[0].events = (short) OsConstants.POLLIN;
            while (!quit) {
                // Leaving the track running with no audio makes Android's AudioTrack thread spin and eat a whole CPU core.
                if (in.available() == 0 && Os.poll(wait, 1500) == 0) {
                    if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) track.pause();
                    Os.poll(wait, -1);
                }
                full(in, head, 8);
                while (head[0] != 'L' || head[1] != 'S') { // Soloist died mid-packet: find the next packet header
                    System.arraycopy(head, 1, head, 0, 7);
                    head[7] = one(in);
                }
                int n = (head[4] & 255) | (head[5] & 255) << 8 | (head[6] & 255) << 16 | (head[7] & 255) << 24;
                if (n < 0 || n > 1 << 20) continue;
                if (n > data.length) data = new byte[n];
                full(in, data, n);
                handle(head[2], data, n);
            }
        } catch (IOException | ErrnoException e) {
            if (!quit) Status.log("Audio error: " + e);
        } finally {
            if (track != null) track.release();
            try { if (fd != null) Os.close(fd); } catch (ErrnoException ignored) { }
        }
    }

    private void handle(int type, byte[] data, int n) {
        switch (type) {
            case 1:
                if (n >= 8) epoch = (data[4] & 255) | (data[5] & 255) << 8 | (data[6] & 255) << 16 | (data[7] & 255) << 24;
                open((data[0] & 255) | (data[1] & 255) << 8 | (data[2] & 255) << 16 | (data[3] & 255) << 24);
                break;
            case 2:
                if (track == null) break;
                if (muted) java.util.Arrays.fill(data, 0, n, (byte) 0);
                if (paused) held.write(data, 0, n); // block cut off by a pause: keep it, do not write to a paused track
                else { startTrack(); track.write(data, 0, n); }
                report();
                break;
            case 3:
                paused = true;
                if (track != null) track.pause();
                break;
            case 4:
                paused = false;
                if (track == null) break;
                if (held.size() > 0) {
                    startTrack();
                    byte[] rest = held.toByteArray();
                    held.reset();
                    track.write(rest, 0, rest.length);
                }
                break;
            case 5:
                held.reset();
                if (track == null) break;
                track.pause();
                track.flush();
                break;
        }
    }

    private void open(int rate) {
        if (track != null) track.release();
        track = null;
        held.reset();
        if (rate < 8000 || rate > 192000) return;
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min * 2, rate * 4 * LATENCY_MS / 1000))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        Status.log("Speaker open: " + rate + " Hz");
        report();
    }

    /** Publishes the real playback position so Shairport Sync can adjust its timing. */
    private void report() {
        if (clock == null || track == null) return;
        long frames, nanos;
        if (track.getTimestamp(stamp) && stamp.framePosition > 0) {
            frames = stamp.framePosition;
            nanos = stamp.nanoTime;
        } else {
            frames = track.getPlaybackHeadPosition() & 0xffffffffL;
            nanos = System.nanoTime();
        }
        clock.putInt(0, ++seq);
        java.util.concurrent.atomic.AtomicInteger fence = FENCE;
        fence.incrementAndGet();
        clock.putInt(4, epoch);
        clock.putLong(8, frames);
        clock.putLong(16, nanos);
        fence.incrementAndGet();
        clock.putInt(0, ++seq);
    }

    private static final java.util.concurrent.atomic.AtomicInteger FENCE = new java.util.concurrent.atomic.AtomicInteger();

    private void startTrack() { if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play(); }

    private static byte one(FileInputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException();
        return (byte) b;
    }

    private static void full(FileInputStream in, byte[] to, int n) throws IOException {
        for (int at = 0; at < n; ) {
            int k = in.read(to, at, n - at);
            if (k < 0) throw new EOFException();
            at += k;
        }
    }
}
