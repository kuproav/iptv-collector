package com.iptvcollector.core;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.KvDao;
import com.iptvcollector.db.StreamDao;
import com.iptvcollector.util.CuratedCatalogue;
import com.iptvcollector.util.HiddenChannels;

import java.util.LinkedHashMap;
import java.util.Map;

/** Aggregated numbers for the main screen and /status endpoint. */
public final class Stats {

    public int total;
    public int available;
    public int unavailable;
    public int unknown;
    /** Size of the editorial catalogue shipped in the APK. */
    public int curatedTotal;
    /** Channels flagged as catalogue members, whatever their health. */
    public int curatedKnown;
    public int curatedAvailable;
    public int curatedUnavailable;
    public int curatedUnknown;
    /** Catalogue channels in the database that this household has hidden. */
    public int hidden;
    public int streams;
    public int streamsOk;
    public int sourcesTotal;
    public int sourcesEnabled;
    public int sourcesOk;
    public long lastSourceUpdate;
    public long lastValidation;
    public long lastPlaylistTime;
    public int playlistCount;
    public boolean playlistExists;
    public boolean epgExists;
    public long epgTime;
    public int epgProgrammes;
    public boolean serviceRunning;
    public String progress = "";
    public Map<String, int[]> byCategory = new LinkedHashMap<String, int[]>();
    public Map<String, int[]> byCategoryCurated = new LinkedHashMap<String, int[]>();

    /** Registry size is fixed for the life of the process (it lives in the APK). */
    private static volatile int registrySize = -1;

    public static Stats load(Context c) {
        Stats s = new Stats();
        SQLiteDatabase db = Db.get(c).getReadableDatabase();
        s.total = ChannelDao.total(db);
        s.available = ChannelDao.countByStatus(db, ChannelDao.STATUS_OK);
        s.unavailable = ChannelDao.countByStatus(db, ChannelDao.STATUS_UNAVAILABLE);
        s.unknown = ChannelDao.countByStatus(db, ChannelDao.STATUS_UNKNOWN);
        int size = registrySize;
        if (size < 0) {
            try {
                size = CuratedCatalogue.load(c).size();
            } catch (Throwable ignored) {
                size = 0;
            }
            registrySize = size;
        }
        s.curatedTotal = size;
        s.curatedKnown = ChannelDao.countCurated(db);
        s.curatedAvailable = ChannelDao.countCuratedByStatus(db, ChannelDao.STATUS_OK);
        s.curatedUnavailable = ChannelDao.countCuratedByStatus(db,
                ChannelDao.STATUS_UNAVAILABLE);
        s.curatedUnknown = ChannelDao.countCuratedByStatus(db, ChannelDao.STATUS_UNKNOWN);
        String hiddenText = KvDao.get(db, HiddenChannels.KV, "");
        if (!hiddenText.isEmpty()) {
            s.hidden = CollectorEngine.hiddenIds(db, CuratedCatalogue.load(c),
                    HiddenChannels.parse(hiddenText)).size();
        }
        s.streams = StreamDao.countAll(db);
        s.streamsOk = StreamDao.countOk(db);
        s.byCategory = ChannelDao.categoryStats(db);
        s.byCategoryCurated = ChannelDao.categoryStatsCurated(db);
        s.lastLastSource(db);
        s.lastValidation = KvDao.getLong(db, CollectorEngine.KV_LAST_VALIDATION, 0);
        s.lastPlaylistTime = KvDao.getLong(db, PlaylistGenerator.KV_LAST_TIME, 0);
        s.playlistCount = (int) KvDao.getLong(db, PlaylistGenerator.KV_LAST_COUNT, 0);
        s.epgTime = KvDao.getLong(db, EpgManager.KV_EPG_TIME, 0);
        s.epgProgrammes = (int) KvDao.getLong(db, EpgManager.KV_EPG_COUNT, 0);
        s.playlistExists = PlaylistFiles.playlist(c).length() > 0;
        s.epgExists = PlaylistFiles.epg(c).length() > 0;
        s.serviceRunning = ServiceState.isRunning() || Config.enabled(c);
        s.progress = Logx.progress();
        return s;
    }

    private void lastLastSource(SQLiteDatabase db) {
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT COUNT(*), SUM(enabled), "
                    + "SUM(CASE WHEN last_success>0 THEN 1 ELSE 0 END), MAX(last_success) FROM sources",
                    null);
            if (c.moveToFirst()) {
                sourcesTotal = c.getInt(0);
                sourcesEnabled = c.getInt(1);
                sourcesOk = c.getInt(2);
                lastSourceUpdate = c.getLong(3);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    public String playlistUrl(Context c) {
        return "http://127.0.0.1:" + Config.port(c) + "/playlist.m3u";
    }

    public String epgUrl(Context c) {
        return "http://127.0.0.1:" + Config.port(c) + "/epg.xml";
    }
}
