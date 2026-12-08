package com.iptvcollector.core;

import android.content.Context;
import android.content.pm.PackageInfo;

import java.util.Map;

/** JSON status document exposed at http://127.0.0.1:8765/status */
public final class StatusJson {

    private StatusJson() {
    }

    public static String build(Context c) {
        Stats s = Stats.load(c);
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        sb.append("\"app\":\"IPTV Collector\",\"version\":\"")
                .append(escape(versionName(c))).append("\",");
        sb.append("\"running\":").append(s.serviceRunning).append(',');
        sb.append("\"busy\":").append(ServiceState.isRunning() && s.progress.length() > 0)
                .append(',');
        sb.append("\"total\":").append(s.total).append(',');
        sb.append("\"available\":").append(s.available).append(',');
        sb.append("\"unavailable\":").append(s.unavailable).append(',');
        sb.append("\"unknown\":").append(s.unknown).append(',');
        sb.append("\"streams\":").append(s.streams).append(',');
        sb.append("\"sources\":").append(s.sourcesTotal).append(',');
        sb.append("\"sources_enabled\":").append(s.sourcesEnabled).append(',');
        sb.append("\"playlist_count\":").append(s.playlistCount).append(',');
        sb.append("\"playlist_file\":").append(s.playlistExists).append(',');
        sb.append("\"epg_file\":").append(s.epgExists).append(',');
        sb.append("\"last_source_update\":").append(s.lastSourceUpdate).append(',');
        sb.append("\"last_validation\":").append(s.lastValidation).append(',');
        sb.append("\"last_playlist\":").append(s.lastPlaylistTime).append(',');
        sb.append("\"progress\":\"").append(escape(s.progress)).append("\",");
        sb.append("\"playlist_url\":\"").append(escape(s.playlistUrl(c))).append("\",");
        sb.append("\"epg_url\":\"").append(escape(s.epgUrl(c))).append('"');
        sb.append(",\"categories\":{");
        boolean first = true;
        for (Map.Entry<String, int[]> e : s.byCategory.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            int[] v = e.getValue(); // [total, available]
            sb.append('"').append(escape(e.getKey())).append("\":[").append(v[1]).append(',')
                    .append(v[0]).append(']');
        }
        sb.append('}');
        sb.append('}');
        return sb.toString();
    }

    /**
     * Version reported by /status: taken from the installed package so it
     * always matches the APK actually running (the old hardcoded string kept
     * saying 0.3.2 after every update).
     */
    static String versionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (pi.versionName != null && pi.versionName.length() > 0) {
                return pi.versionName;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }
}
