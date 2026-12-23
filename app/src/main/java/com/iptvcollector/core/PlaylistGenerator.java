package com.iptvcollector.core;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.db.Channel;
import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.KvDao;
import com.iptvcollector.db.Stream;
import com.iptvcollector.db.StreamDao;
import com.iptvcollector.m3u.M3uParser;
import com.iptvcollector.playlist.PlaylistBuilder;
import com.iptvcollector.util.AtomicFiles;
import com.iptvcollector.util.Categories;
import com.iptvcollector.util.ChannelNames;
import com.iptvcollector.util.CuratedCatalogue;
import com.iptvcollector.util.Federal;
import com.iptvcollector.util.GuideNames;
import com.iptvcollector.util.HiddenChannels;
import com.iptvcollector.util.Logos;
import com.iptvcollector.util.PlaylistOrdering;
import com.iptvcollector.util.Quality;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.io.File;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds and atomically publishes the consolidated playlist. */
public final class PlaylistGenerator {

    public static final String KV_LAST_TIME = "playlist_time";
    public static final String KV_LAST_COUNT = "playlist_count";

    public static final class Result {
        public boolean written;
        public int count;
        public String reason = "";
    }

    private final Context context;

    public PlaylistGenerator(Context context) {
        this.context = context.getApplicationContext();
    }

    public Result generate() {
        Result out = new Result();
        SQLiteDatabase db = Db.get(context).getWritableDatabase();
        int max = Config.maxPlaylist(context);
        boolean hide = Config.hideForeign(context);
        List<Channel> rows = ChannelDao.playlistRows(db, max, hide);
        if (rows.isEmpty() && Config.includeUnavailable(context)) {
            // optional mode: publish channels even when their last check failed
            rows = ChannelDao.allRows(db, max, hide);
        }
        if (rows.isEmpty()) {
            out.reason = "no-available-channels";
            File existing = PlaylistFiles.playlist(context);
            if (existing.exists() && existing.length() > 0) {
                Logx.w("playlist", "Нет доступных каналов — оставлен прежний плейлист");
            }
            return out;
        }
        // The editorial catalogue decides what the household actually sees.
        // Public lists bring thousands of feeds, and keyword categories cannot
        // tell a Krasnodar channel from an Indian one. Everything outside the
        // registry stays in the database but never reaches the player.
        CuratedCatalogue catalogue = CuratedCatalogue.load(context);
        if (catalogue.active()) {
            int before = rows.size();
            rows = catalogue.apply(rows);
            Logx.i("playlist", "Курируемый каталог: " + rows.size() + " из " + before
                    + " доступных (в списке " + catalogue.size() + ")");
            if (rows.isEmpty()) {
                out.reason = "curated-empty";
                File existing = PlaylistFiles.playlist(context);
                if (existing.exists() && existing.length() > 0) {
                    Logx.w("playlist", "Каталог не дал каналов — оставлен прежний плейлист");
                }
                return out;
            }
            rows = withoutHidden(rows, HiddenChannels.parse(
                    KvDao.get(db, HiddenChannels.KV, "")));
        }
        // One channel can arrive from several lists under different spellings
        // ("Дон 24" / "ДОН 24 HD", "Смотрим 100% Классика" / "Smotrim 100%
        // Klassika (1080p)"). Merge those copies before ordering, so the
        // survivor keeps the best stream, the best name and the right category.
        int beforeMerge = rows.size();
        rows = mergeDuplicates(rows);
        if (rows.size() != beforeMerge) {
            Logx.i("playlist", "Слито дублей каналов: " + (beforeMerge - rows.size()));
        }
        // A time-shifted feed ("Россия 1 +1", "Россия К dubl2") must never play
        // under the live channel's name; prefer a verified live mirror.
        preferLiveFeeds(db, rows);
        // Stable per-channel positions: federal twenty first, then the rest.
        // Positions are renumbered without gaps and persisted, so a channel
        // keeps its place even when its stream URL changes.
        Map<Long, Channel> byId = new HashMap<Long, Channel>(rows.size() * 2);
        List<PlaylistOrdering.Row> ordering = new ArrayList<PlaylistOrdering.Row>(rows.size());
        int quality = 0;
        for (Channel ch : rows) {
            byId.put(ch.id, ch);
            boolean isQuality = Urls.isQualityStream(ch.streamUrl);
            if (isQuality) {
                quality++;
            }
            PlaylistOrdering.Row orderingRow = new PlaylistOrdering.Row(ch.id, ch.name,
                    ch.category, ch.slot, ch.isForeign != 0, isQuality);
            orderingRow.priority = ch.priority;
            ordering.add(orderingRow);
        }
        List<PlaylistOrdering.Row> ordered = PlaylistOrdering.order(ordering);
        int moved = 0;
        for (PlaylistOrdering.Row r : ordered) {
            Channel ch = byId.get(r.id);
            if (ch == null) {
                continue;
            }
            if (ch.slot != r.newSlot) {
                ChannelDao.updateSlot(db, r.id, r.newSlot);
                moved++;
            }
            ch.slot = r.newSlot;
        }
        if (moved > 0) {
            Logx.i("playlist", "Слоты обновлены: " + moved + " перестановок");
        }
        if (quality > 0) {
            Logx.i("playlist", "Качественных потоков (Rutube/VK): " + quality);
        }
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>(ordered.size());
        for (PlaylistOrdering.Row r : ordered) {
            Channel ch = byId.get(r.id);
            if (ch == null || ch.streamUrl == null || ch.streamUrl.isEmpty()) {
                continue;
            }
            PlaylistBuilder.Item item = new PlaylistBuilder.Item();
            String shown = ChannelNames.display(ch.name, ch.tvgIdBase);
            item.name = shown.isEmpty() ? ch.name : shown;
            item.tvgId = ch.tvgIdBase;
            // tvg-name is what DRM Play sends to its EPG service for the guide
            // lookup; stream details in it ("(1080p)", "[Not 24/7]") make the
            // service miss the channel, so match against a clean name while
            // the title keeps the full label.
            String guide = ch.tvgName.isEmpty() ? item.name : ch.tvgName;
            guide = ChannelNames.display(guide, ch.tvgIdBase);
            item.tvgName = GuideNames.forMatch(guide.isEmpty() ? item.name : guide);
            item.logo = resolveLogo(ch);
            item.group = Categories.title(ch.category);
            item.url = ch.streamUrl;
            item.language = ch.language;
            item.categoryRank = Categories.rank(ch.category);
            item.sortIndex = r.newSlot;
            item.height = ch.streamHeight;
            item.latencyMs = ch.streamLatency;
            item.failStreak = ch.streamFailStreak;
            item.lastOk = ch.streamLastOk;
            if (Categories.RU_FEDERAL.equals(ch.category)) {
                item.federalSlot = Federal.indexOf(ch.name, ch.tvgIdBase);
            }
            items.add(item);
        }
        if (items.isEmpty()) {
            out.reason = "no-usable-items";
            return out;
        }
        // PlaylistBuilder drops duplicate URLs and duplicate (group, name)
        // pairs; apply the same rules here so the sanity check below compares
        // equal counts ("Россия 1" and "Россия 1 HD" normalize to one entry).
        // When two rows share a name, keep the better stream: higher
        // resolution first, then lower measured latency, then the shorter
        // failure streak, then the freshest success. A 1080p duplicate must
        // not lose to the 576p row that happened to have the lower slot
        // number, and of two 1080p mirrors the faster one wins.
        List<PlaylistBuilder.Item> sorted = uniqueItems(items);
        if (sorted.isEmpty()) {
            out.reason = "no-usable-items";
            return out;
        }
        // The guide URL is advertised unconditionally (0.3.5): a playlist
        // generated before the first epg.xml existed used to stay without
        // url-tvg forever, and the player then never learned where the guide
        // lives — the TV box showed no EPG until the list was re-imported.
        // 0.8.3: it stays in the header even while the guide itself is
        // switched off, so the playlist the player reads does not change; the
        // server answers that address with an empty valid document.
        String epgUrl = "http://127.0.0.1:" + Config.port(context) + "/epg.xml";
        String text = PlaylistBuilder.build(sorted, epgUrl);
        // sanity check: the document must parse back with the same entry count
        try {
            final int[] parsed = {0};
            M3uParser.ParseResult pr = new M3uParser().parse(new StringReader(text),
                    new M3uParser.Listener() {
                        @Override
                        public void onEntry(com.iptvcollector.m3u.M3uEntry entry) {
                            parsed[0]++;
                        }
                    });
            if (pr.entries != sorted.size() || parsed[0] != sorted.size()) {
                out.reason = "sanity-check-failed";
                Logx.e("playlist", "Проверка нового плейлиста не пройдена — файл не заменён");
                return out;
            }
        } catch (Exception e) {
            out.reason = "sanity-exception";
            return out;
        }
        File target = PlaylistFiles.playlist(context);
        File backup = PlaylistFiles.playlistBackup(context);
        // A cycle rebuilds the playlist up to half a dozen times and most of
        // the rebuilds produce the same text. Writing it again cost a flash
        // write each time and, worse, copied the identical file over the
        // backup, so the "previous version" was lost after two rebuilds.
        boolean same = target.length() > 0
                && text.equals(AtomicFiles.readUtf8(target, 4 * 1024 * 1024));
        if (!same) {
            boolean ok = AtomicFiles.writeText(target, text, backup);
            if (!ok || target.length() == 0) {
                out.reason = "write-failed";
                Logx.e("playlist", "Не удалось записать playlist.m3u");
                return out;
            }
        }
        long now = System.currentTimeMillis();
        KvDao.putLong(db, KV_LAST_TIME, now);
        KvDao.putLong(db, KV_LAST_COUNT, sorted.size());
        out.written = true;
        out.count = sorted.size();
        if (!same) {
            Logx.i("playlist", "Плейлист обновлён: " + sorted.size() + " каналов, "
                    + (text.length() / 1024) + " КБ");
        }
        return out;
    }

    /** Drops what the household hid; hiding everything is ignored. */
    static List<Channel> withoutHidden(List<Channel> rows, HiddenChannels hidden) {
        if (hidden.isEmpty()) {
            return rows;
        }
        List<Channel> out = new ArrayList<Channel>(rows.size());
        for (Channel ch : rows) {
            if (!hidden.hides(ch.category, ch.name)) {
                out.add(ch);
            }
        }
        return out.isEmpty() ? rows : out;
    }

    public static int lastCount(Context c) {
        return (int) KvDao.getLong(Db.get(c).getReadableDatabase(), KV_LAST_COUNT, 0);
    }

    /**
     * Collapses copies of one channel that came from different sources.
     *
     * <p>The first copy becomes the survivor; later ones contribute their
     * better stream, better display name, usable tvg-id and the more specific
     * category. The order of the first occurrences is preserved, so the
     * federal block and the existing slots do not move.</p>
     *
     * <p>Pure function over the row list, unit-testable.</p>
     */
    static List<Channel> mergeDuplicates(List<Channel> rows) {
        List<Channel> out = new ArrayList<Channel>(rows.size());
        Map<String, Channel> byKey = new HashMap<String, Channel>(rows.size() * 2);
        for (Channel ch : rows) {
            String key = ChannelNames.identity(ch.name, ch.tvgIdBase);
            if (key.isEmpty()) {
                out.add(ch);
                continue;
            }
            Channel kept = byKey.get(key);
            if (kept == null) {
                byKey.put(key, ch);
                out.add(ch);
            } else {
                mergeInto(kept, ch);
            }
        }
        return out;
    }

    /** True when the title needs no cleanup: no quality tags, no translation. */
    private static boolean isCleanName(String name, String tvgId) {
        String raw = Text.trim(name);
        return !raw.isEmpty() && raw.equals(ChannelNames.display(raw, tvgId));
    }

    private static void mergeInto(Channel kept, Channel add) {
        if (Quality.isBetterStream(add.streamHeight, add.streamLatency, add.streamFailStreak,
                add.streamLastOk, kept.streamHeight, kept.streamLatency, kept.streamFailStreak,
                kept.streamLastOk)) {
            kept.streamId = add.streamId;
            kept.streamUrl = add.streamUrl;
            kept.streamStatus = add.streamStatus;
            kept.streamHeight = add.streamHeight;
            kept.streamLatency = add.streamLatency;
            kept.streamFailStreak = add.streamFailStreak;
            kept.streamLastOk = add.streamLastOk;
        }
        boolean betterName = ChannelNames.score(add.name, add.tvgIdBase)
                > ChannelNames.score(kept.name, kept.tvgIdBase);
        if (!betterName && ChannelNames.score(add.name, add.tvgIdBase)
                == ChannelNames.score(kept.name, kept.tvgIdBase)) {
            // equal-looking names: prefer the spelling that needs no cleanup,
            // so "Смотрим 100% Классика" beats "Smotrim 100% Klassika (1080p)"
            boolean addClean = isCleanName(add.name, add.tvgIdBase);
            boolean keptClean = isCleanName(kept.name, kept.tvgIdBase);
            betterName = addClean && !keptClean;
        }
        if (betterName) {
            kept.name = add.name;
            if (!add.tvgName.isEmpty()) {
                kept.tvgName = add.tvgName;
            }
        }
        boolean keptIdUsable = Text.isUsableTvgId(Text.tvgIdBase(kept.tvgId));
        boolean addIdUsable = Text.isUsableTvgId(Text.tvgIdBase(add.tvgId));
        if (addIdUsable && (!keptIdUsable || betterName)) {
            kept.tvgId = add.tvgId;
            kept.tvgIdBase = add.tvgIdBase;
            kept.epgId = add.epgId;
        }
        if (kept.logo.isEmpty() && !add.logo.isEmpty()) {
            kept.logo = add.logo;
        }
        if ("ru".equals(add.language) && !"ru".equals(kept.language)) {
            kept.language = "ru";
        }
        kept.category = ChannelNames.preferredCategory(kept.category, add.category);
        if (kept.isForeign != 0 && add.isForeign == 0) {
            kept.isForeign = 0;
        }
    }

    /**
     * Replaces a time-shifted preferred stream with a verified live one, and
     * hides the channel when no live feed is verified at all.
     *
     * <p>"Россия 1" in the playlist used to play {@code russia1_plus1} and
     * "Россия К" {@code russia_k_dubl2}, which shifts the whole schedule by
     * one and two hours while the guide stays on the live grid.</p>
     */
    private void preferLiveFeeds(SQLiteDatabase db, List<Channel> rows) {
        for (Channel ch : rows) {
            if (!Urls.isTimeShift(ch.streamUrl)) {
                continue;
            }
            Stream live = StreamDao.bestLive(db, ch.id);
            if (live == null) {
                // No live feed passed a check: an hour-old schedule under the
                // live name is worse than a channel missing for one pass.
                Logx.i("playlist", "Сдвиг времени скрыт без live-потока: "
                        + Text.oneLine(ch.name, 40));
                ch.streamUrl = "";
                ch.streamId = 0;
                continue;
            }
            ch.streamId = live.id;
            ch.streamUrl = live.url;
            ch.streamStatus = live.status;
            ch.streamHeight = live.height;
            ch.streamLatency = live.latencyMs;
            ch.streamFailStreak = live.failStreak;
            ch.streamLastOk = live.lastOk;
            Logx.i("playlist", "Сдвиг времени заменён на live-поток: "
                    + Text.oneLine(ch.name, 40));
        }
    }

    /**
     * Drops the entries that would duplicate another one: the same URL twice,
     * the same (group, name) twice, and the same federal slot twice.
     *
     * <p>The federal rule matters because one channel can arrive from two
     * sources under two names - «Россия К» from the built-in list and «Россия
     * Культура HD» from DRM Play - and each copy used to take a position in the
     * federal block. Of two copies the better stream wins (see
     * {@link Quality#isBetterStream}).
     *
     * <p>Pure function, so a unit test can cover the rules without a database.
     */
    static List<PlaylistBuilder.Item> uniqueItems(List<PlaylistBuilder.Item> items) {
        List<PlaylistBuilder.Item> unique = new ArrayList<PlaylistBuilder.Item>(items.size());
        Set<String> seenUrls = new HashSet<String>();
        Map<String, Integer> byName = new HashMap<String, Integer>();
        Map<Integer, Integer> byFederalSlot = new HashMap<Integer, Integer>();
        for (PlaylistBuilder.Item it : items) {
            if (Text.isBlank(it.name) || !Urls.isHttp(it.url)) {
                continue;
            }
            if (!seenUrls.add(Urls.key(it.url))) {
                continue;
            }
            if (it.federalSlot >= 0) {
                Integer at = byFederalSlot.get(it.federalSlot);
                if (at != null) {
                    PlaylistBuilder.Item kept = unique.get(at);
                    if (Quality.isBetterStream(it.height, it.latencyMs, it.failStreak, it.lastOk,
                            kept.height, kept.latencyMs, kept.failStreak, kept.lastOk)) {
                        unique.set(at, it);
                    }
                    continue;
                }
                byFederalSlot.put(it.federalSlot, unique.size());
            }
            String group = Text.attr(it.group);
            if (group.isEmpty()) {
                group = "Другие";
            }
            String nameKey = group + "|" + Text.nameKey(it.name);
            Integer at = byName.get(nameKey);
            if (at != null) {
                PlaylistBuilder.Item kept = unique.get(at);
                if (Quality.isBetterStream(it.height, it.latencyMs, it.failStreak, it.lastOk,
                        kept.height, kept.latencyMs, kept.failStreak, kept.lastOk)) {
                    unique.set(at, it);
                }
                continue;
            }
            byName.put(nameKey, unique.size());
            unique.add(it);
        }
        return unique;
    }

    /**
     * Logo URL for the playlist.
     *
     * <ul>
     *   <li>a download already in the local cache — served from
     *       /logo/, fast and immune to remote outages;</li>
     *   <li>a remote URL that works (not imgur) — kept as is;</li>
     *   <li>imgur (answers 429 from this network) or nothing — a local
     *       /logo/ address that answers with the cached file or a generated
     *       name tile, never a broken image.</li>
     * </ul>
     */
    private String resolveLogo(Channel ch) {
        String key = Logos.keyFor(ch.id);
        if (LogoStore.cached(context, key) != null) {
            return Logos.localUrl(baseLogoUrl(), ch.id, null);
        }
        String remote = Text.trim(ch.logo);
        if (!Logos.isBlocked(remote)) {
            return remote;
        }
        return Logos.localUrl(baseLogoUrl(), ch.id, ch.name);
    }

    private String baseLogoUrl() {
        return "http://127.0.0.1:" + Config.port(context);
    }
}
