package com.iptvcollector.m3u;

import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Robust streaming M3U / M3U8 parser.
 *
 * <p>Handles BOM, UTF-8 and windows-1251 fallback, CRLF/LF/CR line endings,
 * malformed entries, quoted attributes containing commas, EXTGRP and arbitrary
 * extra attributes. Never buffers the whole playlist: each entry is delivered to
 * the listener as soon as it is complete.</p>
 */
public final class M3uParser {

    public interface Listener {
        void onEntry(M3uEntry entry);
    }

    public static final class ParseResult {
        public int entries;
        public int skipped;
        public boolean looksLikeHls;
        public boolean looksLikeHtml;
        public boolean truncated;
        public String urlTvg = "";
        public String charset = "UTF-8";

        public String summary() {
            return "entries=" + entries + " skipped=" + skipped
                    + (looksLikeHls ? " hls" : "") + (looksLikeHtml ? " html" : "");
        }
    }

    private static final int MAX_LINE = 16 * 1024;
    private static final int MAX_ENTRIES = 60000;

    public ParseResult parse(Reader reader, Listener listener) throws IOException {
        ParseResult r = new ParseResult();
        String pendingMeta = null;
        int pendingLine = 0;
        String extGrp = "";
        boolean headerSeen = false;
        char[] buf = new char[MAX_LINE];
        int lineNo = 0;

        while (true) {
            int len = readLine(reader, buf, r);
            if (len < 0) {
                break;
            }
            lineNo++;
            String line = new String(buf, 0, len).trim();
            if (lineNo == 1 && !line.isEmpty()) {
                line = line.replace("\uFEFF", "").trim();
            }
            if (line.isEmpty()) {
                continue;
            }
            String upper = line.toUpperCase(Locale.ROOT);
            if (line.charAt(0) == '#') {
                if (upper.startsWith("#EXT-X-")) {
                    r.looksLikeHls = true;
                    continue;
                }
                if (!headerSeen && upper.startsWith("#EXTM3U")) {
                    headerSeen = true;
                    int idx = upper.indexOf("URL-TVG=");
                    if (idx > 0) {
                        String val = line.substring(idx + 8).trim();
                        if (val.startsWith("\"")) {
                            val = val.substring(1);
                        }
                        int end = val.indexOf('"');
                        if (end >= 0) {
                            val = val.substring(0, end);
                        }
                        r.urlTvg = val.trim();
                    }
                    continue;
                }
                if (upper.startsWith("#EXTINF:")) {
                    if (pendingMeta != null) {
                        // previous #EXTINF had no media line
                        r.skipped++;
                    }
                    pendingMeta = line.substring(8);
                    pendingLine = lineNo;
                    continue;
                }
                if (upper.startsWith("#EXTGRP:")) {
                    extGrp = line.substring(8).trim();
                    continue;
                }
                // #EXTM3U without colon, comments and player-specific tags are ignored
                if (upper.startsWith("#EXTM3U")) {
                    headerSeen = true;
                }
                continue;
            }
            // Media line
            if (line.charAt(0) == '<' && r.entries == 0) {
                r.looksLikeHtml = true;
                continue;
            }
            if (pendingMeta == null) {
                // Bare URL without EXTINF: keep it only if it looks like a stream and
                // has a plausible name extracted from the path.
                if (Urls.isHttp(line)) {
                    r.skipped++;
                }
                continue;
            }
            M3uEntry entry = new M3uEntry();
            entry.lineNumber = pendingLine;
            parseMeta(pendingMeta, entry);
            if (Text.isBlank(entry.group) && !Text.isBlank(extGrp)) {
                entry.group = extGrp;
            }
            entry.url = line;
            pendingMeta = null;
            // rutube://<id> is the built-in list's placeholder for a live
            // Rutube stream: the collector resolves it to a fresh HLS URL
            // before the entry is stored, so no expiring token ships in the APK.
            boolean playable = Urls.isHttp(entry.url)
                    || entry.url.startsWith("rutube://");
            if (!playable || Text.isBlank(entry.displayName())) {
                r.skipped++;
                continue;
            }
            if (!headerSeen && r.entries == 0) {
                // tolerate playlists missing the #EXTM3U header
                headerSeen = true;
            }
            r.entries++;
            if (listener != null && r.entries <= MAX_ENTRIES) {
                listener.onEntry(entry);
            }
        }
        if (r.entries > MAX_ENTRIES) {
            r.entries = MAX_ENTRIES;
            r.truncated = true;
        }
        if (pendingMeta != null) {
            // playlist ended after #EXTINF without a URL
            r.skipped++;
        }
        return r;
    }

    public ParseResult parse(InputStream in, Listener listener) throws IOException {
        CharsetDetector.Decoded decoded = CharsetDetector.detect(in);
        ParseResult r = new ParseResult();
        r.charset = decoded.charset.name();
        ParseResult inner = parse(decoded.reader, listener);
        inner.charset = r.charset;
        return inner;
    }

    /** Reads one line, truncating overly long lines instead of allocating unbounded memory. */
    private int readLine(Reader reader, char[] buf, ParseResult result) throws IOException {
        int n = 0;
        boolean truncated = false;
        int c = reader.read();
        if (c < 0) {
            return -1;
        }
        while (c >= 0 && c != '\n') {
            if (c != '\r') {
                if (n < buf.length) {
                    buf[n++] = (char) c;
                } else {
                    truncated = true;
                }
            }
            c = reader.read();
        }
        if (truncated) {
            result.truncated = true;
        }
        return n;
    }

    /**
     * Parses the body of an EXTINF line (everything after "#EXTINF:").
     * The display name starts at the first comma outside quotes and may itself
     * contain commas.
     */
    static void parseMeta(String meta, M3uEntry entry) {
        if (meta == null) {
            return;
        }
        int depth = 0;
        char quote = 0;
        int comma = -1;
        for (int i = 0; i < meta.length(); i++) {
            char c = meta.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == ',') {
                comma = i;
                break;
            }
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                if (depth > 0) {
                    depth--;
                }
            }
        }
        String attrsPart;
        if (comma >= 0) {
            attrsPart = meta.substring(0, comma).trim();
            entry.name = Text.trim(meta.substring(comma + 1));
        } else {
            attrsPart = meta.trim();
            entry.name = "";
        }
        // duration is the first token; attributes follow
        int sp = attrsPart.indexOf(' ');
        String attrs = sp < 0 ? "" : attrsPart.substring(sp + 1);
        Map<String, String> map = parseAttributes(attrs);
        entry.tvgId = Text.trim(map.get("tvg-id"));
        entry.tvgName = Text.trim(map.get("tvg-name"));
        entry.logo = Text.trim(map.get("tvg-logo"));
        entry.group = Text.trim(map.get("group-title"));
        for (Map.Entry<String, String> e : map.entrySet()) {
            String k = e.getKey();
            if (!"tvg-id".equals(k) && !"tvg-name".equals(k) && !"tvg-logo".equals(k)
                    && !"group-title".equals(k)) {
                entry.extra.put(k, e.getValue());
            }
        }
        if (entry.name.isEmpty()) {
            entry.name = entry.tvgName;
        }
    }

    /** Parses key="value" pairs; tolerant to single quotes and unquoted values. */
    static Map<String, String> parseAttributes(String attrs) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (attrs == null) {
            return map;
        }
        int i = 0;
        int n = attrs.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(attrs.charAt(i))) {
                i++;
            }
            int keyStart = i;
            while (i < n) {
                char c = attrs.charAt(i);
                if (c == '=' || Character.isWhitespace(c)) {
                    break;
                }
                i++;
            }
            if (i >= n) {
                break;
            }
            String key = attrs.substring(keyStart, i).toLowerCase(Locale.ROOT);
            while (i < n && Character.isWhitespace(attrs.charAt(i))) {
                i++;
            }
            if (i >= n || attrs.charAt(i) != '=') {
                // skip malformed token
                while (i < n && !Character.isWhitespace(attrs.charAt(i))) {
                    i++;
                }
                continue;
            }
            i++; // '='
            while (i < n && Character.isWhitespace(attrs.charAt(i))) {
                i++;
            }
            String value = "";
            if (i < n && (attrs.charAt(i) == '"' || attrs.charAt(i) == '\'')) {
                char q = attrs.charAt(i++);
                int start = i;
                while (i < n && attrs.charAt(i) != q) {
                    i++;
                }
                value = attrs.substring(start, Math.min(i, n));
                if (i < n) {
                    i++;
                }
            } else {
                int start = i;
                while (i < n && !Character.isWhitespace(attrs.charAt(i))) {
                    i++;
                }
                value = attrs.substring(start, i);
            }
            if (!key.isEmpty()) {
                map.put(key, value);
            }
        }
        return map;
    }

    /** Charset detection with BOM handling and windows-1251 fallback. */
    public static final class CharsetDetector {

        public static final class Decoded {
            public final Reader reader;
            public final Charset charset;

            Decoded(Reader reader, Charset charset) {
                this.reader = reader;
                this.charset = charset;
            }
        }

        public static Decoded detect(InputStream in) throws IOException {
            java.io.PushbackInputStream pin = new java.io.PushbackInputStream(in, 8192);
            byte[] sample = new byte[4096];
            int read = 0;
            while (read < sample.length) {
                int r = pin.read(sample, read, sample.length - read);
                if (r < 0) {
                    break;
                }
                read += r;
            }
            Charset charset = Charset.forName("UTF-8");
            int skip = 0;
            if (read >= 3 && (sample[0] & 0xFF) == 0xEF && (sample[1] & 0xFF) == 0xBB
                    && (sample[2] & 0xFF) == 0xBF) {
                charset = Charset.forName("UTF-8");
                skip = 3;
            } else if (read >= 2 && (sample[0] & 0xFF) == 0xFF && (sample[1] & 0xFF) == 0xFE) {
                charset = Charset.forName("UTF-16LE");
                skip = 2;
            } else if (read >= 2 && (sample[0] & 0xFF) == 0xFE && (sample[1] & 0xFF) == 0xFF) {
                charset = Charset.forName("UTF-16BE");
                skip = 2;
            } else if (!isValidUtf8(sample, 0, read) && read > 0) {
                charset = windows1251();
            }
            if (read > skip) {
                pin.unread(sample, skip, read - skip);
            } else if (read > 0) {
                // everything was BOM: push nothing
            }
            return new Decoded(new InputStreamReader(pin, charset), charset);
        }

        private static Charset windows1251() {
            try {
                return Charset.forName("windows-1251");
            } catch (Exception e) {
                return Charset.forName("ISO-8859-1");
            }
        }

        static boolean isValidUtf8(byte[] data, int off, int len) {
            int i = off;
            int end = off + len;
            while (i < end) {
                int b = data[i] & 0xFF;
                if (b < 0x80) {
                    i++;
                    continue;
                }
                int need;
                if ((b & 0xE0) == 0xC0) {
                    need = 1;
                    if (b < 0xC2) {
                        return false;
                    }
                } else if ((b & 0xF0) == 0xE0) {
                    need = 2;
                } else if ((b & 0xF8) == 0xF0) {
                    need = 3;
                    if (b > 0xF4) {
                        return false;
                    }
                } else {
                    return false;
                }
                i++;
                for (int k = 0; k < need; k++) {
                    if (i >= end) {
                        return true; // truncated multibyte at sample end: assume valid
                    }
                    if ((data[i] & 0xC0) != 0x80) {
                        return false;
                    }
                    i++;
                }
            }
            return true;
        }
    }
}
