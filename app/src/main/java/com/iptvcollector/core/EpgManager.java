package com.iptvcollector.core;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.db.Channel;
import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.KvDao;
import com.iptvcollector.m3u.M3uParser;
import com.iptvcollector.net.Net;
import com.iptvcollector.util.AtomicFiles;
import com.iptvcollector.util.Federal;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.zip.GZIPInputStream;

import javax.xml.parsers.SAXParserFactory;

/**
 * Downloads XMLTV guides, keeps only the channels present in the generated
 * playlist and writes a compact local epg.xml. EPG is optional: every failure
 * leaves the previous guide untouched.
 *
 * <p>Parsing uses the platform SAX (Expat) parser in a single streaming pass.
 * Public guides are often 40-50 MB compressed / several hundred MB of XML, and
 * the pull parser used before was an order of magnitude slower on cheap TV
 * boxes (many minutes of blocked collector time). SAX never buffers the guide
 * in memory and is fast enough to finish in under a minute on ARMv7.</p>
 */
public final class EpgManager {

    public static final String KV_EPG_TIME = "epg_time";
    public static final String KV_EPG_COUNT = "epg_count";
    /** Last moment a copied programme still covers (epoch millis). */
    public static final String KV_EPG_UNTIL = "epg_until";
    /** Last download attempt, successful or not (epoch millis). */
    public static final String KV_EPG_ATTEMPT = "epg_attempt";

    /*
     * it999 is a 44 MB gzip / 300 MB XML guide. On the ARMv7 box five minutes
     * of parsing only reached a fifth of the file, which is exactly why the
     * federal channels had no programmes (НТВ, СТС, ТНТ sit late in the file).
     * Both budgets are raised and the copied window is cut to 12h back and
     * 72h ahead, so a complete guide fits comfortably.
     */
    private static final long MAX_DOWNLOAD_BYTES = 64L * 1024 * 1024;
    private static final long MAX_DOWNLOAD_MS = 10 * 60 * 1000L;
    private static final long MAX_PARSE_MS = 20 * 60 * 1000L;
    private static final long MAX_OUTPUT_CHARS = 8L * 1024 * 1024;
    private static final int MAX_PROGRAMMES = 40000;
    private static final int MAX_TEXT_CHARS = 4096;
    private static final int MAX_NAMES_PER_CHANNEL = 20;
    /** Keep a little past programming, as players show the last hour or so. */
    static final long WINDOW_BEFORE_MS = 12 * 3600_000L;
    /** Never copy more than three days ahead: the guide is refreshed daily. */
    static final long WINDOW_AFTER_MS = 72 * 3600_000L;
    /** The merged guide (it999 + teleguide) never grows past this. */
    private static final long MERGE_MAX_BYTES = 10L * 1024 * 1024;

    private final Context context;

    public EpgManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public boolean refresh(boolean force) {
        if (!Config.epgEnabled(context)) {
            return false;
        }
        SQLiteDatabase db = Db.get(context).getWritableDatabase();
        long now = System.currentTimeMillis();
        long last = KvDao.getLong(db, KV_EPG_TIME, 0);
        long until = KvDao.getLong(db, KV_EPG_UNTIL, 0);
        long interval = Config.epgHours(context) * 3600_000L;
        if (!force && last > 0 && now - last < interval && until >= now) {
            return false;
        }
        List<String> urls = Config.epgSources(context);
        if (urls.isEmpty()) {
            return false;
        }
        KvDao.putLong(db, KV_EPG_ATTEMPT, now);
        List<Channel> rows = ChannelDao.playlistRows(db, Config.maxPlaylist(context), false);
        Set<String> ids = new HashSet<String>();
        Map<String, String> byLowerId = new HashMap<String, String>();
        Map<String, String> byName = new HashMap<String, String>();
        Map<String, String> byNameAlt = new HashMap<String, String>();
        Map<Integer, String> byFederal = new HashMap<Integer, String>();
        Set<Integer> ambiguousFederal = new HashSet<Integer>();
        Set<String> ambiguous = new HashSet<String>();
        Set<String> ambiguousAlt = new HashSet<String>();
        Map<String, String> titles = new HashMap<String, String>();
        for (Channel ch : rows) {
            String id = Text.trim(ch.tvgIdBase);
            if (id.isEmpty()) {
                continue;
            }
            ids.add(id);
            byLowerId.put(id.toLowerCase(Locale.ROOT), id);
            titles.put(id, ch.name);
            String key = Text.nameKey(ch.name);
            if (!key.isEmpty()) {
                String prev = byName.put(key, id);
                if (prev != null && !prev.equals(id)) {
                    ambiguous.add(key);
                }
            }
            // Looser key: guides write "Телеканал Звезда" where the playlist
            // writes "Звезда"; both sides normalize the same way, and names
            // that collapse together are remembered and matched by nobody.
            String alt = Text.nameKeyLoose(ch.name);
            if (!alt.isEmpty() && !alt.equals(key)) {
                String prevAlt = byNameAlt.put(alt, id);
                if (prevAlt != null && !prevAlt.equals(id)) {
                    ambiguousAlt.add(alt);
                }
            }
            int slot = Federal.indexOf(ch.name, ch.tvgId);
            if (slot >= 0) {
                // Two playlist entries of the same federal channel (a duplicate
                // imported under another tvg-id) must not both receive a guide.
                String prev = byFederal.put(slot, id);
                if (prev != null && !prev.equals(id)) {
                    ambiguousFederal.add(slot);
                }
            }
        }
        for (Integer slot : ambiguousFederal) {
            byFederal.remove(slot);
        }
        if (ids.isEmpty()) {
            return false;
        }
        File target = PlaylistFiles.epg(context);
        File temp = new File(PlaylistFiles.cacheDir(context), "epg_download.tmp");
        File fallback = new File(target.getPath() + ".fallback");
        GuideResult best = null;
        String bestUrl = "";
        String baseSource = "";
        Set<String> covered = null;
        Map<String, String> icons = new HashMap<String, String>();
        boolean any = false;
        for (String url : urls) {
            if (!Urls.isHttp(url)) {
                continue;
            }
            try {
                Logx.progress("Загрузка телепрограммы…");
                if (!download(url, temp)) {
                    continue;
                }
                Logx.progress("Обработка телепрограммы…");
                File tmpOut = new File(target.getPath() + ".tmp");
                Map<String, String> idMap = new HashMap<String, String>();
                GuideResult res = writeGuide(temp, tmpOut, byLowerId, byName, byNameAlt,
                        byFederal, ambiguous, ambiguousAlt, titles, null, idMap, now);
                if (res.programmes <= 0 || tmpOut.length() == 0) {
                    tmpOut.delete();
                    Logx.w("epg", "В программе нет передач для наших каналов");
                    continue;
                }
                if (res.covering <= 0) {
                    // A guide that stops before "now" is worse than none: the
                    // player would show empty rows for every channel.
                    tmpOut.delete();
                    Logx.w("epg", "Программа устарела (нет передач на сейчас): "
                            + Text.hostOf(url));
                    continue;
                }
                if (res.truncated) {
                    // The parse budget cut the file short. Keep it only as a
                    // candidate and give the next address a chance: a complete
                    // smaller guide beats a partial big one.
                    if (best == null || res.programmes > best.programmes) {
                        if (best != null) {
                            fallback.delete();
                        }
                        best = res;
                        bestUrl = url;
                        AtomicFiles.publish(tmpOut, fallback, null);
                    } else {
                        tmpOut.delete();
                    }
                    Logx.w("epg", "Программа не разобрана целиком: " + res.programmes
                            + " передач, продолжаю со следующего адреса");
                    continue;
                }
                if (AtomicFiles.publish(tmpOut, target, null)) {
                    publish(db, target, res, idMap.size(), url);
                    covered = res.targets;
                    icons.putAll(res.icons);
                    baseSource = url;
                    any = true;
                    break;
                }
                tmpOut.delete();
            } catch (Throwable t) {
                Logx.w("epg", "Ошибка EPG: " + Text.oneLine(t.getClass().getSimpleName() + " "
                        + t.getMessage(), 120));
            } finally {
                temp.delete();
            }
        }
        if (!any && best != null && fallback.length() > 0) {
            if (AtomicFiles.publish(fallback, target, null)) {
                publish(db, target, best, 0, bestUrl);
                covered = best.targets;
                icons.putAll(best.icons);
                baseSource = bestUrl;
                any = true;
            }
        }
        fallback.delete();
        // 0.3.5: the first guide no longer wins the whole refresh. Channels
        // it does not carry are filled from the next address (teleguide has
        // the regional channels it999 lacks), so a channel keeps its guide
        // even when its source is only one of the two.
        if (any && covered != null && urls.size() > 1) {
            boolean merged = mergeExtraGuides(db, target, baseSource, covered, icons,
                    urls, byLowerId, byName, byNameAlt, byFederal, ambiguous, ambiguousAlt,
                    titles, now);
            any = merged || any;
        }
        if (any) {
            applyGuideIcons(db, icons);
        }
        return any;
    }

    /**
     * Copies channels the base guide lacks from the remaining addresses into
     * the published epg.xml. Each source is parsed with the base coverage as
     * a skip list, so only genuinely new channels are merged.
     */
    private boolean mergeExtraGuides(SQLiteDatabase db, File target, String baseSource,
                                     Set<String> covered, Map<String, String> icons,
                                     List<String> urls, Map<String, String> byLowerId,
                                     Map<String, String> byName, Map<String, String> byNameAlt,
                                     Map<Integer, String> byFederal, Set<String> ambiguous,
                                     Set<String> ambiguousAlt, Map<String, String> titles,
                                     long now) {
        boolean merged = false;
        File temp = new File(PlaylistFiles.cacheDir(context), "epg_download.tmp");
        File extra = new File(target.getPath() + ".extra");
        File mergedOut = new File(target.getPath() + ".merged");
        for (String url : urls) {
            if (!Urls.isHttp(url) || url.equals(baseSource)) {
                continue;
            }
            try {
                Logx.progress("Дозагрузка телепрограммы…");
                if (!download(url, temp)) {
                    continue;
                }
                Logx.progress("Обработка телепрограммы…");
                Map<String, String> idMap = new HashMap<String, String>();
                GuideResult res = writeGuide(temp, extra, byLowerId, byName, byNameAlt,
                        byFederal, ambiguous, ambiguousAlt, titles, covered, idMap, now);
                if (res.programmes <= 0 || idMap.isEmpty()) {
                    continue;
                }
                if (target.length() + extra.length() > MERGE_MAX_BYTES) {
                    Logx.w("epg", "Объединённая программа слишком велика — "
                            + Text.hostOf(url) + " пропущен");
                    break;
                }
                if (!mergeFiles(target, extra, mergedOut)) {
                    continue;
                }
                if (AtomicFiles.publish(mergedOut, target, null)) {
                    covered.addAll(res.targets);
                    icons.putAll(res.icons);
                    long count = KvDao.getLong(db, KV_EPG_COUNT, 0) + res.programmes;
                    KvDao.putLong(db, KV_EPG_COUNT, count);
                    long until = KvDao.getLong(db, KV_EPG_UNTIL, 0);
                    if (res.untilMs > until) {
                        KvDao.putLong(db, KV_EPG_UNTIL, res.untilMs);
                    }
                    Logx.i("epg", "Добавлены каналы из " + Text.hostOf(url) + ": "
                            + idMap.size() + ", передач " + res.programmes);
                    merged = true;
                }
            } catch (Throwable t) {
                Logx.w("epg", "Ошибка дозагрузки EPG: "
                        + Text.oneLine(t.getClass().getSimpleName() + " " + t.getMessage(), 120));
            } finally {
                temp.delete();
                extra.delete();
            }
        }
        return merged;
    }

    /** Streams two published guides into one document, without parsing. */
    static boolean mergeFiles(File base, File extra, File out) {
        java.io.BufferedReader rb = null;
        java.io.BufferedReader re = null;
        Writer w = null;
        try {
            rb = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new FileInputStream(base), "UTF-8"), 65536);
            re = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new FileInputStream(extra), "UTF-8"), 65536);
            w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out), "UTF-8"),
                    65536);
            String line;
            while ((line = rb.readLine()) != null) {
                if (line.trim().equals("</tv>")) {
                    break;
                }
                w.write(line);
                w.write('\n');
            }
            boolean body = false;
            while ((line = re.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("<tv ")) {
                    body = true;
                    continue;
                }
                if (t.equals("</tv>")) {
                    break;
                }
                if (t.startsWith("<?xml") || !body) {
                    continue;
                }
                w.write(line);
                w.write('\n');
            }
            w.write("</tv>\n");
            w.flush();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            AtomicFiles.closeQuietly(rb);
            AtomicFiles.closeQuietly(re);
            AtomicFiles.closeQuietly(w);
        }
    }

    /**
     * Guide channels ship an icon (epg.one). Where the playlist logo is the
     * dead imgur link or empty, the guide icon takes its place — the DB is
     * updated so the next playlist rebuild advertises a working logo.
     */
    private void applyGuideIcons(SQLiteDatabase db, Map<String, String> icons) {
        if (icons.isEmpty()) {
            return;
        }
        int done = 0;
        android.database.sqlite.SQLiteStatement st = null;
        db.beginTransaction();
        try {
            st = db.compileStatement("UPDATE channels SET logo=? WHERE tvg_id_base=?"
                    + " AND (logo IS NULL OR logo='' OR logo LIKE '%imgur%')");
            for (Map.Entry<String, String> e : icons.entrySet()) {
                if (done >= 500) {
                    break;
                }
                st.clearBindings();
                st.bindString(1, e.getValue());
                st.bindString(2, e.getKey());
                done += st.executeUpdateDelete();
            }
            db.setTransactionSuccessful();
        } catch (Throwable ignored) {
        } finally {
            db.endTransaction();
            if (st != null) {
                st.close();
            }
        }
        if (done > 0) {
            Logx.i("logos", "Логотипы из телепрограммы: " + done);
        }
    }

    private void publish(SQLiteDatabase db, File target, GuideResult res, int channels,
                         String url) {
        long now = System.currentTimeMillis();
        KvDao.putLong(db, KV_EPG_TIME, now);
        KvDao.putLong(db, KV_EPG_COUNT, res.programmes);
        KvDao.putLong(db, KV_EPG_UNTIL, res.untilMs);
        SimpleDateFormat df = new SimpleDateFormat("dd.MM HH:mm", Locale.US);
        Logx.i("epg", "Телепрограмма обновлена: " + channels + " каналов, "
                + res.programmes + " передач (на сейчас " + res.covering + ", до "
                + df.format(new Date(res.untilMs)) + "), " + (target.length() / 1024)
                + " КБ (" + Text.hostOf(url) + ")");
    }

    private boolean download(String url, File temp) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(temp);
            final FileOutputStream out = fos;
            final long started = System.currentTimeMillis();
            Net.Response r = Net.fetch(url, Net.headers("Accept",
                            "application/xml, application/gzip, application/x-gzip, */*"),
                    20000, 60000, MAX_DOWNLOAD_BYTES, new Net.BodySink() {
                        @Override
                        public void read(InputStream in, Net.Response meta) throws IOException {
                            byte[] buf = new byte[16384];
                            int n;
                            long total = 0;
                            while ((n = in.read(buf)) > 0) {
                                out.write(buf, 0, n);
                                total += n;
                                if (total >= MAX_DOWNLOAD_BYTES) {
                                    break;
                                }
                                if (System.currentTimeMillis() - started > MAX_DOWNLOAD_MS) {
                                    throw new IOException("epg-download-too-slow");
                                }
                            }
                            out.flush();
                        }
                    });
            if (!r.ok() || temp.length() == 0) {
                Logx.w("epg", "Не удалось скачать " + Text.hostOf(url) + ": " + r.describe());
                return false;
            }
            return true;
        } catch (Exception e) {
            Logx.w("epg", "Ошибка загрузки EPG: " + e.getClass().getSimpleName());
            return false;
        } finally {
            AtomicFiles.closeQuietly(fos);
        }
    }

    /** Opens a plain or gzip-compressed guide and keeps the byte stream for closing. */
    private static InputStream openXml(File file) throws IOException {
        InputStream raw = new BufferedInputStream(new FileInputStream(file), 65536);
        raw.mark(2);
        int b1 = raw.read();
        int b2 = raw.read();
        raw.reset();
        if (b1 == 0x1f && b2 == 0x8b) {
            return new GZIPInputStream(raw, 65536);
        }
        return raw;
    }

    /**
     * What one parse pass produced. {@code covering} counts programmes that
     * contain the current moment (a guide with none is stale); {@code untilMs}
     * is the latest stop, used to notice that the stored guide expired;
     * {@code truncated} marks a pass cut short by a size or time budget.
     */
    static final class GuideResult {
        final int programmes;
        final int covering;
        final long untilMs;
        final boolean truncated;
        /** Our channel ids this guide supplied programmes for. */
        final Set<String> targets;
        /** Our channel id → guide icon URL. */
        final Map<String, String> icons;

        GuideResult(int programmes, int covering, long untilMs, boolean truncated) {
            this(programmes, covering, untilMs, truncated, null, null);
        }

        GuideResult(int programmes, int covering, long untilMs, boolean truncated,
                    Set<String> targets, Map<String, String> icons) {
            this.programmes = programmes;
            this.covering = covering;
            this.untilMs = untilMs;
            this.truncated = truncated;
            this.targets = targets == null
                    ? new HashSet<String>() : targets;
            this.icons = icons == null
                    ? new HashMap<String, String>() : icons;
        }
    }

    /**
     * Single streaming pass: channel definitions are matched and written as
     * they appear; programmes are copied only for matched channels.
     *
     * <p>The 9-argument form is kept for the unit tests; production calls
     * always pass the loose-name table and the base coverage.</p>
     */
    static GuideResult writeGuide(File source, File out, Map<String, String> byLowerId,
                                  Map<String, String> byName, Map<Integer, String> byFederal,
                                  Set<String> ambiguous, Map<String, String> titles,
                                  Map<String, String> idMap, long now) {
        return writeGuide(source, out, byLowerId, byName, null, byFederal, ambiguous,
                new HashSet<String>(), titles, null, idMap, now);
    }

    /**
     * @param skipTargets our channel ids already supplied by the base guide;
     *                    this pass only fills the gaps (nullable = fill all)
     */
    static GuideResult writeGuide(File source, File out, Map<String, String> byLowerId,
                                  Map<String, String> byName, Map<String, String> byNameAlt,
                                  Map<Integer, String> byFederal, Set<String> ambiguous,
                                  Set<String> ambiguousAlt, Map<String, String> titles,
                                  Set<String> skipTargets, Map<String, String> idMap,
                                  long now) {
        Writer w = null;
        InputStream in = null;
        GuideHandler handler = null;
        boolean ok = false;
        try {
            w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out), "UTF-8"),
                    65536);
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<tv generator-info-name=\"IPTV Collector\">\n");

            in = openXml(source);
            M3uParser.CharsetDetector.Decoded decoded = M3uParser.CharsetDetector.detect(in);
            // The parse budget starts here, not at "now": that is the moment
            // the whole refresh began, so the download ate into the budget and
            // the second guide of a merge inherited whatever the first one
            // left - on an ARMv7 box often nothing, and it was cut short at
            // once. "now" stays the reference for the programme window only.
            handler = new GuideHandler(w, byLowerId, byName, byNameAlt, byFederal, ambiguous,
                    ambiguousAlt, titles, skipTargets, idMap, now,
                    System.currentTimeMillis() + MAX_PARSE_MS);
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setValidating(false);
            try {
                factory.setFeature(
                        "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            } catch (Throwable ignored) {
                // Expat on Android does not know this feature; it never loads DTDs.
            }
            XMLReader reader = factory.newSAXParser().getXMLReader();
            try {
                reader.setFeature("http://xml.org/sax/features/validation", false);
            } catch (Throwable ignored) {
            }
            // Never fetch the XMLTV DTD from the network.
            reader.setEntityResolver(new org.xml.sax.EntityResolver() {
                @Override
                public InputSource resolveEntity(String publicId, String systemId) {
                    return new InputSource(new java.io.StringReader(""));
                }
            });
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.parse(new InputSource(decoded.reader));
            ok = true;
        } catch (StopParsing stop) {
            ok = true;
            if (handler != null) {
                handler.stopped = true;
            }
        } catch (SAXParseException e) {
            // A truncated or malformed guide: keep what was already copied.
            ok = handler != null && handler.programmes > 0;
            if (handler != null) {
                handler.incomplete = true;
            }
            Logx.w("epg", "Разбор XML: строка " + e.getLineNumber() + ", "
                    + Text.oneLine(e.getMessage(), 100));
        } catch (SAXException e) {
            ok = handler != null && handler.programmes > 0;
            if (handler != null) {
                handler.incomplete = true;
            }
            if (handler == null || !handler.stopped) {
                Logx.w("epg", "Разбор XML не завершён: "
                        + Text.oneLine(String.valueOf(e.getMessage()), 100));
            }
        } catch (Exception e) {
            ok = handler != null && handler.programmes > 0;
            if (handler != null) {
                handler.incomplete = true;
            }
            Logx.w("epg", "Разбор XML не удался: " + e.getClass().getSimpleName());
        } finally {
            if (w != null) {
                try {
                    w.write("</tv>\n");
                    w.flush();
                } catch (Throwable ignored) {
                }
                AtomicFiles.closeQuietly(w);
            }
            if (in != null) {
                AtomicFiles.closeQuietly(in);
            }
        }
        if (!ok) {
            Logx.w("epg", "Гид не содержит данных");
            return new GuideResult(0, 0, 0, true);
        }
        if (handler == null) {
            return new GuideResult(0, 0, 0, true);
        }
        return new GuideResult(handler.programmes, handler.covering, handler.untilMs,
                handler.stopped || handler.incomplete,
                new HashSet<String>(handler.usedTargets), new HashMap<String, String>(handler.icons));
    }

    /** Thrown when the output caps or the time budget are reached. */
    private static final class StopParsing extends SAXException {
        StopParsing() {
            super("epg-parse-limit");
        }
    }

    private static final class GuideHandler extends DefaultHandler {
        private final Writer w;
        private final Map<String, String> byLowerId;
        private final Map<String, String> byName;
        private final Map<String, String> byNameAlt;
        private final Map<Integer, String> byFederal;
        private final Set<String> ambiguous;
        private final Set<String> ambiguousAlt;
        private final Set<String> skipTargets;
        private final Map<String, String> titles;
        private final Map<String, String> idMap;
        private final Map<String, String> icons = new HashMap<String, String>();
        private final long now;
        private final long deadline;
        private final Calendar cal =
                Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        private final Set<String> usedTargets = new HashSet<String>();
        private final StringBuilder text = new StringBuilder(256);
        private final List<String> channelNames = new ArrayList<String>(4);

        private int depth;
        private boolean inChannel;
        private int channelDepth;
        private String channelId;
        private String channelMatch;
        private String channelIcon;
        private boolean inChannelName;

        private boolean inProgramme;
        private int programmeDepth;
        private String progStart;
        private String progStop;
        private String progTarget;
        private String progTitle;
        private String progDesc;
        private boolean inTitle;
        private boolean inDesc;

        private int programmes;
        private int covering;
        private long untilMs;
        private long outputChars;
        private long elements;
        private long lastProgressAt;
        private boolean stopped;
        private boolean incomplete;

        GuideHandler(Writer w, Map<String, String> byLowerId, Map<String, String> byName,
                     Map<String, String> byNameAlt, Map<Integer, String> byFederal,
                     Set<String> ambiguous, Set<String> ambiguousAlt,
                     Map<String, String> titles, Set<String> skipTargets,
                     Map<String, String> idMap, long now, long deadline) {
            this.w = w;
            this.byLowerId = byLowerId;
            this.byName = byName;
            this.byNameAlt = byNameAlt;
            this.byFederal = byFederal;
            this.ambiguous = ambiguous;
            this.ambiguousAlt = ambiguousAlt;
            this.skipTargets = skipTargets;
            this.titles = titles;
            this.idMap = idMap;
            this.now = now;
            this.deadline = deadline;
            this.lastProgressAt = System.currentTimeMillis();
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attrs)
                throws SAXException {
            depth++;
            String name = name(localName, qName);
            if ((++elements & 0x3FFF) == 0 && System.currentTimeMillis() > deadline) {
                stopped = true;
                throw new StopParsing();
            }
            if ("channel".equals(name)) {
                inChannel = true;
                channelDepth = depth;
                channelId = attr(attrs, "id");
                channelMatch = null;
                channelIcon = "";
                channelNames.clear();
                if (!channelId.isEmpty()) {
                    channelMatch = byLowerId.get(channelId.toLowerCase(Locale.ROOT));
                }
            } else if (inChannel && depth == channelDepth + 1
                    && "display-name".equals(name)) {
                if (channelNames.size() < MAX_NAMES_PER_CHANNEL) {
                    text.setLength(0);
                    inChannelName = true;
                }
            } else if (inChannel && "icon".equals(name) && channelIcon.isEmpty()) {
                channelIcon = attr(attrs, "src");
            } else if ("programme".equals(name)) {
                inProgramme = true;
                programmeDepth = depth;
                progStart = attr(attrs, "start");
                progStop = attr(attrs, "stop");
                progTarget = idMap.get(attr(attrs, "channel"));
                progTitle = "";
                progDesc = "";
            } else if (inProgramme && progTarget != null && depth == programmeDepth + 1) {
                if ("title".equals(name)) {
                    text.setLength(0);
                    inTitle = true;
                } else if ("desc".equals(name)) {
                    text.setLength(0);
                    inDesc = true;
                }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if ((inChannelName || inTitle || inDesc) && text.length() < MAX_TEXT_CHARS) {
                int room = MAX_TEXT_CHARS - text.length();
                text.append(ch, start, Math.min(length, room));
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) throws SAXException {
            String name = name(localName, qName);
            if (inChannelName && "display-name".equals(name)) {
                String value = Text.trim(text.toString());
                if (!value.isEmpty()) {
                    channelNames.add(value);
                    if (channelMatch == null) {
                        String key = Text.nameKey(value);
                        if (!key.isEmpty() && !ambiguous.contains(key)) {
                            channelMatch = byName.get(key);
                        }
                        if (channelMatch == null && byNameAlt != null) {
                            // "Телеканал Звезда" against a playlist that says
                            // "Звезда": same normalization on both sides, one
                            // generic leading token dropped.
                            String alt = Text.nameKeyLoose(value);
                            if (!alt.isEmpty() && !alt.equals(key)
                                    && !ambiguousAlt.contains(alt)) {
                                channelMatch = byNameAlt.get(alt);
                            }
                        }
                    }
                    if (channelMatch == null && byFederal != null) {
                        // "Россия Культура", "ТВЦ", "РЕН" and "Культура" name
                        // the same federal channel as "Россия К", "ТВ Центр"
                        // and "РЕН ТВ"; the approved twenty supplies the aliases.
                        int slot = Federal.indexOf(value);
                        if (slot >= 0) {
                            channelMatch = byFederal.get(Integer.valueOf(slot));
                        }
                    }
                }
                inChannelName = false;
            } else if (inChannel && "channel".equals(name)) {
                finishChannel();
                inChannel = false;
            } else if (inTitle && "title".equals(name)) {
                progTitle = Text.trim(text.toString());
                inTitle = false;
            } else if (inDesc && "desc".equals(name)) {
                progDesc = Text.trim(text.toString());
                inDesc = false;
            } else if (inProgramme && "programme".equals(name)) {
                finishProgramme();
                inProgramme = false;
            }
            depth--;
        }

        private void finishChannel() throws SAXException {
            if (channelId == null || channelId.isEmpty() || channelMatch == null) {
                return;
            }
            // A merge pass only adds what the base guide does not carry.
            if (skipTargets != null && skipTargets.contains(channelMatch)) {
                return;
            }
            if (idMap.containsKey(channelId) || !usedTargets.add(channelMatch)) {
                return;
            }
            idMap.put(channelId, channelMatch);
            if (!channelIcon.isEmpty()) {
                icons.put(channelMatch, channelIcon);
            }
            String title = titles.get(channelMatch);
            if (title == null || title.isEmpty()) {
                title = channelNames.isEmpty() ? channelMatch : channelNames.get(0);
            }
            StringBuilder xml = new StringBuilder(256);
            xml.append("  <channel id=\"").append(esc(channelMatch)).append("\">");
            xml.append("<display-name>").append(esc(title)).append("</display-name>");
            if (!channelIcon.isEmpty()) {
                xml.append("<icon src=\"").append(esc(channelIcon)).append("\"/>");
            }
            xml.append("</channel>\n");
            write(xml);
        }

        private void finishProgramme() throws SAXException {
            if (progTarget == null || progStart == null || progStart.isEmpty()) {
                return;
            }
            long startMs = xmltvMillis(cal, progStart);
            long stopMs = progStop == null || progStop.isEmpty()
                    ? -1 : xmltvMillis(cal, progStop);
            // Keep only the window a viewer can use. Past programmes are needed
            // for the "what was on before" row; the far future is dead weight
            // that makes the player parse tens of megabytes.
            if (startMs > 0 && startMs > now + WINDOW_AFTER_MS) {
                return;
            }
            if (stopMs > 0 && stopMs < now - WINDOW_BEFORE_MS) {
                return;
            }
            StringBuilder line = new StringBuilder(256);
            line.append("  <programme start=\"").append(esc(progStart)).append('"');
            if (progStop != null && !progStop.isEmpty()) {
                line.append(" stop=\"").append(esc(progStop)).append('"');
            }
            line.append(" channel=\"").append(esc(progTarget)).append("\">");
            line.append("<title>").append(esc(Text.oneLine(progTitle, 200)))
                    .append("</title>");
            if (progDesc != null && !progDesc.isEmpty()) {
                line.append("<desc>").append(esc(Text.oneLine(progDesc, 400)))
                        .append("</desc>");
            }
            line.append("</programme>\n");
            write(line);

            programmes++;
            if (stopMs > untilMs) {
                untilMs = stopMs;
            }
            if (startMs > 0 && stopMs > startMs && startMs <= now && now < stopMs) {
                covering++;
            }
            long wall = System.currentTimeMillis();
            if (wall - lastProgressAt >= 15000) {
                lastProgressAt = wall;
                Logx.progress("Обработка телепрограммы: " + programmes + " передач");
            }
            if (programmes >= MAX_PROGRAMMES || outputChars >= MAX_OUTPUT_CHARS
                    || wall > deadline) {
                stopped = true;
                throw new StopParsing();
            }
        }

        private void write(CharSequence s) throws SAXException {
            try {
                w.append(s);
            } catch (IOException e) {
                throw new SAXException(e);
            }
            outputChars += s.length();
        }

        @Override
        public void error(SAXParseException e) {
            // Non-fatal validation error: ignore and keep going.
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }
    }

    private static String name(String localName, String qName) {
        return localName == null || localName.isEmpty() ? qName : localName;
    }

    private static String attr(Attributes a, String name) {
        String v = a.getValue("", name);
        if (v == null) {
            v = a.getValue(name);
        }
        return v == null ? "" : v.trim();
    }

    /**
     * Parses an XMLTV timestamp ("20261114050000 +0300", the offset is
     * optional) into epoch milliseconds, or -1 when it is not a timestamp.
     * The supplied calendar is reused: a guide holds hundreds of thousands of
     * timestamps and allocating one per programme is measurable on a TV box.
     */
    static long xmltvMillis(Calendar cal, String raw) {
        if (raw == null) {
            return -1;
        }
        String s = raw.trim();
        if (s.length() < 14) {
            return -1;
        }
        try {
            int year = Integer.parseInt(s.substring(0, 4));
            int month = Integer.parseInt(s.substring(4, 6));
            int day = Integer.parseInt(s.substring(6, 8));
            int hour = Integer.parseInt(s.substring(8, 10));
            int minute = Integer.parseInt(s.substring(10, 12));
            int second = Integer.parseInt(s.substring(12, 14));
            int offsetMinutes = 0;
            if (s.length() > 14) {
                String rest = s.substring(14).trim();
                if (!rest.isEmpty() && (rest.charAt(0) == '+' || rest.charAt(0) == '-')) {
                    String digits = rest.substring(1).replace(":", "").trim();
                    if (digits.length() >= 4) {
                        offsetMinutes = Integer.parseInt(digits.substring(0, 2)) * 60
                                + Integer.parseInt(digits.substring(2, 4));
                        if (rest.charAt(0) == '-') {
                            offsetMinutes = -offsetMinutes;
                        }
                    }
                }
            }
            cal.clear();
            cal.set(year, month - 1, day, hour, minute, second);
            return cal.getTimeInMillis() - offsetMinutes * 60000L;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    if (c < 0x20 && c != '\n' && c != '\t') {
                        sb.append(' ');
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
