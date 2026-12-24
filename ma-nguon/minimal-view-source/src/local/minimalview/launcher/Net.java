package local.minimalview.launcher;

import android.util.Log;

import org.conscrypt.Conscrypt;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyStore;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * Android 7.0 chỉ nhận chứng chỉ ECC loại P-256 nên bị máy chủ đời mới từ chối (BAD_ECC_CERT).
 * Vì vậy app mang theo Conscrypt, bộ TLS chính thức của Google; việc xác minh chứng chỉ vẫn giữ nguyên.
 */
final class Net {
    private static SSLSocketFactory modern;
    private static boolean tried;

    static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        SSLSocketFactory f = factory();
        if (f != null && c instanceof HttpsURLConnection) ((HttpsURLConnection) c).setSSLSocketFactory(f);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        return c;
    }

    private static synchronized SSLSocketFactory factory() {
        if (tried) return modern;
        tried = true;
        try {
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init((KeyStore) null);
            SSLContext tls = SSLContext.getInstance("TLS", Conscrypt.newProvider());
            tls.init(null, trust.getTrustManagers(), null);
            modern = tls.getSocketFactory();
            Log.i("MinimalView", "Modern TLS ready");
        } catch (Exception | LinkageError e) {
            Log.w("MinimalView", "Modern TLS unavailable", e);
        }
        return modern;
    }

    private Net() { }
}
