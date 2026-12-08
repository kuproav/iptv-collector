package com.iptvcollector.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Guesses the vertical resolution of a stream from playlist metadata.
 *
 * <p>Playlists label quality inconsistently: {@code (1080p)}, {@code [HD]},
 * {@code 4K}, {@code FHD}. The collector stores the guess with the stream and
 * replaces it with the real resolution when an HLS master playlist is read, so
 * the HD preference works for both kinds of sources.</p>
 */
public final class Quality {

    /** "1080p", "720p", "576p" - an explicit number is the most reliable hint. */
    private static final Pattern PROGRESSIVE = Pattern.compile("(?<!\\d)(\\d{3,4})\\s*p(?![a-z])");

    private Quality() {
    }

    /** @return guessed height in pixels, or 0 when the name says nothing */
    public static int fromName(String name) {
        if (name == null || name.isEmpty()) {
            return 0;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        Matcher m = PROGRESSIVE.matcher(lower);
        int best = 0;
        while (m.find()) {
            try {
                int h = Integer.parseInt(m.group(1));
                // Ignore nonsense such as "24p"/"50p" frame-rate labels.
                if (h >= 240 && h <= 4320 && h > best) {
                    best = h;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (best > 0) {
            return best;
        }
        if (lower.contains("4k") || lower.contains("uhd") || lower.contains("2160")) {
            return 2160;
        }
        if (lower.contains("fhd") || lower.contains("full hd")) {
            return 1080;
        }
        if (hasWord(lower, "hd") || lower.contains("hdtv")) {
            return 720;
        }
        return 0;
    }

    /** @return height from an HLS RESOLUTION attribute ("1920x1080"), or 0 */
    public static int fromResolution(String resolution) {
        if (resolution == null) {
            return 0;
        }
        String r = resolution.trim().toLowerCase(Locale.ROOT);
        int x = r.indexOf('x');
        if (x <= 0) {
            return 0;
        }
        try {
            int h = Integer.parseInt(r.substring(x + 1).trim());
            return h >= 120 && h <= 4320 ? h : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** True when the height counts as HD (720p and above). */
    public static boolean isHd(int height) {
        return height >= 720;
    }

    /**
     * Picks the better of two verified streams of the same channel.
     *
     * <p>Order of preference: real resolution, then measured response time,
     * then the failure streak, then how recently the stream last worked. This
     * is what the playlist uses when two records normalize to the same name and
     * what the health check uses when it promotes the preferred stream, so a
     * second mirror with the same picture quality does not replace a faster
     * one by accident.</p>
     *
     * <p>Latency {@code 0} means "not measured" (some checks cannot time a
     * stream); it always loses to a measured value instead of looking like an
     * instant response.</p>
     *
     * @return true when the first stream should be preferred over the second
     */
    public static boolean isBetterStream(int height, long latencyMs, int failStreak,
                                         long lastOk, int otherHeight, long otherLatencyMs,
                                         int otherFailStreak, long otherLastOk) {
        if (height != otherHeight) {
            return height > otherHeight;
        }
        long a = latencyMs > 0 ? latencyMs : Long.MAX_VALUE;
        long b = otherLatencyMs > 0 ? otherLatencyMs : Long.MAX_VALUE;
        if (a != b) {
            return a < b;
        }
        if (failStreak != otherFailStreak) {
            return failStreak < otherFailStreak;
        }
        return lastOk > otherLastOk;
    }

    /** "1080p" style label for logs and the UI; empty for unknown. */
    public static String label(int height) {
        if (height <= 0) {
            return "";
        }
        if (height >= 2160) {
            return "4K";
        }
        return height + "p";
    }

    private static boolean hasWord(String text, String word) {
        int from = 0;
        while (true) {
            int at = text.indexOf(word, from);
            if (at < 0) {
                return false;
            }
            boolean leftOk = at == 0 || !isLetter(text.charAt(at - 1));
            int end = at + word.length();
            boolean rightOk = end >= text.length() || !isLetter(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            from = at + 1;
        }
    }

    private static boolean isLetter(char c) {
        return (c >= 'a' && c <= 'z') || Character.isLetter(c);
    }
}
