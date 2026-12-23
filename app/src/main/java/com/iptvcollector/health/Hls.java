package com.iptvcollector.health;

import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Minimal HLS playlist analysis used by the health checker. Pure Java. */
public final class Hls {

    public static final class Variant {
        public String url;
        public long bandwidth;
        public String resolution = "";
    }

    private Hls() {
    }

    public static boolean isPlaylist(String text) {
        return text != null && text.contains("#EXTM3U");
    }

    public static boolean isMaster(String text) {
        return text != null && text.contains("#EXT-X-STREAM-INF");
    }

    public static boolean hasEndList(String text) {
        return text != null && text.contains("#EXT-X-ENDLIST");
    }

    /** All variant streams resolved against the master playlist URL. */
    public static List<Variant> variants(String text, String baseUrl) {
        List<Variant> out = new ArrayList<Variant>();
        if (text == null) {
            return out;
        }
        String[] lines = text.split("\n");
        Variant pending = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pending = new Variant();
                pending.bandwidth = parseBandwidth(line);
                pending.resolution = attrValue(line, "RESOLUTION");
            } else if (!line.startsWith("#") && pending != null) {
                String url = Urls.resolve(baseUrl, line);
                if (url != null && Urls.isHttp(url)) {
                    pending.url = url;
                    out.add(pending);
                }
                pending = null;
            }
        }
        return out;
    }

    /** Lowest-bandwidth variant info: cheapest validation and most available. */
    public static Variant firstVariantInfo(String text, String baseUrl) {
        List<Variant> list = variants(text, baseUrl);
        Variant best = null;
        for (Variant v : list) {
            if (v.url == null) {
                continue;
            }
            if (best == null || (v.bandwidth > 0 && best.bandwidth > 0 && v.bandwidth < best.bandwidth)) {
                best = v;
            }
        }
        return best;
    }

    /** Lowest-bandwidth variant URL. */
    public static String firstVariant(String text, String baseUrl) {
        Variant v = firstVariantInfo(text, baseUrl);
        return v == null ? null : v.url;
    }

    /** Minimal information about a media playlist and its chosen segment. */
    public static final class MediaInfo {
        public String url;
        public double durationSec;
        public int count;
        public double totalDurationSec;
    }

    /**
     * Parses a media playlist and picks the middle segment (works for both a
     * sliding live window and a short VOD list). Also reports the playlist's
     * total duration, which identifies single-still-frame placeholders: a
     * provider that answers "geoblocked"/"no subscription" often serves one
     * long segment followed by #EXT-X-ENDLIST.
     */
    public static MediaInfo mediaInfo(String text, String baseUrl) {
        MediaInfo mi = new MediaInfo();
        if (text == null) {
            return mi;
        }
        List<String> segs = new ArrayList<String>();
        List<Double> durations = new ArrayList<Double>();
        double pending = -1;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF:")) {
                int comma = line.indexOf(',');
                String d = comma > 8 ? line.substring(8, comma) : "";
                try {
                    pending = Double.parseDouble(d);
                } catch (Exception e) {
                    pending = -1;
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                String url = Urls.resolve(baseUrl, line);
                if (url != null && Urls.isHttp(url)) {
                    segs.add(url);
                    durations.add(Double.valueOf(pending > 0 ? pending : 0));
                    if (pending > 0) {
                        mi.totalDurationSec += pending;
                    }
                }
                pending = -1;
            }
        }
        mi.count = segs.size();
        if (segs.isEmpty()) {
            return mi;
        }
        int idx = segs.size() == 1 ? 0 : segs.size() / 2;
        mi.url = segs.get(idx);
        mi.durationSec = durations.get(idx).doubleValue();
        return mi;
    }

    /**
     * The newest segments of a media playlist, in playing order: enough of
     * them to cover {@code minSec} seconds, at most {@code max}. Entries
     * without a duration are skipped.
     */
    public static List<MediaInfo> newestSegments(String text, String baseUrl, double minSec,
                                                 int max) {
        List<MediaInfo> all = new ArrayList<MediaInfo>();
        if (text == null) {
            return all;
        }
        double pending = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF:")) {
                String d = line.substring(8);
                int comma = d.indexOf(',');
                try {
                    pending = Double.parseDouble((comma >= 0 ? d.substring(0, comma) : d).trim());
                } catch (Exception e) {
                    pending = 0;
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                String url = Urls.resolve(baseUrl, line);
                if (pending > 0 && url != null && Urls.isHttp(url)) {
                    MediaInfo mi = new MediaInfo();
                    mi.url = url;
                    mi.durationSec = pending;
                    all.add(mi);
                }
                pending = 0;
            }
        }
        int from = all.size();
        double sum = 0;
        while (from > 0 && all.size() - from < max && sum < minSec) {
            from--;
            sum += all.get(from).durationSec;
        }
        return new ArrayList<MediaInfo>(all.subList(from, all.size()));
    }

    /**
     * Oldest segment listed by a media playlist. A well-formed live window
     * must still serve it; when it 404s the playlist advertises expired
     * segments and players die with 404 / BehindLiveWindowException.
     */
    public static String oldestSegment(String text, String baseUrl) {
        if (text == null) {
            return null;
        }
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String url = Urls.resolve(baseUrl, line);
            if (url != null && Urls.isHttp(url)) {
                return url;
            }
        }
        return null;
    }

    /**
     * Picks a media segment from the middle of the playlist: works for both VOD
     * and sliding-window live playlists where the first segment may have expired.
     */
    public static String firstSegment(String text, String baseUrl) {
        if (text == null) {
            return null;
        }
        List<String> segs = new ArrayList<String>();
        String[] lines = text.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String url = Urls.resolve(baseUrl, line);
            if (url != null && Urls.isHttp(url)) {
                segs.add(url);
            }
        }
        if (segs.isEmpty()) {
            return null;
        }
        if (segs.size() == 1) {
            return segs.get(0);
        }
        return segs.get(segs.size() / 2);
    }

    /**
     * Highest vertical resolution advertised by a master playlist.
     * Returns 0 for media playlists (they carry no RESOLUTION attribute).
     */
    public static int maxHeight(String text) {
        if (text == null) {
            return 0;
        }
        int best = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (!line.startsWith("#EXT-X-STREAM-INF")) {
                continue;
            }
            int h = com.iptvcollector.util.Quality.fromResolution(attrValue(line, "RESOLUTION"));
            if (h > best) {
                best = h;
            }
        }
        return best;
    }

    /** Returns #EXT-X-KEY URI if segments are encrypted (still a valid HLS stream). */
    public static String keyUri(String text, String baseUrl) {
        if (text == null) {
            return null;
        }
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-KEY")) {
                String uri = attrValue(line, "URI");
                if (!Text.isBlank(uri)) {
                    return Urls.resolve(baseUrl, uri);
                }
            }
        }
        return null;
    }

    static long parseBandwidth(String line) {
        String v = attrValue(line, "BANDWIDTH");
        if (Text.isBlank(v)) {
            v = attrValue(line, "AVERAGE-BANDWIDTH");
        }
        try {
            return Long.parseLong(v.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Reads KEY=VALUE from a tag, supporting quoted values and trailing commas. */
    static String attrValue(String line, String key) {
        if (line == null) {
            return "";
        }
        String k = key.toUpperCase(Locale.ROOT) + "=";
        int idx = line.toUpperCase(Locale.ROOT).indexOf(k);
        if (idx < 0) {
            return "";
        }
        int start = idx + k.length();
        if (start >= line.length()) {
            return "";
        }
        if (line.charAt(start) == '"') {
            int end = line.indexOf('"', start + 1);
            return end < 0 ? line.substring(start + 1) : line.substring(start + 1, end);
        }
        int end = start;
        while (end < line.length() && line.charAt(end) != ',') {
            end++;
        }
        return line.substring(start, end).trim();
    }
}
