package com.iptvcollector.util;

import java.util.Locale;
import java.util.regex.Pattern;

/** Text helpers used for channel identity, matching and safe M3U output. */
public final class Text {

    private Text() {
    }

    /*
     * Precompiled once: nameKey runs for every channel on every import and
     * migration, and Pattern compilation is very expensive on Android 6.
     */
    private static final Pattern QUALITY = Pattern.compile(
            "(?<![\\p{L}\\d])(fhd|uhd|hd|sd|hevc|h\\.?264|h\\.?265|4k|8k)(?![\\p{L}\\d])");
    private static final Pattern RESOLUTION = Pattern.compile("\\b\\d{3,4}[pi]\\b");
    private static final Pattern FPS = Pattern.compile("\\b\\d{2,3}\\s?fps\\b");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    public static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** Lower-cases and folds the Cyrillic ё so equal names compare equal. */
    public static String lower(String s) {
        if (s == null) {
            return "";
        }
        return s.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    /**
     * Normalizes a channel name for identity comparison.
     * Removes quality markers, bracketed suffixes, punctuation and extra spaces.
     * Deliberately conservative: only exact normalized equality is used for merging.
     */
    public static String nameKey(String raw) {
        if (raw == null) {
            return "";
        }
        String s = lower(raw);
        StringBuilder noBrackets = new StringBuilder(s.length());
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
                continue;
            }
            if (c == ')' || c == ']' || c == '}') {
                if (depth > 0) {
                    depth--;
                }
                continue;
            }
            if (depth == 0) {
                noBrackets.append(c);
            }
        }
        s = noBrackets.toString();
        // quality / codec markers commonly appended by playlist authors
        s = s.replace("full hd", " ").replace("ultra hd", " ").replace("high definition", " ");
        s = QUALITY.matcher(s).replaceAll(" ");
        s = RESOLUTION.matcher(s).replaceAll(" ");
        s = FPS.matcher(s).replaceAll(" ");
        s = s.replace("ё", "е");
        // punctuation to spaces, keep letters and digits of any script
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            } else {
                sb.append(' ');
            }
        }
        s = SPACES.matcher(sb.toString()).replaceAll(" ").trim();
        return s;
    }

    /**
     * A second, looser key for guide matching only. Guides write
     * "Телеканал Звезда" or "ТВ Центр" where the playlist writes "Звезда" or
     * "ТВ Центр"→"Центр"... both sides run the same function, so one leading
     * generic token ("телеканал", "канал", "тв", "tv") is dropped when what
     * remains is still at least three characters. Short remainders stay put:
     * stripping "ТВ-3" to "3" would collide with every numbered channel.
     */
    public static String nameKeyLoose(String raw) {
        String key = nameKey(raw);
        if (key.isEmpty()) {
            return "";
        }
        int space = key.indexOf(' ');
        if (space <= 0) {
            return key;
        }
        String first = key.substring(0, space);
        String rest = key.substring(space + 1);
        if (rest.length() < 3 || rest.indexOf(' ') < 0 && rest.length() < 4) {
            return key;
        }
        if (first.equals("телеканал") || first.equals("канал")
                || first.equals("тв") || first.equals("tv")) {
            return rest;
        }
        return key;
    }

    /**
     * Removes decorative source annotations from a channel name.
     *
     * <p>Some public playlists append circled or squared letters as provider
     * markers: "НТВ Ⓢ", "Муз-ТВ Ⓢ", "Ⓞ". They mean nothing to the viewer and
     * look like noise in the channel list, so imports and a one-time migration
     * drop them. Only enclosed alphanumerics are affected; the name itself is
     * never shortened otherwise.</p>
     *
     * @return the cleaned name, or the trimmed input when nothing is left
     */
    public static String stripMarkers(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (isEnclosedAlphanumeric(cp)) {
                sb.append(' ');
            } else {
                sb.appendCodePoint(cp);
            }
        }
        String out = SPACES.matcher(sb.toString()).replaceAll(" ").trim();
        return out.isEmpty() ? raw.trim() : out;
    }

    /** Circled/squared/negative letters used as playlist paper marks. */
    private static boolean isEnclosedAlphanumeric(int cp) {
        return (cp >= 0x24B6 && cp <= 0x24E9)   // Ⓐ … ⓩ
                || (cp >= 0x1F110 && cp <= 0x1F12F) // 🄐 … 🄯
                || (cp >= 0x1F130 && cp <= 0x1F149) // 🄰 … 🅉
                || (cp >= 0x1F150 && cp <= 0x1F169) // 🅐 … 🅩
                || (cp >= 0x1F170 && cp <= 0x1F189); // 🅰 … 🆉
    }

    /** Base tvg-id: strips the "@quality" suffix used by iptv-org. */
    public static String tvgIdBase(String tvgId) {
        if (tvgId == null) {
            return "";
        }
        String s = tvgId.trim();
        int at = s.indexOf('@');
        if (at > 0) {
            s = s.substring(0, at);
        }
        return s.trim();
    }

    /**
     * ISO country suffix of a tvg-id base ("NTV.tr" → "tr"), or "" when the
     * id has no two-letter suffix. iptv-org encodes the country this way, so
     * the suffix is the most reliable country signal in a public playlist.
     */
    public static String tvgCountry(String tvgId) {
        String base = lower(tvgIdBase(tvgId));
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) {
            return "";
        }
        String cc = base.substring(dot + 1);
        return cc.length() == 2 ? cc : "";
    }

    public static boolean isUsableTvgId(String tvgId) {
        if (isBlank(tvgId)) {
            return false;
        }
        String s = lower(tvgId).replace("@", "").trim();
        return !(s.isEmpty() || s.equals("none") || s.equals("null") || s.equals("n/a")
                || s.equals("-") || s.equals("0") || s.equals("undefined"));
    }

    public static boolean hasCyrillic(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0400' && c <= '\u04FF') {
                return true;
            }
        }
        return false;
    }

    /** Removes characters that would break an M3U attribute or line. */
    public static String attr(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length() && sb.length() < 512; i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\r' || c == '\n' || c == '\t') {
                sb.append(' ');
            } else if (c < 0x20) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    /** Single-line display text for logs and lists. */
    public static String oneLine(String s, int max) {
        if (s == null) {
            return "";
        }
        String out = s.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (out.length() > max) {
            out = out.substring(0, max) + "…";
        }
        return out;
    }

    public static String hostOf(String url) {
        try {
            java.net.URI u = new java.net.URI(url.trim());
            String h = u.getHost();
            return h == null ? "" : h;
        } catch (Exception e) {
            return "";
        }
    }

    /** Case-insensitive check whether any of the needles occurs in the haystack. */
    public static boolean containsAny(String haystack, String... needles) {
        if (haystack == null) {
            return false;
        }
        String h = lower(haystack);
        for (String n : needles) {
            if (n != null && !n.isEmpty() && h.contains(n)) {
                return true;
            }
        }
        return false;
    }
}
