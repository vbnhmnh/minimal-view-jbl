package local.loaspotify;

import android.util.Log;

import java.util.ArrayDeque;

/** Short status and log, read by the app screen and by the computer. */
final class Status {
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    static volatile String title = "Starting…";
    static volatile Runnable changed;

    static void set(String text) {
        title = text;
        log("* " + text);
    }

    static void log(String line) {
        Log.i("LoaSpotify", line);
        synchronized (lines) {
            lines.addLast(line);
            while (lines.size() > 60) lines.removeFirst();
        }
        Runnable r = changed;
        if (r != null) r.run();
    }

    static String text() {
        StringBuilder b = new StringBuilder();
        synchronized (lines) {
            for (String s : lines) b.append(s).append('\n');
        }
        return b.toString();
    }
}
