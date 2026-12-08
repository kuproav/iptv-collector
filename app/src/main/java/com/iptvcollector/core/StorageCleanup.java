package com.iptvcollector.core;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.db.EventDao;

import java.io.File;

/**
 * Keeps the private storage bounded without user action. Runs at the start of
 * every collector cycle, when no download is in progress:
 *
 * <ul>
 *   <li>trims the persistent event log to its row cap;</li>
 *   <li>removes interrupted downloads and stale cache files;</li>
 *   <li>removes temporary files left by an atomic write;</li>
 *   <li>removes the old EPG backup (the guide is validated before publishing,
 *       and a second 7 MB copy is not worth the flash space).</li>
 * </ul>
 */
public final class StorageCleanup {

    /** Cache entries older than this are leftovers from an interrupted job. */
    private static final long CACHE_TTL_MS = 6 * 3600_000L;

    private StorageCleanup() {
    }

    public static void run(Context context, SQLiteDatabase db) {
        try {
            EventDao.trim(db);
        } catch (Throwable ignored) {
        }
        File files = null;
        try {
            files = context.getFilesDir();
        } catch (Throwable ignored) {
        }
        if (files == null) {
            return;
        }
        try {
            // A killed process can leave a half-written guide behind. The
            // collector is not busy here, so the file is never in use.
            delete(new File(PlaylistFiles.cacheDir(context), "epg_download.tmp"));
        } catch (Throwable ignored) {
        }
        try {
            purge(new File(files, "cache"), System.currentTimeMillis() - CACHE_TTL_MS);
        } catch (Throwable ignored) {
        }
        delete(new File(files, "playlist.m3u.tmp"));
        delete(new File(files, "playlist.backup.m3u.tmp"));
        delete(new File(files, "epg.xml.tmp"));
        delete(new File(files, "epg.backup.xml.tmp"));
        // No longer used by EpgManager; free the flash on updated devices.
        delete(new File(files, "epg.backup.xml"));
    }

    /** Deletes files in {@code dir} older than {@code cutoffMs}. */
    static int purge(File dir, long cutoffMs) {
        File[] entries = dir == null ? null : dir.listFiles();
        if (entries == null) {
            return 0;
        }
        int removed = 0;
        for (File entry : entries) {
            if (entry.isDirectory()) {
                removed += purge(entry, cutoffMs);
                continue;
            }
            if (entry.lastModified() < cutoffMs && entry.delete()) {
                removed++;
            }
        }
        return removed;
    }

    private static void delete(File file) {
        try {
            if (file.exists()) {
                file.delete();
            }
        } catch (Throwable ignored) {
        }
    }
}
