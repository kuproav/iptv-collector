package com.iptvcollector.health;

import com.iptvcollector.net.Net;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * Lightweight stream health check.
 *
 * <p>Order: URL scheme -> DNS -> HTTP status (redirects followed manually) ->
 * content type -> real bytes. For HLS the master playlist is parsed, a variant
 * playlist is fetched and one media segment is read (never the whole stream).</p>
 */
public final class StreamChecker {

    public static final class Result {
        public boolean ok;
        public String reason = "";
        public int status;
        public long latencyMs;
        public String contentType = "";
        public boolean hls;
        public long bytes;
        public String finalUrl = "";
        /** Height from the HLS master playlist, 0 when unknown. */
        public int height;
        /** Advertised bitrate of the checked variant, 0 when unknown. */
        public long bitrate;
        /** Measured download speed of the segment, bits per second. */
        public long throughputBps;
        /** Real content bitrate of the segment, kbit/s; 0 when unknown. */
        public int contentKbps;
        /** True when the measured speed cannot sustain the stream. */
        public boolean slow;
        /** The stream looked slow only because the home line was busy. */
        public boolean linkBusy;
        /** Not measured: caught stuttering in the evening, waits for one. */
        public boolean waitsEvening;
        /**
         * True when the stream is fine by our own TLS bundle but the device's
         * system trust store rejects it. The bundled player opens HTTPS with
         * the system store, so such a stream shows nothing to the user; it is
         * treated as an immediate failure.
         */
        public boolean hardFail;

        public String summary() {
            if (ok) {
                return "OK " + (hls ? "HLS " : "") + latencyMs + "ms " + bytes + "B";
            }
            return "FAIL " + reason;
        }
    }

    private static final int MAX_PLAYLIST_BYTES = 768 * 1024;
    private static final int MAX_SEGMENT_BYTES = 256 * 1024;
    private static final long BUDGET_MS = 40 * 1000L;
    /**
     * The measured payload rate must exceed the advertised bitrate by this
     * factor before a stream counts as too slow. See the throughput comment in
     * {@link #check(String)}.
     */
    private static final double SLOW_HEADROOM = 1.25;
    /**
     * Above this margin one 256 KB sample settles the matter; below it the
     * stream has to prove itself by downloading whole segments, see
     * {@link #loadRatio}. Of 125 measured channels about 5 fall below 2; the
     * ones between 2 and 3 all proved healthy, so testing them was wasted.
     */
    private static final double SURE_HEADROOM = 2.0;
    /** Loading may take at most this share of the playing time. */
    private static final double MAX_LOAD = 0.9;
    /** The same for a stream that has recently been caught stuttering. */
    private static final double MAX_LOAD_STRICT = 0.6;
    private static final int MAX_FULL_SEGMENT_BYTES = 12 * 1024 * 1024;
    /**
     * Below this content bitrate a segment is a still frame with silence, not
     * television: "no subscription"/"geoblock" cards measure ~60 kbit/s while
     * the cheapest real channels (radio with a logo) start at ~500 kbit/s.
     */
    private static final int STATIC_KBPS = 150;

    private final int connectMs;
    private final int readMs;

    public StreamChecker(int connectMs, int readMs) {
        this.connectMs = Math.max(2000, connectMs);
        this.readMs = Math.max(2000, readMs);
    }

    public Result check(String url) {
        return check(url, false);
    }

    /**
     * @param strict the stream was recently caught stuttering: always run the
     *               whole-segment test and demand a wider margin, so a channel
     *               that chokes every evening does not come back on one lucky
     *               sample
     */
    public Result check(String url, boolean strict) {
        Result r = new Result();
        long started = System.currentTimeMillis();
        r.finalUrl = url;
        if (!Urls.isHttp(url)) {
            r.reason = "bad-url";
            return r;
        }
        String host = Text.hostOf(url).toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            r.reason = "bad-host";
            return r;
        }
        if (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1")
                || host.equals("[::1]") || host.equals("0.0.0.0")) {
            r.reason = "local-url";
            return r;
        }
        String dns = Net.checkDns(host, connectMs);
        if (!dns.isEmpty()) {
            r.reason = "dns";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }

        Body body = fetchBytes(url, 192 * 1024, 256 * 1024);
        r.status = body.meta.status;
        r.contentType = body.meta.contentType;
        r.finalUrl = Text.isBlank(body.meta.finalUrl) ? url : body.meta.finalUrl;
        if (!body.meta.error.isEmpty()) {
            r.reason = body.meta.error;
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        if (r.status < 200 || r.status >= 300) {
            r.reason = "http-" + r.status;
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        if (body.bytes.length == 0) {
            r.reason = "empty-response";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        r.bytes = body.bytes.length;
        // A provider that has no right to show the channel often redirects to
        // a "blocked" card: a valid 1080p HLS still with a QR-code picture.
        // It passes every byte/bitrate check, so the redirect target itself is
        // the only reliable signal.
        if (Urls.isPlaceholder(r.finalUrl)) {
            r.ok = false;
            r.hardFail = true;
            r.reason = "placeholder-redirect";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        String text = playlistText(body.bytes);
        String ct = Net.normalizeContentType(r.contentType);
        boolean hls = Urls.looksHls(url, ct) || text.contains("#EXTM3U")
                || text.contains("#EXT-X-");
        r.hls = hls;

        if (!hls) {
            if (ct.contains("text/html") && looksHtml(text)) {
                r.reason = "html-page";
            } else if (body.bytes.length < 188) {
                r.reason = "too-little-data";
            } else {
                r.ok = true;
            }
            r.latencyMs = System.currentTimeMillis() - started;
            return finish(r, started);
        }

        // HLS: master -> media -> segment
        String playlistText = text;
        String playlistUrl = r.finalUrl;
        if (looksHtml(playlistText)) {
            r.reason = "html-page";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        if (!Hls.isPlaylist(playlistText)) {
            r.reason = "not-a-playlist";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        int depth = 0;
        while (Hls.isMaster(playlistText) && depth < 2) {
            if (expired(started)) {
                r.reason = "timeout";
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
            // Remember the best advertised resolution before descending into
            // one variant: this is what the HD preference ranks streams by.
            int masterHeight = Hls.maxHeight(playlistText);
            if (masterHeight > r.height) {
                r.height = masterHeight;
            }
            Hls.Variant vinfo = Hls.firstVariantInfo(playlistText, playlistUrl);
            if (vinfo == null) {
                r.reason = "no-variant";
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
            if (vinfo.bandwidth > 0) {
                r.bitrate = vinfo.bandwidth;
            }
            Body v = fetchBytes(vinfo.url, MAX_PLAYLIST_BYTES, MAX_PLAYLIST_BYTES);
            if (!v.meta.error.isEmpty() || v.meta.status < 200 || v.meta.status >= 300) {
                r.reason = "variant-" + (v.meta.error.isEmpty() ? v.meta.status : v.meta.error);
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
            String vText = playlistText(v.bytes);
            if (!Hls.isPlaylist(vText)) {
                r.reason = "variant-not-playlist";
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
            playlistText = vText;
            playlistUrl = Text.isBlank(v.meta.finalUrl) ? vinfo.url : v.meta.finalUrl;
            depth++;
        }
        if (expired(started)) {
            r.reason = "timeout";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        Hls.MediaInfo media = Hls.mediaInfo(playlistText, playlistUrl);
        String segment = media.url;
        if (segment == null) {
            r.reason = Hls.hasEndList(playlistText) ? "empty-playlist" : "no-segments";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        // A provider that refuses to stream (geo-blocked, "no subscription")
        // often answers with one long still frame followed by #EXT-X-ENDLIST.
        // A real live window or a 24/7 loop is never under a minute long.
        if (Hls.hasEndList(playlistText) && media.totalDurationSec > 0
                && media.totalDurationSec < 60) {
            r.ok = false;
            r.reason = "placeholder-playlist:" + (int) media.totalDurationSec + "s";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        // The playlist must be internally consistent: its oldest listed segment
        // has to exist. A server that keeps only the last couple of segments but
        // still lists older ones makes every player stumble (the Bridge server
        // returned 404 for the first entry immediately).
        String oldest = Hls.oldestSegment(playlistText, playlistUrl);
        if (oldest != null) {
            Body o = fetchBytes(oldest, 2048, 8192);
            if (o.meta.status == 404 || o.meta.status == 410) {
                r.ok = false;
                r.reason = "stale-window";
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
        }
        Body seg = fetchBytes(segment, MAX_SEGMENT_BYTES, MAX_SEGMENT_BYTES);
        if (!seg.meta.error.isEmpty()) {
            r.reason = "segment-" + seg.meta.error;
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        if (seg.meta.status < 200 || seg.meta.status >= 300) {
            r.reason = "segment-http-" + seg.meta.status;
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        if (seg.bytes.length < 188) {
            r.reason = "segment-empty";
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        // Real content bitrate: a fully downloaded segment weighs the actual
        // payload, independent of the advertised BANDWIDTH. A frozen card
        // with silent audio is ~60 kbit/s even when the manifest promises
        // 800 kbit/s.
        if (seg.bytes.length < MAX_SEGMENT_BYTES) {
            if (media.durationSec > 0) {
                r.contentKbps = (int) Math.round(seg.bytes.length * 8.0 / 1000.0
                        / media.durationSec);
            }
            if (looksStatic(seg.bytes.length, media.durationSec)) {
                r.ok = false;
                r.reason = "static:" + r.contentKbps + "kbps";
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
        }
        // Real throughput of the segment: a stream that needs almost all of the
        // measured bandwidth will stutter even though every request succeeds.
        // Only the time spent reading the body counts: on a fast CDN a 256 KB
        // sample is fetched in less time than the connection takes to open, so
        // the whole-request time made every high-bitrate stream look "slow"
        // (that is how «Мир» and other federal HD feeds disappeared while
        // playing perfectly). The headroom is 25 %, not 100 %: a player keeps
        // several segments buffered, and demanding twice the bitrate rejected
        // streams that are perfectly watchable.
        r.throughputBps = throughputBps(seg.bytes.length, seg.meta.latencyMs, seg.meta.headerMs);
        long need = r.bitrate > 0 ? r.bitrate : 2_000_000L;
        // One sample is a coin toss for a server near its limit: «Bridge»
        // passed with 2.2 against 1.7 Mbit/s and then froze for ten seconds
        // out of forty, while a healthy CDN could fail on one hiccup. Close
        // calls are decided by what the viewer sees: do whole segments load
        // faster than they play?
        double load = strict || r.throughputBps < need * SURE_HEADROOM
                ? loadRatio(playlistText, playlistUrl) : 0;
        if (load > 0) {
            if (stutters(load, strict)) {
                r.ok = false;
                r.slow = true;
                r.reason = "slow:load " + (int) Math.round(load * 100) + "%";
                r.latencyMs = System.currentTimeMillis() - started;
                return r;
            }
        } else if (r.throughputBps < need * SLOW_HEADROOM) {
            r.ok = false;
            r.slow = true;
            r.reason = "slow:" + (r.throughputBps / 1000) + "<" + (need / 1000);
            r.latencyMs = System.currentTimeMillis() - started;
            return r;
        }
        r.ok = true;
        r.bytes = seg.bytes.length;
        r.latencyMs = System.currentTimeMillis() - started;
        return finish(r, started);
    }

    /** @return true when loading takes too large a share of the playing time */
    static boolean stutters(double load, boolean strict) {
        return load > (strict ? MAX_LOAD_STRICT : MAX_LOAD);
    }

    /**
     * Downloads the newest segments completely, one after another like a
     * player does, and returns loading time divided by playing time. Above 1
     * the picture is bound to freeze. Stops as soon as the segments have taken
     * longer than they play.
     *
     * @return the ratio, or 0 when nothing could be measured
     */
    private double loadRatio(String playlistText, String playlistUrl) {
        double media = 0;
        long spent = 0;
        for (Hls.MediaInfo s : Hls.newestSegments(playlistText, playlistUrl, 12, 3)) {
            long from = System.currentTimeMillis();
            // half as long again as it plays is a clear failure: stop reading
            long until = from + (long) (s.durationSec * 1500);
            Body b = fetchBytes(s.url, MAX_FULL_SEGMENT_BYTES, MAX_FULL_SEGMENT_BYTES, until);
            long took = System.currentTimeMillis() - from;
            if (b.meta.status == 404 || b.meta.status == 410) {
                continue;                   // slid out of the live window
            }
            spent += took;
            media += s.durationSec;
            if (spent > media * 1300) {
                break;
            }
        }
        return media > 0 ? spent / 1000.0 / media : 0;
    }

    /**
     * Final step for results that reached a healthy payload: for HTTPS URLs
     * verify that the system trust store (the one the device player uses)
     * accepts the certificate. Our own bundle is broader, so a stream can pass
     * our check yet be unplayable; such a stream is an immediate failure.
     */
    private static Result finish(Result r, long started) {
        if (r.ok && (r.finalUrl.startsWith("https://") || r.finalUrl.startsWith("HTTPS"))) {
            String probe = systemTlsProbe(r.finalUrl);
            if (!probe.isEmpty()) {
                r.ok = false;
                r.hardFail = true;
                r.reason = "system-tls";
            }
        }
        r.latencyMs = System.currentTimeMillis() - started;
        return r;
    }

    /** @return "" when the system trust store accepts the URL, else a reason */
    private static String systemTlsProbe(String url) {
        String host = Text.hostOf(url).toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            return "";
        }
        Boolean cached;
        synchronized (PROBE_CACHE) {
            long[] hit = PROBE_CACHE.get(host);
            cached = hit != null && System.currentTimeMillis() - hit[0] < PROBE_TTL_MS
                    ? (hit[1] == 1) : null;
        }
        if (cached != null) {
            return cached ? "" : "cached";
        }
        boolean accepted = false;
        try {
            // System trust store, NOT the bundled Mozilla CA list: this mirrors
            // what the device player sees.
            javax.net.ssl.HttpsURLConnection c = (javax.net.ssl.HttpsURLConnection)
                    new java.net.URL(url).openConnection();
            c.setSSLSocketFactory(systemFactory());
            c.setConnectTimeout(Math.max(4000, connectTimeoutMs()));
            c.setReadTimeout(4000);
            c.setRequestMethod("GET");
            c.connect();
            java.io.InputStream in = c.getInputStream();
            in.read();
            in.close();
            accepted = true;
        } catch (javax.net.ssl.SSLException e) {
            accepted = false;
        } catch (Exception e) {
            // plain network problems are not a TLS verdict; stay optimistic
            accepted = true;
        }
        synchronized (PROBE_CACHE) {
            PROBE_CACHE.put(host, new long[]{System.currentTimeMillis(), accepted ? 1 : 0});
            if (PROBE_CACHE.size() > 512) {
                PROBE_CACHE.clear();
            }
        }
        return accepted ? "" : "system-tls";
    }

    private static volatile javax.net.ssl.SSLSocketFactory systemFactory;

    /**
     * Socket factory over the system trust store, built once: loading the
     * store and creating an SSLContext for every probed host was repeated work.
     */
    private static javax.net.ssl.SSLSocketFactory systemFactory() throws Exception {
        javax.net.ssl.SSLSocketFactory f = systemFactory;
        if (f == null) {
            javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory
                    .getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((java.security.KeyStore) null);
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            f = ctx.getSocketFactory();
            systemFactory = f;
        }
        return f;
    }

    private static volatile int probeTimeoutMs = 8000;

    /** Connect timeout for the TLS probe, set by the engine per batch. */
    public static void setProbeTimeout(int ms) {
        probeTimeoutMs = Math.max(4000, ms);
    }

    private static int connectTimeoutMs() {
        return probeTimeoutMs;
    }

    private static final java.util.Map<String, long[]> PROBE_CACHE =
            new java.util.HashMap<String, long[]>();
    private static final long PROBE_TTL_MS = 60 * 60 * 1000L;

    private static boolean expired(long started) {
        return System.currentTimeMillis() - started > BUDGET_MS;
    }

    /**
     * @return true when a fully downloaded segment carries a still frame with
     *         silence instead of television (bitrate below {@link #STATIC_KBPS})
     */
    static boolean looksStatic(int bytes, double durationSec) {
        if (bytes <= 0 || durationSec <= 0) {
            return false;
        }
        return (bytes * 8.0 / 1000.0 / durationSec) < STATIC_KBPS;
    }

    /**
     * Payload rate of a segment in bits per second, measured over the body
     * transfer only: the name lookup, connect and header wait are subtracted
     * from the total request time. A 256 KB sample arrives in ~150 ms on a
     * 13 Mbit/s link while the connection setup alone can take 100-200 ms, so
     * counting them made fast streams look slow.
     *
     * @param bytes     payload size
     * @param latencyMs whole request time
     * @param headerMs  time until the response headers (0 when unknown)
     */
    static long throughputBps(int bytes, long latencyMs, long headerMs) {
        long setup = Math.max(0L, headerMs);
        long transfer = Math.max(1L, latencyMs - setup);
        return bytes * 8000L / transfer;
    }

    /**
     * Decodes a playlist body. Some CDNs (stream.mcquack.net, for one) return
     * a gzip stream while ignoring "Accept-Encoding: identity" and without
     * sending Content-Encoding, so neither HttpURLConnection nor the caller
     * decompresses it; without the magic-byte check the playlist looks like
     * arbitrary bytes and the mirror is rejected as "variant-not-playlist".
     */
    static String playlistText(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        byte[] data = bytes;
        if (bytes.length > 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
            GZIPInputStream in = null;
            try {
                in = new GZIPInputStream(new ByteArrayInputStream(bytes));
                ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length * 4);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() >= MAX_PLAYLIST_BYTES) {
                        break;
                    }
                }
                data = out.toByteArray();
            } catch (Throwable ignored) {
                // not actually gzip: fall through with the raw bytes
                data = bytes;
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        return new String(data, java.nio.charset.Charset.forName("UTF-8"));
    }

    private static boolean looksHtml(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        return t.startsWith("<!doctype") || t.startsWith("<html") || t.startsWith("<?xml")
                && !t.contains("<tv");
    }

    private static final class Body {
        Net.Response meta = new Net.Response();
        byte[] bytes = new byte[0];
    }

    private Body fetchBytes(String url, int maxBytes, int hardCap) {
        return fetchBytes(url, maxBytes, hardCap, Long.MAX_VALUE);
    }

    private Body fetchBytes(String url, final int maxBytes, int hardCap, final long until) {
        final Body b = new Body();
        final ByteArrayOutputStream bos = new ByteArrayOutputStream(16 * 1024);
        b.meta = Net.fetch(url, Net.headers(
                "Range", "bytes=0-" + (maxBytes - 1),
                "Accept", "application/vnd.apple.mpegurl, application/x-mpegurl, "
                        + "application/x-mpegURL, video/*, audio/*, */*"),
                connectMs, readMs, hardCap, new Net.BodySink() {
                    @Override
                    public void read(InputStream in, Net.Response meta) throws IOException {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                            if (bos.size() >= maxBytes
                                    || System.currentTimeMillis() > until) {
                                break;
                            }
                        }
                    }
                });
        b.bytes = bos.toByteArray();
        return b;
    }
}
