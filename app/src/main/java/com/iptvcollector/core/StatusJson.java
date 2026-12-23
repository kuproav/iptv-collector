package com.iptvcollector.core;

import android.content.Context;
import android.content.pm.PackageInfo;

import com.iptvcollector.db.Db;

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
        // The catalogue is what the household watches: 108 channels in the
        // playlist next to "available: 342" (a few hundred junk rows of the
        // whole database) read like a broken package. These are the honest
        // numbers; "available" stays as a database-wide diagnostic.
        sb.append("\"curated_total\":").append(s.curatedTotal).append(',');
        sb.append("\"curated_known\":").append(s.curatedKnown).append(',');
        sb.append("\"available_curated\":").append(s.curatedAvailable).append(',');
        sb.append("\"unavailable_curated\":").append(s.curatedUnavailable).append(',');
        sb.append("\"unknown_curated\":").append(s.curatedUnknown).append(',');
        sb.append("\"hidden\":").append(s.hidden).append(',');
        sb.append("\"evening\":").append(com.iptvcollector.util.Evening.is(
                System.currentTimeMillis())).append(',');
        sb.append("\"epg_file\":").append(s.epgExists).append(',');
        sb.append("\"last_source_update\":").append(s.lastSourceUpdate).append(',');
        sb.append("\"last_validation\":").append(s.lastValidation).append(',');
        sb.append("\"last_playlist\":").append(s.lastPlaylistTime).append(',');
        sb.append("\"progress\":\"").append(escape(s.progress)).append("\",");
        sb.append("\"playlist_url\":\"").append(escape(s.playlistUrl(c))).append("\",");
        sb.append("\"epg_url\":\"").append(escape(s.epgUrl(c))).append('"');
        // Requests from the player since this process started (epoch millis,
        // 0 = never). See LocalHttpServer.Hits.
        sb.append(",\"http_since\":")
                .append(com.iptvcollector.httpserver.LocalHttpServer.Hits.SINCE);
        sb.append(",\"playlist_requests\":")
                .append(com.iptvcollector.httpserver.LocalHttpServer.Hits.playlist());
        sb.append(",\"playlist_last_request\":")
                .append(com.iptvcollector.httpserver.LocalHttpServer.Hits.playlistLast());
        sb.append(",\"epg_requests\":")
                .append(com.iptvcollector.httpserver.LocalHttpServer.Hits.epg());
        sb.append(",\"epg_last_request\":")
                .append(com.iptvcollector.httpserver.LocalHttpServer.Hits.epgLast());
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
        sb.append(",\"categories_curated\":{");
        first = true;
        for (Map.Entry<String, int[]> e : s.byCategoryCurated.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            int[] v = e.getValue(); // [total, available]
            sb.append('"').append(escape(e.getKey())).append("\":[").append(v[1]).append(',')
                    .append(v[0]).append(']');
        }
        sb.append('}');
        // Diagnostic view of the editorial catalogue: channel status is not
        // enough to appear in the playlist, the preferred stream must be
        // verified and active too. This list shows both halves.
        sb.append(",\"curated\":[");
        appendCurated(c, sb);
        sb.append(']');
        sb.append('}');
        return sb.toString();
    }

    private static void appendCurated(Context c, StringBuilder sb) {
        android.database.Cursor cur = null;
        try {
            android.database.sqlite.SQLiteDatabase db =
                    Db.get(c).getReadableDatabase();
            cur = db.rawQuery("SELECT c.name,c.category,c.status,"
                    + "ifnull(s.id,0),ifnull(s.status,-1),ifnull(s.active,-1),"
                    + "ifnull(substr(s.url,1,120),'') "
                    + "FROM channels c LEFT JOIN streams s ON s.id=c.preferred_stream_id "
                    + "WHERE c.curated=1 ORDER BY c.category,c.name LIMIT 250", null);
            boolean first = true;
            while (cur.moveToNext()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append("{\"n\":\"").append(escape(cur.getString(0)))
                        .append("\",\"c\":\"").append(escape(cur.getString(1)))
                        .append("\",\"st\":").append(cur.getInt(2))
                        .append(",\"sid\":").append(cur.getLong(3))
                        .append(",\"sst\":").append(cur.getInt(4))
                        .append(",\"act\":").append(cur.getInt(5))
                        .append(",\"u\":\"").append(escape(cur.getString(6)))
                        .append("\"}");
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                cur.close();
            }
        }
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
