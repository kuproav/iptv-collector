package com.iptvcollector.core;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** All user-configurable values with safe defaults for a weak Android 6 box. */
public final class Config {

    private static final String PREFS = "iptv_config";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_INITIALIZED = "initialized";
    public static final String KEY_REFRESH_HOURS = "refresh_hours";
    public static final String KEY_VALIDATE_HOURS = "validate_hours";
    public static final String KEY_RETRY_HOURS = "retry_hours";
    public static final String KEY_EPG_HOURS = "epg_hours";
    public static final String KEY_BATCH_VALIDATE = "batch_validate";
    public static final String KEY_BATCH_RETRY = "batch_retry";
    public static final String KEY_CONCURRENCY = "concurrency";
    public static final String KEY_CONNECT_TIMEOUT = "connect_timeout_s";
    public static final String KEY_READ_TIMEOUT = "read_timeout_s";
    public static final String KEY_MAX_PLAYLIST = "max_playlist";
    public static final String KEY_INCLUDE_UNAVAILABLE = "include_unavailable";
    public static final String KEY_HIDE_FOREIGN = "hide_foreign";
    public static final String KEY_PORT = "port";
    public static final String KEY_EPG_ENABLED = "epg_enabled";
    public static final String KEY_EPG_SOURCES = "epg_sources";
    public static final String KEY_LAST_ALARM = "last_alarm";
    public static final String KEY_FAIL_THRESHOLD = "fail_threshold";

    /**
     * it999 comes first since 0.3.4: it carries every federal channel except
     * Матч ТВ, while teleguide lacks Россия К and has half the channels. The
     * collector still falls through to the next address when a guide is
     * unreachable or stops covering the current time.
     */
    public static final String DEFAULT_EPG =
            "http://epg.it999.ru/edem.xml.gz\n"
                    + "http://www.teleguide.info/download/new3/xmltv.xml.gz";

    /** The pre-0.3.4 default, recognised and replaced during migration. */
    private static final String LEGACY_EPG_TELEGUIDE =
            "http://www.teleguide.info/download/new3/xmltv.xml.gz";
    private static final String LEGACY_EPG_IT999 = "http://epg.it999.ru/edem.xml.gz";
    private static final String KEY_EPG_SOURCES_MIGRATED = "epg_sources_v2";
    private static final String KEY_EPG_OFF_MIGRATED = "epg_off_v083";

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context c) {
        return prefs(c).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context c, boolean v) {
        prefs(c).edit().putBoolean(KEY_ENABLED, v).apply();
    }

    public static boolean initialized(Context c) {
        return prefs(c).getBoolean(KEY_INITIALIZED, false);
    }

    public static void setInitialized(Context c, boolean v) {
        prefs(c).edit().putBoolean(KEY_INITIALIZED, v).apply();
    }

    public static int refreshHours(Context c) {
        return clamp(prefs(c).getInt(KEY_REFRESH_HOURS, 12), 1, 168);
    }

    public static int validateHours(Context c) {
        return clamp(prefs(c).getInt(KEY_VALIDATE_HOURS, 24), 1, 168);
    }

    public static int retryHours(Context c) {
        return clamp(prefs(c).getInt(KEY_RETRY_HOURS, 4), 1, 72);
    }

    public static int epgHours(Context c) {
        return clamp(prefs(c).getInt(KEY_EPG_HOURS, 24), 1, 168);
    }

    public static int batchValidate(Context c) {
        return clamp(prefs(c).getInt(KEY_BATCH_VALIDATE, 300), 20, 2000);
    }

    public static int batchRetry(Context c) {
        return clamp(prefs(c).getInt(KEY_BATCH_RETRY, 80), 10, 500);
    }

    public static int concurrency(Context c) {
        return clamp(prefs(c).getInt(KEY_CONCURRENCY, 3), 1, 4);
    }

    public static int connectTimeoutMs(Context c) {
        return clamp(prefs(c).getInt(KEY_CONNECT_TIMEOUT, 8), 3, 30) * 1000;
    }

    public static int readTimeoutMs(Context c) {
        return clamp(prefs(c).getInt(KEY_READ_TIMEOUT, 8), 3, 30) * 1000;
    }

    public static int maxPlaylist(Context c) {
        return clamp(prefs(c).getInt(KEY_MAX_PLAYLIST, 1200), 10, 5000);
    }

    public static boolean includeUnavailable(Context c) {
        return prefs(c).getBoolean(KEY_INCLUDE_UNAVAILABLE, false);
    }

    /**
     * "Clean playlist" mode: hide non-Russian and religious channels from the
     * playlist and skip validating them. Default on per user decision.
     */
    public static boolean hideForeign(Context c) {
        return prefs(c).getBoolean(KEY_HIDE_FOREIGN, true);
    }

    public static int port(Context c) {
        return clamp(prefs(c).getInt(KEY_PORT, 8765), 1024, 65535);
    }

    /**
     * Whether the collector builds its own XMLTV guide. Off by default since
     * 0.8.3: DRM Play never reads /epg.xml - it sends the channel name to its
     * own guide service - so the daily 44 MB download and the parse of up to
     * twenty minutes served nobody. The switch stays in the settings for
     * players that do read XMLTV.
     */
    public static boolean epgEnabled(Context c) {
        return prefs(c).getBoolean(KEY_EPG_ENABLED, false);
    }

    /**
     * One-time 0.8.3 step: switches the guide off on boxes that were installed
     * while it was on by default. Runs once, so turning it back on in the
     * settings afterwards sticks.
     *
     * @return true when the guide was on and has just been switched off
     */
    public static boolean migrateEpgOff(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean(KEY_EPG_OFF_MIGRATED, false)) {
            return false;
        }
        boolean wasOn = p.getBoolean(KEY_EPG_ENABLED, true);
        p.edit().putBoolean(KEY_EPG_ENABLED, false)
                .putBoolean(KEY_EPG_OFF_MIGRATED, true).apply();
        return wasOn;
    }

    public static int failThreshold(Context c) {
        return clamp(prefs(c).getInt(KEY_FAIL_THRESHOLD, 3), 3, 10);
    }

    public static List<String> epgSources(Context c) {
        String raw = prefs(c).getString(KEY_EPG_SOURCES, DEFAULT_EPG);
        List<String> out = new ArrayList<String>();
        if (raw != null) {
            for (String line : raw.split("\\r?\\n")) {
                String s = line.trim();
                if (!s.isEmpty() && !s.startsWith("#")) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    public static void setEpgSources(Context c, String newlineSeparated) {
        prefs(c).edit().putString(KEY_EPG_SOURCES, newlineSeparated).apply();
    }

    /**
     * One-time 0.3.4 migration: devices seeded with the old default kept
     * teleguide first, so the first successful (and much sparser) guide always
     * won the race and it999 was never tried. A list that contains nothing but
     * the two historical default addresses is replaced by the new order; a
     * list the user edited is left untouched.
     */
    public static void migrateEpgSources(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean(KEY_EPG_SOURCES_MIGRATED, false)) {
            return;
        }
        try {
            String raw = p.getString(KEY_EPG_SOURCES, "");
            if (raw != null && !raw.trim().isEmpty() && isOnlyLegacyEpg(raw)) {
                p.edit().putString(KEY_EPG_SOURCES, DEFAULT_EPG).apply();
                Logx.i("epg", "Адреса телепрограммы обновлены: it999 первым");
            }
        } catch (Throwable ignored) {
        }
        p.edit().putBoolean(KEY_EPG_SOURCES_MIGRATED, true).apply();
    }

    /** True when every address is one of the two historical defaults. */
    static boolean isOnlyLegacyEpg(String raw) {
        boolean any = false;
        for (String line : raw.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) {
                continue;
            }
            if (!s.equals(LEGACY_EPG_TELEGUIDE) && !s.equals(LEGACY_EPG_IT999)) {
                return false;
            }
            any = true;
        }
        return any;
    }

    public static void putInt(Context c, String key, int value) {
        prefs(c).edit().putInt(key, value).apply();
    }

    public static void putBool(Context c, String key, boolean value) {
        prefs(c).edit().putBoolean(key, value).apply();
    }

    public static void putLong(Context c, String key, long value) {
        prefs(c).edit().putLong(key, value).apply();
    }

    public static long getLong(Context c, String key, long def) {
        return prefs(c).getLong(key, def);
    }

    /** Default public playlists (all verified reachable at build time). */
    public static final class DefaultSource {
        public final String url;
        public final String kind;
        public final int priority;

        DefaultSource(String url, String kind, int priority) {
            this.url = url;
            this.kind = kind;
            this.priority = priority;
        }
    }

    public static List<DefaultSource> defaultSources() {
        List<DefaultSource> list = new ArrayList<DefaultSource>();
        // A tiny built-in list of verified federal streams (assets/builtin.m3u).
        // It fills gaps left by public playlists: Россия 24 and Карусель are
        // missing there, Россия 24 only works from the Smotrim CDN.
        list.add(new DefaultSource("builtin://extra", "builtin", 1));
        // drm-play.com publishes a large Russian list that is regenerated on
        // every request and never cleaned: dead entries stay until the
        // collector's own check drops them.
        list.add(new DefaultSource(CollectorEngine.DRM_SOURCE_URL, "drmplay", 3));
        // Free-TV publishes the official federal streams (Россия 1, Матч ТВ,
        // Пятый, Карусель) that iptv-org does not carry. The list is small and
        // many streams need a modern TLS stack, but on Android 9+ they work.
        list.add(new DefaultSource(
                "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_russia.m3u8",
                "m3u", 5));
        list.add(new DefaultSource("https://iptv-org.github.io/iptv/languages/rus.m3u", "m3u", 10));
        list.add(new DefaultSource("https://iptv-org.github.io/iptv/countries/ru.m3u", "m3u", 20));
        return list;
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }
}
