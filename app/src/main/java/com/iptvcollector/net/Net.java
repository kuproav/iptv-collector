package com.iptvcollector.net;

import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Small HTTP client built on HttpURLConnection with manual redirect handling,
 * hard size limits, timeouts and DNS caching. No third-party libraries.
 */
public final class Net {

    public static final String USER_AGENT = "IPTVCollector/1.0 (Android TV; +local)";
    public static final int MAX_REDIRECTS = 5;

    static {
        // Connections are reused (see fetchInternal), but an idle one is
        // dropped after 15 seconds instead of the platform's five minutes:
        // some IPTV servers allow one connection per address, and a socket
        // the collector forgot must not stand in the way of the player on the
        // same box. Read by the platform pool when it is first used.
        try {
            if (System.getProperty("http.keepAliveDuration") == null) {
                System.setProperty("http.keepAliveDuration", "15000");
            }
        } catch (Throwable ignored) {
        }
    }

    private Net() {
    }

    public static final class Response {
        public int status;
        public String finalUrl = "";
        public String contentType = "";
        public String etag = "";
        public String lastModified = "";
        /** Raw Date header, used by the HTTP time sync. */
        public String dateHeader = "";
        public long contentLength = -1;
        public long bytesRead;
        public int redirects;
        /** Total time of the request: name lookup, connect, headers and body. */
        public long latencyMs;
        /**
         * Time until the response headers arrived. The difference to
         * {@link #latencyMs} is the time spent reading the body, which is what
         * a throughput estimate has to use: on a fast link a small sample
         * (256 KB) is dominated by name lookup and connection setup, and
         * dividing it by the whole request time understates the rate by half.
         */
        public long headerMs;
        public String error = "";
        public boolean truncated;

        public boolean ok() {
            return error.isEmpty() && status >= 200 && status < 300;
        }

        public boolean notModified() {
            return error.isEmpty() && status == 304;
        }

        public String describe() {
            if (!error.isEmpty()) {
                return "ERR " + error;
            }
            return "HTTP " + status + " " + contentType + " " + bytesRead + "B";
        }
    }

    public interface BodySink {
        void read(InputStream in, Response meta) throws IOException;
    }

    public static Response fetch(String url, Map<String, String> headers, int connectMs, int readMs,
                                 long maxBytes, BodySink sink) {
        return fetchInternal(url, "GET", null, headers, connectMs, readMs, maxBytes, sink);
    }

    /** POST variant for provider APIs that expect a signed form body. */
    public static Response fetchPost(String url, Map<String, String> headers, byte[] body,
                                     int connectMs, int readMs, long maxBytes, BodySink sink) {
        return fetchInternal(url, "POST", body, headers, connectMs, readMs, maxBytes, sink);
    }

    private static Response fetchInternal(String url, String method, byte[] body,
                                          Map<String, String> headers, int connectMs, int readMs,
                                          long maxBytes, BodySink sink) {
        Response meta = new Response();
        long started = System.currentTimeMillis();
        String current = url;
        try {
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                if (!Urls.isHttp(current)) {
                    meta.error = "unsupported-url";
                    break;
                }
                HttpURLConnection c = null;
                // True once the body was read through our sink: closing the
                // stream then returns the socket to the pool, and the next
                // request to the same host (HLS master -> variant -> segment)
                // skips the TCP and TLS handshakes - the expensive part of a
                // check on an ARMv7 box. Every other exit disconnects.
                boolean keepAlive = false;
                try {
                    c = (HttpURLConnection) new URL(current).openConnection();
                    if (c instanceof javax.net.ssl.HttpsURLConnection) {
                        javax.net.ssl.SSLSocketFactory f = Tls.factory();
                        if (f != null) {
                            ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(f);
                        }
                    }
                    c.setConnectTimeout(connectMs);
                    c.setReadTimeout(readMs);
                    c.setInstanceFollowRedirects(false);
                    c.setUseCaches(false);
                    c.setRequestMethod(method);
                    c.setRequestProperty("User-Agent", USER_AGENT);
                    c.setRequestProperty("Accept", "*/*");
                    c.setRequestProperty("Accept-Encoding", "identity");
                    if (headers != null) {
                        for (Map.Entry<String, String> e : headers.entrySet()) {
                            if (e.getKey() != null && e.getValue() != null) {
                                c.setRequestProperty(e.getKey(), e.getValue());
                            }
                        }
                    }
                    if (body != null) {
                        c.setDoOutput(true);
                        c.setFixedLengthStreamingMode(body.length);
                        java.io.OutputStream out = c.getOutputStream();
                        try {
                            out.write(body);
                            out.flush();
                        } finally {
                            out.close();
                        }
                    }
                    int code = c.getResponseCode();
                    meta.status = code;
                    meta.headerMs = System.currentTimeMillis() - started;
                    meta.contentType = safe(c.getContentType());
                    meta.etag = safe(c.getHeaderField("ETag"));
                    meta.lastModified = safe(c.getHeaderField("Last-Modified"));
                    meta.dateHeader = safe(c.getHeaderField("Date"));
                    meta.contentLength = c.getContentLength();
                    meta.finalUrl = Text.trim(c.getURL().toString());
                    if (code >= 300 && code < 400 && code != 304) {
                        String location = c.getHeaderField("Location");
                        if (Text.isBlank(location)) {
                            meta.error = "redirect-without-location";
                            break;
                        }
                        String next = Urls.resolve(current, location);
                        if (!Urls.isHttp(next)) {
                            meta.error = "redirect-to-unsupported-scheme";
                            break;
                        }
                        if (hop >= MAX_REDIRECTS) {
                            meta.error = "too-many-redirects";
                            break;
                        }
                        meta.redirects++;
                        current = next;
                        continue;
                    }
                    if (code == 304) {
                        meta.latencyMs = System.currentTimeMillis() - started;
                        return meta;
                    }
                    if (code >= 200 && code < 300 && sink != null) {
                        InputStream in = c.getInputStream();
                        LimitedInputStream limited = new LimitedInputStream(in, maxBytes);
                        try {
                            sink.read(limited, meta);
                            keepAlive = !limited.truncated;
                        } finally {
                            meta.bytesRead = limited.count;
                            meta.truncated = limited.truncated;
                            closeQuietly(limited);
                            closeQuietly(in);
                        }
                    } else if (code >= 400) {
                        meta.error = "http-" + code;
                    }
                    meta.latencyMs = System.currentTimeMillis() - started;
                    return meta;
                } catch (SocketTimeoutException e) {
                    meta.error = "timeout";
                    break;
                } catch (UnknownHostException e) {
                    meta.error = "dns";
                    break;
                } catch (java.net.MalformedURLException e) {
                    meta.error = "bad-url";
                    break;
                } catch (IOException e) {
                    meta.error = "io:" + Text.oneLine(e.getClass().getSimpleName() + " "
                            + e.getMessage(), 90);
                    break;
                } finally {
                    if (c != null && !keepAlive) {
                        c.disconnect();
                    }
                }
            }
            if (meta.error.isEmpty() && meta.redirects > MAX_REDIRECTS) {
                meta.error = "too-many-redirects";
            }
        } catch (Exception e) {
            meta.error = "fatal:" + e.getClass().getSimpleName();
        }
        meta.latencyMs = System.currentTimeMillis() - started;
        return meta;
    }

    /**
     * Minimal HTTP POST over a plain socket. Used when a provider rejects a
     * request that lacks {@code Origin}: HttpURLConnection silently drops that
     * header (it is in the restricted list), so the provider answers 403.
     * Accepts a URL with http scheme only and decodes chunked responses.
     */
    public static Response fetchPostRaw(String url, Map<String, String> headers, byte[] body,
                                        int connectMs, int readMs, long maxBytes, BodySink sink) {
        Response meta = new Response();
        long started = System.currentTimeMillis();
        Socket socket = null;
        try {
            URL u = new URL(url);
            String host = u.getHost();
            int port = u.getPort() > 0 ? u.getPort() : 80;
            String path = u.getFile();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            meta.finalUrl = url;
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), connectMs);
            socket.setSoTimeout(readMs);

            StringBuilder req = new StringBuilder(512);
            req.append("POST ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host);
            if (port != 80) {
                req.append(':').append(port);
            }
            req.append("\r\n");
            req.append("Accept: */*\r\n");
            req.append("Accept-Encoding: identity\r\n");
            req.append("Content-Type: application/x-www-form-urlencoded\r\n");
            req.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
            req.append("Connection: close\r\n");
            boolean hasUserAgent = false;
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    String k = e.getKey();
                    String v = e.getValue();
                    if (k == null || v == null) {
                        continue;
                    }
                    String lk = k.toLowerCase(Locale.ROOT);
                    if (lk.equals("user-agent")) {
                        hasUserAgent = true;
                    }
                    if (lk.equals("host") || lk.equals("content-length")
                            || lk.equals("content-type") || lk.equals("connection")
                            || lk.equals("accept") || lk.equals("accept-encoding")) {
                        continue;
                    }
                    req.append(k).append(": ").append(v).append("\r\n");
                }
            }
            if (!hasUserAgent) {
                req.append("User-Agent: ").append(USER_AGENT).append("\r\n");
            }
            req.append("\r\n");

            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes("UTF-8"));
            if (body != null && body.length > 0) {
                out.write(body);
            }
            out.flush();

            InputStream in = socket.getInputStream();
            String statusLine = readAsciiLine(in);
            if (statusLine == null || !statusLine.startsWith("HTTP/")) {
                meta.error = "bad-status-line";
                return meta;
            }
            String[] parts = statusLine.split(" ");
            try {
                meta.status = Integer.parseInt(parts[1]);
            } catch (Exception ignored) {
                meta.error = "bad-status-line";
                return meta;
            }
            boolean chunked = false;
            String line;
            while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (name.equals("content-type")) {
                    meta.contentType = value;
                } else if (name.equals("content-length")) {
                    try {
                        meta.contentLength = Long.parseLong(value);
                    } catch (Exception ignored) {
                    }
                } else if (name.equals("transfer-encoding")
                        && value.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                } else if (name.equals("etag")) {
                    meta.etag = value;
                } else if (name.equals("last-modified")) {
                    meta.lastModified = value;
                } else if (name.equals("date")) {
                    meta.dateHeader = value;
                }
            }
            meta.headerMs = System.currentTimeMillis() - started;
            if (meta.status >= 200 && meta.status < 300 && sink != null) {
                InputStream bodyIn = chunked ? new ChunkedInputStream(in) : in;
                LimitedInputStream limited = new LimitedInputStream(bodyIn, maxBytes);
                try {
                    sink.read(limited, meta);
                } finally {
                    meta.bytesRead = limited.count;
                    meta.truncated = limited.truncated;
                    closeQuietly(limited);
                }
            } else if (meta.status >= 300 && meta.status < 400) {
                meta.error = "redirect";
            } else if (meta.status >= 400) {
                meta.error = "http-" + meta.status;
            }
        } catch (SocketTimeoutException e) {
            meta.error = "timeout";
        } catch (UnknownHostException e) {
            meta.error = "dns";
        } catch (Exception e) {
            meta.error = "io:" + Text.oneLine(e.getClass().getSimpleName() + " "
                    + e.getMessage(), 90);
        } finally {
            closeQuietly(socket);
            meta.latencyMs = System.currentTimeMillis() - started;
        }
        return meta;
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = in.read()) >= 0) {
            any = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                bos.write(b);
            }
            if (bos.size() > 8192) {
                break;
            }
        }
        if (!any && bos.size() == 0) {
            return null;
        }
        return new String(bos.toByteArray(), "ISO-8859-1");
    }

    /** Decoder for Transfer-Encoding: chunked, as Cloudflare uses here. */
    private static final class ChunkedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;
        private boolean eof;
        private boolean first = true;

        ChunkedInputStream(InputStream in) {
            this.in = in;
        }

        private boolean nextChunk() throws IOException {
            if (eof) {
                return false;
            }
            if (!first) {
                readAsciiLine(in); // CRLF after the previous chunk
            }
            first = false;
            String line = readAsciiLine(in);
            if (line == null) {
                eof = true;
                return false;
            }
            int semi = line.indexOf(';');
            String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
            try {
                remaining = Long.parseLong(hex, 16);
            } catch (Exception e) {
                eof = true;
                return false;
            }
            if (remaining == 0) {
                String trailer;
                while ((trailer = readAsciiLine(in)) != null && !trailer.isEmpty()) {
                    // drain trailers
                }
                eof = true;
                return false;
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xff);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (eof) {
                return -1;
            }
            while (remaining == 0) {
                if (!nextChunk()) {
                    return -1;
                }
            }
            int want = (int) Math.min(len, remaining);
            int n = in.read(b, off, want);
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }
    }

    public static String readText(InputStream in, int maxBytes) throws IOException {
        return new String(readFully(in, maxBytes), Charset.forName("UTF-8"));
    }

    public static byte[] readFully(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() >= maxBytes) {
                break;
            }
        }
        return bos.toByteArray();
    }

    public static String getTextBlocking(String url, long maxBytes, int connectMs, int readMs) {
        final StringBuilder sb = new StringBuilder();
        final long cap = maxBytes;
        Response r = fetch(url, null, connectMs, readMs, maxBytes, new BodySink() {
            @Override
            public void read(InputStream in, Response meta) throws IOException {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    total += n;
                    if (total >= cap) {
                        break;
                    }
                }
                sb.append(new String(bos.toByteArray(), "UTF-8"));
            }
        });
        if (!r.ok()) {
            return "";
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- DNS

    private static final Map<String, long[]> DNS_CACHE = new ConcurrentHashMap<String, long[]>();
    private static final int DNS_CACHE_SIZE = 256;
    private static final long DNS_TTL_MS = 10 * 60 * 1000L;
    /**
     * A failed lookup is cached for a few seconds only. Ten minutes was wrong:
     * right after a wake the box runs a scheduled pass while the radio is still
     * coming up, every host resolves as "dns", and the cached negatives then
     * made the whole pass fail again for another ten minutes even after the
     * network was back.
     */
    private static final long DNS_FAIL_TTL_MS = 20 * 1000L;
    private static final ExecutorService DNS_EXEC =
            Executors.newFixedThreadPool(2, new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "dns");
                    t.setDaemon(true);
                    return t;
                }
            });

    /**
     * @return empty string when the host resolves, otherwise a short error code.
     */
    public static String checkDns(String host, int timeoutMs) {
        if (Text.isBlank(host)) {
            return "no-host";
        }
        if (isIpLiteral(host)) {
            return "";
        }
        long now = System.currentTimeMillis();
        long[] cached = DNS_CACHE.get(host);
        if (cached != null && cached[1] > now) {
            return cached[0] == 1 ? "" : "dns";
        }
        boolean ok;
        Future<Boolean> f = null;
        try {
            final String h = host;
            f = DNS_EXEC.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    try {
                        InetAddress[] all = InetAddress.getAllByName(h);
                        return all != null && all.length > 0;
                    } catch (Exception e) {
                        return Boolean.FALSE;
                    }
                }
            });
            Boolean result = f.get(Math.max(1500, timeoutMs), TimeUnit.MILLISECONDS);
            ok = result != null && result.booleanValue();
        } catch (Exception e) {
            ok = false;
            if (f != null) {
                f.cancel(true);
            }
        }
        if (DNS_CACHE.size() > DNS_CACHE_SIZE) {
            DNS_CACHE.clear();
        }
        DNS_CACHE.put(host, new long[]{ok ? 1 : 0, now + (ok ? DNS_TTL_MS : DNS_FAIL_TTL_MS)});
        return ok ? "" : "dns";
    }

    // ------------------------------------------------------------ outage probe

    private static volatile long dnsProbeUntil;
    private static volatile boolean dnsProbeOk = true;

    /**
     * True when name resolution works at all right now.
     *
     * <p>Needed to tell a genuinely dead stream (its own host does not
     * resolve) from a box-wide outage: after a wake the network sometimes
     * comes up seconds after the scheduled pass starts, and in that window
     * every single check fails with "dns". Recording those as stream failures
     * used to wipe the verified state of the whole catalogue, so a pass is
     * postponed instead. The answer is cached only briefly - a positive for a
     * minute, a negative for 15 seconds - so recovery is noticed at once.
     */
    public static boolean dnsUsable(int timeoutMs) {
        long now = System.currentTimeMillis();
        if (now < dnsProbeUntil) {
            return dnsProbeOk;
        }
        boolean ok = resolveNow("connectivitycheck.gstatic.com", timeoutMs)
                || resolveNow("raw.githubusercontent.com", timeoutMs);
        dnsProbeOk = ok;
        dnsProbeUntil = System.currentTimeMillis() + (ok ? 60_000L : 15_000L);
        return ok;
    }

    // ---------------------------------------------------------- link probe

    private static final String[] ONLINE_PROBES = {
            "http://api.browser.yandex.ru/generate_204",
            "http://connectivitycheck.gstatic.com/generate_204",
            "https://raw.githubusercontent.com/",
            "http://ya.ru/"
    };
    private static volatile long onlineProbeUntil;
    private static volatile boolean onlineProbeOk = true;

    /**
     * True when the box can reach the internet at all right now: any HTTP
     * answer from any of four unrelated hosts counts. Used to tell a dead
     * stream from a dead link when a check ends in a timeout - name lookups
     * are cached, so a Wi-Fi drop in the middle of a pass does not show up as
     * "dns". A positive answer is cached for 30 seconds, a negative for 20.
     */
    public static boolean online(int timeoutMs) {
        long now = System.currentTimeMillis();
        if (now < onlineProbeUntil) {
            return onlineProbeOk;
        }
        int t = Math.max(3000, Math.min(timeoutMs, 6000));
        boolean ok = false;
        for (String url : ONLINE_PROBES) {
            Response r = fetch(url, null, t, t, 1024, null);
            if (r.status > 0) {
                ok = true;
                break;
            }
        }
        onlineProbeOk = ok;
        onlineProbeUntil = System.currentTimeMillis() + (ok ? 30_000L : 20_000L);
        return ok;
    }

    private static boolean resolveNow(final String host, int timeoutMs) {
        Future<Boolean> f = null;
        try {
            f = DNS_EXEC.submit(new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    try {
                        InetAddress[] all = InetAddress.getAllByName(host);
                        return all != null && all.length > 0;
                    } catch (Exception e) {
                        return Boolean.FALSE;
                    }
                }
            });
            Boolean r = f.get(Math.max(1500, timeoutMs), TimeUnit.MILLISECONDS);
            return r != null && r.booleanValue();
        } catch (Exception e) {
            if (f != null) {
                f.cancel(true);
            }
            return false;
        }
    }

    private static boolean isIpLiteral(String host) {
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!(Character.isDigit(c) || c == '.' || c == ':' || c == '[' || c == ']')) {
                return false;
            }
        }
        return host.indexOf('.') > 0 || host.indexOf(':') >= 0;
    }

    // ------------------------------------------------------------ helpers

    public static Map<String, String> headers(String... kv) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i] != null && kv[i + 1] != null) {
                m.put(kv[i], kv[i + 1]);
            }
        }
        return m;
    }

    public static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    public static String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        String ct = contentType.toLowerCase(Locale.ROOT);
        int sep = ct.indexOf(';');
        return (sep >= 0 ? ct.substring(0, sep) : ct).trim();
    }

    public static boolean isTextual(String contentType) {
        String ct = normalizeContentType(contentType);
        return ct.contains("text/") || ct.contains("mpegurl") || ct.contains("xml")
                || ct.contains("json") || ct.contains("octet-stream") || ct.isEmpty();
    }

    public static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Cap-aware stream: silently truncates instead of failing (for probes). */
    public static final class LimitedInputStream extends FilterInputStream {
        public long count;
        public boolean truncated;
        private final long limit;

        public LimitedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.limit = maxBytes <= 0 ? Long.MAX_VALUE : maxBytes;
        }

        @Override
        public int read() throws IOException {
            if (count >= limit) {
                truncated = true;
                return -1;
            }
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (count >= limit) {
                truncated = true;
                return -1;
            }
            int want = (int) Math.min(len, limit - count);
            int n = super.read(b, off, want);
            if (n > 0) {
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(Math.min(n, Math.max(0, limit - count)));
            count += skipped;
            return skipped;
        }
    }

    /** Resolves headers for conditional GET. */
    public static Map<String, String> conditional(String etag, String lastModified) {
        Map<String, String> h = new HashMap<String, String>();
        if (!Text.isBlank(etag)) {
            h.put("If-None-Match", etag);
        }
        if (!Text.isBlank(lastModified)) {
            h.put("If-Modified-Since", lastModified);
        }
        return h;
    }
}
