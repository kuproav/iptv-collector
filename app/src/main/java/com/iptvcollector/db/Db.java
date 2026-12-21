package com.iptvcollector.db;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * SQLite storage. Write-ahead logging with {@code synchronous=NORMAL}: a commit
 * appends to the log without an fsync (the rollback journal used before
 * synced twice per statement, and a health pass makes thousands of them), and
 * readers - /status, the main screen - no longer wait for the collector's
 * write transactions. A power cut can lose the last few commits, never the
 * database; everything stored here is re-derived by the next pass anyway.
 */
public final class Db extends SQLiteOpenHelper {

    public static final String NAME = "iptv.db";
    public static final int VERSION = 6;

    private static volatile Db instance;

    public static Db get(Context context) {
        if (instance == null) {
            synchronized (Db.class) {
                if (instance == null) {
                    instance = new Db(context.getApplicationContext(), NAME);
                }
            }
        }
        return instance;
    }

    /**
     * Opens the same schema under another file name. Only the on-device test
     * suite uses it: it creates a database from scratch and checks that
     * {@link #onCreate} produces every column the code reads. A fresh install
     * that misses a column is exactly how 0.8.0 shipped a broken playlist.
     */
    public static Db open(Context context, String name) {
        return new Db(context.getApplicationContext(), name);
    }

    private Db(Context context, String name) {
        super(context, name, null, VERSION);
        try {
            setWriteAheadLoggingEnabled(true);
        } catch (Throwable ignored) {
            // the rollback journal still works, only slower
        }
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        try {
            db.setForeignKeyConstraintsEnabled(true);
        } catch (Exception ignored) {
        }
        try {
            db.execSQL("PRAGMA synchronous=NORMAL");
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sources ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "url TEXT NOT NULL UNIQUE,"
                + "kind TEXT NOT NULL DEFAULT 'm3u',"
                + "name TEXT,"
                + "enabled INTEGER NOT NULL DEFAULT 1,"
                + "etag TEXT,"
                + "last_modified TEXT,"
                + "last_fetch INTEGER NOT NULL DEFAULT 0,"
                + "last_success INTEGER NOT NULL DEFAULT 0,"
                + "last_error TEXT,"
                + "fail_count INTEGER NOT NULL DEFAULT 0,"
                + "channel_count INTEGER NOT NULL DEFAULT 0,"
                + "priority INTEGER NOT NULL DEFAULT 100,"
                + "auto INTEGER NOT NULL DEFAULT 0,"
                + "parent_url TEXT)");

        db.execSQL("CREATE TABLE channels ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "dedup_key TEXT NOT NULL UNIQUE,"
                + "name TEXT NOT NULL,"
                + "tvg_id TEXT,"
                + "tvg_id_base TEXT,"
                + "tvg_name TEXT,"
                + "logo TEXT,"
                + "group_title TEXT,"
                + "category TEXT NOT NULL DEFAULT 'other',"
                + "language TEXT,"
                + "epg_id TEXT,"
                + "status INTEGER NOT NULL DEFAULT 0,"
                + "preferred_stream_id INTEGER NOT NULL DEFAULT 0,"
                + "last_ok INTEGER NOT NULL DEFAULT 0,"
                + "last_fail INTEGER NOT NULL DEFAULT 0,"
                + "fail_streak INTEGER NOT NULL DEFAULT 0,"
                + "last_check INTEGER NOT NULL DEFAULT 0,"
                + "created INTEGER NOT NULL DEFAULT 0,"
                + "updated INTEGER NOT NULL DEFAULT 0,"
                + "source_id INTEGER NOT NULL DEFAULT 0,"
                + "pinned INTEGER NOT NULL DEFAULT 0,"
                + "slot INTEGER NOT NULL DEFAULT 0,"
                + "is_foreign INTEGER NOT NULL DEFAULT 0,"
                + "curated INTEGER NOT NULL DEFAULT 0)");

        db.execSQL("CREATE TABLE streams ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "channel_id INTEGER NOT NULL,"
                + "source_id INTEGER NOT NULL DEFAULT 0,"
                + "url TEXT NOT NULL,"
                + "url_key TEXT NOT NULL UNIQUE,"
                + "status INTEGER NOT NULL DEFAULT 0,"
                + "last_ok INTEGER NOT NULL DEFAULT 0,"
                + "last_fail INTEGER NOT NULL DEFAULT 0,"
                + "fail_streak INTEGER NOT NULL DEFAULT 0,"
                + "last_checked INTEGER NOT NULL DEFAULT 0,"
                + "latency_ms INTEGER NOT NULL DEFAULT 0,"
                + "content_type TEXT,"
                + "is_hls INTEGER NOT NULL DEFAULT 0,"
                + "height INTEGER NOT NULL DEFAULT 0,"
                + "active INTEGER NOT NULL DEFAULT 1)");

        db.execSQL("CREATE INDEX idx_channels_status ON channels(status)");
        db.execSQL("CREATE INDEX idx_channels_category ON channels(category)");
        db.execSQL("CREATE INDEX idx_channels_last_check ON channels(last_check)");
        db.execSQL("CREATE INDEX idx_streams_channel ON streams(channel_id)");
        db.execSQL("CREATE INDEX idx_streams_status ON streams(status)");

        db.execSQL("CREATE TABLE events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "ts INTEGER NOT NULL,"
                + "level TEXT,"
                + "tag TEXT,"
                + "message TEXT)");
        db.execSQL("CREATE INDEX idx_events_ts ON events(ts)");

        db.execSQL("CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Version 1 is the initial schema. Future migrations go here; data is
        // never dropped automatically so a previously working playlist survives.
        if (oldVersion < 2) {
            // Stable per-channel position in the playlist; 0 means "not yet placed".
            try {
                db.execSQL("ALTER TABLE channels ADD COLUMN slot INTEGER NOT NULL DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
        if (oldVersion < 3) {
            // Foreign channels that belong to a domestic category (sport,
            // nature, travel) are ordered after the Russian ones.
            try {
                db.execSQL("ALTER TABLE channels ADD COLUMN is_foreign INTEGER NOT NULL DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
        if (oldVersion < 4) {
            // Real or guessed vertical resolution, used to prefer HD streams.
            try {
                db.execSQL("ALTER TABLE streams ADD COLUMN height INTEGER NOT NULL DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
        if (oldVersion < 5) {
            // 0.7.4: channels of the editorial catalogue are checked first, so
            // a fresh install shows the whole package in one pass instead of
            // waiting weeks behind thousands of unverified foreign feeds.
            try {
                db.execSQL("ALTER TABLE channels ADD COLUMN curated INTEGER NOT NULL DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
        if (oldVersion < 6) {
            // 0.8.1: onCreate() forgot this column, so a clean install of 0.8.0
            // created a database whose every catalogue query failed with
            // "no such column: curated" and the playlist stayed empty. The
            // statement is repeated here for the databases that were created by
            // that build (user_version 5, no column) and for the ones that
            // already have it (the exception is the duplicate-column error).
            try {
                db.execSQL("ALTER TABLE channels ADD COLUMN curated INTEGER NOT NULL DEFAULT 0");
            } catch (Exception ignored) {
            }
        }
    }
}
