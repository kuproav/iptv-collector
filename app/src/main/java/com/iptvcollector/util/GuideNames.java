package com.iptvcollector.util;

import java.util.regex.Pattern;

/**
 * Canonical channel name used for matching against an EPG service.
 *
 * <p>Some players (DRM Play is the one we ship) do not read an XMLTV file and
 * do not use {@code tvg-id}. They send the channel name to a guide service and
 * the service answers with the guide for that exact name. Playlist titles carry
 * stream details that are not part of the channel name — {@code (1080p)},
 * {@code (576i)}, {@code [Not 24/7]}, {@code [Geo-blocked]} — and those
 * suffixes make the lookup miss: the service knows "Россия-24" but not
 * "Россия-24 (1080p)".</p>
 *
 * <p>{@link #forMatch} removes such decoration, so the playlist can keep the
 * informative title while {@code tvg-name} stays a clean channel name. A
 * short "HD"/"FHD" tail is removed only when the name also carried a
 * resolution tag: "Premialnoe HD (1080p)" becomes "Premialnoe", while
 * "Home 4K" is left alone because the quality word may be part of the name
 * there.</p>
 */
public final class GuideNames {

    /** "(1080p)", "(576i)", "(406p)" — stream resolution, not a channel name. */
    private static final Pattern RESOLUTION =
            Pattern.compile("\\(\\s*\\d{3,4}\\s*[pi]\\s*\\)", Pattern.CASE_INSENSITIVE);

    /** "[Not 24/7]" and "[Geo-blocked]": availability notes from iptv-org. */
    private static final Pattern STATUS = Pattern.compile(
            "\\[\\s*(?:not\\s*24\\s*/\\s*7|geo[\\s-]*blocked)\\s*\\]",
            Pattern.CASE_INSENSITIVE);

    /** "HD"/"FHD"/"4K" tail, removed only from names that had other tags. */
    private static final Pattern QUALITY_TAIL = Pattern.compile(
            "\\s+(?:FULL\\s*HD|FHD|UHD|HD|4K|SD)\\s*$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private GuideNames() {
    }

    /**
     * @param name playlist title or tvg-name; may be null
     * @return the name without stream-quality and availability decoration,
     *         never null; the trimmed input when nothing is left
     */
    public static String forMatch(String name) {
        if (name == null) {
            return "";
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String out = RESOLUTION.matcher(trimmed).replaceAll(" ");
        out = STATUS.matcher(out).replaceAll(" ");
        boolean tagged = !out.equals(trimmed);
        if (tagged) {
            String prev;
            do {
                prev = out;
                out = QUALITY_TAIL.matcher(out).replaceAll("");
            } while (!prev.equals(out));
        }
        out = SPACES.matcher(out).replaceAll(" ").trim();
        if (out.isEmpty()) {
            return trimmed;
        }
        return out;
    }
}
