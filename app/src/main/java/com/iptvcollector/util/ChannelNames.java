package com.iptvcollector.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical channel naming and identity for the playlist output.
 *
 * <p>One channel arrives from several playlists under different spellings:
 * "Дон 24" from a public list and "ДОН 24 HD" from the provider, "Смотрим 100%
 * Классика" and "Smotrim 100% Klassika (1080p)", "Subbota!" and "Суббота HD".
 * The playlist used to de-duplicate only by {@code (group, nameKey)}, so the
 * same channel in two categories, or in Latin and Cyrillic, produced two
 * entries. {@link #identity(String, String)} turns both spellings into one key:
 * the name is freed of quality tags, transliterated to Latin and folded to
 * lowercase, while a country or time-shift variant keeps its own key.</p>
 *
 * <p>{@link #display(String, String)} is the name shown to the viewer: quality
 * and availability tags are removed, known Latin spellings are replaced by the
 * Russian name, and "Звезда HD" becomes "Звезда". The quality is already
 * visible from the stream itself; it does not belong in the title.</p>
 *
 * <p>Pure Java, no Android dependencies, unit-testable.</p>
 */
public final class ChannelNames {

    /** "(+1)", "(+2)", " +4" at the end: a time-shifted feed, not the same channel. */
    private static final Pattern SHIFT = Pattern.compile(
            "\\(\\s*\\+\\s*(\\d{1,2})\\s*\\)|\\s\\+\\s*(\\d{1,2})\\s*$");

    /** Quality/codec words that playlist authors append to the name. */
    private static final Pattern QUALITY = Pattern.compile(
            "(?<![\\p{L}\\d])(?:full\\s*hd|ultra\\s*hd|fhd|uhd|4k|8k|hevc|h\\.?26[45]"
                    + "|1080[pi]|720[pi]|576[pi]|480[pi]|2160[pi]|hd|sd)(?![\\p{L}\\d])",
            Pattern.CASE_INSENSITIVE);

    /** A bare "HD"/"SD" tail that stays after the bracketed tags are gone. */
    private static final Pattern QUALITY_TAIL = Pattern.compile(
            "\\s+(?:full\\s*hd|fhd|uhd|hd|sd)\\s*$", Pattern.CASE_INSENSITIVE);

    /** "(HD)", "[HD]" — same marker in brackets. */
    private static final Pattern QUALITY_BRACKET = Pattern.compile(
            "[\\[(]\\s*(?:full\\s*hd|fhd|uhd|hd|sd)\\s*[\\])]",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SPACES = Pattern.compile("\\s+");

    /** Cyrillic letters and their Latin transliteration. */
    private static final String CYR = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя";
    private static final String[] LAT = {
            "a", "b", "v", "g", "d", "e", "e", "zh", "z", "i", "i", "k",
            "l", "m", "n", "o", "p", "r", "s", "t", "u", "f", "h", "ts",
            "ch", "sh", "sch", "", "y", "", "e", "yu", "ya"
    };

    private ChannelNames() {
    }

    /**
     * Identity of one playlist entry for merging.
     *
     * @param name  playlist title (possibly with quality tags and a (+N) suffix)
     * @param tvgId full tvg-id, may be null
     * @return stable key; empty only for an empty name
     */
    public static String identity(String name, String tvgId) {
        String raw = Text.trim(name);
        if (raw.isEmpty()) {
            return "";
        }
        String shift = shiftOf(raw);
        // Federal channels have many spellings ("Россия К" / "Россия Культура",
        // "Матч ТВ" / "MATCH TV"). A shift feed is never the same channel, so
        // the federal shortcut is skipped when the name carries (+N).
        if (shift.isEmpty() && !Federal.isForeignCountry(tvgId)) {
            int fed = Federal.indexOf(raw, tvgId);
            if (fed >= 0) {
                return "fed:" + fed;
            }
        }
        String s = Text.lower(raw);
        s = GuideNames.forMatch(s);
        s = QUALITY.matcher(s).replaceAll(" ");
        String latin = translit(s);
        StringBuilder sb = new StringBuilder(latin.length());
        for (int i = 0; i < latin.length(); i++) {
            char c = latin.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            } else {
                sb.append(' ');
            }
        }
        String key = SPACES.matcher(sb).replaceAll(" ").trim();
        String variant = variantOf(tvgId);
        if (!variant.isEmpty()) {
            key = key.isEmpty() ? variant : key + "|" + variant;
        }
        if (!shift.isEmpty()) {
            key = key.isEmpty() ? shift : key + "|" + shift;
        }
        return key;
    }

    /** True when the name is a time-shifted feed: "(+1)" or a trailing " +2". */
    public static boolean isShiftName(String name) {
        return !shiftOf(name == null ? "" : name).isEmpty();
    }

    /**
     * Name to show in the playlist.
     *
     * @param name  source title
     * @param tvgId full tvg-id, used only to keep foreign names foreign
     * @return cleaned title, never null
     */
    public static String display(String name, String tvgId) {
        String trimmed = Text.trim(name);
        if (trimmed.isEmpty()) {
            return "";
        }
        String out = GuideNames.forMatch(trimmed);
        out = QUALITY_BRACKET.matcher(out).replaceAll(" ");
        String prev;
        do {
            prev = out;
            out = QUALITY_TAIL.matcher(out).replaceAll("");
        } while (!prev.equals(out));
        out = RussianNames.apply(out, tvgId);
        out = SPACES.matcher(out).replaceAll(" ").trim();
        return out.isEmpty() ? trimmed : out;
    }

    /**
     * Higher is a better display name for the viewer. Cyrillic wins for a
     * Russian channel, the official federal spelling gets a bonus, and an
     * ALL-CAPS provider label loses to normal capitalisation.
     */
    public static int score(String name, String tvgId) {
        String shown = display(name, tvgId);
        if (shown.isEmpty()) {
            return -100;
        }
        int score = 0;
        if (Text.hasCyrillic(shown) && !Federal.isForeignCountry(tvgId)) {
            score += 3;
        }
        if (!isShouty(shown)) {
            score += 1;
        }
        if (Federal.indexOf(shown, tvgId) >= 0) {
            score += 2;
            if (Federal.isPrimaryAlias(shown)) {
                score += 1;
            }
        }
        return score;
    }

    /**
     * Category to keep when two copies of one channel were filed differently.
     * A regional channel stays regional instead of becoming "Развлечения";
     * a documentary stays documentary instead of "Кино".
     */
    public static String preferredCategory(String a, String b) {
        return weight(a) >= weight(b) ? a : b;
    }

    private static int weight(String category) {
        if (category == null) {
            return 0;
        }
        if (Categories.RU_FEDERAL.equals(category)) {
            return 100;
        }
        if (Categories.RU_REGIONAL.equals(category)) {
            return 80;
        }
        if (Categories.RU_NEWS.equals(category)) {
            return 70;
        }
        if (Categories.EDU_DOC.equals(category)) {
            return 65;
        }
        if (Categories.SPORTS.equals(category) || Categories.KIDS.equals(category)) {
            return 60;
        }
        if (Categories.MUSIC.equals(category) || Categories.MOVIES.equals(category)) {
            return 50;
        }
        if (Categories.ENTERTAINMENT.equals(category)) {
            return 30;
        }
        if (Categories.INTERNATIONAL.equals(category)) {
            return 20;
        }
        return 10;
    }

    /** "(+2)" or a trailing " +2", normalised to "+2"; empty for the live feed. */
    private static String shiftOf(String raw) {
        Matcher m = SHIFT.matcher(raw);
        if (!m.find()) {
            return "";
        }
        String digits = m.group(1) != null ? m.group(1) : m.group(2);
        return "+" + digits;
    }

    /**
     * Feed variant encoded in the tvg-id after "@". Quality suffixes are not
     * variants; {@code @PlusN} is ignored here because the name carries the
     * shift and a public list sometimes puts it on the main row.
     */
    private static String variantOf(String tvgId) {
        String country = Text.tvgCountry(tvgId);
        StringBuilder sb = new StringBuilder();
        if (!country.isEmpty() && !"ru".equals(country)) {
            sb.append(country);
        }
        String full = Text.lower(Text.trim(tvgId));
        int at = full.indexOf('@');
        if (at >= 0 && at + 1 < full.length()) {
            String suffix = full.substring(at + 1).trim();
            String slug = suffix.replaceAll("[^0-9a-z]+", "-").replaceAll("^-+|-+$", "");
            boolean quality = suffix.equals("hd") || suffix.equals("sd") || suffix.equals("fhd")
                    || suffix.equals("uhd") || suffix.equals("4k") || suffix.equals("8k")
                    || suffix.equals("hevc") || suffix.startsWith("h264")
                    || suffix.startsWith("h265") || suffix.matches("\\d{3,4}[pi]");
            boolean plus = suffix.matches("plus\\d{1,2}");
            if (!slug.isEmpty() && !quality && !plus) {
                if (sb.length() > 0) {
                    sb.append('-');
                }
                sb.append(slug);
            }
        }
        return sb.toString();
    }

    /** Cyrillic to Latin, letter by letter; other characters are kept. */
    private static String translit(String s) {
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int at = CYR.indexOf(c);
            if (at >= 0) {
                out.append(LAT[at]);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean isShouty(String s) {
        boolean letter = false;
        boolean lower = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetter(c)) {
                letter = true;
                if (Character.isLowerCase(c)) {
                    lower = true;
                }
            }
        }
        return letter && !lower && s.length() >= 6;
    }

    /** Exposed for diagnostics and tests: language-neutral transliteration. */
    static String transliteration(String s) {
        return translit(Text.lower(s));
    }
}
