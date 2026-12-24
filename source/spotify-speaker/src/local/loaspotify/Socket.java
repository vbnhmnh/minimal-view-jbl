package local.loaspotify;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.SecureRandom;

/** Minimal WebSocket client, only for Soloist on this same speaker. */
final class Socket implements Closeable {
    private static final int MAX = 4 << 20;
    private final java.net.Socket tcp = new java.net.Socket();
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();

    Socket(int port) throws IOException {
        tcp.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        tcp.setTcpNoDelay(true);
        in = new DataInputStream(new BufferedInputStream(tcp.getInputStream()));
        out = tcp.getOutputStream();
        byte[] key = new byte[16];
        random.nextBytes(key);
        out.write(("GET / HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + Base64.encodeToString(key, Base64.NO_WRAP)
                + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes("US-ASCII"));
        out.flush();
        String first = line();
        if (!first.contains(" 101")) throw new IOException("WebSocket: " + first);
        while (!line().isEmpty()) { /* skip the remaining headers */ }
    }

    private String line() throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.readByte()) != '\n'; ) if (c != '\r' && b.length() < 4096) b.append((char) c);
        return b.toString();
    }

    synchronized void send(String text) throws IOException { frame(1, text.getBytes("UTF-8")); }

    private synchronized void frame(int op, byte[] data) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x80 | op);
        if (data.length < 126) b.write(0x80 | data.length);
        else if (data.length < 65536) { b.write(0x80 | 126); b.write(data.length >> 8); b.write(data.length); }
        else throw new IOException("Too long");
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        b.write(mask);
        for (int i = 0; i < data.length; i++) b.write(data[i] ^ mask[i & 3]);
        out.write(b.toByteArray());
        out.flush();
    }

    /** Returns the next message; throws IOException when the connection drops. */
    String receive() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (true) {
            int a = in.readUnsignedByte(), b = in.readUnsignedByte();
            long n = b & 127;
            if (n == 126) n = in.readUnsignedShort();
            else if (n == 127) n = in.readLong();
            if (n < 0 || n + message.size() > MAX) throw new IOException("Message too large");
            byte[] mask = new byte[4];
            if ((b & 128) != 0) in.readFully(mask);
            byte[] data = new byte[(int) n];
            in.readFully(data);
            if ((b & 128) != 0) for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
            int op = a & 15;
            if (op == 8) throw new IOException("Closed");
            if (op == 9) { frame(10, data); continue; }
            if (op == 10) continue;
            message.write(data);
            if ((a & 128) != 0) return message.toString("UTF-8");
        }
    }

    @Override public void close() {
        try { tcp.close(); } catch (IOException ignored) { }
    }
}
