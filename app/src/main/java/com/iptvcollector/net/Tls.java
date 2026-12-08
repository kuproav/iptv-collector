package com.iptvcollector.net;

import android.content.Context;

import com.iptvcollector.core.Logx;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

/**
 * Android 6 ships a 2015-era system trust store: Let's Encrypt / ISRG Root X1
 * and several current roots are missing, which makes almost every modern HTTPS
 * playlist source fail with "Trust anchor for certification path not found".
 *
 * The app therefore installs a bundled Mozilla CA bundle as the process-wide
 * HTTPS trust store and also forces TLS 1.2+ on every socket, because several
 * API 23 devices still negotiate outdated protocols against modern servers.
 * Hostname verification stays enabled (Android default).
 */
public final class Tls {

    private static volatile boolean initialized;
    private static volatile String error = "";
    private static volatile int certCount;
    private static volatile SSLSocketFactory factory;

    private Tls() {
    }

    public static synchronized void ensure(Context context) {
        if (initialized) {
            return;
        }
        initialized = true;
        InputStream in = null;
        try {
            in = context.getAssets().open("cacert.pem");
            byte[] data = readAll(in);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            // The Mozilla bundle starts with "##" comment lines and Android 6's
            // OpenSSL-based parser returns an empty list for that stream, so
            // feed each PEM block separately.
            List<Certificate> certs = parsePemBlocks(cf, data);
            int parseFailures = 0;
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            int index = 0;
            for (Certificate cert : certs) {
                try {
                    ks.setCertificateEntry("ca-" + (index++), cert);
                } catch (Exception e) {
                    parseFailures++;
                }
            }
            certCount = index;
            if (index == 0) {
                if (error.isEmpty()) {
                    error = "no-certificates";
                }
                Logx.w("tls", "Не удалось загрузить корневые сертификаты: " + error);
                return;
            }
            if (parseFailures > 0) {
                Logx.w("tls", "Пропущено сертификатов: " + parseFailures);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance("X509");
            tmf.init(ks);
            TrustManager[] managers = tmf.getTrustManagers();
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, managers, null);
            SSLSocketFactory raw = ctx.getSocketFactory();
            SSLSocketFactory wrapped = new ProtocolSocketFactory(raw);
            // Android's HttpsURLConnection implementation consults the JSSE
            // default when no per-connection factory is set, and the platform
            // default when it is set later; install both for API 23 safety.
            SSLContext.setDefault(ctx);
            HttpsURLConnection.setDefaultSSLSocketFactory(wrapped);
            factory = wrapped;
            error = "";
            Logx.i("tls", "Загружено корневых сертификатов: " + index);
        } catch (Throwable t) {
            error = t.getClass().getSimpleName() + ": " + t.getMessage();
            Logx.w("tls", "Ошибка инициализации TLS: " + error);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Trust store installed by {@link #ensure(Context)}, or null before init. */
    public static SSLSocketFactory factory() {
        return factory;
    }

    public static String error() {
        return error;
    }

    public static int certCount() {
        return certCount;
    }

    /**
     * Splits a PEM bundle into individual certificates. Android 6 returns an
     * empty collection from generateCertificates() when the file contains the
     * Mozilla "##" comment preamble.
     */
    private static List<Certificate> parsePemBlocks(CertificateFactory cf, byte[] data) {
        final byte[] begin = "-----BEGIN CERTIFICATE-----".getBytes();
        final byte[] end = "-----END CERTIFICATE-----".getBytes();
        List<Certificate> out = new ArrayList<Certificate>();
        int pos = 0;
        while (pos < data.length) {
            int start = indexOf(data, begin, pos);
            if (start < 0) {
                break;
            }
            int endAt = indexOf(data, end, start);
            if (endAt < 0) {
                break;
            }
            int stop = endAt + end.length;
            byte[] block = new byte[stop - start];
            System.arraycopy(data, start, block, 0, block.length);
            try {
                out.add(cf.generateCertificate(new ByteArrayInputStream(block)));
            } catch (Exception e) {
                error = "parse:" + e.getClass().getSimpleName();
            }
            pos = stop;
        }
        return out;
    }

    private static int indexOf(byte[] data, byte[] pattern, int from) {
        outer:
        for (int i = Math.max(0, from); i + pattern.length <= data.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(262144);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /** Enables TLS 1.2 (and 1.3 when present) on every created socket. */
    private static final class ProtocolSocketFactory extends SSLSocketFactory {

        private static final String[] PREFERRED = {"TLSv1.3", "TLSv1.2"};

        private final SSLSocketFactory delegate;

        ProtocolSocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        private Socket tune(Socket socket) {
            if (socket instanceof SSLSocket) {
                SSLSocket ssl = (SSLSocket) socket;
                try {
                    List<String> supported = new ArrayList<String>();
                    for (String p : ssl.getSupportedProtocols()) {
                        supported.add(p);
                    }
                    List<String> enabled = new ArrayList<String>();
                    for (String p : PREFERRED) {
                        if (supported.contains(p)) {
                            enabled.add(p);
                        }
                    }
                    if (!enabled.isEmpty()) {
                        List<String> current = new ArrayList<String>();
                        for (String p : ssl.getEnabledProtocols()) {
                            current.add(p);
                        }
                        for (String p : enabled) {
                            if (!current.contains(p)) {
                                current.add(p);
                            }
                        }
                        ssl.setEnabledProtocols(current.toArray(new String[0]));
                    }
                } catch (Exception ignored) {
                }
            }
            return socket;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose)
                throws java.io.IOException {
            return tune(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws java.io.IOException {
            return tune(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws java.io.IOException {
            return tune(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws java.io.IOException {
            return tune(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
                                   int localPort) throws java.io.IOException {
            return tune(delegate.createSocket(address, port, localAddress, localPort));
        }
    }
}
