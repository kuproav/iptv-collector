package com.iptvcollector.util;

/**
 * Logo URL policy.
 *
 * <p>iptv-org publishes most channel logos on i.imgur.com, which answers
 * HTTP 429 from this network, so an imgur link never renders on either box.
 * Every decision about a broken or missing logo funnels through here so the
 * playlist builder, the DB fix-up pass and the tests agree on one rule.</p>
 *
 * <p>Pure Java, unit-testable.</p>
 */
public final class Logos {

    private Logos() {
    }

    /** Hosts that are known to refuse us; such a logo is replaced locally. */
    public static boolean isBlocked(String url) {
        if (Text.isBlank(url)) {
            return false;
        }
        String host = Text.hostOf(url).toLowerCase(java.util.Locale.ROOT);
        return host.equals("i.imgur.com") || host.equals("imgur.com")
                || host.endsWith(".imgur.com");
    }

    /**
     * A URL worth downloading to the local cache: reachable over http(s),
     * not a known-blocked host, and a raster image by extension. SVG logos
     * render in browsers but the players on both boxes ignore them.
     */
    public static boolean cacheable(String url) {
        if (!Urls.isHttp(url) || isBlocked(url)) {
            return false;
        }
        String s = url.toLowerCase(java.util.Locale.ROOT);
        String path = s;
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        int h = path.indexOf('#');
        if (h >= 0) {
            path = path.substring(0, h);
        }
        if (path.endsWith(".svg") || path.endsWith(".svgz")) {
            return false;
        }
        return true;
    }

    /** Stable, URL-safe per-channel key used by /logo/ routes. */
    public static String keyFor(long channelId) {
        return "c" + Long.toString(channelId, 36);
    }

    /** Only "c" + base-36 digits is accepted; anything else is a probe. */
    public static boolean validKey(String key) {
        if (key == null || key.length() < 2 || key.length() > 12
                || key.charAt(0) != 'c') {
            return false;
        }
        for (int i = 1; i < key.length(); i++) {
            char ch = key.charAt(i);
            boolean digit = (ch >= '0' && ch <= '9')
                    || (ch >= 'a' && ch <= 'z');
            if (!digit) {
                return false;
            }
        }
        return true;
    }

    /**
     * Local logo URL for a channel. {@code name} goes into the query so the
     * server can draw a placeholder tile without touching the database.
     */
    public static String localUrl(String baseUrl, long channelId, String name) {
        StringBuilder sb = new StringBuilder(baseUrl.length() + 48);
        sb.append(baseUrl).append("/logo/").append(keyFor(channelId));
        if (!Text.isBlank(name)) {
            try {
                sb.append("?n=").append(java.net.URLEncoder.encode(
                        Text.oneLine(name, 40), "UTF-8"));
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    /**
     * First usable logo for {@code channelId} from the iptv-org logos.json
     * document, or "" when it has none. Only raster images of other hosts
     * are accepted — the imgur entry that most channels carry is exactly the
     * one that never loads.
     */
    public static String alternativeInJson(String logosJson, String channelId) {
        if (Text.isBlank(logosJson) || Text.isBlank(channelId)) {
            return "";
        }
        int at = 0;
        while (true) {
            int obj = logosJson.indexOf('{', at);
            if (obj < 0) {
                return "";
            }
            int end = logosJson.indexOf('}', obj);
            if (end < 0) {
                return "";
            }
            at = end + 1;
            String chunk = logosJson.substring(obj + 1, end);
            String ch = jsonStringField(chunk, "channel");
            if (!channelId.equals(ch)) {
                continue;
            }
            String format = jsonStringField(chunk, "format");
            if (!format.isEmpty() && !isRasterFormat(format)) {
                continue;
            }
            String url = jsonStringField(chunk, "url");
            if (cacheable(url)) {
                return url;
            }
        }
    }

    /**
     * Builds the whole channel → first working logo table from the iptv-org
     * logos.json document in one pass. Calling {@link #alternativeInJson} per
     * row re-scans the eight-megabyte document every time; the index is built
     * once per cycle and each lookup is O(1). The same acceptance rules
     * apply: not imgur, raster format, http(s).
     */
    public static java.util.Map<String, String> indexInJson(String logosJson) {
        java.util.Map<String, String> index =
                new java.util.HashMap<String, String>();
        if (Text.isBlank(logosJson)) {
            return index;
        }
        int at = 0;
        while (true) {
            int obj = logosJson.indexOf('{', at);
            if (obj < 0) {
                return index;
            }
            int end = logosJson.indexOf('}', obj);
            if (end < 0) {
                return index;
            }
            at = end + 1;
            String chunk = logosJson.substring(obj + 1, end);
            String ch = jsonStringField(chunk, "channel");
            if (ch.isEmpty() || index.containsKey(ch)) {
                continue;
            }
            String format = jsonStringField(chunk, "format");
            if (!format.isEmpty() && !isRasterFormat(format)) {
                continue;
            }
            String url = jsonStringField(chunk, "url");
            if (cacheable(url)) {
                index.put(ch, url);
            }
        }
    }

    private static boolean isRasterFormat(String format) {
        String f = format.toLowerCase(java.util.Locale.ROOT);
        return f.equals("png") || f.equals("jpg") || f.equals("jpeg")
                || f.equals("webp") || f.equals("gif");
    }

    /** Value of a simple string field ("name":"value") inside a JSON object. */
    static String jsonStringField(String object, String field) {
        String needle = "\"" + field + "\"";
        int at = object.indexOf(needle);
        if (at < 0) {
            return "";
        }
        int colon = object.indexOf(':', at + needle.length());
        if (colon < 0) {
            return "";
        }
        int quote = object.indexOf('"', colon + 1);
        if (quote < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(32);
        for (int i = quote + 1; i < object.length(); i++) {
            char c = object.charAt(i);
            if (c == '\\' && i + 1 < object.length()) {
                char n = object.charAt(i + 1);
                i++;
                if (n == 'n' || n == 't' || n == 'r') {
                    sb.append(' ');
                } else if (n == 'u' && i + 4 < object.length()) {
                    try {
                        sb.append((char) Integer.parseInt(
                                object.substring(i + 1, i + 5), 16));
                        i += 4;
                    } catch (NumberFormatException ignored) {
                    }
                } else {
                    sb.append(n);
                }
                continue;
            }
            if (c == '"') {
                break;
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
