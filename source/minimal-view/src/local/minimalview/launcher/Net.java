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
 * Android 7.0 only accepts P-256 ECC certificates, so connections to newer servers fail (BAD_ECC_CERT).
 * The app therefore ships Conscrypt, Google's own TLS library; certificate verification stays on.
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
