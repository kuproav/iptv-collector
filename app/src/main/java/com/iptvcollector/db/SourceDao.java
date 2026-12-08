package com.iptvcollector.db;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.TextUtils;

import com.iptvcollector.util.Text;

import java.util.ArrayList;
import java.util.List;

/** Source table access. */
public final class SourceDao {

    private static final String[] COLS = {
            "id", "url", "kind", "name", "enabled", "etag", "last_modified", "last_fetch",
            "last_success", "last_error", "fail_count", "channel_count", "priority", "auto",
            "parent_url"
    };

    private SourceDao() {
    }

    public static List<Source> all(SQLiteDatabase db) {
        List<Source> out = new ArrayList<Source>();
        Cursor c = null;
        try {
            c = db.query("sources", COLS, null, null, null, null, "priority ASC, id ASC");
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

    public static List<Source> enabled(SQLiteDatabase db) {
        List<Source> out = new ArrayList<Source>();
        Cursor c = null;
        try {
            c = db.query("sources", COLS, "enabled=1", null, null, null, "priority ASC, id ASC");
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

    public static Source byUrl(SQLiteDatabase db, String url) {
        Cursor c = null;
        try {
            c = db.query("sources", COLS, "url=?", new String[]{url}, null, null, null);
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

    public static long insert(SQLiteDatabase db, String url, String kind, boolean enabled,
                              int priority, boolean auto, String parentUrl, String name) {
        ContentValues v = new ContentValues();
        v.put("url", url);
        v.put("kind", kind);
        v.put("enabled", enabled ? 1 : 0);
        v.put("priority", priority);
        v.put("auto", auto ? 1 : 0);
        v.put("parent_url", parentUrl == null ? "" : parentUrl);
        v.put("name", name == null ? "" : name);
        try {
            return db.insertWithOnConflict("sources", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        } catch (Exception e) {
            return -1;
        }
    }

    public static void setEnabled(SQLiteDatabase db, long id, boolean enabled) {
        ContentValues v = new ContentValues();
        v.put("enabled", enabled ? 1 : 0);
        db.update("sources", v, "id=?", new String[]{String.valueOf(id)});
    }

    public static void delete(SQLiteDatabase db, long id, boolean keepChannels) {
        db.beginTransaction();
        try {
            // Streams of the removed source are deactivated, never deleted, so a
            // previously working playlist entry can still be rolled back.
            ContentValues v = new ContentValues();
            v.put("active", 0);
            db.update("streams", v, "source_id=?", new String[]{String.valueOf(id)});
            db.delete("sources", "id=?", new String[]{String.valueOf(id)});
            if (!keepChannels) {
                // Orphan channels without any remaining active stream stay in the
                // database (history) but are no longer offered to the player.
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public static void afterFetch(SQLiteDatabase db, long id, String etag, String lastModified,
                                  long now, boolean success, String error, int channelCount) {
        ContentValues v = new ContentValues();
        v.put("last_fetch", now);
        if (success) {
            v.put("last_success", now);
            v.put("last_error", "");
            v.put("fail_count", 0);
            v.put("channel_count", channelCount);
            if (etag != null) {
                v.put("etag", etag);
            }
            if (lastModified != null) {
                v.put("last_modified", lastModified);
            }
        } else {
            v.put("last_error", Text.oneLine(error, 300));
        }
        try {
            db.update("sources", v, "id=?", new String[]{String.valueOf(id)});
        } catch (Exception ignored) {
        }
    }

    public static void bumpFailure(SQLiteDatabase db, long id, String error) {
        try {
            db.execSQL("UPDATE sources SET fail_count=fail_count+1, last_error=?, last_fetch=? "
                            + "WHERE id=?",
                    new Object[]{Text.oneLine(error, 300),
                            Long.valueOf(System.currentTimeMillis()), Long.valueOf(id)});
        } catch (Exception ignored) {
        }
    }

    private static Source map(Cursor c) {
        Source s = new Source();
        s.id = c.getLong(0);
        s.url = safe(c.getString(1));
        s.kind = c.isNull(2) ? "m3u" : c.getString(2);
        s.name = safe(c.getString(3));
        s.enabled = c.getInt(4) != 0;
        s.etag = safe(c.getString(5));
        s.lastModified = safe(c.getString(6));
        s.lastFetch = c.getLong(7);
        s.lastSuccess = c.getLong(8);
        s.lastError = safe(c.getString(9));
        s.failCount = c.getInt(10);
        s.channelCount = c.getInt(11);
        s.priority = c.getInt(12);
        s.auto = c.getInt(13) != 0;
        s.parentUrl = safe(c.getString(14));
        if (TextUtils.isEmpty(s.name)) {
            s.name = s.url;
        }
        return s;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
