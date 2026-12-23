package com.iptvcollector.db;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import com.iptvcollector.m3u.M3uEntry;
import com.iptvcollector.util.Categorizer;
import com.iptvcollector.util.Categories;
import com.iptvcollector.util.ChannelNames;
import com.iptvcollector.util.Federal;
import com.iptvcollector.util.Quality;
import com.iptvcollector.util.RussianNames;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Channel rows, de-duplication and validation queues. */
public final class ChannelDao {

    public static final int STATUS_UNKNOWN = 0;
    public static final int STATUS_OK = 1;
    public static final int STATUS_UNAVAILABLE = 2;
    public static final int STATUS_DISABLED = 3;

    private ChannelDao() {
    }

    // ------------------------------------------------------------ identity

    /**
     * Identity key: the canonical name (transliterated, without quality tags)
     * plus a country or time-shift variant; federal channels collapse to their
     * approved slot ("fed:5"), so "Россия К" and "Россия Культура HD" are one
     * row. Loose name matching is deliberate: the same channel arrives in
     * Cyrillic from the provider and in Latin from public lists.
     *
     * <p>The name is normalized exactly as the row stores it - provider marks
     * removed and the Russian spelling restored - because the same function
     * keys existing rows during a migration. Computing the key from the raw
     * Latin name while storing the Cyrillic one made every later import create
     * a second, streamless channel ("Crimea 24" next to "Крым 24").</p>
     */
    public static String dedupKey(M3uEntry e) {
        String name = RussianNames.apply(Text.stripMarkers(Text.trim(e.displayName())), e.tvgId);
        String key = ChannelNames.identity(name, e.tvgId);
        if (key.length() < 3 || isGenericName(key)) {
            return "";
        }
        return "c:" + key;
    }

    private static boolean isGenericName(String key) {
        String[] generic = {"tv", "тв", "канал", "channel", "live", "прямой эфир",
                "тест", "test", "hd", "music", "кино", "спорт", "новости", "радио",
                "stream", "radio"};
        for (String g : generic) {
            if (key.equals(g)) {
                return true;
            }
        }
        return false;
    }

    /** True when this exact stream already has a row (its url_key is unique). */
    private static boolean streamUrlTaken(SQLiteDatabase db, String urlKey) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT 1 FROM streams WHERE url_key=?",
                    new String[]{urlKey});
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    // -------------------------------------------------------------- upsert

    /** Reusable prepared statements for fast bulk import. */
    public static final class Session implements Closeable {
        private final SQLiteDatabase db;
        private final SQLiteStatement insChannel;
        private final SQLiteStatement updChannel;
        private final SQLiteStatement insStream;
        private final SQLiteStatement actStream;
        private final SQLiteStatement setPreferred;
        private final SQLiteStatement updStreamHeight;
        private final SQLiteStatement updStreamUrl;

        public int created;
        public int updated;
        public int streamsAdded;
        public int streamsSeen;
        public int entriesAccepted;
        public int skipped;

        public Session(SQLiteDatabase db) {
            this.db = db;
            insChannel = db.compileStatement("INSERT INTO channels(dedup_key,name,tvg_id,"
                    + "tvg_id_base,tvg_name,logo,group_title,category,language,epg_id,status,"
                    + "preferred_stream_id,created,updated,source_id,last_check,is_foreign) "
                    + "VALUES(?,?,?,?,?,?,?,?,?,?,0,0,?,?,?,0,?)");
            updChannel = db.compileStatement("UPDATE channels SET name=?,tvg_name=?,logo=?,"
                    + "group_title=?,category=?,language=?,tvg_id=?,tvg_id_base=?,epg_id=?,"
                    + "updated=?,is_foreign=? WHERE id=?");
            insStream = db.compileStatement("INSERT OR IGNORE INTO streams(channel_id,source_id,"
                    + "url,url_key,status,active,fail_streak,height) VALUES(?,?,?,?,0,1,0,?)");
            actStream = db.compileStatement("UPDATE streams SET active=1 WHERE id=?");
            setPreferred = db.compileStatement("UPDATE channels SET preferred_stream_id=? "
                    + "WHERE id=? AND preferred_stream_id=0");
            updStreamHeight = db.compileStatement("UPDATE streams SET height=? "
                    + "WHERE id=? AND height<?");
            updStreamUrl = db.compileStatement("UPDATE streams SET url=?, active=1 WHERE id=?");
        }

        /** @return true when the entry was accepted */
        public boolean upsert(M3uEntry e, long sourceId, String sourceUrl, long now) {
            String key = dedupKey(e);
            if (key.isEmpty() || !Urls.isHttp(e.url)) {
                skipped++;
                return false;
            }
            String name = Text.trim(e.displayName());
            if (name.isEmpty()) {
                skipped++;
                return false;
            }
            // Time-shifted copies advertise the channel's full resolution but
            // play another hour; they must not become channels or mirrors.
            if (Urls.isTimeShift(e.url) || ChannelNames.isShiftName(name)) {
                skipped++;
                return false;
            }
            // Circled provider marks ("НТВ Ⓢ") are playlist noise, not a name.
            name = Text.stripMarkers(name);
            // Channels whose picture is black for every player are dropped at
            // the door, never imported or validated.
            if (Categorizer.isBlacklisted(name, e.group)) {
                skipped++;
                return false;
            }
            // Russian channels published in Latin get their native name BEFORE
            // categorization, so the Cyrillic federal aliases ("Домашний",
            // "Пятый канал") are matched too. dedup_key is computed from the
            // same canonical name (see dedupKey), so a re-import finds this row
            // instead of creating a Latin twin. A tvg-id that names another
            // country is never renamed ("NTV" from Albania).
            name = RussianNames.apply(name, e.tvgId);
            String language = Categorizer.detectLanguage(name, e.group, sourceUrl);
            String category = Categorizer.categorize(name, e.group, language, Text.trim(e.tvgId));
            // approved federal twenty always wins its category regardless of
            // what the source playlist grouped it as (Матч ТВ is "sports" in
            // iptv-org but must sit in the federal block); the tvg-id country
            // guard keeps foreign namesakes out
            if (Federal.indexOf(name, e.tvgId) >= 0) {
                category = Categories.RU_FEDERAL;
            }
            // foreign sport/docu channels join the domestic category, ordered last
            int foreignFlag = Categorizer.isForeign(name, e.group, language, Text.trim(e.tvgId))
                    && (Categories.SPORTS.equals(category) || Categories.EDU_DOC.equals(category))
                    ? 1 : 0;
            String tvgBase = Text.tvgIdBase(e.tvgId);
            String tvgName = Text.trim(e.tvgName);
            String logo = Text.trim(e.logo);
            String group = Text.trim(e.group);
            long channelId = -1;
            boolean existed = false;
            Cursor c = null;
            String oldName = "", oldTvgName = "", oldLogo = "", oldGroup = "", oldCategory = "",
                    oldLanguage = "", oldTvgId = "", oldTvgBase = "";
            try {
                c = db.rawQuery("SELECT id,name,tvg_name,logo,group_title,category,language,"
                        + "tvg_id,tvg_id_base FROM channels WHERE dedup_key=?",
                        new String[]{key});
                if (c != null && c.moveToFirst()) {
                    existed = true;
                    channelId = c.getLong(0);
                    oldName = safe(c.getString(1));
                    oldTvgName = safe(c.getString(2));
                    oldLogo = safe(c.getString(3));
                    oldGroup = safe(c.getString(4));
                    oldCategory = safe(c.getString(5));
                    oldLanguage = safe(c.getString(6));
                    oldTvgId = safe(c.getString(7));
                    oldTvgBase = safe(c.getString(8));
                }
            } catch (Exception ex) {
                // fall through to insert
            } finally {
                if (c != null) {
                    c.close();
                }
            }
            String urlKey = Urls.streamKey(e.url);
            // A new channel whose URL is already a mirror of another row is an
            // alias ("RBK-TV" next to "РБК"), not a channel. The UNIQUE
            // url_key refuses its stream, which used to leave an empty row
            // whose preferred stream pointed at the other channel - a second
            // playlist entry for the same feed. The feed is already reachable
            // under the name that owns it.
            if (!existed && streamUrlTaken(db, urlKey)) {
                skipped++;
                return false;
            }
            // A federal channel can never be demoted by a timeshift variant:
            // iptv-org publishes "Mir.ru@Kazakhstan" and "Carousel.ru@Plus4"
            // under the same tvg-id base, hence the same dedup row, so the
            // last imported variant used to hide the channel as foreign.
            if (existed && Categories.RU_FEDERAL.equals(oldCategory)
                    && (Categories.INTERNATIONAL.equals(category)
                    || Categories.RELIGION.equals(category))) {
                category = Categories.RU_FEDERAL;
            }
            try {
                if (!existed) {
                    insChannel.clearBindings();
                    insChannel.bindString(1, key);
                    insChannel.bindString(2, name);
                    insChannel.bindString(3, Text.trim(e.tvgId));
                    insChannel.bindString(4, tvgBase);
                    insChannel.bindString(5, tvgName);
                    insChannel.bindString(6, logo);
                    insChannel.bindString(7, group);
                    insChannel.bindString(8, category);
                    insChannel.bindString(9, language);
                    insChannel.bindString(10, tvgBase);
                    insChannel.bindLong(11, now);
                    insChannel.bindLong(12, now);
                    insChannel.bindLong(13, sourceId);
                    insChannel.bindLong(14, foreignFlag);
                    channelId = insChannel.executeInsert();
                    created++;
                } else {
                    // The same channel comes in several spellings; keep the
                    // best one for the viewer instead of the first imported.
                    boolean betterName = ChannelNames.score(name, e.tvgId)
                            > ChannelNames.score(oldName, oldTvgId);
                    boolean changed = (betterName || oldName.isEmpty())
                            && !name.equals(oldName);
                    changed = changed || !tvgName.equals(oldTvgName)
                            || !logo.equals(oldLogo)
                            || !group.equals(oldGroup)
                            || !category.equals(oldCategory)
                            || !language.equals(oldLanguage)
                            || !Text.trim(e.tvgId).equals(oldTvgId)
                            || !tvgBase.equals(oldTvgBase);
                    if (changed) {
                        updChannel.clearBindings();
                        updChannel.bindString(1, betterName || oldName.isEmpty() ? name : oldName);
                        updChannel.bindString(2, tvgName.isEmpty() ? oldTvgName : tvgName);
                        updChannel.bindString(3, logo.isEmpty() ? oldLogo : logo);
                        updChannel.bindString(4, group.isEmpty() ? oldGroup : group);
                        updChannel.bindString(5, category);
                        updChannel.bindString(6, language.isEmpty() ? oldLanguage : language);
                        updChannel.bindString(7,
                                Text.trim(e.tvgId).isEmpty() ? oldTvgId : Text.trim(e.tvgId));
                        updChannel.bindString(8, tvgBase.isEmpty() ? oldTvgBase : tvgBase);
                        updChannel.bindString(9, tvgBase.isEmpty() ? oldTvgBase : tvgBase);
                        updChannel.bindLong(10, now);
                        updChannel.bindLong(11, foreignFlag);
                        updChannel.bindLong(12, channelId);
                        updChannel.execute();
                        updated++;
                    }
                }
            } catch (Exception ex) {
                skipped++;
                return false;
            }

            // stream
            // A "(1080p)" / "[HD]" label in the playlist is a quality hint that
            // survives even when the stream is plain MPEG-TS and no HLS master
            // playlist can be parsed. A real measurement overrides it later.
            int guessHeight = Quality.fromName(e.displayName());
            long streamId = -1;
            Cursor sc = null;
            try {
                sc = db.rawQuery("SELECT id FROM streams WHERE url_key=?",
                        new String[]{urlKey});
                if (sc != null && sc.moveToFirst()) {
                    streamId = sc.getLong(0);
                    actStream.clearBindings();
                    actStream.bindLong(1, streamId);
                    actStream.execute();
                    // A signed URL changes with every fetch; keep one row and
                    // refresh its token instead of inserting a mirror each day.
                    updStreamUrl.clearBindings();
                    updStreamUrl.bindString(1, e.url);
                    updStreamUrl.bindLong(2, streamId);
                    updStreamUrl.execute();
                    if (guessHeight > 0) {
                        updStreamHeight.clearBindings();
                        updStreamHeight.bindLong(1, guessHeight);
                        updStreamHeight.bindLong(2, streamId);
                        updStreamHeight.bindLong(3, guessHeight);
                        updStreamHeight.execute();
                    }
                    streamsSeen++;
                }
            } catch (Exception ignored) {
            } finally {
                if (sc != null) {
                    sc.close();
                }
            }
            if (streamId <= 0) {
                try {
                    insStream.clearBindings();
                    insStream.bindLong(1, channelId);
                    insStream.bindLong(2, sourceId);
                    insStream.bindString(3, e.url);
                    insStream.bindString(4, urlKey);
                    insStream.bindLong(5, guessHeight);
                    long inserted = insStream.executeInsert();
                    if (inserted > 0) {
                        streamId = inserted;
                        streamsAdded++;
                    }
                } catch (Exception ignored) {
                }
            }
            if (streamId > 0) {
                try {
                    // Importing a playlist must not point a channel that has a
                    // verified working stream to an unverified URL. Otherwise
                    // the last source in the fetch order always wins and a
                    // dead link displaces a stream that plays.
                    if (!hasWorkingStream(db, channelId, streamId)) {
                        setPreferred.clearBindings();
                        setPreferred.bindLong(1, streamId);
                        setPreferred.bindLong(2, channelId);
                        setPreferred.execute();
                    }
                } catch (Exception ignored) {
                }
            }
            entriesAccepted++;
            return true;
        }

        /** @return true when the channel already has a verified stream other than this one */
        private static boolean hasWorkingStream(SQLiteDatabase db, long channelId, long streamId) {
            Cursor c = null;
            try {
                c = db.rawQuery("SELECT 1 FROM streams WHERE channel_id=? AND status=1 AND id<>?"
                        + " LIMIT 1",
                        new String[]{String.valueOf(channelId), String.valueOf(streamId)});
                return c.moveToFirst();
            } catch (Exception ignored) {
                return false;
            } finally {
                if (c != null) {
                    c.close();
                }
            }
        }

        @Override
        public void close() {
            closeQuietly(insChannel);
            closeQuietly(updChannel);
            closeQuietly(insStream);
            closeQuietly(actStream);
            closeQuietly(setPreferred);
            closeQuietly(updStreamHeight);
            closeQuietly(updStreamUrl);
        }

        private static void closeQuietly(SQLiteStatement s) {
            if (s != null) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    // ----------------------------------------------------------- queries

    private static final String PLAYLIST_ORDER =
            " ORDER BY CASE WHEN c.slot>0 THEN 0 ELSE 1 END,"
                    + " CASE WHEN c.slot>0 THEN c.slot ELSE 2147483647 END,"
                    + " CASE c.category"
                    + " WHEN 'ru_federal' THEN 0 WHEN 'movies' THEN 1 WHEN 'music' THEN 2"
                    + " WHEN 'kids' THEN 3 WHEN 'sports' THEN 4 WHEN 'ru_news' THEN 5"
                    + " WHEN 'entertainment' THEN 6 WHEN 'edu_doc' THEN 7"
                    + " WHEN 'international' THEN 8 WHEN 'religion' THEN 10"
                    + " WHEN 'ru_regional' THEN 11 ELSE 9 END,"
                    + " CASE WHEN c.language='ru' THEN 0 ELSE 1 END,"
                    + " c.name COLLATE NOCASE, c.id";

    /**
     * Categories removed by the "clean playlist" switch. ifnull() keeps rows
     * with an empty category visible: "NULL NOT IN (...)" is NULL in SQLite,
     * so such a channel would silently disappear from the playlist and from
     * the health queue forever.
     */
    public static final String HIDDEN_FILTER =
            " AND ifnull(c.category,'') NOT IN ('international','religion')";

    /** Available channels joined with their preferred stream. */
    public static List<Channel> playlistRows(SQLiteDatabase db, int limit, boolean hideForeign) {
        return playlistQuery(db, limit, true, hideForeign);
    }

    /** All channels that have a preferred stream, regardless of health. */
    public static List<Channel> allRows(SQLiteDatabase db, int limit, boolean hideForeign) {
        return playlistQuery(db, limit, false, hideForeign);
    }

    private static List<Channel> playlistQuery(SQLiteDatabase db, int limit, boolean onlyOk,
                                               boolean hideForeign) {
        List<Channel> out = new ArrayList<Channel>();
        Cursor c = null;
        try {
            String where = onlyOk ? " WHERE c.status=1 AND s.status=1 AND s.active=1"
                    : " WHERE s.active=1 AND c.status<>3";
            if (hideForeign) {
                where += HIDDEN_FILTER;
            }
            c = db.rawQuery("SELECT c.id,c.name,c.tvg_id_base,c.tvg_name,c.logo,c.category,"
                    + "c.language,s.url,c.preferred_stream_id,c.status,c.slot,c.is_foreign,"
                    + "s.height,s.latency_ms,s.fail_streak,s.last_ok"
                    + " FROM channels c JOIN streams s ON s.id=c.preferred_stream_id"
                    + where + PLAYLIST_ORDER + " LIMIT " + Math.max(1, limit), null);
            while (c.moveToNext()) {
                Channel ch = new Channel();
                ch.id = c.getLong(0);
                ch.name = safe(c.getString(1));
                ch.tvgIdBase = safe(c.getString(2));
                ch.tvgName = safe(c.getString(3));
                ch.logo = safe(c.getString(4));
                ch.category = safe(c.getString(5));
                ch.language = safe(c.getString(6));
                ch.streamUrl = safe(c.getString(7));
                ch.preferredStreamId = c.getLong(8);
                ch.status = c.getInt(9);
                ch.slot = c.getInt(10);
                ch.isForeign = c.getInt(11);
                ch.streamHeight = c.getInt(12);
                ch.streamLatency = c.getLong(13);
                ch.streamFailStreak = c.getInt(14);
                ch.streamLastOk = c.getLong(15);
                out.add(ch);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    /** Channels due for a health check. */
    public static List<Channel> due(SQLiteDatabase db, long beforeMs, int limit,
                                   boolean onlyUnavailable, boolean hideForeign) {
        return due(db, beforeMs, limit, onlyUnavailable, hideForeign, false);
    }

    /**
     * @param curatedOnly when the editorial catalogue is active only its
     *                    channels can reach the playlist, so only they are
     *                    worth a health check; the other rows stay in the
     *                    database as candidates and cost no traffic
     */
    public static List<Channel> due(SQLiteDatabase db, long beforeMs, int limit,
                                   boolean onlyUnavailable, boolean hideForeign,
                                   boolean curatedOnly) {
        List<Channel> out = new ArrayList<Channel>();
        Cursor c = null;
        try {
            String hidden = hideForeign ? HIDDEN_FILTER : "";
            String sql = "SELECT c.id,c.name,c.category,c.language,c.status,"
                    + "c.preferred_stream_id,c.fail_streak,s.id,s.url,s.fail_streak,s.status"
                    + " FROM channels c LEFT JOIN streams s ON s.id=c.preferred_stream_id"
                    + " WHERE c.last_check<=? AND c.pinned=0"
                    + " AND (s.id IS NULL OR s.active=1 OR c.curated=1)"
                    + hidden
                    + (curatedOnly ? " AND c.curated=1" : "")
                    + (onlyUnavailable ? " AND c.status<>1" : "")
                    + " ORDER BY CASE WHEN c.curated=1 THEN 0 ELSE 1 END,"
                    + " CASE WHEN c.last_check=0 THEN 0 ELSE 1 END,"
                    + " CASE WHEN c.language='ru' THEN 0 ELSE 1 END,"
                    + " CASE c.category"
                    + " WHEN 'ru_federal' THEN 0 WHEN 'ru_regional' THEN 1 WHEN 'ru_news' THEN 2"
                    + " WHEN 'sports' THEN 3 WHEN 'movies' THEN 4 WHEN 'kids' THEN 5"
                    + " WHEN 'entertainment' THEN 6 WHEN 'music' THEN 7 WHEN 'edu_doc' THEN 8"
                    + " ELSE 9 END,"
                    + " c.last_check ASC, c.id ASC"
                    + " LIMIT " + Math.max(1, limit);
            c = db.rawQuery(sql, new String[]{String.valueOf(beforeMs)});
            while (c.moveToNext()) {
                Channel ch = new Channel();
                ch.id = c.getLong(0);
                ch.name = safe(c.getString(1));
                ch.category = safe(c.getString(2));
                ch.language = safe(c.getString(3));
                ch.status = c.getInt(4);
                ch.preferredStreamId = c.getLong(5);
                ch.failStreak = c.getInt(6);
                ch.streamId = c.getLong(7);
                ch.streamUrl = safe(c.getString(8));
                ch.streamFailStreak = c.getInt(9);
                ch.streamStatus = c.getInt(10);
                out.add(ch);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    /** Number of channels still waiting for a health check. */
    public static int countDue(SQLiteDatabase db, long beforeMs, boolean onlyUnavailable,
                               boolean hideForeign) {
        return countDue(db, beforeMs, onlyUnavailable, hideForeign, false);
    }

    public static int countDue(SQLiteDatabase db, long beforeMs, boolean onlyUnavailable,
                               boolean hideForeign, boolean curatedOnly) {
        String hidden = hideForeign ? HIDDEN_FILTER : "";
        String sql = "SELECT COUNT(*) FROM channels c"
                + " LEFT JOIN streams s ON s.id=c.preferred_stream_id"
                + " WHERE c.last_check<=? AND c.pinned=0"
                + " AND (s.id IS NULL OR s.active=1 OR c.curated=1)"
                + hidden
                + (curatedOnly ? " AND c.curated=1" : "")
                + (onlyUnavailable ? " AND c.status<>1" : "");
        Cursor c = null;
        try {
            c = db.rawQuery(sql, new String[]{String.valueOf(beforeMs)});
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

    public static void afterCheck(SQLiteDatabase db, long channelId, long now, boolean ok,
                                  long streamId, int channelFailStreak, int channelStatus) {
        try {
            String sql = "UPDATE channels SET last_check=?, status=?, fail_streak=?,"
                    + (ok ? " last_ok=?, preferred_stream_id=?," : " last_fail=?,")
                    + " updated=? WHERE id=?";
            Object[] args = ok
                    ? new Object[]{Long.valueOf(now), Long.valueOf(channelStatus),
                    Long.valueOf(channelFailStreak), Long.valueOf(now), Long.valueOf(streamId),
                    Long.valueOf(now), Long.valueOf(channelId)}
                    : new Object[]{Long.valueOf(now), Long.valueOf(channelStatus),
                    Long.valueOf(channelFailStreak), Long.valueOf(now), Long.valueOf(now),
                    Long.valueOf(channelId)};
            db.execSQL(sql, args);
        } catch (Exception ignored) {
        }
    }

    /** Marks a channel as looked at without changing what is known about it. */
    public static void touch(SQLiteDatabase db, long channelId, long now) {
        try {
            db.execSQL("UPDATE channels SET last_check=? WHERE id=?",
                    new Object[]{Long.valueOf(now), Long.valueOf(channelId)});
        } catch (Exception ignored) {
        }
    }

    public static void promoteStream(SQLiteDatabase db, long channelId, long streamId, long now) {
        try {
            db.execSQL("UPDATE channels SET preferred_stream_id=?, status=1, fail_streak=0,"
                    + " last_ok=?, updated=? WHERE id=?",
                    new Object[]{streamId, now, now, channelId});
        } catch (Exception ignored) {
        }
    }

    /**
     * Re-points channels at a verified mirror when their preferred stream is no
     * longer verified.
     *
     * <p>The playlist only publishes a channel whose preferred stream passed a
     * check. One bad pass on that URL - a wake-up before DNS was ready is
     * enough - therefore dropped a channel that still had dozens of working
     * mirrors, even though the channel itself was marked available. The
     * preferred stream is repaired here, so the channel keeps its place in the
     * playlist instead of disappearing.
     *
     * @return number of channels whose preferred stream was replaced
     */
    public static int repairPreferred(SQLiteDatabase db, long now) {
        List<Long> ids = new ArrayList<Long>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT c.id FROM channels c"
                    + " LEFT JOIN streams p ON p.id=c.preferred_stream_id"
                    + " WHERE (p.id IS NULL OR p.active=0 OR p.status<>1)"
                    + " AND EXISTS(SELECT 1 FROM streams m WHERE m.channel_id=c.id"
                    + " AND m.active=1 AND m.status=1)"
                    + " ORDER BY c.id", null);
            while (c.moveToNext()) {
                ids.add(c.getLong(0));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        int repaired = 0;
        for (Long id : ids) {
            Stream best = StreamDao.bestLive(db, id.longValue());
            if (best == null) {
                continue;
            }
            promoteStream(db, id.longValue(), best.id, now);
            repaired++;
        }
        return repaired;
    }

    /** Persists the stable playlist position of a channel. */
    public static void updateSlot(SQLiteDatabase db, long channelId, int slot) {
        try {
            db.execSQL("UPDATE channels SET slot=? WHERE id=?",
                    new Object[]{Integer.valueOf(slot), Long.valueOf(channelId)});
        } catch (Exception ignored) {
        }
    }

    /**
     * Attaches a mirror to an already identified channel. Unlike
     * {@link Session#upsert} it does not derive the channel identity from the
     * name, so short names ("Ю", "ЧЕ!") and Latin brands keep their mirror
     * instead of being rejected by the generic-name guard.
     *
     * @return true when a new stream row was inserted
     */
    public static boolean addStream(SQLiteDatabase db, long channelId, String url, long sourceId) {
        if (channelId <= 0 || !Urls.isHttp(url)) {
            return false;
        }
        String key = Urls.key(url);
        if (key.isEmpty()) {
            return false;
        }
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT id FROM streams WHERE url_key=?", new String[]{key});
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                db.execSQL("UPDATE streams SET active=1, channel_id=?, source_id=? WHERE id=?",
                        new Object[]{Long.valueOf(channelId), Long.valueOf(sourceId),
                                Long.valueOf(id)});
                return false;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        try {
            db.execSQL("INSERT INTO streams(channel_id,source_id,url,url_key,is_hls,active)"
                            + " VALUES(?,?,?,?,1,1)",
                    new Object[]{Long.valueOf(channelId), Long.valueOf(sourceId), url, key});
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int total(SQLiteDatabase db) {
        return scalar(db, "SELECT COUNT(*) FROM channels");
    }

    public static int countByStatus(SQLiteDatabase db, int status) {
        return scalar(db, "SELECT COUNT(*) FROM channels WHERE status=" + status);
    }

    /**
     * Health of the editorial catalogue only. The main screen used to show the
     * all-database numbers ("доступно 342" next to a 108-channel playlist)
     * because a few thousand junk rows were still counted. These counters are
     * what the household actually sees.
     */
    public static int countCuratedByStatus(SQLiteDatabase db, int status) {
        return scalar(db, "SELECT COUNT(*) FROM channels WHERE curated=1 AND status=" + status);
    }

    /** @return channels currently flagged as belonging to the catalogue. */
    public static int countCurated(SQLiteDatabase db) {
        return scalar(db, "SELECT COUNT(*) FROM channels WHERE curated=1");
    }

    /** Category totals for the catalogue channels only. */
    public static Map<String, int[]> categoryStatsCurated(SQLiteDatabase db) {
        Map<String, int[]> out = new LinkedHashMap<String, int[]>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT category, COUNT(*), SUM(CASE WHEN status=1 THEN 1 ELSE 0 END)"
                    + " FROM channels WHERE curated=1 GROUP BY category", null);
            while (c.moveToNext()) {
                out.put(safe(c.getString(0)), new int[]{c.getInt(1), c.getInt(2)});
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public static Map<String, int[]> categoryStats(SQLiteDatabase db) {
        Map<String, int[]> out = new LinkedHashMap<String, int[]>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT category, COUNT(*), SUM(CASE WHEN status=1 THEN 1 ELSE 0 END)"
                    + " FROM channels GROUP BY category", null);
            while (c.moveToNext()) {
                out.put(safe(c.getString(0)), new int[]{c.getInt(1), c.getInt(2)});
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public static int sourceChannelCount(SQLiteDatabase db, long sourceId) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COUNT(DISTINCT channel_id) FROM streams WHERE source_id=?",
                    new String[]{String.valueOf(sourceId)});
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

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
