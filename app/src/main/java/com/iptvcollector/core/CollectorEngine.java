package com.iptvcollector.core;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.Base64;

import com.iptvcollector.db.Channel;
import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.KvDao;
import com.iptvcollector.db.Source;
import com.iptvcollector.db.SourceCleanup;
import com.iptvcollector.db.SourceDao;
import com.iptvcollector.db.Stream;
import com.iptvcollector.db.StreamDao;
import com.iptvcollector.health.LinkGauge;
import com.iptvcollector.health.StreamChecker;
import com.iptvcollector.core.LogoStore;import com.iptvcollector.m3u.M3uEntry;
import com.iptvcollector.m3u.M3uParser;
import com.iptvcollector.net.Net;
import com.iptvcollector.providers.VkCatalog;
import com.iptvcollector.util.HiddenChannels;
import com.iptvcollector.util.Evening;
import com.iptvcollector.util.Categorizer;
import com.iptvcollector.util.Categories;
import com.iptvcollector.util.ChannelNames;
import com.iptvcollector.util.CuratedCatalogue;
import com.iptvcollector.util.AtomicFiles;
import com.iptvcollector.util.Federal;
import com.iptvcollector.util.GuideNames;
import com.iptvcollector.util.Logos;
import com.iptvcollector.util.Quality;
import com.iptvcollector.util.RussianNames;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.NetworkInterface;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Orchestrates source refresh, stream validation, alternative selection,
 * playlist generation and EPG refresh. Runs on a single background thread.
 */
public final class CollectorEngine {

    public static final String KV_NEXT_REFRESH = "next_refresh";
    public static final String KV_NEXT_VALIDATE = "next_validate";
    public static final String KV_NEXT_RETRY = "next_retry";
    public static final String KV_NEXT_EPG = "next_epg";
    public static final String KV_LAST_VALIDATION = "last_validation";
    public static final String KV_LAST_SOURCE_REFRESH = "last_source_refresh";
    public static final String KV_LAST_RUN = "last_run";
    public static final String KV_SOURCES_SEEDED = "sources_seeded";

    private static final long SOURCE_MAX_BYTES = 14L * 1024 * 1024;
    private static final int MAX_ENTRIES_PER_SOURCE = 20000;
    private static final long INDEX_MAX_BYTES = 3L * 1024 * 1024;
    private static final int MAX_DISCOVERED = 12;
    private static final String KV_LOGOS_FIX_NEXT = "logos_fix_next";
    private static final long LOGOS_FIX_EVERY_MS = 24 * 3600_000L;
    /** Consecutive "the box is offline" results that end a validation pass. */
    private static final int OUTAGE_ABORT = 4;

    /**
     * drm-play.com sits behind a browser check: its frontend answers 403 to the
     * collector user agent, so the provider request pretends to be the TV
     * browser the official app uses.
     */
    private static final String DRM_UA = "Mozilla/5.0 (Linux; Android 14; TX5) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    public static final String DRM_SOURCE_URL = "http://drm-play.com/iptv.php?tv=nodrm-1";

    private static final Pattern HREF = Pattern.compile(
            "(?i)href\\s*=\\s*[\"']([^\"']{1,500}?)[\"']");
    private static final Pattern DOWNLOAD_URL = Pattern.compile(
            "\"download_url\"\\s*:\\s*\"([^\"]{1,500})\"");
    private static final Pattern M3U_HINT = Pattern.compile("(?i)\\.m3u8?($|[?#])");

    private final Context context;
    private final AtomicBoolean busy = new AtomicBoolean(false);
    /** Last moment any stream passed a check: proof that the link is up. */
    private volatile long lastStreamOkAt;

    public CollectorEngine(Context context) {
        this.context = context.getApplicationContext();
    }

    public boolean isBusy() {
        return busy.get();
    }

    // ------------------------------------------------------------ entry point

    public void runDueTasks(boolean manual) {
        TimeSync.run();
        if (!busy.compareAndSet(false, true)) {
            Logx.w("engine", "Предыдущее обновление ещё выполняется — пропуск");
            return;
        }
        long started = System.currentTimeMillis();
        boolean changed = false;
        try {
            SQLiteDatabase db = Db.get(context).getWritableDatabase();
            StorageCleanup.run(context, db);
            seedDefaults(db);
            ensureBuiltinSource(db);
            ensureVkSource(db);
            migrateSourcesV2(db);
            migrateSourcesV3(db);
            migrateSourcesV4(db);
            int cleanedSources = migrateSourcesV5Cleanup(db);
            migrateSourcesDrmV1(db);
            migrateTimeShiftV1(db);
            int ts2 = migrateTimeShiftV2(db);
            int streamKeys = migrateStreamKeysV1(db);
            int identity = migrateIdentityV2(db);
            int empties = purgeEmptyChannels(db);
            rerankInactive(db);
            int recategorized = migrateCategoriesV2(db);
            int fixed = migrateForeignNameCollisions(db);
            int purged = migrateJunkV1(db);
            int cleaned = migrateNameMarkers(db);
            int refreshed = migrateQualityOrderV2(db);
            int fedFixed = migrateFederalCategories(db);
            int builtinAdded = migrateBuiltinAssets(db);
            int curatedReset = syncCurated(db);
            int hqRetry = retryFederalHdOnce(db);
            int reverify = migrateReverifyUnverified(db);
            int fedReverify = migrateReverifyFederalSlow(db);
            int cardReverify = migrateReverifyCards(db);
            int logosFixed = fixBlockedLogos(db);
            Config.migrateEpgSources(context);
            dropGuideWhenDisabled(db);
            if (recategorized + fixed + purged + cleaned + refreshed + fedFixed + hqRetry
                    + logosFixed + ts2 + streamKeys + identity + empties + curatedReset
                    + cleanedSources > 0) {
                // the visible playlist must reflect the new categories even
                // when no scheduled task is due in this cycle
                Logx.progress("Создание плейлиста…");
                generatePlaylist();
            }
            long now = System.currentTimeMillis();

            // A scheduled pass that starts before the network is back (the box
            // wakes from sleep and the radio comes up a couple of seconds
            // later) used to mark the entire catalogue as failing: every check
            // ended in "dns" and the playlist lost the channels whose mirrors
            // were fine. Network work is postponed instead; local maintenance
            // above has already run.
            boolean online = Net.dnsUsable(Config.connectTimeoutMs(context));
            if (!online) {
                Logx.w("net", "Сеть/DNS пока недоступна — сетевые задачи отложены");
                long later = now + 5 * 60_000L;
                if (due(db, KV_NEXT_REFRESH)) {
                    KvDao.putLong(db, KV_NEXT_REFRESH, later);
                }
                if (due(db, KV_NEXT_VALIDATE)) {
                    KvDao.putLong(db, KV_NEXT_VALIDATE, later);
                }
                if (due(db, KV_NEXT_RETRY)) {
                    KvDao.putLong(db, KV_NEXT_RETRY, later);
                }
                if (Config.epgEnabled(context) && due(db, KV_NEXT_EPG)) {
                    KvDao.putLong(db, KV_NEXT_EPG, later);
                }
            }

            ServiceState.setPhase("refresh");
            Logx.progress("Обновление списка источников…");
            boolean refreshDue = online
                    && (manual || due(db, KV_NEXT_REFRESH));
            boolean validateDue = online
                    && (manual || curatedReset > 0 || builtinAdded > 0 || hqRetry > 0
                    || reverify > 0 || fedReverify > 0 || cardReverify > 0 || due(db, KV_NEXT_VALIDATE));
            boolean retryDue = online && (manual || due(db, KV_NEXT_RETRY));
            // The stored guide may stop covering the current time (an upgrade
            // from a build whose parse was cut short, or a guide without the
            // current programmes). Refresh at once, but not more than twice an
            // hour so a dead address cannot keep pulling tens of megabytes.
            boolean epgStale = Config.epgEnabled(context)
                    && KvDao.getLong(db, EpgManager.KV_EPG_UNTIL, 0) < now;
            // A rebuilt database has no guide file at all, while KV_EPG_UNTIL
            // may still hold a value from before the rebuild. The stored
            // "stale" test then says the guide is fine and the household waits
            // for the daily schedule with "нет данных" on every channel. A
            // missing file always forces a refresh; the ten-minute guard keeps
            // a dead address from being hammered.
            boolean epgMissing = Config.epgEnabled(context)
                    && PlaylistFiles.epg(context).length() == 0;
            long epgAttempt = KvDao.getLong(db, EpgManager.KV_EPG_ATTEMPT, 0);
            boolean epgDue = online && Config.epgEnabled(context)
                    && (epgMissing
                    ? (epgAttempt == 0 || now - epgAttempt > 10 * 60_000L)
                    : (epgStale
                    ? (epgAttempt == 0 || now - epgAttempt > 2 * 3600_000L)
                    : (manual || due(db, KV_NEXT_EPG))));
            if (!refreshDue && !validateDue && !retryDue && !epgDue) {
                return;
            }
            // Reserve every due task before the long work starts: a second
            // alarm or startService call must not begin another pass while
            // this one is running.
            long guard = now + 30 * 60_000L;
            if (refreshDue) {
                KvDao.putLong(db, KV_NEXT_REFRESH, guard);
            }
            if (validateDue) {
                KvDao.putLong(db, KV_NEXT_VALIDATE, guard);
            }
            if (retryDue) {
                KvDao.putLong(db, KV_NEXT_RETRY, guard);
            }
            if (epgDue) {
                KvDao.putLong(db, KV_NEXT_EPG, guard);
            }

            if (refreshDue) {
                refreshSources(db, manual);
                KvDao.putLong(db, KV_NEXT_REFRESH, System.currentTimeMillis()
                        + Config.refreshHours(context) * 3600_000L);
                KvDao.putLong(db, KV_LAST_SOURCE_REFRESH, System.currentTimeMillis());
                changed = true;
                // An import creates new rows after the pass above has already
                // flagged the old ones. Marking them now means the validation
                // slice that follows checks the catalogue instead of whatever
                // thousands of junk rows happened to be due first — that is
                // what made a clean install show an empty playlist for hours.
                curatedReset += syncCurated(db);
            }

            ServiceState.setPhase("validate");
            if (validateDue) {
                ValidateResult vr = validate(db, Config.batchValidate(context), false);
                long done = System.currentTimeMillis();
                if (vr.deferred) {
                    // network still coming up: try again soon, keep everything
                    KvDao.putLong(db, KV_NEXT_VALIDATE, done + vr.pauseMs());
                } else {
                    KvDao.putLong(db, KV_LAST_VALIDATION, done);
                    KvDao.putLong(db, KV_NEXT_RETRY, done
                            + Config.retryHours(context) * 3600_000L);
                    if (vr.remaining > 0) {
                        // Large catalogues cannot be checked in one pass; continue
                        // with the next slice instead of waiting for the full cycle.
                        KvDao.putLong(db, KV_NEXT_VALIDATE, done + 60_000L);
                        Logx.i("check", "Осталось проверить " + vr.remaining
                                + " каналов — проверка будет продолжена");
                    } else {
                        KvDao.putLong(db, KV_NEXT_VALIDATE,
                                Evening.nextCheck(done, Config.validateHours(context)));
                    }
                    changed = true;
                }
            } else if (retryDue) {
                ValidateResult rr = validate(db, Config.batchRetry(context), true);
                if (rr.deferred) {
                    KvDao.putLong(db, KV_NEXT_RETRY, System.currentTimeMillis() + rr.pauseMs());
                } else {
                    KvDao.putLong(db, KV_NEXT_RETRY, System.currentTimeMillis()
                            + Config.retryHours(context) * 3600_000L);
                    KvDao.putLong(db, KV_LAST_VALIDATION, System.currentTimeMillis());
                    changed = true;
                }
            }

            ServiceState.setPhase("playlist");
            if (changed) {
                Logx.progress("Создание плейлиста…");
                generatePlaylist();
            }

            if (Config.epgEnabled(context) && epgDue) {
                ServiceState.setPhase("epg");
                boolean epgOk = new EpgManager(context).refresh(manual || epgStale || epgMissing);
                KvDao.putLong(db, KV_NEXT_EPG, System.currentTimeMillis()
                        + Config.epgHours(context) * 3600_000L);
                if (epgOk) {
                    // the playlist advertises url-tvg from now on regardless
                    generatePlaylist();
                }
            }
            // 0.3.5: bring remote logos into the local cache after the visible
            // playlist is settled. Bounded per cycle; a warmed logo switches
            // its channel to the local /logo/ address on the next rebuild.
            if (Config.enabled(context)) {
                int warmed = warmLogos(db);
                if (warmed > 0) {
                    Logx.progress("Создание плейлиста…");
                    generatePlaylist();
                }
            }
            KvDao.putLong(db, KV_LAST_RUN, System.currentTimeMillis());
            if (Config.initialized(context)) {
                // already running normally
            } else if (PlaylistFiles.playlist(context).length() > 0) {
                Config.setInitialized(context, true);
            }
            Logx.i("engine", "Цикл завершён за "
                    + ((System.currentTimeMillis() - started) / 1000) + " с; каталог "
                    + ChannelDao.countCuratedByStatus(db, ChannelDao.STATUS_OK) + " из "
                    + CuratedCatalogue.load(context).size() + " (в базе "
                    + ChannelDao.total(db) + ", из них доступно "
                    + ChannelDao.countByStatus(db, ChannelDao.STATUS_OK) + ")");
        } catch (Throwable t) {
            Logx.e("engine", "Ошибка цикла: " + t.getClass().getSimpleName() + ": "
                    + Text.oneLine(String.valueOf(t.getMessage()), 160));
        } finally {
            Logx.progress("");
            busy.set(false);
            ServiceState.setPhase("");
            Scheduler.scheduleNext(context);
        }
    }

    /**
     * 0.8.3: the XMLTV guide is off unless the owner turns it on. A guide
     * file left from the time it was on would be served for weeks with
     * yesterday's programmes, so it is removed; /epg.xml then answers with an
     * empty, valid document.
     */
    private void dropGuideWhenDisabled(SQLiteDatabase db) {
        try {
            if (Config.migrateEpgOff(context)) {
                Logx.i("epg", "Телепрограмма XMLTV выключена: DRM Play её не читает. "
                        + "Включить можно в настройках");
            }
            if (Config.epgEnabled(context)) {
                return;
            }
            File guide = PlaylistFiles.epg(context);
            if (guide.length() > 0 && guide.delete()) {
                KvDao.putLong(db, EpgManager.KV_EPG_COUNT, 0);
                KvDao.putLong(db, EpgManager.KV_EPG_UNTIL, 0);
                Logx.i("epg", "Старый файл телепрограммы удалён");
            }
        } catch (Throwable t) {
            Logx.w("epg", "Отключение телепрограммы: " + t.getClass().getSimpleName());
        }
    }

    private boolean due(SQLiteDatabase db, String key) {
        long next = KvDao.getLong(db, key, 0);
        return next <= 0 || System.currentTimeMillis() >= next;
    }

    /**
     * Keeps the DB in sync with the editorial catalogue: flags the channels
     * that belong to it, applies their shelf (so the statistics screen shows
     * «Смотрим»/«НТВ» instead of the old categories), and when the registry
     * itself changed after an APK update, re-queues those channels for a
     * health check — otherwise a fresh install waits weeks behind thousands
     * of unverified foreign feeds.
     *
     * @return number of channels queued for an immediate check
     */
    private int syncCurated(SQLiteDatabase db) {
        CuratedCatalogue catalogue = CuratedCatalogue.load(context);
        if (!catalogue.active()) {
            return 0;
        }
        List<Object[]> mark = new ArrayList<Object[]>();
        List<Long> clear = new ArrayList<Long>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,name,is_foreign,curated,ifnull(category,''),"
                    + "ifnull(tvg_id_base,'') FROM channels", null);
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = safeStr(c.getString(1));
                int foreign = c.getInt(2);
                int curated = c.getInt(3);
                String current = safeStr(c.getString(4));
                String tvgBase = safeStr(c.getString(5));
                // The title is not enough: iptv-org names the channel in Latin
                // ("Channel One (Russia)", "STS (576p)") while the registry
                // says "Первый канал" and "СТС". The tvg-id survives both
                // spellings, so it is the second key.
                CuratedCatalogue.Entry entry = catalogue.match(name, tvgBase);
                if (entry != null && (foreign != 0 || Federal.isForeignCountry(tvgBase))
                        && (Categories.RU_FEDERAL.equals(entry.category)
                        || Categories.RU_KUBAN.equals(entry.category))) {
                    entry = null;               // a foreign feed with a Russian name
                }
                if (entry == null) {
                    if (curated != 0) {
                        clear.add(Long.valueOf(id));
                    }
                } else if (curated == 0 || !entry.category.equals(current)) {
                    mark.add(new Object[]{entry.category, Long.valueOf(id)});
                }
            }
        } catch (Throwable t) {
            Logx.w("engine", "Каталог: сверка не удалась: " + t.getClass().getSimpleName());
            return 0;
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (!mark.isEmpty() || !clear.isEmpty()) {
            db.beginTransaction();
            try {
                for (Long id : clear) {
                    db.execSQL("UPDATE channels SET curated=0 WHERE id=?", new Object[]{id});
                }
                for (Object[] row : mark) {
                    db.execSQL("UPDATE channels SET curated=1, category=? WHERE id=?", row);
                }
                db.setTransactionSuccessful();
            } catch (Throwable t) {
                Logx.w("engine", "Каталог: флаги не сохранены: " + t.getClass().getSimpleName());
            } finally {
                db.endTransaction();
            }
            Logx.i("engine", "Каталог: отмечено " + mark.size() + ", снято " + clear.size());
        }
        int reset = 0;
        String signature = catalogue.signature();
        if (!signature.equals(KvDao.get(db, "curated_sig", ""))) {
            try {
                reset = db.compileStatement("UPDATE channels SET last_check=0, fail_streak=0"
                        + " WHERE curated=1").executeUpdateDelete();
                KvDao.put(db, "curated_sig", signature);
                Logx.i("engine", "Каталог обновлён — в проверку поставлено: " + reset);
            } catch (Throwable t) {
                Logx.w("engine", "Каталог: очередь не сброшена: " + t.getClass().getSimpleName());
            }
        }
        int changed = mark.size() + clear.size();
        // A channel can stay "available" from an old check while its preferred
        // stream was deactivated or replaced by a dead mirror. The playlist
        // joins the preferred stream, so such a channel silently disappears.
        // Queue it again: the checker may reactivate a verified stream.
        try {
            int stuck = db.compileStatement("UPDATE channels SET last_check=0, fail_streak=0"
                    + " WHERE curated=1 AND status=1 AND (preferred_stream_id=0 OR NOT EXISTS("
                    + "SELECT 1 FROM streams s WHERE s.id=preferred_stream_id"
                    + " AND s.status=1 AND s.active=1))").executeUpdateDelete();
            if (stuck > 0) {
                reset += stuck;
                Logx.i("engine", "Каталог: без рабочего потока — в проверку: " + stuck);
            }
        } catch (Throwable t) {
            Logx.w("engine", "Каталог: ремонт потоков: " + t.getClass().getSimpleName());
        }
        return reset + changed;
    }

    /**
     * UI action «Проверить каналы каталога»: validates only the registry
     * channels and rebuilds the playlist, so a new package becomes visible in
     * one short pass instead of waiting for the general queue.
     */
    public void checkCuratedNow() {
        if (!busy.compareAndSet(false, true)) {
            Logx.w("engine", "Проверка уже идёт — запрос каталога пропущен");
            return;
        }
        try {
            SQLiteDatabase db = Db.get(context).getWritableDatabase();
            syncCurated(db);
            int queued = db.compileStatement("UPDATE channels SET last_check=0, fail_streak=0"
                    + " WHERE curated=1 AND status<>1").executeUpdateDelete();
            ServiceState.setPhase("curated");
            Logx.progress("Проверка каналов каталога…");
            queued += hiddenIds(db).size();     // they take a place in the batch
            ValidateResult vr = validate(db, Math.max(60, Math.min(300, queued + 20)), false);
            generatePlaylist();
            Logx.i("engine", "Каталог проверен: " + vr.checked + " каналов, доступно "
                    + ChannelDao.countCuratedByStatus(db, ChannelDao.STATUS_OK) + " из "
                    + CuratedCatalogue.load(context).size());
        } catch (Throwable t) {
            Logx.e("engine", "Проверка каталога: " + t.getClass().getSimpleName());
        } finally {
            ServiceState.setPhase("");
            Logx.progress("");
            busy.set(false);
            Scheduler.scheduleNext(context);
        }
    }

    public void seedDefaults(SQLiteDatabase db) {
        try {
            if (!KvDao.get(db, KV_SOURCES_SEEDED, "").isEmpty()) {
                return;
            }
            for (Config.DefaultSource s : Config.defaultSources()) {
                String name = s.url.startsWith("builtin://") ? "Встроенные каналы" : s.url;
                SourceDao.insert(db, s.url, s.kind, true, s.priority, false, "", name);
            }
            KvDao.put(db, KV_SOURCES_SEEDED, "1");
            Logx.i("sources", "Загружены источники по умолчанию");
        } catch (Throwable ignored) {
        }
    }

    /**
     * One-time 0.2 migration: category feeds, the global index and the
     * repository source brought mostly foreign noise; Russian coverage is
     * already provided by the language and country feeds.
     */
    private void migrateSourcesV2(SQLiteDatabase db) {
        if (!KvDao.get(db, "sources_v2", "").isEmpty()) {
            return;
        }
        try {
            db.execSQL("UPDATE sources SET enabled=0 WHERE kind='github_repo'"
                    + " OR url LIKE '%/index.m3u%'"
                    + " OR url LIKE '%/categories/%'");
            KvDao.put(db, "sources_v2", "1");
            Logx.i("sources", "Фильтр 0.2: нерусские категории и индексные источники отключены");
        } catch (Throwable ignored) {
        }
    }

    /**
     * One-time 0.2.2 migration: add the Free-TV Russia list. It carries the
     * official federal streams (Россия 1, Матч ТВ, Пятый, Карусель) and is
     * small enough to fetch on every refresh. INSERT OR IGNORE keeps devices
     * that already added the source by hand untouched.
     */
    private void migrateSourcesV3(SQLiteDatabase db) {
        if (!KvDao.get(db, "sources_v3", "").isEmpty()) {
            return;
        }
        try {
            db.execSQL("INSERT OR IGNORE INTO sources"
                            + "(url,kind,name,enabled,priority,auto,parent_url)"
                            + " VALUES(?,?,?,?,?,?,?)",
                    new Object[]{
                            "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_russia.m3u8",
                            "m3u", "Free-TV Russia", 1, 5, 0,
                            "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_russia.m3u8"});
            KvDao.put(db, "sources_v3", "1");
            Logx.i("sources", "Шаг 0.2.2: добавлен источник Free-TV Russia");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 0.3.7: drm-play.com publishes a large Russian list that already contains
     * many channels iptv-org does not carry. The provider regenerates it on
     * every request and never removes dead entries, so the collector treats it
     * as a normal source and only the streams that pass the check reach the
     * playlist.
     */
    private void migrateSourcesDrmV1(SQLiteDatabase db) {
        if (!KvDao.get(db, "sources_drm_v1", "").isEmpty()) {
            return;
        }
        try {
            SourceDao.insert(db, DRM_SOURCE_URL, "drmplay", true, 3, false, "",
                    "DRM Play (List-1)");
            KvDao.put(db, "sources_drm_v1", "1");
            Logx.i("sources", "Добавлен источник DRM Play (List-1)");
        } catch (Throwable ignored) {
        }
    }

    /**
     * The provider expects {@code svc=base64(unix seconds)} and a MAC in
     * {@code a}; the MAC is not tied to the device, but a plausible value is
     * sent to keep the request well-formed.
     */
    private String drmPlayBody() {
        long sec = System.currentTimeMillis() / 1000L;
        String svc = Base64.encodeToString(String.valueOf(sec).getBytes(), Base64.NO_WRAP);
        return "svc=" + Uri.encode(svc) + "&a=" + Uri.encode(macAddress());
    }

    private String macAddress() {
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!"wlan0".equals(ni.getName())) {
                    continue;
                }
                byte[] hw = ni.getHardwareAddress();
                if (hw == null || hw.length != 6) {
                    break;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < hw.length; i++) {
                    if (i > 0) {
                        sb.append(':');
                    }
                    sb.append(String.format("%02x", hw[i] & 0xff));
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return "00:11:22:33:44:55";
    }

    /**
     * 0.4.1: a public list carries a time-shifted mirror
     * (thestream.cyou/...req_offset_...). It advertises 1080p, so the quality
     * ranking promoted it over the live stream, yet it shows another hour of
     * the channel. Such URLs are not live and are switched off.
     */
    private int migrateTimeShiftV1(SQLiteDatabase db) {
        if (!KvDao.get(db, "timeshift_v1", "").isEmpty()) {
            return 0;
        }
        int n = 0;
        try {
            n = db.compileStatement("UPDATE streams SET active=0"
                    + " WHERE url LIKE '%req_offset_%'").executeUpdateDelete();
        } catch (Throwable ignored) {
        }
        KvDao.put(db, "timeshift_v1", "1");
        if (n > 0) {
            Logx.i("engine", "Отключены time-shift потоки: " + n);
        }
        return n;
    }

    /**
     * Deactivates time-shifted copies and disables the channels that are only
     * a shift: "Пятый канал (+4)", "Карусель (+7)" and the iptv-org feeds with
     * a {@code @PlusN} id. The household asked for one live entry per channel;
     * the main row keeps its live streams, the shifted mirrors go away.
     *
     * <p>Runs on every pass rather than once: a source can publish a new
     * {@code plusN} URL after the first import (iptv-org did, 29 streams and
     * 69 channels in one pass). The scan is two small queries, so keeping the
     * database clean every time is cheaper than trusting a one-time key.</p>
     */
    private int migrateTimeShiftV2(SQLiteDatabase db) {
        int changed = 0;
        Cursor c = null;
        try {
            List<Long> streamIds = new ArrayList<Long>();
            c = db.rawQuery("SELECT id,url FROM streams WHERE active=1", null);
            while (c.moveToNext()) {
                if (Urls.isTimeShift(c.getString(1))) {
                    streamIds.add(Long.valueOf(c.getLong(0)));
                }
            }
            closeQuietly(c);
            c = null;
            List<Long> channelIds = new ArrayList<Long>();
            c = db.rawQuery("SELECT id,name FROM channels WHERE status<>3", null);
            while (c.moveToNext()) {
                if (ChannelNames.isShiftName(c.getString(1))) {
                    channelIds.add(Long.valueOf(c.getLong(0)));
                }
            }
            closeQuietly(c);
            c = null;
            db.beginTransaction();
            try {
                SQLiteStatement st = db.compileStatement(
                        "UPDATE streams SET active=0 WHERE id=?");
                for (Long id : streamIds) {
                    st.clearBindings();
                    st.bindLong(1, id.longValue());
                    st.executeUpdateDelete();
                    changed++;
                }
                st = db.compileStatement("UPDATE channels SET status=3 WHERE id=?");
                for (Long id : channelIds) {
                    st.clearBindings();
                    st.bindLong(1, id.longValue());
                    st.executeUpdateDelete();
                    changed++;
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Throwable t) {
            changed = 0;
            Logx.w("engine", "Отключение сдвигов времени не удалось: "
                    + t.getClass().getSimpleName());
        } finally {
            closeQuietly(c);
        }
        if (changed > 0) {
            Logx.i("engine", "Отключены сдвиги времени: " + changed + " записей");
        }
        return changed;
    }

    /** Signed-token rows of one Rutube/VK path collapsed into a single mirror. */
    private int migrateStreamKeysV1(SQLiteDatabase db) {
        if (!KvDao.get(db, "stream_keys_v1", "").isEmpty()) {
            return 0;
        }
        List<StreamRow> rows = new ArrayList<StreamRow>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,channel_id,url,url_key,status FROM streams", null);
            while (c.moveToNext()) {
                StreamRow r = new StreamRow();
                r.id = c.getLong(0);
                r.channelId = c.getLong(1);
                r.url = safe(c.getString(2));
                r.key = safe(c.getString(3));
                r.status = c.getInt(4);
                rows.add(r);
            }
        } catch (Throwable t) {
            Logx.w("engine", "Схлопывание токенов не удалось: "
                    + t.getClass().getSimpleName());
            return 0;
        } finally {
            closeQuietly(c);
        }
        Map<String, List<StreamRow>> groups = new HashMap<String, List<StreamRow>>();
        for (StreamRow r : rows) {
            String k = Urls.streamKey(r.url);
            if (k.isEmpty()) {
                continue;
            }
            List<StreamRow> g = groups.get(k);
            if (g == null) {
                g = new ArrayList<StreamRow>();
                groups.put(k, g);
            }
            g.add(r);
        }
        int removed = 0;
        int updated = 0;
        boolean done = false;
        db.beginTransaction();
        try {
            SQLiteStatement del = db.compileStatement("DELETE FROM streams WHERE id=?");
            SQLiteStatement setKey = db.compileStatement(
                    "UPDATE streams SET url_key=?,url=?,active=1 WHERE id=?");
            SQLiteStatement repoint = db.compileStatement(
                    "UPDATE channels SET preferred_stream_id=? WHERE preferred_stream_id=?");
            for (Map.Entry<String, List<StreamRow>> e : groups.entrySet()) {
                List<StreamRow> g = e.getValue();
                if (g.size() == 1) {
                    StreamRow r = g.get(0);
                    if (!e.getKey().equals(r.key)) {
                        setKey.clearBindings();
                        setKey.bindString(1, e.getKey());
                        setKey.bindString(2, r.url);
                        setKey.bindLong(3, r.id);
                        setKey.executeUpdateDelete();
                        updated++;
                    }
                    continue;
                }
                boolean sameChannel = true;
                for (StreamRow r : g) {
                    if (r.channelId != g.get(0).channelId) {
                        sameChannel = false;
                        break;
                    }
                }
                if (!sameChannel) {
                    // The canonical key is global; two channels sharing one
                    // URL is not a token duplicate and must not be merged.
                    continue;
                }
                StreamRow keep = g.get(0);
                for (StreamRow r : g) {
                    if (r.status == 1 && keep.status != 1) {
                        keep = r;
                    } else if (r.status == keep.status && r.id > keep.id) {
                        keep = r;
                    }
                }
                for (StreamRow r : g) {
                    if (r.id == keep.id) {
                        continue;
                    }
                    repoint.clearBindings();
                    repoint.bindLong(1, keep.id);
                    repoint.bindLong(2, r.id);
                    repoint.executeUpdateDelete();
                    del.clearBindings();
                    del.bindLong(1, r.id);
                    del.executeUpdateDelete();
                    removed++;
                }
                setKey.clearBindings();
                setKey.bindString(1, e.getKey());
                setKey.bindString(2, keep.url);
                setKey.bindLong(3, keep.id);
                setKey.executeUpdateDelete();
                updated++;
            }
            db.setTransactionSuccessful();
            done = true;
        } catch (Throwable t) {
            removed = 0;
            updated = 0;
            Logx.w("engine", "Схлопывание токенов отменено: "
                    + t.getClass().getSimpleName());
        } finally {
            db.endTransaction();
        }
        if (done) {
            KvDao.put(db, "stream_keys_v1", "1");
        }
        if (removed > 0 || updated > 0) {
            Logx.i("engine", "Токены потоков схлопнуты: -" + removed
                    + " строк, обновлено " + updated);
        }
        return removed + updated;
    }

    /**
     * Merges the channel rows that are the same channel under different
     * spellings. The row with the best name wins the visible title and the
     * tvg-id; every stream follows to the survivor, the losers are deleted.
     * The playlist already collapses such copies, this makes the base itself
     * clean instead of carrying dozens of hidden duplicates.
     */
    private int migrateIdentityV2(SQLiteDatabase db) {
        if (!KvDao.get(db, "identity_v3", "").isEmpty()) {
            return 0;
        }
        List<IdentityRow> rows = new ArrayList<IdentityRow>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,dedup_key,name,tvg_id,tvg_id_base,tvg_name,logo,"
                    + "category,status,slot,preferred_stream_id,last_ok,last_check,"
                    + "language,is_foreign FROM channels", null);
            while (c.moveToNext()) {
                IdentityRow r = new IdentityRow();
                r.id = c.getLong(0);
                r.oldKey = safe(c.getString(1));
                r.name = safe(c.getString(2));
                r.tvgId = safe(c.getString(3));
                r.tvgBase = safe(c.getString(4));
                r.tvgName = safe(c.getString(5));
                r.logo = safe(c.getString(6));
                r.category = safe(c.getString(7));
                r.status = c.getInt(8);
                r.slot = c.getInt(9);
                r.preferred = c.getLong(10);
                r.lastOk = c.getLong(11);
                r.lastCheck = c.getLong(12);
                r.language = safe(c.getString(13));
                r.isForeign = c.getInt(14);
                rows.add(r);
            }
        } catch (Throwable t) {
            Logx.w("engine", "Слияние каналов не удалось: "
                    + t.getClass().getSimpleName());
            return 0;
        } finally {
            closeQuietly(c);
        }
        Map<String, List<IdentityRow>> groups = new HashMap<String, List<IdentityRow>>();
        for (IdentityRow r : rows) {
            String key = ChannelNames.identity(r.name, r.tvgBase);
            if (key.isEmpty()) {
                continue;
            }
            List<IdentityRow> g = groups.get(key);
            if (g == null) {
                g = new ArrayList<IdentityRow>();
                groups.put(key, g);
            }
            g.add(r);
        }
        int merged = 0;
        int keyed = 0;
        boolean done = false;
        db.beginTransaction();
        try {
            SQLiteStatement del = db.compileStatement("DELETE FROM channels WHERE id=?");
            SQLiteStatement move = db.compileStatement(
                    "UPDATE streams SET channel_id=? WHERE channel_id=?");
            SQLiteStatement dupe = db.compileStatement(
                    "DELETE FROM streams WHERE channel_id=? AND url_key IN"
                            + " (SELECT url_key FROM streams WHERE channel_id=?)");
            SQLiteStatement setOne = db.compileStatement(
                    "UPDATE channels SET dedup_key=? WHERE id=?");
            SQLiteStatement upd = db.compileStatement("UPDATE channels SET dedup_key=?,"
                    + "name=?,tvg_id=?,tvg_id_base=?,tvg_name=?,logo=?,category=?,status=?,"
                    + "slot=?,preferred_stream_id=?,last_ok=?,last_check=?,language=?,"
                    + "is_foreign=? WHERE id=?");
            for (Map.Entry<String, List<IdentityRow>> e : groups.entrySet()) {
                List<IdentityRow> g = e.getValue();
                String key = "c:" + e.getKey();
                if (g.size() == 1) {
                    IdentityRow r = g.get(0);
                    if (!key.equals(r.oldKey)) {
                        setOne.clearBindings();
                        setOne.bindString(1, key);
                        setOne.bindLong(2, r.id);
                        setOne.executeUpdateDelete();
                        keyed++;
                    }
                    continue;
                }
                IdentityRow survivor = null;
                for (IdentityRow r : g) {
                    if (r.slot > 0 && (survivor == null || survivor.slot == 0
                            || r.slot < survivor.slot)) {
                        survivor = r;
                    }
                }
                IdentityRow bestName = g.get(0);
                for (IdentityRow r : g) {
                    int score = ChannelNames.score(r.name, r.tvgBase);
                    int best = ChannelNames.score(bestName.name, bestName.tvgBase);
                    if (score > best || (score == best && betterNamed(r, bestName))) {
                        bestName = r;
                    }
                }
                if (survivor == null) {
                    survivor = bestName;
                }
                String tvgBase = pickTvg(g, bestName);
                String category = g.get(0).category;
                String logo = "";
                boolean ok = false;
                boolean ru = false;
                boolean foreign = true;
                long lastOk = 0;
                long lastCheck = 0;
                int slot = survivor.slot > 0 ? survivor.slot : Integer.MAX_VALUE;
                for (IdentityRow r : g) {
                    category = ChannelNames.preferredCategory(category, r.category);
                    if (logo.isEmpty() && !r.logo.isEmpty()) {
                        logo = r.logo;
                    }
                    if (r.status == 1) {
                        ok = true;
                    }
                    if ("ru".equals(r.language)) {
                        ru = true;
                    }
                    if (r.isForeign == 0) {
                        foreign = false;
                    }
                    if (r.lastOk > lastOk) {
                        lastOk = r.lastOk;
                    }
                    if (r.lastCheck > lastCheck) {
                        lastCheck = r.lastCheck;
                    }
                    if (r.slot > 0 && r.slot < slot) {
                        slot = r.slot;
                    }
                }
                if (!bestName.logo.isEmpty()) {
                    logo = bestName.logo;
                }
                if (slot == Integer.MAX_VALUE) {
                    slot = 0;
                }
                for (IdentityRow r : g) {
                    if (r.id == survivor.id) {
                        continue;
                    }
                    // The survivor may already hold the same URL: a UNIQUE
                    // url_key would abort the move and roll the merge back.
                    dupe.clearBindings();
                    dupe.bindLong(1, r.id);
                    dupe.bindLong(2, survivor.id);
                    dupe.executeUpdateDelete();
                    move.clearBindings();
                    move.bindLong(1, survivor.id);
                    move.bindLong(2, r.id);
                    move.executeUpdateDelete();
                }
                for (IdentityRow r : g) {
                    if (r.id == survivor.id) {
                        continue;
                    }
                    del.clearBindings();
                    del.bindLong(1, r.id);
                    del.executeUpdateDelete();
                }
                String shown = ChannelNames.display(bestName.name, tvgBase);
                if (shown.isEmpty()) {
                    shown = bestName.name;
                }
                long preferred = survivor.preferred;
                if (!streamOk(db, preferred)) {
                    Stream best = StreamDao.bestLive(db, survivor.id);
                    preferred = best == null ? 0 : best.id;
                }
                upd.clearBindings();
                upd.bindString(1, key);
                upd.bindString(2, shown);
                upd.bindString(3, tvgBase);
                upd.bindString(4, tvgBase);
                upd.bindString(5, GuideNames.forMatch(shown));
                upd.bindString(6, logo);
                upd.bindString(7, category);
                upd.bindLong(8, ok ? 1 : 2);
                upd.bindLong(9, slot);
                upd.bindLong(10, preferred);
                upd.bindLong(11, lastOk);
                upd.bindLong(12, lastCheck);
                upd.bindString(13, ru ? "ru" : survivor.language);
                upd.bindLong(14, foreign ? 1 : 0);
                upd.bindLong(15, survivor.id);
                upd.executeUpdateDelete();
                merged += g.size() - 1;
            }
            db.setTransactionSuccessful();
            done = true;
        } catch (Throwable t) {
            merged = 0;
            keyed = 0;
            Logx.w("engine", "Слияние каналов отменено: "
                    + t.getClass().getSimpleName());
        } finally {
            db.endTransaction();
        }
        if (done) {
            KvDao.put(db, "identity_v3", "1");
        }
        if (merged > 0 || keyed > 0) {
            Logx.i("engine", "Каналы слиты: -" + merged + " дублей, ключей обновлено "
                    + keyed);
        }
        return merged + keyed;
    }

    private static boolean betterNamed(IdentityRow a, IdentityRow b) {
        if ((a.status == 1) != (b.status == 1)) {
            return a.status == 1;
        }
        return a.id < b.id;
    }

    private static String pickTvg(List<IdentityRow> group, IdentityRow preferred) {
        String own = Text.tvgIdBase(preferred.tvgId);
        boolean ownUsable = Text.isUsableTvgId(own);
        if (ownUsable && own.indexOf('.') >= 0) {
            return own;
        }
        for (IdentityRow r : group) {
            String base = Text.tvgIdBase(r.tvgId);
            if (Text.isUsableTvgId(base) && base.indexOf('.') >= 0) {
                return base;
            }
        }
        if (ownUsable) {
            return own;
        }
        for (IdentityRow r : group) {
            String base = Text.tvgIdBase(r.tvgId);
            if (Text.isUsableTvgId(base)) {
                return base;
            }
        }
        return "";
    }

    /**
     * 0.8.1: removes what the disabled sources left behind. The 0.7.0 step only
     * flipped {@code sources.enabled}, so the 10 000 channels of the world
     * index and their 11 300 streams stayed in the database, slowed every
     * health pass and inflated the counters. Runs once after the upgrade and
     * again whenever the sources screen disables or deletes a source.
     */
    private int migrateSourcesV5Cleanup(SQLiteDatabase db) {
        boolean firstRun = KvDao.get(db, "sources_v5", "").isEmpty();
        if (!firstRun && !SourceCleanup.isDirty(db)) {
            return 0;
        }
        try {
            int removed = SourceCleanup.purgeDisabled(db);
            SourceCleanup.clearDirty(db);
            KvDao.put(db, "sources_v5", "1");
            if (firstRun) {
                Logx.i("sources", "Шаг 0.8.1: убраны каналы отключённых источников ("
                        + removed + ")");
            }
            return removed;
        } catch (Throwable t) {
            Logx.w("sources", "Чистка источников: " + t.getClass().getSimpleName());
            return 0;
        }
    }

    /**
     * Removes channels that have no stream at all: an import created the row
     * but its URL already belonged to another channel, so the row can never be
     * played or checked. Pinned channels are kept, and so are the catalogue
     * channels: a curated channel without a live mirror must stay in the
     * database, otherwise it can never come back when a source finds one.
     */
    private int purgeEmptyChannels(SQLiteDatabase db) {
        int removed = 0;
        try {
            SQLiteStatement st = db.compileStatement("DELETE FROM channels"
                    + " WHERE pinned=0 AND curated=0"
                    + " AND NOT EXISTS(SELECT 1 FROM streams s WHERE s.channel_id=channels.id)");
            removed = st.executeUpdateDelete();
        } catch (Throwable t) {
            Logx.w("engine", "Удаление пустых каналов не удалось: "
                    + t.getClass().getSimpleName());
        }
        if (removed > 0) {
            Logx.i("engine", "Удалены пустые каналы: " + removed);
        }
        return removed;
    }

    private static boolean streamOk(SQLiteDatabase db, long id) {
        if (id <= 0) {
            return false;
        }
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT url FROM streams WHERE id=? AND active=1 AND status=1",
                    new String[]{String.valueOf(id)});
            return c.moveToFirst() && !Urls.isTimeShift(c.getString(0));
        } catch (Throwable ignored) {
            return false;
        } finally {
            closeQuietly(c);
        }
    }

    private static void closeQuietly(Cursor c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static final class IdentityRow {
        long id;
        String oldKey;
        String name;
        String tvgId;
        String tvgBase;
        String tvgName;
        String logo;
        String category;
        String language;
        int status;
        int slot;
        int isForeign;
        long preferred;
        long lastOk;
        long lastCheck;
    }

    private static final class StreamRow {
        long id;
        long channelId;
        String url;
        String key;
        int status;
    }

    /**
     * Channels whose preferred stream was switched off (time-shift cleanup, a
     * removed mirror) keep pointing at it until their next check. This pass
     * promotes the best still-active verified mirror right away.
     */
    private void rerankInactive(SQLiteDatabase db) {
        List<Long> ids = new ArrayList<Long>();
        android.database.Cursor c = null;
        try {
            c = db.rawQuery("SELECT c.id FROM channels c"
                    + " LEFT JOIN streams s ON s.id=c.preferred_stream_id"
                    + " WHERE s.id IS NULL OR s.active=0", null);
            while (c.moveToNext()) {
                ids.add(c.getLong(0));
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        int changed = 0;
        for (Long id : ids) {
            Stream best = StreamDao.bestLive(db, id);
            if (best != null) {
                ChannelDao.promoteStream(db, id, best.id, now);
                changed++;
            }
        }
        if (changed > 0) {
            Logx.i("engine", "Лучший поток пересчитан для " + changed + " каналов");
        }
    }

    /**
     * Resolves provider placeholders in place: {@code rtb.drmplay.*} and
     * {@code rutube://<id>} become the live Rutube HLS URL. The entry keeps its
     * name/group, so the mirror joins the same channel through the identity
     * key instead of creating a second row.
     */
    private void resolveDrmEntries(List<M3uEntry> entries) {
        int tried = 0;
        int resolvedCount = 0;
        for (M3uEntry e : entries) {
            if (tried >= 120) {
                break;
            }
            String u = e.url;
            if (u == null) {
                continue;
            }
            String resolved = null;
            if (u.startsWith("rutube://")) {
                tried++;
                resolved = resolveRutubeId(u.substring("rutube://".length()));
            } else if (u.contains("rtb.drmplay.tv/") || u.contains("rtb.drmplay.top/")) {
                tried++;
                resolved = resolveRtb(u);
            } else {
                continue;
            }
            if (resolved == null || resolved.isEmpty() || resolved.equals(u)) {
                continue;
            }
            e.url = resolved;
            resolvedCount++;
        }
        if (resolvedCount > 0) {
            Logx.i("sources", "Rutube: развёрнуто ссылок: " + resolvedCount);
        }
    }

    private String resolveRtb(String url) {
        int at = url.indexOf("rtb.drmplay.tv/");
        String id;
        if (at >= 0) {
            id = url.substring(at + "rtb.drmplay.tv/".length());
        } else {
            at = url.indexOf("rtb.drmplay.top/");
            if (at < 0) {
                return null;
            }
            id = url.substring(at + "rtb.drmplay.top/".length());
        }
        return resolveRutubeId(id);
    }

    /** Rutube live HLS by video id; used by rtb placeholders and builtin.m3u. */
    private String resolveRutubeId(String id) {
        try {
            if (id == null) {
                return null;
            }
            int cut = id.indexOf('?');
            if (cut >= 0) {
                id = id.substring(0, cut);
            }
            id = id.replace("/", "").trim();
            if (id.isEmpty()) {
                return null;
            }
            String api = "https://rutube.ru/api/play/options/" + id
                    + "?no_404=true&referer=https%3A%2F%2Frutube.ru&pver=v2&client=wdp&2k=1&av1=1";
            final StringBuilder sb = new StringBuilder();
            Net.Response r = Net.fetch(api, Net.headers(
                            "User-Agent", DRM_UA,
                            "Accept", "application/json, */*",
                            "Referer", "https://rutube.ru/"),
                    8000, 12000, 2L * 1024 * 1024, new Net.BodySink() {
                        @Override
                        public void read(InputStream in, Net.Response meta) throws IOException {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                sb.append(new String(buf, 0, n, "UTF-8"));
                                if (sb.length() > 2 * 1024 * 1024) {
                                    break;
                                }
                            }
                        }
                    });
            if (!r.ok() || sb.length() == 0) {
                return null;
            }
            Matcher m = Pattern.compile(
                    "\"live_streams\"\\s*:\\s*\\{\\s*\"hls\"\\s*:\\s*\\[\\s*\\{[^}]*\"url\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(sb);
            if (m.find()) {
                String u = m.group(1).replace("\\/", "/")
                        .replace("\\u0026", "&")
                        .replace("\\u003d", "=")
                        .replace("\\u003f", "?");
                return u.startsWith("http") ? u : null;
            }
        } catch (Throwable t) {
            Logx.w("sources", "Rutube: " + t.getClass().getSimpleName());
        }
        return null;
    }

    /**
     * One-time 0.2.3 migration: remove the DLTV and EBS educational packages
     * and every channel whose name starts with "Al "/"Al-". New imports are
     * filtered by {@link com.iptvcollector.util.Categorizer#isBlacklisted};
     * this pass cleans the catalogue that was already on the device.
     *
     * @return number of removed channels
     */
    private int migrateJunkV1(SQLiteDatabase db) {
        if (!KvDao.get(db, "purge_junk_v1", "").isEmpty()) {
            return 0;
        }
        int removed = 0;
        try {
            List<Long> ids = new ArrayList<Long>();
            android.database.Cursor c = db.rawQuery("SELECT id,name FROM channels", null);
            try {
                while (c.moveToNext()) {
                    if (Categorizer.isBlacklisted(c.getString(1), "")) {
                        ids.add(c.getLong(0));
                    }
                }
            } finally {
                c.close();
            }
            for (Long id : ids) {
                String[] arg = new String[]{String.valueOf(id)};
                db.delete("streams", "channel_id=?", arg);
                removed += db.delete("channels", "id=?", arg);
            }
            KvDao.put(db, "purge_junk_v1", "1");
            if (removed > 0) {
                Logx.i("engine", "Удалены мусорные каналы (DLTV/EBS/AL): " + removed);
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    /**
     * One-time 0.3.1 migration: drop circled/squared provider marks from the
     * names of channels imported before the import filter existed.
     *
     * @return number of renamed channels
     */
    private int migrateNameMarkers(SQLiteDatabase db) {
        if (!KvDao.get(db, "names_markers_v1", "").isEmpty()) {
            return 0;
        }
        int changed = 0;
        try {
            List<Long> ids = new ArrayList<Long>();
            List<String> names = new ArrayList<String>();
            android.database.Cursor c = db.rawQuery("SELECT id,name FROM channels", null);
            try {
                while (c.moveToNext()) {
                    String old = c.getString(1);
                    String cleaned = Text.stripMarkers(old);
                    if (!cleaned.isEmpty() && !cleaned.equals(old)) {
                        ids.add(c.getLong(0));
                        names.add(cleaned);
                    }
                }
            } finally {
                c.close();
            }
            for (int i = 0; i < ids.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("name", names.get(i));
                changed += db.update("channels", v, "id=?",
                        new String[]{String.valueOf(ids.get(i))});
            }
            KvDao.put(db, "names_markers_v1", "1");
            if (changed > 0) {
                Logx.i("engine", "Убраны служебные метки в названиях: " + changed);
            }
        } catch (Throwable ignored) {
        }
        return changed;
    }

    /**
     * One-time 0.3.3 migration.
     *
     * <p>The rule that picks the best duplicate changed: resolution, then
     * measured latency, then the failure streak, then freshness. The playlist
     * on disk was built with the older rule, so every channel is re-evaluated
     * against the streams that already passed a check and gets the best one
     * promoted; the returned flag then forces one immediate rebuild. The
     * faster/better mirrors show up without waiting for the next validation
     * round.</p>
     */
    private int migrateQualityOrderV2(SQLiteDatabase db) {
        if (!KvDao.get(db, "quality_order_v2", "").isEmpty()) {
            return 0;
        }
        int promoted = 0;
        try {
            // One ordered pass over the verified streams instead of a query per
            // channel. A 10k-channel catalogue made the per-channel variant (and
            // a correlated UPDATE) hold the write lock for minutes on ARMv7,
            // which also froze /status. The comparison is Quality.isBetterStream,
            // exactly the rule the runtime uses.
            Map<Long, long[]> best = new HashMap<Long, long[]>();
            android.database.Cursor c = db.rawQuery(
                    "SELECT channel_id,id,height,latency_ms,fail_streak,last_ok FROM streams"
                            + " WHERE active=1 AND status=1 ORDER BY channel_id,id", null);
            try {
                while (c.moveToNext()) {
                    long channelId = c.getLong(0);
                    long[] cur = best.get(channelId);
                    if (cur == null) {
                        best.put(channelId, new long[]{
                                c.getLong(1), c.getInt(2), c.getLong(3),
                                c.getInt(4), c.getLong(5)});
                    } else if (Quality.isBetterStream(c.getInt(2), c.getLong(3),
                            c.getInt(4), c.getLong(5),
                            (int) cur[1], cur[2], (int) cur[3], cur[4])) {
                        best.put(channelId, new long[]{
                                c.getLong(1), c.getInt(2), c.getLong(3),
                                c.getInt(4), c.getLong(5)});
                    }
                }
            } finally {
                c.close();
            }
            db.beginTransaction();
            try {
                SQLiteStatement st = db.compileStatement("UPDATE channels"
                        + " SET preferred_stream_id=? WHERE id=? AND preferred_stream_id<>?");
                for (Map.Entry<Long, long[]> e : best.entrySet()) {
                    long id = e.getValue()[0];
                    st.clearBindings();
                    st.bindLong(1, id);
                    st.bindLong(2, e.getKey());
                    st.bindLong(3, id);
                    promoted += st.executeUpdateDelete();
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Throwable t) {
            Logx.w("engine", "Пересмотр лучших потоков не удался: "
                    + t.getClass().getSimpleName());
        }
        KvDao.put(db, "quality_order_v2", "1");
        Logx.i("engine", "Лучший поток выбран заново для " + promoted
                + " каналов: плейлист пересобирается");
        return 1;
    }

    /**
     * Re-reads assets/builtin.m3u once per installed version. The regular
     * source refresh runs every 24 hours, so without this a release that adds
     * HD mirrors would not change anything on an already installed box for a
     * day. New URLs are marked unchecked inside fetchBuiltin; the caller then
     * forces one validation pass so they are probed immediately.
     *
     * @return number of new streams imported (0 when nothing changed)
     */
    private int migrateBuiltinAssets(SQLiteDatabase db) {
        String version = StatusJson.versionName(context);
        // Include the install timestamp: a locally rebuilt APK often keeps the
        // same versionName, and a stale key used to keep the old builtin list
        // (without the new mirrors) forever.
        String stamp = version + ":" + installTime();
        if (version.isEmpty() || stamp.equals(KvDao.get(db, "builtin_assets_v", ""))) {
            return 0;
        }
        Source source = SourceDao.byUrl(db, "builtin://extra");
        int added = source == null ? 0 : fetchBuiltin(db, source);
        KvDao.put(db, "builtin_assets_v", stamp);
        if (added > 0) {
            Logx.i("engine", "Встроенные ссылки обновлены (" + version + "): "
                    + added + " новых, проверяются сейчас");
        }
        return added;
    }

    /** Package install/update time, used to refresh builtin assets per build. */
    private String installTime() {
        try {
            return String.valueOf(context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).lastUpdateTime);
        } catch (Throwable t) {
            return "0";
        }
    }

    /**
     * One-time fix for federal channels imported before the federal table knew
     * them. Such a row can sit in 'international' — «Мир» did — and the clean
     * playlist switch then hides it both from the playlist and from the health
     * queue, so its HD mirror is never even probed. Whenever the current name
     * and tvg-id resolve to a federal slot, the category is rewritten and the
     * channel is queued for an immediate check.
     *
     * @return number of channels repaired
     */
    private int migrateFederalCategories(SQLiteDatabase db) {
        if (!KvDao.get(db, "categories_fed_v1", "").isEmpty()) {
            return 0;
        }
        List<Long> ids = new ArrayList<Long>();
        android.database.Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,name,tvg_id_base FROM channels"
                    + " WHERE category IS NULL OR category<>'ru_federal'", null);
            while (c.moveToNext()) {
                String name = safeStr(c.getString(1));
                String tvg = safeStr(c.getString(2));
                if (Federal.indexOf(name, tvg) >= 0) {
                    ids.add(c.getLong(0));
                }
            }
        } catch (Throwable t) {
            Logx.w("engine", "Категории федеральных: " + t.getClass().getSimpleName());
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (!ids.isEmpty()) {
            db.beginTransaction();
            SQLiteStatement st = null;
            try {
                st = db.compileStatement("UPDATE channels SET category='ru_federal',"
                        + " is_foreign=0, last_check=0 WHERE id=?");
                for (int i = 0; i < ids.size(); i++) {
                    st.clearBindings();
                    st.bindLong(1, ids.get(i).longValue());
                    st.execute();
                }
                db.setTransactionSuccessful();
            } catch (Throwable t) {
                Logx.w("engine", "Возврат федеральных в плейлист: "
                        + t.getClass().getSimpleName());
                return 0;
            } finally {
                db.endTransaction();
                if (st != null) {
                    st.close();
                }
            }
            Logx.i("engine", "Федеральные каналы возвращены в плейлист: " + ids.size()
                    + " (были скрыты как зарубежные)");
        }
        KvDao.put(db, "categories_fed_v1", "1");
        return ids.size();
    }

    /**
     * One-time 0.3.4 retry of federal HD streams. Updates before 0.3.4 could
     * mark an HD link as failed because the CDN answered with a gzipped
     * playlist that had no Content-Encoding header, and a failed stream is
     * never re-probed by the "new links" pass. The stored fail_streak then
     * kept the SD mirror as the preferred stream forever, which is why the
     * TV still showed 576p for НТВ, СТС, ТВ-3, Домашний and Мир after the
     * fix. Every not-yet-working 720p+ stream of a federal channel gets
     * exactly one more chance.
     *
     * @return number of channels queued for a check
     */
    private int retryFederalHdOnce(SQLiteDatabase db) {
        if (!KvDao.get(db, "retry_hq_v4", "").isEmpty()) {
            return 0;
        }
        int queues = 0;
        int streams = 0;
        try {
            // Only streams that are not currently in use are reset, so the
            // playlist does not lose its federal block while they re-check.
            // Built-in links are reset regardless of stored height: a curated
            // link (cdn-dvr.ntv.ru) may have height=0 while showing 1080p.
            String candidates = "SELECT channel_id FROM streams WHERE active=1 AND status<>1"
                    + " AND (height>=720 OR source_id IN"
                    + " (SELECT id FROM sources WHERE kind='builtin'))";
            queues = db.compileStatement("UPDATE channels SET last_check=0"
                    + " WHERE category='ru_federal' AND id IN (" + candidates + ")")
                    .executeUpdateDelete();
            streams = db.compileStatement("UPDATE streams SET fail_streak=0,"
                    + " last_checked=0, status=0 WHERE active=1 AND status<>1"
                    + " AND (height>=720 OR source_id IN (SELECT id FROM sources WHERE kind='builtin'))"
                    + " AND channel_id IN (SELECT id FROM channels WHERE category='ru_federal')")
                    .executeUpdateDelete();
        } catch (Throwable t) {
            Logx.w("engine", "Перепроверка HD федеральных: " + t.getClass().getSimpleName());
            return 0;
        }
        if (queues > 0) {
            Logx.i("engine", "HD-потоки федеральных каналов проверяются заново: "
                    + queues + " каналов, " + streams + " ссылок");
        }
        KvDao.put(db, "retry_hq_v4", "1");
        return queues;
    }

    /**
     * One-time 0.5.6 step: queue every channel whose preferred stream is not
     * verified for an immediate re-check.
     *
     * <p>Before this version a pass that ran before the network was ready
     * marked hundreds of streams as failing with "dns". The channels kept
     * working mirrors, so they stayed "available" and were not due again for a
     * whole day - which is how the federal block vanished. Their checks are
     * reset once after the update, so the playlist recovers on the first pass
     * instead of the next day.
     *
     * @return number of channels re-queued (0 = nothing to do)
     */
    private int migrateReverifyUnverified(SQLiteDatabase db) {
        if (!KvDao.get(db, "reverify_unverified_v056", "").isEmpty()) {
            return 0;
        }
        int queued = 0;
        try {
            // Only channels that were checked before: untested ones
            // (last_check=0) are already first in the queue, and resetting the
            // whole catalogue would only bury the stranded channels.
            queued = db.compileStatement("UPDATE channels SET last_check=0 WHERE pinned=0"
                    + " AND last_check>0 AND id IN (SELECT c.id FROM channels c"
                    + " LEFT JOIN streams p ON p.id=c.preferred_stream_id"
                    + " WHERE p.id IS NULL OR p.active=0 OR p.status<>1)")
                    .executeUpdateDelete();
        } catch (Throwable t) {
            Logx.w("engine", "Не удалось поставить каналы в очередь проверки: "
                    + t.getClass().getSimpleName());
            return 0;
        }
        KvDao.put(db, "reverify_unverified_v056", "1");
        if (queued > 0) {
            Logx.i("engine", "Каналы без проверенного потока поставлены в очередь: " + queued);
        }
        return queued;
    }

    /**
     * One-time 0.5.7 step: let the federal channels be re-checked.
     *
     * <p>Until 0.5.7 the throughput test divided a 256 KB segment sample by the
     * whole request time - name lookup, connect, headers and body. On a fast
     * link the fixed part dominates a small sample, so a 6.6 Mbit/s federal
     * stream "measured" 5-8 Mbit/s and was declared slow. «Мир» and other HD
     * feeds disappeared from the playlist while playing perfectly. The
     * measurement is fixed in this build; the stored verdicts are not, so every
     * federal channel is queued once and the block is complete on the first
     * pass after the update.
     *
     * @return number of channels re-queued (0 = nothing to do)
     */
    private int migrateReverifyFederalSlow(SQLiteDatabase db) {
        if (!KvDao.get(db, "reverify_federal_v057", "").isEmpty()) {
            return 0;
        }
        int channels = 0;
        try {
            // Unverified streams only: a verified preferred stream keeps the
            // channel in the playlist while its mirrors are checked again.
            db.compileStatement("UPDATE streams SET status=0, fail_streak=0,"
                    + " last_checked=0 WHERE active=1 AND status<>1 AND channel_id IN"
                    + " (SELECT id FROM channels WHERE category='ru_federal')")
                    .executeUpdateDelete();
            channels = db.compileStatement("UPDATE channels SET last_check=0,"
                    + " fail_streak=0 WHERE category='ru_federal'")
                    .executeUpdateDelete();
        } catch (Throwable t) {
            Logx.w("engine", "Не удалось поставить федеральные каналы в очередь: "
                    + t.getClass().getSimpleName());
            return 0;
        }
        KvDao.put(db, "reverify_federal_v057", "1");
        if (channels > 0) {
            Logx.i("engine", "Федеральные каналы поставлены в очередь проверки: " + channels);
        }
        return channels;
    }

    /**
     * One-time step per release that changed the checking rules (0.8.4:
     * "/lock/banner_N/" cards, 0.8.5: stuttering): the catalogue is checked
     * again right after the update. A channel that passed under the old rules
     * is stored as available and would stay until its next daily check.
     * Statuses are not touched, so the playlist stays complete while the pass
     * runs.
     *
     * @return number of channels re-queued (0 = nothing to do)
     */
    private int migrateReverifyCards(SQLiteDatabase db) {
        if (!KvDao.get(db, "reverify_v085", "").isEmpty()) {
            return 0;
        }
        int queued;
        try {
            queued = db.compileStatement("UPDATE channels SET last_check=0 WHERE curated=1")
                    .executeUpdateDelete();
        } catch (Throwable t) {
            Logx.w("engine", "Перепроверка каталога: " + t.getClass().getSimpleName());
            return 0;
        }
        KvDao.put(db, "reverify_v085", "1");
        if (queued > 0) {
            Logx.i("engine", "Каталог перепроверяется по новым правилам: " + queued);
        }
        return queued;
    }

    /**
     * One-time 0.7.0 step: the global index and the five world category feeds
     * are switched off for good. 0.3.5 enabled them to fill gaps, but on TX5
     * they imported 9 000 rows to produce a few hundred live ones and every
     * Indian, Chinese and Arabic feed the playlist carried. The editorial
     * catalogue now decides the lineup, and the Russian lists already carry
     * everything the household watches.
     */
    private void migrateSourcesV4(SQLiteDatabase db) {
        if (!KvDao.get(db, "sources_v4", "").isEmpty()) {
            return;
        }
        try {
            int off = db.compileStatement("UPDATE sources SET enabled=0 WHERE kind='github_repo'"
                    + " OR url LIKE '%iptv-org.github.io/iptv/index.m3u%'"
                    + " OR url LIKE '%iptv-org.github.io/iptv/categories/%'")
                    .executeUpdateDelete();
            KvDao.put(db, "sources_v4", "1");
            Logx.i("sources", "Шаг 0.7.0: мировой индекс и категории отключены ("
                    + off + " источников)");
        } catch (Throwable t) {
            Logx.w("sources", "Отключение мировых списков: " + t.getClass().getSimpleName());
        }
    }

    /**
     * Replaces dead imgur logos (HTTP 429 from this network) with the first
     * working alternative iptv-org publishes in logos.json. The document is
     * cached for a week; the pass touches only channels whose stored logo is
     * actually broken, at most 300 per cycle.
     *
     * <p>The whole lookup table is built once from the document, then the
     * matching rows are read and updated in two short steps — the first
     * revision scanned three thousand rows against the eight-megabyte
     * document inside one write transaction and starved every other
     * database user for minutes on the Android 6 box.</p>
     *
     * @return number of channels whose logo changed
     */
    private int fixBlockedLogos(SQLiteDatabase db) {
        // The lookup needs the whole eight-megabyte logos.json in memory. A
        // channel the document cannot help stays in the query below forever,
        // so without this guard the file was read and scanned on every tick -
        // once a minute while a long validation was running.
        long nowMs = System.currentTimeMillis();
        long nextFix = KvDao.getLong(db, KV_LOGOS_FIX_NEXT, 0);
        if (nowMs < nextFix && nextFix - nowMs <= LOGOS_FIX_EVERY_MS) {
            return 0;
        }
        List<Object[]> updates = new ArrayList<Object[]>();
        android.database.Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,tvg_id_base FROM channels"
                    + " WHERE tvg_id_base<>'' AND (logo LIKE '%imgur%'"
                    + " OR logo IS NULL OR logo='') LIMIT 300", null);
            while (c.moveToNext() && updates.size() < 300) {
                updates.add(new Object[]{Long.valueOf(c.getLong(0)),
                        safeStr(c.getString(1))});
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (updates.isEmpty()) {
            return 0;
        }
        KvDao.putLong(db, KV_LOGOS_FIX_NEXT, nowMs + LOGOS_FIX_EVERY_MS);
        String json = logosJson(db);
        if (json.isEmpty()) {
            // no document (offline, nothing cached): try again in an hour
            KvDao.putLong(db, KV_LOGOS_FIX_NEXT, nowMs + 3600_000L);
            return 0;
        }
        java.util.Map<String, String> index = Logos.indexInJson(json);
        if (index.isEmpty()) {
            return 0;
        }
        // keep only the rows the document can actually replace
        List<Object[]> todo = new ArrayList<Object[]>();
        for (Object[] row : updates) {
            String alt = index.get((String) row[1]);
            if (alt != null && !alt.isEmpty()) {
                todo.add(new Object[]{row[0], alt});
            }
        }
        if (todo.isEmpty()) {
            return 0;
        }
        int changed = 0;
        db.beginTransaction();
        android.database.sqlite.SQLiteStatement st = null;
        try {
            st = db.compileStatement("UPDATE channels SET logo=? WHERE id=?");
            for (Object[] up : todo) {
                st.clearBindings();
                st.bindString(1, (String) up[1]);
                st.bindLong(2, ((Long) up[0]).longValue());
                changed += st.executeUpdateDelete();
            }
            db.setTransactionSuccessful();
        } catch (Throwable ignored) {
        } finally {
            db.endTransaction();
            if (st != null) {
                st.close();
            }
        }
        if (changed > 0) {
            Logx.i("logos", "Логотипы imgur заменены: " + changed);
        }
        return changed;
    }

    /** iptv-org logos.json, cached in files/ for a week. */
    private String logosJson(SQLiteDatabase db) {
        File cache = new File(context.getFilesDir(), "logos.json");
        long now = System.currentTimeMillis();
        if (cache.exists() && cache.length() > 0
                && now - cache.lastModified() < 7 * 24 * 3600_000L) {
            try {
                return AtomicFiles.readUtf8(cache, 8 * 1024 * 1024);
            } catch (Throwable ignored) {
            }
        }
        String fresh = Net.getTextBlocking(
                "https://iptv-org.github.io/api/logos.json",
                8L * 1024 * 1024, 15000, 30000);
        if (!fresh.isEmpty() && fresh.length() > 1024) {
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(cache);
                try {
                    out.write(fresh.getBytes("UTF-8"));
                } finally {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
            return fresh;
        }
        if (cache.exists() && cache.length() > 0) {
            // network is down: the stale copy still fixes logos
            try {
                return AtomicFiles.readUtf8(cache, 8 * 1024 * 1024);
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /**
     * Downloads working remote logos into the local cache so the playlist can
     * serve them from the box itself. Bounded: 60 per cycle, two downloads in
     * parallel, raster images only.
     *
     * @return number of newly cached files
     */
    private int warmLogos(SQLiteDatabase db) {
        List<Channel> rows = ChannelDao.playlistRows(db, Config.maxPlaylist(context),
                Config.hideForeign(context));
        java.util.LinkedHashMap<Long, String> jobs = new java.util.LinkedHashMap<Long, String>();
        for (Channel ch : rows) {
            String remote = Text.trim(ch.logo);
            if (!Logos.cacheable(remote) || Logos.isBlocked(remote)) {
                continue;
            }
            if (LogoStore.cached(context, Logos.keyFor(ch.id)) != null) {
                continue;
            }
            jobs.put(Long.valueOf(ch.id), remote);
            if (jobs.size() >= 200) {
                break;
            }
        }
        return LogoStore.warm(context, jobs, 60);
    }

    /**
     * One-time 0.2.1 migration.
     *
     * <ul>
     *   <li>channels with a black-screen picture (City Eden) are deleted;</li>
     *   <li>every channel is re-categorized with the current rules, including
     *       the foreign sport/docu flag;</li>
     *   <li>known Russian channels published in Latin are renamed to Cyrillic.</li>
     * </ul>
     *
     * @return number of channels whose category changed
     */
    private int migrateCategoriesV2(SQLiteDatabase db) {
        if (!KvDao.get(db, "categories_v3", "").isEmpty()) {
            return 0;
        }
        int changed = 0;
        try {
            // 1) hard blacklist: these channels never show a picture
            int removed = 0;
            try {
                android.database.Cursor bad = db.rawQuery("SELECT id FROM channels WHERE lower(name) LIKE ?",
                        new String[]{"%city eden%"});
                List<Long> ids = new ArrayList<Long>();
                try {
                    while (bad.moveToNext()) {
                        ids.add(bad.getLong(0));
                    }
                } finally {
                    bad.close();
                }
                for (Long id : ids) {
                    db.delete("streams", "channel_id=?", new String[]{String.valueOf(id)});
                    removed += db.delete("channels", "id=?", new String[]{String.valueOf(id)});
                }
            } catch (Throwable ignored) {
            }
            if (removed > 0) {
                Logx.i("engine", "Удалены каналы с чёрным экраном: " + removed);
            }
            // 2) re-categorize everything, 3) rename to Russian where known
            List<Object[]> updates = new ArrayList<Object[]>();
            android.database.Cursor c = db.rawQuery(
                    "SELECT id,name,group_title,language,category,tvg_id_base FROM channels", null);
            try {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String original = safeStr(c.getString(1));
                    String group = safeStr(c.getString(2));
                    String language = safeStr(c.getString(3));
                    String old = safeStr(c.getString(4));
                    String tvgBase = safeStr(c.getString(5));
                    // native name first: the Cyrillic federal aliases must match
                    String name = RussianNames.apply(original, tvgBase);
                    String category = Categorizer.categorize(name, group, language, tvgBase);
                    if (Federal.indexOf(name, tvgBase) >= 0) {
                        category = Categories.RU_FEDERAL;
                    }
                    int foreign = Categorizer.isForeign(name, group, language, tvgBase)
                            && (Categories.SPORTS.equals(category)
                            || Categories.EDU_DOC.equals(category)) ? 1 : 0;
                    boolean nameChanged = !name.equals(original);
                    if (!category.equals(old) || foreign != 0 || nameChanged) {
                        updates.add(new Object[]{category, Integer.valueOf(foreign),
                                name, Long.valueOf(id)});
                    }
                }
            } finally {
                c.close();
            }
            db.beginTransaction();
            SQLiteStatement st = null;
            try {
                // Compiled once: per-row execSQL re-parses the statement and is
                // far too slow for a ten-thousand-channel catalogue.
                st = db.compileStatement(
                        "UPDATE channels SET category=?, is_foreign=?, name=? WHERE id=?");
                for (Object[] u : updates) {
                    st.clearBindings();
                    st.bindString(1, (String) u[0]);
                    st.bindLong(2, ((Integer) u[1]).intValue());
                    st.bindString(3, (String) u[2]);
                    st.bindLong(4, ((Long) u[3]).longValue());
                    st.execute();
                }
                db.setTransactionSuccessful();
            } finally {
                if (st != null) {
                    st.close();
                }
                db.endTransaction();
            }
            changed = updates.size();
            KvDao.put(db, "categories_v3", "1");
            Logx.i("engine", "Категории 0.2.1: обновлено " + changed + " каналов");
        } catch (Throwable t) {
            Logx.e("engine", "Ошибка перекатегоризации: " + t.getClass().getSimpleName());
        }
        return changed;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    /**
     * One-time 0.2.1 fix-up. The first rename pass renamed by name only, so
     * foreign namesakes ("NTV" from Albania, Turkey, Canada, "TNT" from the
     * USA, "Channel One" from the USA) became Cyrillic and jumped into the
     * federal block. This pass restores their Latin names from the tvg-id,
     * re-categorizes them as foreign and frees their federal slots.
     *
     * @return number of channels corrected
     */
    private int migrateForeignNameCollisions(SQLiteDatabase db) {
        if (!KvDao.get(db, "categories_v2g", "").isEmpty()) {
            return 0;
        }
        int changed = 0;
        try {
            List<Object[]> updates = new ArrayList<Object[]>();
            android.database.Cursor c = db.rawQuery(
                    "SELECT id,name,group_title,language,category,tvg_id_base"
                            + " FROM channels WHERE tvg_id_base LIKE '%.__'"
                            + " AND category='ru_federal'", null);
            try {
                while (c.moveToNext()) {
                    String tvgBase = safeStr(c.getString(5));
                    if (!Federal.isForeignCountry(tvgBase)) {
                        continue;
                    }
                    String current = safeStr(c.getString(1));
                    String restored = RussianNames.restoreForeign(current, tvgBase);
                    String group = safeStr(c.getString(2));
                    String language = safeStr(c.getString(3));
                    String old = safeStr(c.getString(4));
                    String category = Categorizer.categorize(restored, group, language, tvgBase);
                    if (Federal.indexOf(restored, tvgBase) >= 0) {
                        category = Categories.RU_FEDERAL;
                    }
                    int foreign = Categorizer.isForeign(restored, group, language, tvgBase)
                            && (Categories.SPORTS.equals(category)
                            || Categories.EDU_DOC.equals(category)) ? 1 : 0;
                    if (!restored.equals(current) || !category.equals(old)) {
                        updates.add(new Object[]{category, Integer.valueOf(foreign),
                                restored, Long.valueOf(c.getLong(0))});
                    }
                }
            } finally {
                c.close();
            }
            db.beginTransaction();
            SQLiteStatement st = null;
            try {
                // slot = 0: a foreign namesake must not keep a reserved slot
                // in the Russian federal block
                st = db.compileStatement(
                        "UPDATE channels SET category=?, is_foreign=?, name=?, slot=0 WHERE id=?");
                for (Object[] u : updates) {
                    st.clearBindings();
                    st.bindString(1, (String) u[0]);
                    st.bindLong(2, ((Integer) u[1]).intValue());
                    st.bindString(3, (String) u[2]);
                    st.bindLong(4, ((Long) u[3]).longValue());
                    st.execute();
                }
                db.setTransactionSuccessful();
            } finally {
                if (st != null) {
                    st.close();
                }
                db.endTransaction();
            }
            changed = updates.size();
            KvDao.put(db, "categories_v2g", "1");
            Logx.i("engine", "Зарубежные тёзки исправлены: " + changed);
        } catch (Throwable t) {
            Logx.e("engine", "Ошибка исправления тёзок: " + t.getClass().getSimpleName());
        }
        return changed;
    }

    // ---------------------------------------------------------- source refresh

    public void refreshSources(SQLiteDatabase db, boolean force) {
        List<Source> sources = SourceDao.enabled(db);
        // 1) resolve repository / index sources into concrete playlists
        for (Source s : sources) {
            if ("github_repo".equals(s.kind)) {
                expandRepository(db, s, force);
            } else if ("html".equals(s.kind)) {
                discoverFromPage(db, s, s.url, s.priority + 1);
            }
        }
        // 2) fetch every concrete playlist
        for (Source s : SourceDao.enabled(db)) {
            if ("github_repo".equals(s.kind)) {
                continue;
            }
            fetchSource(db, s, force);
        }
        Logx.i("sources", "Источники обработаны: " + SourceDao.enabled(db).size());
    }

    /**
     * Keeps the built-in channel list available on devices that were seeded
     * before it existed. Idempotent, so it runs on every cycle.
     */
    private void ensureBuiltinSource(SQLiteDatabase db) {
        try {
            if (SourceDao.byUrl(db, "builtin://extra") == null) {
                SourceDao.insert(db, "builtin://extra", "builtin", true, 1, false,
                        "", "Встроенные каналы");
                Logx.i("sources", "Добавлен встроенный список каналов");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * VK Видео publishes official live TV channels as public videos; the
     * catalog of their ids ships in the APK. The source is seeded on devices
     * that were set up before it existed.
     */
    private void ensureVkSource(SQLiteDatabase db) {
        try {
            if (SourceDao.byUrl(db, VkCatalog.SOURCE_URL) == null) {
                SourceDao.insert(db, VkCatalog.SOURCE_URL, VkCatalog.KIND, true, 2, false,
                        "", VkCatalog.SOURCE_NAME);
                Logx.i("sources", "Добавлен источник VK Видео (телеканалы)");
            }
        } catch (Throwable ignored) {
        }
    }

    private int fetchBuiltin(SQLiteDatabase db, Source source) {
        List<M3uEntry> entries = new ArrayList<M3uEntry>();
        InputStream in = null;
        try {
            in = context.getAssets().open("builtin.m3u");
            M3uParser parser = new M3uParser();
            parser.parse(in, new M3uParser.Listener() {
                @Override
                public void onEntry(M3uEntry e) {
                    if (Urls.isHttp(e.url) || (e.url != null && e.url.startsWith("rutube://"))) {
                        entries.add(e);
                    }
                }
            });
            resolveDrmEntries(entries);
            long now = System.currentTimeMillis();
            if (entries.isEmpty()) {
                SourceDao.afterFetch(db, source.id, "", "", now, false, "empty-playlist",
                        source.channelCount);
                return 0;
            }
            int created;
            int added;
            db.beginTransaction();
            ChannelDao.Session session = new ChannelDao.Session(db);
            try {
                for (M3uEntry e : entries) {
                    session.upsert(e, source.id, source.url, now);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
                created = session.created;
                added = session.streamsAdded;
                session.close();
            }
            int channelCount = ChannelDao.sourceChannelCount(db, source.id);
            SourceDao.afterFetch(db, source.id, "", "", now, true, "", channelCount);
            // A freshly imported URL must be tested before it can replace the
            // current stream, and federal channels are at the front of the
            // check queue once marked unchecked. Without this a new HD mirror
            // would wait for its channel's regular 24h rotation.
            if (added > 0) {
                try {
                    db.execSQL("UPDATE channels SET last_check=0 WHERE id IN (SELECT DISTINCT"
                                    + " channel_id FROM streams WHERE source_id=? AND active=1"
                                    + " AND status=0)",
                            new Object[]{Long.valueOf(source.id)});
                } catch (Throwable ignored) {
                }
            }
            Logx.i("sources", "Встроенные каналы: " + entries.size() + " записей, новых "
                    + created + " каналов, " + added + " ссылок");
            return added;
        } catch (Throwable t) {
            Logx.w("sources", "Встроенный список: " + t.getClass().getSimpleName());
            return 0;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * Imports the bundled VK catalog: every live channel is resolved to a
     * current HLS URL and then upserted like a normal playlist entry, so it
     * merges with an existing channel instead of creating a duplicate. The
     * health check later picks the best of the resulting mirrors.
     */
    private int fetchVk(SQLiteDatabase db, Source source) {
        long now = System.currentTimeMillis();
        VkCatalog.Result vr = VkCatalog.load(context);
        if (vr.entries.isEmpty()) {
            SourceDao.afterFetch(db, source.id, "", "", now, false, vr.error,
                    source.channelCount);
            Logx.w("vk", "Каталог VK не развёрнут: " + vr.error);
            return 0;
        }
        Map<String, Long> byTvg = new HashMap<String, Long>();
        Map<String, Long> byName = new HashMap<String, Long>();
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,name,tvg_id_base FROM channels", null);
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = Text.trim(c.getString(1));
                String base = Text.lower(Text.trim(c.getString(2)));
                if (!base.isEmpty() && !byTvg.containsKey(base)) {
                    byTvg.put(base, Long.valueOf(id));
                }
                String nk = Text.nameKey(name);
                // A VK channel is Russian: matching it by name to a foreign
                // namesake ("CTV" from India) would give the wrong content.
                String cc = Text.tvgCountry(base);
                boolean foreignId = !cc.isEmpty() && !"ru".equals(cc);
                if (!nk.isEmpty() && !foreignId && !byName.containsKey(nk)) {
                    byName.put(nk, Long.valueOf(id));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        int matched = 0;
        int unmatched = 0;
        int manualAdded = 0;
        int created;
        int added;
        // VK signs every HLS URL with a fresh token, so the same channel gets
        // a new URL on every pass. Drop the previous mirrors of this source
        // (except the one currently playing) instead of accumulating one dead
        // row per channel per refresh.
        try {
            db.execSQL("DELETE FROM streams WHERE source_id=? AND id NOT IN"
                            + " (SELECT preferred_stream_id FROM channels WHERE preferred_stream_id<>0)",
                    new Object[]{Long.valueOf(source.id)});
        } catch (Throwable ignored) {
        }
        db.beginTransaction();
        ChannelDao.Session session = new ChannelDao.Session(db);
        try {
            for (M3uEntry e : vr.entries) {
                Long ref = byTvg.get(Text.lower(Text.tvgIdBase(e.tvgId)));
                if (ref == null) {
                    ref = byName.get(Text.nameKey(e.name));
                }
                if (ref != null) {
                    matched++;
                    // The channel is already known: attach the mirror directly,
                    // so even a two-letter name ("Ю") gets its 1080p stream.
                    if (ChannelDao.addStream(db, ref.longValue(), e.url, source.id)) {
                        manualAdded++;
                    }
                } else {
                    unmatched++;
                    session.upsert(e, source.id, source.url, now);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
            created = session.created;
            added = session.streamsAdded + manualAdded;
            session.close();
        }
        int channelCount = ChannelDao.sourceChannelCount(db, source.id);
        SourceDao.afterFetch(db, source.id, "", "", now, true, "", channelCount);
        if (added > 0) {
            try {
                db.execSQL("UPDATE channels SET last_check=0 WHERE id IN (SELECT DISTINCT"
                                + " channel_id FROM streams WHERE source_id=? AND active=1"
                                + " AND status=0)",
                        new Object[]{Long.valueOf(source.id)});
            } catch (Throwable ignored) {
            }
        }
        Logx.i("vk", "VK: развёрнуто " + vr.resolved + " из " + (vr.resolved + vr.failed)
                + ", сопоставлено " + matched + ", новых каналов " + created
                + ", новых ссылок " + added
                + (unmatched > 0 ? ", без пары " + unmatched : ""));
        return added;
    }

    private void fetchSource(final SQLiteDatabase db, Source source, boolean force) {
        if ("builtin".equals(source.kind)) {
            fetchBuiltin(db, source);
            return;
        }
        if (VkCatalog.KIND.equals(source.kind)) {
            fetchVk(db, source);
            return;
        }
        final List<M3uEntry> entries = new ArrayList<M3uEntry>();
        final StringBuilder html = new StringBuilder();
        final M3uParser parser = new M3uParser();
        final String[] parserSummary = {""};
        final boolean[] looksHtml = {false};
        Map<String, String> headers = force ? new HashMap<String, String>()
                : Net.conditional(source.etag, source.lastModified);
        final boolean drm = "drmplay".equals(source.kind);
        if (drm) {
            // The provider frontend rejects the collector user agent and only
            // answers a browser-like POST carrying a signed form body.
            headers = new HashMap<String, String>();
            headers.put("User-Agent", DRM_UA);
            headers.put("Origin", "http://ott.drm-play.com");
            headers.put("Referer", "http://ott.drm-play.com/android/lite/");
            headers.put("Content-Type", "application/x-www-form-urlencoded");
        }
        Net.BodySink sink = new Net.BodySink() {
                        @Override
                        public void read(InputStream in, Net.Response meta) throws IOException {
                            String ct = Net.normalizeContentType(meta.contentType);
                            if (ct.contains("text/html") || ct.contains("application/json")) {
                                looksHtml[0] = true;
                                ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
                                byte[] buf = new byte[8192];
                                int n;
                                int total = 0;
                                while ((n = in.read(buf)) > 0) {
                                    bos.write(buf, 0, n);
                                    total += n;
                                    if (total >= INDEX_MAX_BYTES) {
                                        break;
                                    }
                                }
                                html.append(new String(bos.toByteArray(), "UTF-8"));
                                return;
                            }
                            M3uParser.ParseResult pr = parser.parse(in,
                                    new M3uParser.Listener() {
                                        @Override
                                        public void onEntry(M3uEntry e) {
                                            if (entries.size() >= MAX_ENTRIES_PER_SOURCE) {
                                                return;
                                            }
                                            if (Text.trim(e.displayName()).length() > 120) {
                                                e.name = Text.oneLine(e.displayName(), 120);
                                            }
                                            if (!Urls.isHttp(e.url)) {
                                                return;
                                            }
                                            entries.add(e);
                                        }
                                    });
                            parserSummary[0] = pr.summary();
                            if (pr.looksLikeHtml) {
                                looksHtml[0] = true;
                            }
                        }
                    };
        try {
            Net.Response r = drm
                    ? Net.fetchPostRaw(source.url, headers, drmPlayBody().getBytes("UTF-8"),
                        Config.connectTimeoutMs(context), Config.readTimeoutMs(context),
                        SOURCE_MAX_BYTES, sink)
                    : Net.fetch(source.url, headers,
                        Config.connectTimeoutMs(context), Config.readTimeoutMs(context),
                        SOURCE_MAX_BYTES, sink);
            long now = System.currentTimeMillis();
            if (r.notModified()) {
                SourceDao.afterFetch(db, source.id, source.etag, source.lastModified, now, true,
                        "", source.channelCount);
                Logx.i("sources", "Без изменений: " + Text.hostOf(source.url));
                return;
            }
            if (!r.ok()) {
                SourceDao.afterFetch(db, source.id, source.etag, source.lastModified, now, false,
                        r.describe(), source.channelCount);
                SourceDao.bumpFailure(db, source.id, r.describe());
                Logx.w("sources", "Ошибка источника " + Text.hostOf(source.url) + ": "
                        + r.describe());
                return;
            }
            if (looksHtml[0] || (entries.isEmpty() && html.length() > 0)) {
                // page with links instead of a playlist
                int found = discoverFromPage(db, source, source.url, source.priority + 1);
                if (!"github_repo".equals(source.kind) && !"html".equals(source.kind)) {
                    // remember the source is actually an index page
                    db.execSQL("UPDATE sources SET kind='html' WHERE id=?",
                            new Object[]{Long.valueOf(source.id)});
                }
                SourceDao.afterFetch(db, source.id, r.etag, r.lastModified, now, true,
                        found > 0 ? "" : "no-playlists-in-page", source.channelCount);
                if (found == 0) {
                    Logx.w("sources", "Индексная страница без плейлистов: "
                            + Text.hostOf(source.url));
                }
                return;
            }
            if (entries.isEmpty()) {
                SourceDao.afterFetch(db, source.id, source.etag, source.lastModified, now, false,
                        "empty-playlist", source.channelCount);
                Logx.w("sources", "Пустой плейлист: " + Text.hostOf(source.url));
                return;
            }
            if (drm) {
                resolveDrmEntries(entries);
            }
            int created;
            int added;
            int inserted;
            db.beginTransaction();
            ChannelDao.Session session = new ChannelDao.Session(db);
            try {
                for (M3uEntry e : entries) {
                    session.upsert(e, source.id, source.url, now);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
                created = session.created;
                added = session.streamsAdded;
                inserted = session.entriesAccepted;
                session.close();
            }
            int channelCount = ChannelDao.sourceChannelCount(db, source.id);
            if (added > 0) {
                // Newly resolved mirrors must be probed before the next regular
                // rotation, otherwise a fresh 720p/1080p URL waits for a day.
                try {
                    db.execSQL("UPDATE channels SET last_check=0 WHERE id IN (SELECT DISTINCT"
                                    + " channel_id FROM streams WHERE source_id=? AND active=1"
                                    + " AND status=0)",
                            new Object[]{Long.valueOf(source.id)});
                } catch (Throwable ignored) {
                }
            }
            SourceDao.afterFetch(db, source.id, r.etag, r.lastModified, now, true, "", channelCount);
            Logx.i("sources", Text.hostOf(source.url) + ": " + entries.size() + " записей, новых "
                    + created + " каналов, " + added + " ссылок за "
                    + (r.latencyMs / 1000) + " с");
        } catch (Throwable t) {
            SourceDao.bumpFailure(db, source.id, t.getClass().getSimpleName());
            Logx.w("sources", "Сбой источника " + Text.hostOf(source.url) + ": "
                    + t.getClass().getSimpleName());
        } finally {
            entries.clear();
            html.setLength(0);
        }
    }

    // ------------------------------------------------------------ discovery

    private void expandRepository(SQLiteDatabase db, Source source, boolean force) {
        String[] ownerRepo = parseGithub(source.url);
        if (ownerRepo == null) {
            SourceDao.bumpFailure(db, source.id, "not-a-github-repository");
            return;
        }
        String owner = ownerRepo[0];
        String repo = ownerRepo[1];
        Set<String> candidates = new LinkedHashSet<String>();

        // 1) GitHub API: files in the repository root
        String api = "https://api.github.com/repos/" + owner + "/" + repo + "/contents/";
        String json = Net.getTextBlocking(api, 2 * 1024 * 1024, 10000, 15000);
        Matcher dm = DOWNLOAD_URL.matcher(json);
        while (dm.find() && candidates.size() < MAX_DISCOVERED) {
            String u = dm.group(1);
            if (M3U_HINT.matcher(u).find()) {
                candidates.add(u);
            }
        }
        // 2) GitHub Pages index
        if (candidates.isEmpty()) {
            candidates.addAll(discoverLinks("https://" + owner + ".github.io/" + repo + "/",
                    repo));
        }
        // 3) published site root filtered by repository name
        if (candidates.isEmpty()) {
            candidates.addAll(discoverLinks("https://" + owner + ".github.io/", repo));
        }
        // 4) README links
        if (candidates.isEmpty()) {
            String readme = Net.getTextBlocking(
                    "https://raw.githubusercontent.com/" + owner + "/" + repo + "/HEAD/README.md",
                    512 * 1024, 10000, 15000);
            if (!readme.isEmpty()) {
                candidates.addAll(extractM3uLinks(readme,
                        "https://raw.githubusercontent.com/" + owner + "/" + repo + "/HEAD/"));
            }
        }
        int added = 0;
        for (String url : candidates) {
            if (SourceDao.byUrl(db, url) == null) {
                long id = SourceDao.insert(db, url, "m3u", true, source.priority + 1, true,
                        source.url, url);
                if (id > 0) {
                    added++;
                }
            }
        }
        long now = System.currentTimeMillis();
        if (added > 0) {
            SourceDao.afterFetch(db, source.id, source.etag, source.lastModified, now, true, "",
                    added);
            Logx.i("sources", "Репозиторий " + owner + "/" + repo + ": найдено " + added
                    + " плейлистов");
        } else {
            db.execSQL("UPDATE sources SET last_fetch=?, last_error=? WHERE id=?",
                    new Object[]{Long.valueOf(now), "no-playlists-in-repository",
                            Long.valueOf(source.id)});
            Logx.w("sources", "В репозитории " + owner + "/" + repo
                    + " нет опубликованных плейлистов (используются прямые ссылки)");
        }
    }

    private int discoverFromPage(SQLiteDatabase db, Source source, String pageUrl, int priority) {
        String page = Net.getTextBlocking(pageUrl, INDEX_MAX_BYTES,
                Config.connectTimeoutMs(context), Config.readTimeoutMs(context));
        if (page.isEmpty()) {
            return 0;
        }
        Set<String> links = extractM3uLinks(page, pageUrl);
        int added = 0;
        for (String url : links) {
            if (SourceDao.byUrl(db, url) == null) {
                long id = SourceDao.insert(db, url, "m3u", true, priority, true, pageUrl, url);
                if (id > 0) {
                    added++;
                }
            }
        }
        return added;
    }

    private List<String> discoverLinks(String pageUrl, String repoFilter) {
        String page = Net.getTextBlocking(pageUrl, INDEX_MAX_BYTES,
                Config.connectTimeoutMs(context), Config.readTimeoutMs(context));
        List<String> out = new ArrayList<String>();
        if (page.isEmpty()) {
            return out;
        }
        Set<String> links = extractM3uLinks(page, pageUrl);
        for (String u : links) {
            if (repoFilter == null || repoFilter.isEmpty() || u.contains("/" + repoFilter + "/")) {
                out.add(u);
            }
            if (out.size() >= MAX_DISCOVERED) {
                break;
            }
        }
        return out;
    }

    private Set<String> extractM3uLinks(String page, String baseUrl) {
        Set<String> out = new LinkedHashSet<String>();
        Matcher m = HREF.matcher(page);
        while (m.find() && out.size() < MAX_DISCOVERED) {
            String ref = m.group(1).trim();
            if (!M3U_HINT.matcher(ref).find()) {
                continue;
            }
            String abs = Urls.resolve(baseUrl, ref);
            if (abs != null && Urls.isHttp(abs)) {
                out.add(abs);
            }
        }
        return out;
    }

    private String[] parseGithub(String url) {
        if (url == null) {
            return null;
        }
        String s = url.trim();
        if (!s.toLowerCase(java.util.Locale.ROOT).contains("github.com")) {
            return null;
        }
        try {
            java.net.URI u = new java.net.URI(s);
            String[] parts = u.getPath().split("/");
            if (parts.length < 3) {
                return null;
            }
            String owner = parts[1];
            String repo = parts[2];
            if (repo.endsWith(".git")) {
                repo = repo.substring(0, repo.length() - 4);
            }
            if (owner.isEmpty() || repo.isEmpty()) {
                return null;
            }
            return new String[]{owner, repo};
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------- validation

    public static final class ValidateResult {
        public int checked;
        public int available;
        public int remaining;
        /** Set when the pass did not run because name resolution was down. */
        public boolean deferred;
        /** The home line was busy: measuring streams made no sense. */
        public boolean linkBusy;

        long pauseMs() {
            return linkBusy ? 30 * 60_000L : 5 * 60_000L;
        }
    }

    private static final String KV_LINK_USUAL = "link_usual_bps";
    /** Speed samples of the current pass. */
    private volatile LinkGauge gauge = new LinkGauge(0);

    /** Database rows of the channels hidden on this box. */
    private Set<Long> hiddenIds(SQLiteDatabase db) {
        return hiddenIds(db, CuratedCatalogue.load(context),
                HiddenChannels.parse(KvDao.get(db, HiddenChannels.KV, "")));
    }

    public static Set<Long> hiddenIds(SQLiteDatabase db, CuratedCatalogue catalogue,
                                      HiddenChannels hidden) {
        Set<Long> out = new HashSet<Long>();
        if (hidden.isEmpty()) {
            return out;
        }
        Cursor c = null;
        try {
            c = db.rawQuery("SELECT id,name,ifnull(tvg_id_base,'') FROM channels"
                    + " WHERE curated=1", null);
            while (c.moveToNext()) {
                CuratedCatalogue.Entry e = catalogue.match(c.getString(1), c.getString(2));
                if (e != null && hidden.hides(e.category, e.name)) {
                    out.add(Long.valueOf(c.getLong(0)));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public ValidateResult validate(SQLiteDatabase db, int budget, boolean onlyUnavailable) {
        ValidateResult out = new ValidateResult();
        long now = System.currentTimeMillis();
        // The evening pass looks at everything, whatever was checked during the
        // day. Half an hour back is still evening for a pass started at 20:00.
        boolean evening = Evening.is(now);
        long before = now - (onlyUnavailable
                ? Config.retryHours(context) * 3600_000L
                : (evening ? 30 * 60_000L : Config.validateHours(context) * 3600_000L));
        // With the editorial catalogue active nothing else can reach the
        // playlist, so nothing else is checked: on the devices that is ~160
        // channels instead of ~850, four fifths of the traffic and CPU.
        boolean curatedOnly = CuratedCatalogue.load(context).active();
        if (!Net.dnsUsable(Config.connectTimeoutMs(context))) {
            // Nothing would be proven: every check would fail with "dns" and
            // the verified state of hundreds of streams would be thrown away.
            Logx.w("check", "Сеть/DNS недоступна — проверка каналов отложена");
            out.deferred = true;
            out.remaining = ChannelDao.countDue(db, before, onlyUnavailable,
                    Config.hideForeign(context), curatedOnly);
            return out;
        }

        List<Channel> batch = ChannelDao.due(db, before, budget, onlyUnavailable,
                Config.hideForeign(context), curatedOnly);
        if (batch.isEmpty() && onlyUnavailable) {
            batch = ChannelDao.due(db, before, budget, false, Config.hideForeign(context),
                    curatedOnly);
        }
        // What nobody sees here costs no traffic either.
        Set<Long> hidden = hiddenIds(db);
        if (!hidden.isEmpty()) {
            List<Channel> visible = new ArrayList<Channel>(batch.size());
            for (Channel ch : batch) {
                if (hidden.contains(Long.valueOf(ch.id))) {
                    ChannelDao.touch(db, ch.id, now);
                } else {
                    visible.add(ch);
                }
            }
            batch = visible;
        }
        if (batch.isEmpty()) {
            Logx.i("check", "Очередь проверок пуста");
            return out;
        }
        StreamChecker checker = new StreamChecker(Config.connectTimeoutMs(context),
                Config.readTimeoutMs(context));
        StreamChecker.setProbeTimeout(Config.connectTimeoutMs(context));
        // Somebody is probably watching in the evening: leave them the line.
        int concurrency = evening ? Math.min(2, Config.concurrency(context))
                : Config.concurrency(context);
        gauge = new LinkGauge(KvDao.getLong(db, KV_LINK_USUAL, 0));
        int busyRun = 0;
        ExecutorService pool = Executors.newFixedThreadPool(concurrency, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "stream-check");
                t.setDaemon(true);
                return t;
            }
        });
        int done = 0;
        int ok = 0;
        int replaced = 0;
        int probed = 0;
        int deferred = 0;
        int outageRun = 0;
        boolean aborted = false;
        try {
            List<CheckJob> jobs = new ArrayList<CheckJob>();
            for (Channel ch : batch) {
                Stream target = null;
                if (ch.streamId > 0 && !ch.streamUrl.isEmpty()) {
                    target = StreamDao.byId(db, ch.streamId);
                }
                if (target == null) {
                    target = StreamDao.best(db, ch.id, 0);
                }
                if (target == null) {
                    // no stream rows: keep the channel but mark it checked
                    ChannelDao.afterCheck(db, ch.id, now, false, 0, ch.failStreak,
                            ChannelDao.STATUS_UNKNOWN);
                    done++;
                    continue;
                }
                CheckJob job = new CheckJob();
                job.channel = ch;
                job.stream = target;
                jobs.add(job);
            }
            List<Future<StreamChecker.Result>> futures =
                    new ArrayList<Future<StreamChecker.Result>>(jobs.size());
            for (final CheckJob job : jobs) {
                futures.add(pool.submit(new Callable<StreamChecker.Result>() {
                    @Override
                    public StreamChecker.Result call() throws Exception {
                        StreamChecker.Result r = probe(db, checker, job.stream);
                        if (!r.ok && !r.slow && !r.hardFail && !r.linkBusy
                                && job.channel.status == ChannelDao.STATUS_OK) {
                            // A channel that worked until now gets a second
                            // look: a single lost request used to hide it for
                            // four hours. Stuttering and placeholders do not.
                            Thread.sleep(3000);
                            r = probe(db, checker, job.stream);
                        }
                        return r;
                    }
                }));
            }
            int chunk = 0;
            for (int i = 0; i < jobs.size(); i++) {
                CheckJob job = jobs.get(i);
                StreamChecker.Result res;
                try {
                    res = futures.get(i).get();
                } catch (Exception e) {
                    res = new StreamChecker.Result();
                    res.reason = "check-failed";
                }
                if (res.linkBusy) {
                    ChannelDao.touch(db, job.channel.id, now);
                    if (++busyRun >= 4) {
                        aborted = true;
                        out.linkBusy = true;
                        for (int k = i + 1; k < futures.size(); k++) {
                            futures.get(k).cancel(true);
                        }
                        Logx.w("check", "Домашний интернет сейчас занят — проверка отложена "
                                + "на полчаса, каналы не тронуты");
                        break;
                    }
                    continue;
                }
                // Decided before the transaction: the probe behind it may take
                // seconds and must not hold the write lock.
                if (isOutage(res)) {
                    // network dropped mid-pass: nothing proven, nothing recorded
                    deferred++;
                    if (++outageRun >= OUTAGE_ABORT) {
                        // The box is offline. Every remaining check would only
                        // wait for its timeout; stop here, keep what is stored
                        // and let the caller come back in a few minutes.
                        aborted = true;
                        for (int k = i + 1; k < futures.size(); k++) {
                            futures.get(k).cancel(true);
                        }
                        Logx.w("check", "Сеть пропала во время проверки — проход прерван, "
                                + "результаты не записаны для " + (jobs.size() - i) + " каналов");
                        break;
                    }
                    continue;
                }
                outageRun = 0;
                // One transaction per result instead of an implicit one per
                // statement (stream row, channel row, promotion, log lines).
                int verdict;
                db.beginTransaction();
                try {
                    verdict = applyResult(db, job, res, checker);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                if (verdict < 0) {
                    deferred++;
                    continue;
                }
                boolean channelOk = verdict > 0;
                done++;
                if (channelOk) {
                    ok++;
                }
                // alternative stream discovery on failure (one candidate per run)
                if (!res.ok) {
                    Alternative alt = tryAlternative(db, job, checker);
                    if (alt.changed) {
                        replaced++;
                        channelOk = alt.ok;
                    }
                }
                chunk++;
                if (chunk >= 100) {
                    chunk = 0;
                    int total = ChannelDao.total(db);
                    int avail = ChannelDao.countByStatus(db, ChannelDao.STATUS_OK);
                    Logx.progress("Проверка каналов: " + done + "/" + jobs.size()
                            + ", доступно " + avail + " из " + total);
                    if (ok > 0) {
                        generatePlaylist();
                    }
                }
            }
            if (!aborted) {
                KvDao.putLong(db, KV_LINK_USUAL, gauge.usualAfter());
                probed = probeUntested(db, batch, checker, pool, now);
            }
        } catch (Throwable t) {
            Logx.e("check", "Сбой проверки: " + t.getClass().getSimpleName());
        } finally {
            pool.shutdownNow();
        }
        if (ok > 0 || done > 0) {
            generatePlaylist();
        }
        out.checked = done;
        out.available = ok;
        out.remaining = ChannelDao.countDue(db, before, onlyUnavailable,
                Config.hideForeign(context), curatedOnly);
        out.deferred = aborted;
        Logx.i("check", "Проверено " + done + " каналов, доступно " + ok
                + (replaced > 0 ? ", заменено ссылок: " + replaced : "")
                + (probed > 0 ? ", новых ссылок проверено: " + probed : "")
                + (deferred > 0 ? ", отложено из-за сети: " + deferred : "")
                + (out.remaining > 0 ? ", в очереди ещё " + out.remaining : ""));
        return out;
    }

    /**
     * Never-tested mirrors probed in one pass. The regular queue only ever
     * looks at a channel's current stream, so a better HD mirror imported from
     * a new source would otherwise wait forever; a couple per channel, capped,
     * keeps the extra work small.
     */
    private static final int MAX_UNTESTED_PROBES = 80;

    private int probeUntested(SQLiteDatabase db, List<Channel> batch, StreamChecker checker,
                              ExecutorService pool, long now) {
        List<CheckJob> probes = new ArrayList<CheckJob>();
        for (Channel ch : batch) {
            if (probes.size() >= MAX_UNTESTED_PROBES) {
                break;
            }
            for (Stream s : StreamDao.untested(db, ch.id, 2)) {
                CheckJob job = new CheckJob();
                job.channel = ch;
                job.stream = s;
                probes.add(job);
                if (probes.size() >= MAX_UNTESTED_PROBES) {
                    break;
                }
            }
        }
        if (probes.isEmpty()) {
            return 0;
        }
        List<Future<StreamChecker.Result>> futures =
                new ArrayList<Future<StreamChecker.Result>>(probes.size());
        for (final CheckJob job : probes) {
            futures.add(pool.submit(new Callable<StreamChecker.Result>() {
                @Override
                public StreamChecker.Result call() {
                    return probe(db, checker, job.stream);
                }
            }));
        }
        int tested = 0;
        int logged = 0;
        for (int i = 0; i < probes.size(); i++) {
            CheckJob job = probes.get(i);
            StreamChecker.Result res;
            try {
                res = futures.get(i).get();
            } catch (Exception e) {
                continue;
            }
            tested++;
            if (!res.ok) {
                if (isOutage(res)) {
                    // network dropped: the mirror stays untested instead of bad
                    tested--;
                    continue;
                }
                StreamDao.recordFail(db, job.stream.id, 0, now, Config.failThreshold(context));
                if (logged < 8) {
                    logged++;
                    Logx.i("check", "Новая ссылка не работает для «"
                            + Text.oneLine(job.channel.name, 50) + "»: "
                            + Text.oneLine(res.summary(), 80) + " — "
                            + Text.oneLine(job.stream.url, 70));
                }
                continue;
            }
            lastStreamOkAt = System.currentTimeMillis();
            StreamDao.recordOk(db, job.stream.id, res.latencyMs, res.contentType, res.hls,
                    res.height, now);
            Stream best = StreamDao.bestLive(db, job.channel.id);
            if (best == null) {
                continue;
            }
            ChannelDao.promoteStream(db, job.channel.id, best.id, now);
            if (best.id == job.stream.id) {
                Logx.i("check", "Новая ссылка лучше текущей для «"
                        + Text.oneLine(job.channel.name, 50) + "»"
                        + (Quality.label(best.height).isEmpty() ? ""
                        : " (" + Quality.label(best.height) + ")") + ": "
                        + Text.oneLine(best.url, 80));
            }
        }
        if (tested > 0) {
            Logx.i("check", "Проверено новых ссылок: " + tested);
        }
        return tested;
    }

    /** How long a stream caught stuttering has to pass the stricter test. */
    private static final long SLOW_MEMORY_MS = 7 * 24 * 3600_000L;

    /**
     * Checks one stream and remembers stuttering. For a week after such a
     * verdict the stream must load with a wide margin to come back; without
     * this an overloaded server drifts in and out of the playlist.
     */
    private StreamChecker.Result probe(SQLiteDatabase db, StreamChecker checker, Stream s) {
        String key = "slow_" + s.id;
        String eveningKey = "slow_evening_" + s.id;
        long started = System.currentTimeMillis();
        boolean evening = Evening.is(started);
        boolean failedEvening = remembered(db, eveningKey, started);
        if (failedEvening && !evening) {
            // At three in the morning the same server is idle and passes any
            // test, only to freeze again at prime time.
            StreamChecker.Result wait = new StreamChecker.Result();
            wait.slow = true;
            wait.waitsEvening = true;
            wait.reason = "slow:evening";
            return wait;
        }
        boolean strict = failedEvening || remembered(db, key, started);
        StreamChecker.Result r = checker.check(s.url, strict);
        long now = System.currentTimeMillis();
        gauge.note(r.throughputBps, now);
        if (r.slow && gauge.busy(now)) {
            r.slow = false;
            r.linkBusy = true;
        } else if (r.slow) {
            KvDao.putLong(db, key, now);
            if (evening) {
                KvDao.putLong(db, eveningKey, now);
            }
        } else if (r.ok && strict) {
            KvDao.putLong(db, key, 0);
            KvDao.putLong(db, eveningKey, 0);
        }
        return r;
    }

    private static boolean remembered(SQLiteDatabase db, String key, long now) {
        long age = now - KvDao.getLong(db, key, 0);
        return age >= 0 && age < SLOW_MEMORY_MS;
    }

    private static final class CheckJob {
        Channel channel;
        Stream stream;
    }

    private static final class Alternative {
        boolean changed;
        boolean ok;
    }

    /**
     * Records one check result.
     *
     * @return 1 when the channel ended up available, 0 when it did not,
     *         -1 when nothing could be proven (name resolution died mid-pass)
     *         and no row was touched
     */
    private int applyResult(SQLiteDatabase db, CheckJob job, StreamChecker.Result res,
                            StreamChecker checker) {
        long now = System.currentTimeMillis();
        if (res.ok) {
            lastStreamOkAt = now;
        }
        if (res.reason != null && res.reason.startsWith("stale-window")) {
            Logx.w("check", "Битое окно плейлиста у «"
                    + Text.oneLine(job.channel.name, 50) + "»: самый старый сегмент уже удалён");
        } else if (res.reason != null && res.reason.startsWith("static:")) {
            Logx.w("check", "Стоп-кадр без звука у «"
                    + Text.oneLine(job.channel.name, 50) + "»: " + res.reason);
        } else if (res.reason != null && res.reason.startsWith("placeholder-playlist")) {
            Logx.w("check", "Заглушка вместо эфира у «"
                    + Text.oneLine(job.channel.name, 50) + "»: " + res.reason);
        }
        int threshold = res.slow ? 2 : Config.failThreshold(context);
        if (res.ok) {
            StreamDao.recordOk(db, job.stream.id, res.latencyMs, res.contentType, res.hls,
                    res.height, now);
            ChannelDao.afterCheck(db, job.channel.id, now, true, job.stream.id, 0,
                    ChannelDao.STATUS_OK);
            // HD preference: among verified streams keep the 1080p/720p/HD one
            Stream hd = StreamDao.bestLive(db, job.channel.id);
            if (hd != null && hd.id != job.stream.id) {
                ChannelDao.promoteStream(db, job.channel.id, hd.id, now);
                String label = com.iptvcollector.util.Quality.label(hd.height);
                Logx.i("check", "HD-вариант выбран для «"
                        + Text.oneLine(job.channel.name, 50) + "»"
                        + (label.isEmpty() ? "" : " (" + label + ")") + ": "
                        + Text.oneLine(hd.url, 80));
            }
            return 1;
        }
        StreamDao.recordFail(db, job.stream.id,
                res.hardFail ? Math.max(0, threshold - 1) : job.stream.failStreak,
                now, threshold);
        int streak = res.hardFail ? threshold : job.stream.failStreak + 1;
        int okCount = StreamDao.okCount(db, job.channel.id);
        int status;
        if (okCount > 0) {
            status = ChannelDao.STATUS_OK;
        } else if (com.iptvcollector.util.Backoff.shouldMarkUnavailable(streak, threshold)) {
            status = ChannelDao.STATUS_UNAVAILABLE;
        } else if (job.channel.status == ChannelDao.STATUS_UNAVAILABLE) {
            status = ChannelDao.STATUS_UNAVAILABLE;
        } else {
            status = ChannelDao.STATUS_UNKNOWN;
        }
        ChannelDao.afterCheck(db, job.channel.id, now, false, job.stream.id, streak, status);
        // The channel stays available through a mirror: point the playlist at
        // that verified mirror at once. Otherwise the playlist join
        // (preferred stream must be verified) would hide the channel until the
        // next full pass, which is exactly how the federal block disappeared.
        if (okCount > 0) {
            Stream mirror = StreamDao.bestLive(db, job.channel.id);
            if (mirror != null && mirror.id != job.stream.id) {
                ChannelDao.promoteStream(db, job.channel.id, mirror.id, now);
                Logx.i("check", "Основной поток не открылся — выбран проверенный: «"
                        + Text.oneLine(job.channel.name, 45) + "» ("
                        + Text.oneLine(String.valueOf(res.reason), 40) + ")");
            }
        }
        if (res.waitsEvening) {
            return 0;                   // already reported in the evening
        }
        if (res.slow) {
            Logx.w("check", (Evening.is(now) ? "Затыкается вечером: «" : "Затыкается: «")
                    + Text.oneLine(job.channel.name, 50) + "» ("
                    + res.reason + ")");
        } else if (res.hardFail && !"system-tls".equals(res.reason)) {
            Logx.w("check", "Заглушка вместо эфира у «" + Text.oneLine(job.channel.name, 50)
                    + "»: " + res.reason);
        } else if (res.hardFail) {
            Logx.w("check", "Плеер не откроет HTTPS («" + Text.oneLine(job.channel.name, 45)
                    + "»): сертификат не принят системным хранилищем");
        } else if (streak == threshold) {
            Logx.w("check", "Канал недоступен: " + Text.oneLine(job.channel.name, 60) + " ("
                    + res.reason + ")");
        }
        return 0;
    }

    /**
     * True when a failed check says nothing about the stream: the box itself
     * could not resolve anything at that moment. Such results are never
     * written to the database.
     */
    private boolean isOutage(StreamChecker.Result res) {
        if (res == null || res.ok) {
            return false;
        }
        if (res.linkBusy) {
            return true;
        }
        String reason = res.reason == null ? "" : res.reason;
        if (reason.startsWith("dns")) {
            return !Net.dnsUsable(Config.connectTimeoutMs(context));
        }
        // Wi-Fi that drops in the middle of a pass does not fail with "dns":
        // the names are cached, the sockets time out. Those results used to be
        // written as stream failures. A timeout or a socket error counts as a
        // verdict only while the box itself can still reach the internet.
        if (!looksLikeLinkDown(reason)) {
            return false;
        }
        if (System.currentTimeMillis() - lastStreamOkAt < 30_000L) {
            return false;               // another stream answered a moment ago
        }
        return !Net.online(Config.connectTimeoutMs(context));
    }

    /** Failure reasons a dead link produces: a timeout or a socket error. */
    static boolean looksLikeLinkDown(String reason) {
        String r = reason == null ? "" : reason;
        if (r.startsWith("segment-")) {
            r = r.substring("segment-".length());
        } else if (r.startsWith("variant-")) {
            r = r.substring("variant-".length());
        }
        return r.equals("timeout") || r.startsWith("io:");
    }

    /** Looks for a different URL of the same channel; never invents URLs. */
    private Alternative tryAlternative(SQLiteDatabase db, CheckJob job, StreamChecker checker) {
        Alternative alt = new Alternative();
        try {
            List<Stream> candidates = StreamDao.forChannel(db, job.channel.id);
            int tried = 0;
            for (Stream cand : candidates) {
                if (cand.id == job.stream.id || !cand.active) {
                    continue;
                }
                if (tried >= 3) {
                    break;
                }
                tried++;
                StreamChecker.Result r = probe(db, checker, cand);
                if (isOutage(r)) {
                    // network gone: do not judge the mirror
                    return alt;
                }
                long now = System.currentTimeMillis();
                if (r.ok) {
                    lastStreamOkAt = now;
                    StreamDao.recordOk(db, cand.id, r.latencyMs, r.contentType, r.hls,
                            r.height, now);
                    ChannelDao.promoteStream(db, job.channel.id, cand.id, now);
                    alt.changed = true;
                    alt.ok = true;
                    Logx.i("check", "Замена ссылки для «" + Text.oneLine(job.channel.name, 50)
                            + "»: " + Text.oneLine(cand.url, 80) + " (старая сохранена)");
                    return alt;
                } else {
                    StreamDao.recordFail(db, cand.id, cand.failStreak, now,
                            Config.failThreshold(context));
                }
            }
        } catch (Throwable t) {
            Logx.w("check", "Замена невозможна: " + t.getClass().getSimpleName()
                    + ": " + Text.oneLine(String.valueOf(t.getMessage()), 80));
        }
        return alt;
    }

    // --------------------------------------------------------------- playlist

    public PlaylistGenerator.Result generatePlaylist() {
        try {
            SQLiteDatabase db = Db.get(context).getWritableDatabase();
            int fixed = ChannelDao.repairPreferred(db, System.currentTimeMillis());
            if (fixed > 0) {
                Logx.i("playlist", "Основной поток заменён проверенным зеркалом: " + fixed);
            }
        } catch (Throwable t) {
            Logx.w("playlist", "Не удалось восстановить основные потоки: "
                    + t.getClass().getSimpleName());
        }
        return new PlaylistGenerator(context).generate();
    }

    public boolean epgNow() {
        return new EpgManager(context).refresh(true);
    }
}
