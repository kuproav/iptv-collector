package com.iptvcollector.db;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.util.Backoff;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.util.ArrayList;
import java.util.List;

/** Stream URLs and their health state. */
public final class StreamDao {

    public static final int STATUS_UNKNOWN = 0;
    public static final int STATUS_OK = 1;
    public static final int STATUS_FAILED = 2;

    private StreamDao() {
    }

    private static final String[] COLS = {
            "id", "channel_id", "source_id", "url", "url_key", "status", "last_ok", "last_fail",
            "fail_streak", "last_checked", "latency_ms", "content_type", "is_hls", "active",
            "height"
    };

    public static Stream byId(SQLiteDatabase db, long id) {
        if (id <= 0) {
            return null;
        }
        Cursor c = null;
        try {
            c = db.query("streams", COLS, "id=?", new String[]{String.valueOf(id)}, null, null, null);
            if (c.moveToFirst()) {
                return map(c);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return null;
    }

    /**
     * Ordering used when looking for a working alternative: a verified stream
     * first, then URLs that were never tried, and only then the ones already
     * known to fail. Within a group the most trusted source wins, so the
     * built-in list is tried before a random public playlist. Sorting by the
     * raw status column used to put dead links first and hid fresh,
     * untested candidates.
     */
    private static final String SELECT_COLS =
            "SELECT s.id,s.channel_id,s.source_id,s.url,s.url_key,s.status,s.last_ok,s.last_fail,"
                    + "s.fail_streak,s.last_checked,s.latency_ms,s.content_type,s.is_hls,"
                    + "s.active,s.height";
    private static final String FROM_STREAMS =
            " FROM streams s LEFT JOIN sources src ON src.id=s.source_id";
    private static final String TRY_ORDER =
            " ORDER BY CASE WHEN s.status=1 THEN 0 WHEN s.status=0 THEN 1 ELSE 2 END,"
                    + " COALESCE(src.priority,100) ASC, s.fail_streak ASC,"
                    + " s.latency_ms ASC, s.id ASC";

    public static List<Stream> forChannel(SQLiteDatabase db, long channelId) {
        List<Stream> out = new ArrayList<Stream>();
        Cursor c = null;
        try {
            c = db.rawQuery(SELECT_COLS + FROM_STREAMS
                            + " WHERE s.channel_id=? AND s.active=1" + TRY_ORDER,
                    new String[]{String.valueOf(channelId)});
            while (c.moveToNext()) {
                out.add(map(c));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    /**
     * Streams nobody has tested yet, best advertised quality first. A URL that
     * arrives from a new mirror stays status=0 until something probes it; the
     * validator uses this list so a fresh 1080p mirror is not ignored forever.
     */
    public static List<Stream> untested(SQLiteDatabase db, long channelId, int limit) {
        List<Stream> out = new ArrayList<Stream>();
        Cursor c = null;
        try {
            c = db.rawQuery(SELECT_COLS + FROM_STREAMS
                            + " WHERE s.channel_id=? AND s.active=1 AND s.status=0"
                            + " AND s.fail_streak=0"
                            + " ORDER BY s.height DESC, COALESCE(src.priority,100) ASC, s.id ASC"
                            + " LIMIT " + Math.max(1, limit),
                    new String[]{String.valueOf(channelId)});
            while (c.moveToNext()) {
                out.add(map(c));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    /** Best candidate for a channel: working stream first, then least failing. */
    public static Stream best(SQLiteDatabase db, long channelId, long excludeId) {
        Cursor c = null;
        try {
            String where = " WHERE s.channel_id=? AND s.active=1";
            if (excludeId > 0) {
                where += " AND s.id<>" + excludeId;
            }
            c = db.rawQuery(SELECT_COLS + FROM_STREAMS + where + TRY_ORDER + " LIMIT 1",
                    new String[]{String.valueOf(channelId)});
            if (c.moveToFirst()) {
                return map(c);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return null;
    }

    /**
     * Best verified stream with an HD preference: measured/guessed height first
     * (1080 over 720 over SD), then the same tie-breaks the playlist uses -
     * lowest measured latency, shortest failure streak, freshest success.
     * Unmeasured latency (0) sorts last so it cannot win by looking instant.
     * Only streams that passed a check (status=1) count.
     */
    public static Stream bestHd(SQLiteDatabase db, long channelId) {
        Cursor c = null;
        try {
            String sort = "height DESC,"
                    + " CASE WHEN latency_ms>0 THEN 0 ELSE 1 END ASC,"
                    + " latency_ms ASC, fail_streak ASC, last_ok DESC, id ASC";
            c = db.query("streams", COLS, "channel_id=? AND active=1 AND status=1",
                    new String[]{String.valueOf(channelId)}, null, null, sort, "1");
            if (c.moveToFirst()) {
                return map(c);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return null;
    }

    /**
     * Best verified stream that is not a time-shifted copy of the channel.
     *
     * <p>iptv-org publishes "Россия 1 +1" and "Россия К dubl2" under the same
     * tvg-id base as the live channel, so the shift sometimes wins the quality
     * ranking and the viewer gets another hour of the schedule under the main
     * name. The playlist prefers a real live feed whenever one is verified.</p>
     */
    public static Stream bestLive(SQLiteDatabase db, long channelId) {
        Cursor c = null;
        try {
            String sort = "height DESC,"
                    + " CASE WHEN latency_ms>0 THEN 0 ELSE 1 END ASC,"
                    + " latency_ms ASC, fail_streak ASC, last_ok DESC, id ASC";
            c = db.query("streams", COLS, "channel_id=? AND active=1 AND status=1",
                    new String[]{String.valueOf(channelId)}, null, null, sort, null);
            while (c.moveToNext()) {
                String url = c.getString(c.getColumnIndexOrThrow("url"));
                if (!Urls.isTimeShift(url)) {
                    return map(c);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return null;
    }

    /** Inserts a stream if the URL is new; returns its id. */
    public static long upsert(SQLiteDatabase db, long channelId, long sourceId, String url) {
        String key = Urls.key(url);
        if (Text.isBlank(key)) {
            return -1;
        }
        Cursor c = null;
        long existing = -1;
        try {
            c = db.query("streams", new String[]{"id", "active"}, "url_key=?",
                    new String[]{key}, null, null, null);
            if (c.moveToFirst()) {
                existing = c.getLong(0);
                if (c.getInt(1) == 0) {
                    ContentValues v = new ContentValues();
                    v.put("active", 1);
                    db.update("streams", v, "id=?", new String[]{String.valueOf(existing)});
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (existing > 0) {
            return existing;
        }
        ContentValues v = new ContentValues();
        v.put("channel_id", channelId);
        v.put("source_id", sourceId);
        v.put("url", url);
        v.put("url_key", key);
        v.put("status", STATUS_UNKNOWN);
        v.put("active", 1);
        try {
            return db.insert("streams", null, v);
        } catch (Exception e) {
            return -1;
        }
    }

    public static void recordOk(SQLiteDatabase db, long streamId, long latencyMs,
                                String contentType, boolean hls, int height, long now) {
        ContentValues v = new ContentValues();
        v.put("status", STATUS_OK);
        v.put("fail_streak", 0);
        v.put("last_ok", now);
        v.put("last_checked", now);
        v.put("latency_ms", latencyMs);
        v.put("content_type", Text.oneLine(contentType, 120));
        v.put("is_hls", hls ? 1 : 0);
        if (height > 0) {
            v.put("height", height);
        }
        try {
            db.update("streams", v, "id=?", new String[]{String.valueOf(streamId)});
        } catch (Exception ignored) {
        }
    }

    public static void recordFail(SQLiteDatabase db, long streamId, int previousStreak,
                                  long now, int threshold) {
        int streak = previousStreak + 1;
        ContentValues v = new ContentValues();
        v.put("status", Backoff.shouldMarkUnavailable(streak, threshold) ? STATUS_FAILED
                : STATUS_UNKNOWN);
        v.put("fail_streak", streak);
        v.put("last_fail", now);
        v.put("last_checked", now);
        try {
            db.update("streams", v, "id=?", new String[]{String.valueOf(streamId)});
        } catch (Exception ignored) {
        }
    }

    public static int okCount(SQLiteDatabase db, long channelId) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COUNT(*) FROM streams WHERE channel_id=? AND active=1 "
                    + "AND status=1", new String[]{String.valueOf(channelId)});
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return 0;
    }

    public static int countAll(SQLiteDatabase db) {
        return scalar(db, "SELECT COUNT(*) FROM streams WHERE active=1");
    }

    public static int countOk(SQLiteDatabase db) {
        return scalar(db, "SELECT COUNT(*) FROM streams WHERE active=1 AND status=1");
    }

    private static int scalar(SQLiteDatabase db, String sql) {
        Cursor c = null;
        try {
            c = db.rawQuery(sql, null);
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return 0;
    }

    private static Stream map(Cursor c) {
        Stream s = new Stream();
        s.id = c.getLong(0);
        s.channelId = c.getLong(1);
        s.sourceId = c.getLong(2);
        s.url = c.getString(3) == null ? "" : c.getString(3);
        s.urlKey = c.getString(4) == null ? "" : c.getString(4);
        s.status = c.getInt(5);
        s.lastOk = c.getLong(6);
        s.lastFail = c.getLong(7);
        s.failStreak = c.getInt(8);
        s.lastChecked = c.getLong(9);
        s.latencyMs = c.getLong(10);
        s.contentType = c.getString(11) == null ? "" : c.getString(11);
        s.hls = c.getInt(12) != 0;
        s.active = c.getInt(13) != 0;
        s.height = c.getInt(14);
        return s;
    }
}
