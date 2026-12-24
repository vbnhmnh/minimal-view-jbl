package local.loaspotify;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.system.ErrnoException;
import android.system.Os;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Cài, cập nhật và khởi chạy Spotify Soloist (tải thẳng từ Spotify) cùng bộ thư viện Linux đi kèm. */
final class Engine {
    private static final String URL_ARM = "https://soloist-builds.spotifycdn.com/soloist_release_arm32.tar.gz";
    private static final Pattern BUILD = Pattern.compile("build (\\d{9,11})");
    private static final long DAY = 24L * 3600 * 1000;

    final String name;
    final File root, runtime, binary, data, cache, fifo;
    private final Context context;
    private final SharedPreferences prefs;

    Engine(Context context) {
        this.context = context;
        name = SpeakerName.get(context);
        root = context.getFilesDir();
        runtime = new File(root, "rt");
        binary = new File(runtime, "soloist");
        data = new File(root, "data");
        cache = new File(context.getCacheDir(), "soloist");
        fifo = new File(root, "audio.fifo");
        prefs = context.getSharedPreferences("engine", Context.MODE_PRIVATE);
        data.mkdirs();
        cache.mkdirs();
    }

    void prepareRuntime() throws IOException {
        long stamp;
        try {
            stamp = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
        if (prefs.getLong("runtime", 0) == stamp) return;
        runtime.mkdirs();
        for (String name : context.getAssets().list("rt")) {
            File to = new File(runtime, name), temp = new File(runtime, name + ".new");
            copy(context.getAssets().open("rt/" + name), temp);
            temp.setExecutable(true, true);
            if (!temp.renameTo(to)) throw new IOException("rename " + name);
        }
        prefs.edit().putLong("runtime", stamp).apply();
    }

    // ---------- Đồng hồ ----------

    private static final long CLOCK_FLOOR = 1796083200000L; // 01/12/2026

    /**
     * Loa không giữ được giờ khi mất nguồn, bật lên ở năm 1970 cho tới khi lấy được giờ từ mạng.
     * Soloist chạy lúc giờ còn sai thì báo "login failed" và không tự thử lại, nên phải chờ.
     */
    boolean clockReady() {
        return System.currentTimeMillis() >= Math.max(CLOCK_FLOOR, prefs.getLong("built", 0) * 1000);
    }

    // ---------- Khoá API ----------

    boolean hasKey() { return new File(data, "credentials/api_key").exists(); }

    /** Script trên máy tính đặt khoá vào đây; app nạp vào Soloist rồi xoá ngay. */
    void importKey() throws IOException, InterruptedException {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) return;
        File file = new File(dir, "api-key");
        if (!file.exists() || !binary.exists()) return;
        String key;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            key = r.readLine();
        }
        wipe(file);
        if (key == null || !key.trim().matches("[\\x21-\\x7e]{1,4096}")) {
            Status.log("Invalid API key. Enter it again from your computer.");
            return;
        }
        Process p = command("setup-api-key", "--data-dir", data.getAbsolutePath()).start();
        try (OutputStream o = p.getOutputStream()) { o.write((key.trim() + "\n").getBytes("UTF-8")); }
        drain(p);
        Status.log(p.waitFor() == 0 ? "API key saved." : "Soloist rejected the API key.");
    }

    private static void wipe(File file) throws IOException {
        long n = file.length();
        try (FileOutputStream o = new FileOutputStream(file)) { o.write(new byte[(int) Math.min(n, 8192)]); }
        if (!file.delete()) Status.log("Couldn't delete the temporary key file.");
    }

    // ---------- Tải và cập nhật ----------

    /** Bản build hết hạn sau 90 ngày: từ ngày thứ 60 thì tìm bản mới, mỗi ngày một lần. */
    boolean updateDue() {
        long built = prefs.getLong("built", 0) * 1000, now = System.currentTimeMillis();
        return !binary.exists() || (now - built > 60 * DAY && now - prefs.getLong("checked", 0) > DAY);
    }

    void download() throws IOException, InterruptedException {
        prefs.edit().putLong("checked", System.currentTimeMillis()).apply();
        File temp = new File(runtime, "soloist.new");
        HttpURLConnection c = (HttpURLConnection) new URL(URL_ARM).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            untar(new GZIPInputStream(new BufferedInputStream(c.getInputStream()), 65536), "soloist", temp);
        } finally {
            c.disconnect();
        }
        temp.setExecutable(true, true);
        long built = buildOf(temp);
        if (built == 0) { temp.delete(); throw new IOException("The downloaded build doesn't run on this speaker"); }
        if (binary.exists() && built <= prefs.getLong("built", 0)) { temp.delete(); return; }
        if (!temp.renameTo(binary)) throw new IOException("rename soloist");
        prefs.edit().putLong("built", built).apply();
        Status.log("Soloist ready, build " + new java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US)
                .format(new java.util.Date(built * 1000)));
    }

    private long buildOf(File file) throws IOException, InterruptedException {
        ProcessBuilder b = command("--version");
        b.command().set(b.command().indexOf(binary.getAbsolutePath()), file.getAbsolutePath());
        Process p = b.start();
        p.getOutputStream().close();
        Matcher m = BUILD.matcher(drain(p));
        p.waitFor();
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    static void untar(InputStream raw, String wanted, File to) throws IOException {
        try (DataInputStream in = new DataInputStream(raw)) {
            byte[] head = new byte[512];
            while (true) {
                in.readFully(head);
                if (head[0] == 0) throw new IOException(wanted + " not found in the download");
                String name = text(head, 0, 100);
                long size = Long.parseLong(text(head, 124, 12).trim(), 8);
                boolean match = (head[156] == '0' || head[156] == 0) && (name.equals(wanted) || name.endsWith("/" + wanted));
                byte[] buffer = new byte[65536];
                try (OutputStream out = match ? new FileOutputStream(to) : null) {
                    for (long left = size; left > 0; ) {
                        int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                        if (n < 0) throw new IOException("Download is incomplete");
                        if (out != null) out.write(buffer, 0, n);
                        left -= n;
                    }
                }
                if (match) return;
                in.readFully(new byte[(int) ((512 - size % 512) % 512)]);
            }
        }
    }

    private static String text(byte[] b, int at, int n) {
        int end = at;
        while (end < at + n && b[end] != 0) end++;
        return new String(b, at, end - at);
    }

    // ---------- Chạy ----------

    /** Chạy một chương trình Linux khác trong bộ thư viện đi kèm. */
    ProcessBuilder program(String name, String... args) {
        ProcessBuilder b = command(args);
        b.command().set(b.command().indexOf(binary.getAbsolutePath()), new File(runtime, name).getAbsolutePath());
        return b;
    }

    private ProcessBuilder command(String... args) {
        List<String> list = new ArrayList<>(Arrays.asList(new File(runtime, "ld-linux-armhf.so.3").getAbsolutePath(),
                "--library-path", runtime.getAbsolutePath(), binary.getAbsolutePath()));
        list.addAll(Arrays.asList(args));
        ProcessBuilder b = new ProcessBuilder(list).directory(runtime).redirectErrorStream(true);
        Map<String, String> env = b.environment();
        env.remove("LD_PRELOAD");
        env.remove("LD_LIBRARY_PATH");
        env.put("HOME", root.getAbsolutePath());
        env.put("TMPDIR", context.getCacheDir().getAbsolutePath());
        env.put("LANG", "C.UTF-8");
        env.put("LOA_AUDIO_FIFO", fifo.getAbsolutePath());
        env.put("LOA_LATENCY_US", String.valueOf((AudioPipe.LATENCY_MS + 80) * 1000));
        String certs = new File(runtime, "cacert.pem").getAbsolutePath(); // Android 7 thiếu chứng chỉ gốc mới
        env.put("SSL_CERT_FILE", certs);
        env.put("SPOTIFY_SSL_CERT_FILE", certs);
        return b;
    }

    Process start(int volume) throws IOException {
        killLeftover();
        new File(data, "ws.port").delete();
        writeQuality(data);
        return command("-n", name, "--integrator-name", "loa-jbl", "-D", data.getAbsolutePath(),
                "-C", cache.getAbsolutePath(), "-z", "100", "-w", "127.0.0.1:0", "--volume-passthrough",
                "-i", String.valueOf(volume)).start();
    }

    /**
     * Chọn 320 kbps (mức 4, "Very high"); để mặc định Soloist chỉ phát 160 kbps. Soloist đọc file này lúc khởi động;
     * file riêng của từng tài khoản được ưu tiên hơn file chung nên phải ghi cả hai.
     * Dấu "non_metered_quality_migrated…" khiến Soloist bỏ qua các mức này, nên xoá để nó đọc lại.
     */
    static void writeQuality(File data) {
        File settings = new File(data, "settings");
        settings.mkdirs();
        List<File> files = new ArrayList<>();
        files.add(new File(settings, "prefs"));
        File[] users = new File(settings, "Users").listFiles();
        if (users != null) for (File u : users) if (u.isDirectory()) files.add(new File(u, "prefs"));
        for (File f : files) {
            try {
                StringBuilder b = new StringBuilder();
                if (f.exists()) try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
                    for (String s; (s = r.readLine()) != null; ) 
                        if (!s.startsWith("audio.play_bitrate_") && !s.startsWith("audio.non_metered_quality_migrated")) b.append(s).append('\n');
                }
                b.append("audio.play_bitrate_enumeration=4\naudio.play_bitrate_non_metered_enumeration=4\n")
                        .append("audio.play_bitrate_non_metered_migrated=true\n");
                File temp = new File(f.getPath() + ".new");
                try (FileOutputStream o = new FileOutputStream(temp)) { o.write(b.toString().getBytes("UTF-8")); }
                if (!temp.renameTo(f)) throw new IOException("rename");
            } catch (IOException e) {
                Status.log("Couldn't set audio quality: " + e.getMessage());
            }
        }
    }

    /** Nếu app từng bị hệ thống tắt đột ngột, bản Soloist cũ còn giữ khoá thư mục dữ liệu. */
    private void killLeftover() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(new File(data, "soloist.pid"))))) {
            int pid = Integer.parseInt(r.readLine().trim());
            byte[] cmd = new byte[4096];
            int n;
            try (FileInputStream f = new FileInputStream("/proc/" + pid + "/cmdline")) { n = f.read(cmd); }
            if (n > 0 && new String(cmd, 0, n).contains(binary.getAbsolutePath())) Os.kill(pid, 9);
        } catch (IOException | NumberFormatException | NullPointerException | ErrnoException ignored) {
            // Không có bản cũ.
        }
    }

    /** Cổng WebSocket, hoặc 0 nếu Soloist chưa sẵn sàng. */
    int port() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(new File(data, "ws.port"))))) {
            return Integer.parseInt(r.readLine().trim());
        } catch (IOException | NumberFormatException | NullPointerException e) {
            return 0;
        }
    }

    /** Android không có /etc/resolv.conf; libc đi kèm đã được chỉnh để đọc file này trong thư mục chạy. */
    boolean writeDns() throws IOException {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network net = cm.getActiveNetwork();
        LinkProperties link = net == null ? null : cm.getLinkProperties(net);
        if (link == null || link.getLinkAddresses().isEmpty()) return false;
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (InetAddress a : link.getDnsServers()) if (a.getAddress().length == 4 && n++ < 3) b.append("nameserver ").append(a.getHostAddress()).append('\n');
        if (n == 0) b.append("nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
        b.append("options timeout:3 attempts:3\n");
        File to = new File(runtime, "resolv.conf"), temp = new File(runtime, "resolv.new");
        String next = b.toString();
        if (to.length() == next.length() && next.equals(read(to))) return true;
        try (FileOutputStream o = new FileOutputStream(temp)) { o.write(next.getBytes("US-ASCII")); }
        return temp.renameTo(to);
    }

    private static String read(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) { in.readFully(b); }
        return new String(b, "US-ASCII");
    }

    String address() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network net = cm.getActiveNetwork();
        LinkProperties link = net == null ? null : cm.getLinkProperties(net);
        if (link != null) for (android.net.LinkAddress a : link.getLinkAddresses())
            if (a.getAddress().getAddress().length == 4) return a.getAddress().getHostAddress();
        return null;
    }

    private static String drain(Process p) throws IOException {
        StringBuilder b = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            for (String s; (s = r.readLine()) != null; ) if (b.length() < 65536) b.append(s).append('\n');
        }
        return b.toString();
    }

    private static void copy(InputStream in, File to) throws IOException {
        try (InputStream i = in; OutputStream o = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
        }
    }
}
