package com.iptvcollector.db;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.util.Text;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Persistent event log with a hard row cap so flash usage stays bounded. */
public final class EventDao {

    public static final int MAX_ROWS = 800;
    private static final int TRIM_TO = 400;
    private static int insertsSinceTrim;

    private EventDao() {
    }

    public static void add(SQLiteDatabase db, String level, String tag, String message) {
        try {
            ContentValues v = new ContentValues();
            v.put("ts", System.currentTimeMillis());
            v.put("level", level == null ? "I" : level);
            v.put("tag", Text.oneLine(tag, 32));
            v.put("message", Text.oneLine(message, 500));
            db.insert("events", null, v);
            insertsSinceTrim++;
            if (insertsSinceTrim > 40) {
                insertsSinceTrim = 0;
                trim(db);
            }
        } catch (Exception ignored) {
        }
    }

    public static void trim(SQLiteDatabase db) {
        try {
            int count = 0;
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM events", null);
            if (c.moveToFirst()) {
                count = c.getInt(0);
            }
            c.close();
            if (count > MAX_ROWS) {
                db.execSQL("DELETE FROM events WHERE id IN (SELECT id FROM events ORDER BY id ASC "
                        + "LIMIT " + (count - TRIM_TO) + ")");
            }
        } catch (Exception ignored) {
        }
    }

    public static void clear(SQLiteDatabase db) {
        try {
            db.delete("events", null, null);
        } catch (Exception ignored) {
        }
    }

    public static List<String> list(SQLiteDatabase db, int limit) {
        List<String> out = new ArrayList<String>();
        Cursor c = null;
        SimpleDateFormat fmt = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault());
        try {
            c = db.rawQuery("SELECT ts,level,tag,message FROM events ORDER BY id DESC LIMIT "
                    + Math.max(1, limit), null);
            while (c.moveToNext()) {
                String line = fmt.format(new Date(c.getLong(0))) + " " + c.getString(1) + "/"
                        + c.getString(2) + ": " + c.getString(3);
                out.add(line);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public static int count(SQLiteDatabase db) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COUNT(*) FROM events", null);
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
}
