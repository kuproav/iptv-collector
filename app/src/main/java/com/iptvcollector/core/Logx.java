package com.iptvcollector.core;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import com.iptvcollector.db.Db;
import com.iptvcollector.db.EventDao;

import java.util.List;

/** Logging to logcat, the persistent event table and the UI progress line. */
public final class Logx {

    private static final String TAG = "IPTVCollector";
    private static volatile Context app;
    private static volatile String progress = "";
    private static volatile long progressAt;
    private static volatile String lastError = "";

    private Logx() {
    }

    public static void init(Context context) {
        app = context.getApplicationContext();
    }

    public static void i(String tag, String message) {
        Log.i(TAG, tag + ": " + message);
        write("I", tag, message);
    }

    public static void w(String tag, String message) {
        Log.w(TAG, tag + ": " + message);
        write("W", tag, message);
    }

    public static void e(String tag, String message) {
        Log.e(TAG, tag + ": " + message);
        lastError = tag + ": " + message;
        write("E", tag, message);
    }

    private static void write(String level, String tag, String message) {
        final Context c = app;
        if (c == null) {
            return;
        }
        try {
            SQLiteDatabase db = Db.get(c).getWritableDatabase();
            EventDao.add(db, level, tag, message);
        } catch (Throwable ignored) {
            // logging must never break the collector
        }
    }

    public static void progress(String message) {
        progress = message == null ? "" : message;
        progressAt = System.currentTimeMillis();
    }

    public static String progress() {
        if (progressAt == 0) {
            return "";
        }
        // hide stale progress after 10 minutes
        if (System.currentTimeMillis() - progressAt > 10 * 60 * 1000L) {
            return "";
        }
        return progress;
    }

    public static String lastError() {
        return lastError;
    }

    public static List<String> tail(Context c, int limit) {
        try {
            return EventDao.list(Db.get(c).getReadableDatabase(), limit);
        } catch (Throwable t) {
            return java.util.Collections.emptyList();
        }
    }

    public static void clear(Context c) {
        try {
            EventDao.clear(Db.get(c).getWritableDatabase());
        } catch (Throwable ignored) {
        }
    }
}
