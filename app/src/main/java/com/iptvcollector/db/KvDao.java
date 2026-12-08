package com.iptvcollector.db;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Tiny key/value store for scheduling checkpoints and counters. */
public final class KvDao {

    private KvDao() {
    }

    public static String get(SQLiteDatabase db, String key, String def) {
        Cursor c = null;
        try {
            c = db.query("kv", new String[]{"value"}, "key=?", new String[]{key}, null, null, null);
            if (c.moveToFirst()) {
                String v = c.getString(0);
                return v == null ? def : v;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return def;
    }

    public static long getLong(SQLiteDatabase db, String key, long def) {
        try {
            return Long.parseLong(get(db, key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    public static void put(SQLiteDatabase db, String key, String value) {
        try {
            ContentValues v = new ContentValues();
            v.put("key", key);
            v.put("value", value == null ? "" : value);
            db.insertWithOnConflict("kv", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
        }
    }

    public static void putLong(SQLiteDatabase db, String key, long value) {
        put(db, key, String.valueOf(value));
    }
}
