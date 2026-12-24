package local.minimalview.launcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lyrics; times == null means the lyrics have no timestamps. */
final class Lyrics {
    private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET = Pattern.compile("(?m)^\\[offset:\\s*([+-]?\\d+)\\s*\\]");

    final long[] times;
    final String[] lines;

    Lyrics(long[] times, String[] lines) {
        this.times = times;
        this.lines = lines;
    }

    static Lyrics synced(String lrc) {
        final List<Object[]> rows = new ArrayList<>();
        long offset = 0;
        Matcher shift = OFFSET.matcher(lrc);
        if (shift.find()) offset = Long.parseLong(shift.group(1));
        for (String raw : lrc.split("\\r?\\n")) {
            Matcher m = STAMP.matcher(raw);
            List<Long> stamps = new ArrayList<>();
            int end = 0;
            while (m.find() && m.start() == end) {
                long ms = 0;
                if (m.group(3) != null) ms = Math.round(Double.parseDouble("0." + m.group(3)) * 1000);
                stamps.add(Long.parseLong(m.group(1)) * 60000 + Long.parseLong(m.group(2)) * 1000 + ms);
                end = m.end();
            }
            String text = raw.substring(end).trim();
            for (Long t : stamps) rows.add(new Object[]{Math.max(0, t - offset), text});
        }
        Collections.sort(rows, new Comparator<Object[]>() {
            @Override public int compare(Object[] a, Object[] b) { return Long.compare((Long) a[0], (Long) b[0]); }
        });
        // Blank lines = instrumental part: merge into one music note, drop at the end of the track.
        while (!rows.isEmpty() && ((String) rows.get(rows.size() - 1)[1]).isEmpty()) rows.remove(rows.size() - 1);
        for (int i = rows.size() - 1; i > 0; i--) {
            if (((String) rows.get(i)[1]).isEmpty() && ((String) rows.get(i - 1)[1]).isEmpty()) rows.remove(i);
        }
        if (rows.isEmpty()) return null;
        long[] times = new long[rows.size()];
        String[] lines = new String[rows.size()];
        for (int i = 0; i < times.length; i++) {
            times[i] = (Long) rows.get(i)[0];
            String text = (String) rows.get(i)[1];
            lines[i] = text.isEmpty() ? "♪" : text;
        }
        return new Lyrics(times, lines);
    }

    static Lyrics plain(String text) {
        String clean = text.trim();
        return clean.isEmpty() ? null : new Lyrics(null, clean.split("\\r?\\n"));
    }

    int indexAt(long position) {
        int low = 0, high = times.length - 1, found = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (times[mid] <= position) { found = mid; low = mid + 1; } else high = mid - 1;
        }
        return found;
    }
}
