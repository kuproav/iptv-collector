package com.iptvcollector.util;

/**
 * URL validation and normalization. Only HTTP(S) is accepted: local files,
 * javascript:, data: and custom schemes in untrusted playlists are rejected.
 */
public final class Urls {

    public static final int MAX_URL_LENGTH = 2048;

    private Urls() {
    }

    public static boolean isHttp(String url) {
        if (Text.isBlank(url) || url.length() > MAX_URL_LENGTH) {
            return false;
        }
        String s = url.trim();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == '"' || c == '<' || c == '>') {
                return false;
            }
        }
        String lower = s.toLowerCase(java.util.Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false;
        }
        String host = Text.hostOf(s);
        return host != null && !host.isEmpty() && !host.startsWith(".");
    }

    /** Canonical key used for stream de-duplication (path stays case sensitive). */
    public static String key(String url) {
        if (url == null) {
            return "";
        }
        String s = url.trim();
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        int schemeEnd = s.indexOf("://");
        if (schemeEnd > 0) {
            String scheme = s.substring(0, schemeEnd).toLowerCase(java.util.Locale.ROOT);
            String rest = s.substring(schemeEnd + 3);
            int slash = rest.indexOf('/');
            String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
            String path = slash >= 0 ? rest.substring(slash) : "/";
            s = scheme + "://" + hostPort.toLowerCase(java.util.Locale.ROOT) + path;
        }
        return s;
    }

    /**
     * Key used to store a stream as a mirror rather than a new row.
     *
     * <p>Rutube and VK put a fresh signed token into every playlist fetch:
     * {@code .../index.m3u8?s=...&e=...} for Rutube and
     * {@code .../hls/<id>.m3u8/sig/.../expires/...} for VK. Hashing the whole
     * URL made the collector insert the same channel again on every refresh
     * (1 460 Rutube rows for 51 real paths). The stable part is the path
     * without the query for Rutube and the path up to ".m3u8" for VK; the
     * caller updates the URL in place so the freshest token is kept.</p>
     */
    public static String streamKey(String url) {
        String k = key(url);
        if (Text.isBlank(k)) {
            return "";
        }
        if (isRutube(k)) {
            int q = k.indexOf('?');
            return q >= 0 ? k.substring(0, q) : k;
        }
        if (isVk(k)) {
            int q = k.indexOf('?');
            String path = q >= 0 ? k.substring(0, q) : k;
            int at = path.toLowerCase(java.util.Locale.ROOT).indexOf(".m3u8");
            if (at >= 0) {
                return path.substring(0, at + 5);
            }
            return path;
        }
        return k;
    }

    public static boolean looksHls(String url, String contentType) {
        String u = url == null ? "" : url.toLowerCase(java.util.Locale.ROOT);
        if (u.contains(".m3u8")) {
            return true;
        }
        String ct = contentType == null ? "" : contentType.toLowerCase(java.util.Locale.ROOT);
        return ct.contains("mpegurl") || ct.contains("vnd.apple.mpegurl");
    }

    /**
     * True for a stream served by Rutube: its own edge hosts (bl.rutube.ru),
     * the rtbcdn.ru balancer or a resolved rtb.drmplay id. These mirrors are
     * 720p+ CDN streams with stable segment windows, so the playlist gives
     * them the earliest free slots.
     */
    public static boolean isRutube(String url) {
        if (Text.isBlank(url)) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.contains("rutube") || u.contains("rtbcdn");
    }

    /**
     * True for a stream served by VK Видео: its own CDN (okcdn.ru) or the
     * legacy vkuser.net hosts that the player endpoint still returns.
     */
    public static boolean isVk(String url) {
        if (Text.isBlank(url)) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.contains("okcdn.ru") || u.contains("vkuser.net")
                || u.contains("vk.com/video");
    }

    /**
     * True for a URL that is a provider's "this channel is blocked / not
     * available" card rather than a stream. Cinerama, for example, redirects
     * every unavailable channel to {@code /blocked/index.m3u8}, which is a
     * perfectly valid 1080p HLS still with a QR-code picture — the old static
     * check could not see it because the card is encoded at ~1.7 Mbps.
     */
    public static boolean isPlaceholder(String url) {
        if (Text.isBlank(url)) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return u.contains("/blocked/") || u.endsWith("/blocked")
                || u.contains("/geoblock/") || u.contains("/geo-blocked/")
                || u.contains("/geoblocked/")
                || u.contains("/noaccess/") || u.contains("/no-access/")
                || u.contains("/access-denied/")
                // limehd: "/streaming/lock/banner_423/index.m3u8", a silent
                // "not available in this player" card. It rolls like a live
                // window at ~300 kbit/s, more than some real channels, so
                // neither the bitrate nor the ENDLIST rule can see it.
                || u.contains("/lock/") || u.contains("/banner_");
    }

    /**
     * True for a URL that is a time-shifted copy of a channel rather than its
     * live feed: "russia1_plus1", "russia_k_dubl2", "...req_offset_...".
     *
     * <p>The match needs a separator before the marker and a number after it,
     * so ordinary names such as "plustv", "15plusmg" or "plus/index" do not
     * count.</p>
     */
    public static boolean isTimeShift(String url) {
        if (Text.isBlank(url)) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.ROOT);
        if (u.contains("req_offset_")) {
            return true;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[/_.-](?:plus|dubl)\\d{1,2}(?:[/_.-]|$)")
                .matcher(u);
        return m.find();
    }

    /**
     * Official, open CDN mirrors (Rutube, VK, NTV) that are worth placing in
     * the first playlist slots: they are 720p+ and keep a correct HLS window.
     */
    public static boolean isQualityStream(String url) {
        if (Text.isBlank(url)) {
            return false;
        }
        String u = url.toLowerCase(java.util.Locale.ROOT);
        return isRutube(u) || isVk(u) || u.contains("cdn.ntv.ru");
    }

    /** Resolves a possibly relative URI against an absolute base (RFC 3986 style). */
    public static String resolve(String base, String ref) {
        if (ref == null) {
            return base;
        }
        String r = ref.trim();
        if (r.isEmpty()) {
            return base;
        }
        String lower = r.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return r;
        }
        if (base == null) {
            return null;
        }
        try {
            java.net.URI b = new java.net.URI(base.trim());
            java.net.URI resolved = b.resolve(r);
            return resolved.toString();
        } catch (Exception e) {
            // fall back to manual joining for URLs java.net.URI rejects
            int schemeEnd = base.indexOf("://");
            if (schemeEnd < 0) {
                return null;
            }
            int pathStart = base.indexOf('/', schemeEnd + 3);
            String origin = pathStart < 0 ? base : base.substring(0, pathStart);
            if (r.startsWith("//")) {
                return base.substring(0, schemeEnd) + ":" + r;
            }
            if (r.startsWith("/")) {
                return origin + r;
            }
            String path = pathStart < 0 ? "/" : base.substring(pathStart);
            int cut = path.lastIndexOf('/');
            if (cut < 0) {
                cut = 0;
            }
            return origin + path.substring(0, cut + 1) + r;
        }
    }

    /** True when both URLs share scheme+host+port. */
    public static boolean sameOrigin(String a, String b) {
        try {
            java.net.URI ua = new java.net.URI(a);
            java.net.URI ub = new java.net.URI(b);
            return eq(ua.getScheme(), ub.getScheme()) && eq(ua.getHost(), ub.getHost())
                    && effectivePort(ua) == effectivePort(ub);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    private static int effectivePort(java.net.URI u) {
        if (u.getPort() > 0) {
            return u.getPort();
        }
        return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }
}
