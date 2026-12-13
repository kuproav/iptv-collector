package com.iptvcollector.db;

import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.core.Logx;

/**
 * Removes the leftovers of sources that were switched off.
 *
 * <p>Turning a source off only flipped {@code sources.enabled}; its channels
 * and streams stayed in the database forever. On the SberBox that kept 10 000
 * channels of the disabled iptv-org world index and 11 300 streams alive, and
 * the health checker spent its whole budget on them while the editorial
 * catalogue waited. The rows also inflated every count on the main screen.</p>
 *
 * <p>Two rules keep the cleanup safe:</p>
 * <ul>
 *   <li>channels of the editorial catalogue and pinned channels are never
 *       removed, and their streams are never touched — a curated channel may
 *       still be playing from a list that was switched off later;</li>
 *   <li>streams with {@code source_id=0} (imported by hand or by an older
 *       build that did not record the source) are kept.</li>
 * </ul>
 */
public final class SourceCleanup {

    /** Set by the sources screen when a source is disabled or deleted. */
    public static final String KV_DIRTY = "sources_dirty";

    private SourceCleanup() {
    }

    /**
     * Deletes streams that belong to disabled sources and the non-curated
     * channels that are left without any stream.
     *
     * @return number of removed channels
     */
    public static int purgeDisabled(SQLiteDatabase db) {
        int streams = 0;
        int channels = 0;
        try {
            streams = db.compileStatement("DELETE FROM streams WHERE source_id>0"
                    + " AND channel_id IN (SELECT id FROM channels"
                    + " WHERE curated=0 AND pinned=0)"
                    + " AND source_id NOT IN (SELECT id FROM sources WHERE enabled=1)")
                    .executeUpdateDelete();
            channels = db.compileStatement("DELETE FROM channels WHERE curated=0 AND pinned=0"
                    + " AND NOT EXISTS(SELECT 1 FROM streams s WHERE s.channel_id=channels.id)")
                    .executeUpdateDelete();
        } catch (Throwable t) {
            Logx.w("sources", "Чистка отключённых источников не удалась: "
                    + t.getClass().getSimpleName());
            return 0;
        }
        if (streams > 0 || channels > 0) {
            Logx.i("sources", "Убрано от отключённых источников: каналов " + channels
                    + ", потоков " + streams);
        }
        return channels;
    }

    /** Marks the database for a cleanup pass on the next collector cycle. */
    public static void markDirty(SQLiteDatabase db) {
        KvDao.put(db, KV_DIRTY, "1");
    }

    /** @return true when a cleanup is pending. */
    public static boolean isDirty(SQLiteDatabase db) {
        return !KvDao.get(db, KV_DIRTY, "").isEmpty();
    }

    public static void clearDirty(SQLiteDatabase db) {
        KvDao.put(db, KV_DIRTY, "");
    }
}
