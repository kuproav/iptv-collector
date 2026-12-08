package com.iptvcollector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

/** EPG guide parsing: matching, rewriting, freshness and size limits. */
public class EpgManagerTest {

    private static final SimpleDateFormat XMLTV =
            new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US);

    private File dir;
    private File guide;
    private File out;

    @Before
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("epgtest").toFile();
        guide = new File(dir, "guide.xml");
        out = new File(dir, "out.xml");
    }

    @After
    public void tearDown() {
        delete(dir);
    }

    @Test
    public void matchesByTvgIdAndRewritesChannelIds() throws Exception {
        long now = System.currentTimeMillis();
        writeGuide(guide, false,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<tv>\n"
                        + "<channel id=\"one.tv\"><display-name>Первый</display-name>"
                        + "<icon src=\"http://logo/1.png\"/></channel>\n"
                        + "<channel id=\"other.tv\"><display-name>Чужой</display-name></channel>\n"
                        + "<programme start=\"" + ts(now - 3600_000L) + "\" stop=\""
                        + ts(now + 3600_000L) + "\""
                        + " channel=\"one.tv\"><title>Новости &amp; погода</title>"
                        + "<desc>Утренний выпуск</desc></programme>\n"
                        + "<programme start=\"" + ts(now - 1800_000L) + "\" stop=\""
                        + ts(now + 1800_000L) + "\""
                        + " channel=\"other.tv\"><title>Не нужно</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        byLowerId.put("one.tv", "One.ru");
        Map<String, String> byName = new HashMap<String, String>();
        byName.put("первый", "One.ru");
        Set<String> ambiguous = new HashSet<String>();
        Map<String, String> titles = new HashMap<String, String>();
        titles.put("One.ru", "Первый канал");
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId, byName,
                new HashMap<Integer, String>(), ambiguous, titles, idMap, now);

        String xml = read(out);
        assertEquals(1, res.programmes);
        assertEquals(1, res.covering);
        assertFalse(res.truncated);
        assertEquals(1, idMap.size());
        assertEquals("One.ru", idMap.get("one.tv"));
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
        assertTrue(xml.contains("<channel id=\"One.ru\"><display-name>Первый канал</display-name>"
                + "<icon src=\"http://logo/1.png\"/></channel>"));
        assertTrue(xml.contains("<programme start=\""));
        assertTrue(xml.contains("<title>Новости &amp; погода</title>"));
        assertTrue(xml.contains("<desc>Утренний выпуск</desc>"));
        assertFalse(xml.contains("Не нужно"));
        assertFalse(xml.contains("other.tv"));
        assertTrue(xml.endsWith("</tv>\n"));
    }

    @Test
    public void fallsBackToDisplayNameForNumericIds() throws Exception {
        long now = System.currentTimeMillis();
        writeGuide(guide, true,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<tv>\n"
                        + "<channel id=\"101\"><display-name>Россия 1</display-name></channel>\n"
                        + "<programme start=\"" + ts(now) + "\" channel=\"101\">"
                        + "<title>Вести</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        Map<String, String> byName = new HashMap<String, String>();
        byName.put("россия 1", "Rossia1.ru");
        Set<String> ambiguous = new HashSet<String>();
        Map<String, String> titles = new HashMap<String, String>();
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId, byName,
                new HashMap<Integer, String>(), ambiguous, titles, idMap, now);

        String xml = read(out);
        assertEquals(1, res.programmes);
        assertEquals("Rossia1.ru", idMap.get("101"));
        assertTrue(xml.contains("channel=\"Rossia1.ru\""));
        assertTrue(xml.contains("<channel id=\"Rossia1.ru\"><display-name>Россия 1</display-name>"));
    }

    @Test
    public void matchesFederalNamesakesThroughTheApprovedAliases() throws Exception {
        long now = System.currentTimeMillis();
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"187\"><display-name>Россия Культура</display-name></channel>\n"
                        + "<channel id=\"649\"><display-name>ТВЦ</display-name></channel>\n"
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"187\"><title>Культура</title>"
                        + "</programme>\n"
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"649\"><title>Город</title>"
                        + "</programme>\n"
                        + "</tv>\n");

        // The playlist calls them "Россия К" and "ТВ Центр", so only the
        // federal slot table can connect the guide names to them.
        Map<Integer, String> byFederal = new HashMap<Integer, String>();
        byFederal.put(5, "RussiaK.ru");
        byFederal.put(9, "TVCentr.ru");
        Map<String, String> titles = new HashMap<String, String>();
        titles.put("RussiaK.ru", "Россия К");
        titles.put("TVCentr.ru", "ТВ Центр");
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out,
                new HashMap<String, String>(), new HashMap<String, String>(), byFederal,
                new HashSet<String>(), titles, idMap, now);

        String xml = read(out);
        assertEquals(2, res.programmes);
        assertEquals(2, res.covering);
        assertEquals("RussiaK.ru", idMap.get("187"));
        assertEquals("TVCentr.ru", idMap.get("649"));
        assertTrue(xml.contains("<channel id=\"RussiaK.ru\"><display-name>Россия К</display-name>"));
        assertTrue(xml.contains("<channel id=\"TVCentr.ru\"><display-name>ТВ Центр</display-name>"));
    }

    @Test
    public void keepsTheUsableWindowAndReportsTheLastStop() throws Exception {
        long now = System.currentTimeMillis();
        long hour = 3600_000L;
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"one\"><display-name>Один</display-name></channel>\n"
                        // far in the past: dropped
                        + "<programme start=\"" + ts(now - 30 * hour) + "\" stop=\""
                        + ts(now - 29 * hour) + "\" channel=\"one\"><title>Старое</title>"
                        + "</programme>\n"
                        // within the past window: kept
                        + "<programme start=\"" + ts(now - 3 * hour) + "\" stop=\""
                        + ts(now - 2 * hour) + "\" channel=\"one\"><title>Недавнее</title>"
                        + "</programme>\n"
                        // current: kept and counted as covering
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"one\"><title>Сейчас</title>"
                        + "</programme>\n"
                        // far in the future: dropped
                        + "<programme start=\"" + ts(now + 10 * 24 * hour) + "\" stop=\""
                        + ts(now + 10 * 24 * hour + hour) + "\" channel=\"one\">"
                        + "<title>Далеко</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        byLowerId.put("one", "One.ru");
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId,
                new HashMap<String, String>(), new HashMap<Integer, String>(),
                new HashSet<String>(), new HashMap<String, String>(), idMap, now);

        String xml = read(out);
        assertEquals(2, res.programmes);
        assertEquals(1, res.covering);
        // XMLTV timestamps have second precision, so the reported stop is the
        // whole second at or before the real one.
        long expectedStop = now + 600_000L;
        assertEquals(expectedStop - expectedStop % 1000,
                res.untilMs - res.untilMs % 1000);
        assertTrue(xml.contains("<title>Недавнее</title>"));
        assertTrue(xml.contains("<title>Сейчас</title>"));
        assertFalse(xml.contains("Старое"));
        assertFalse(xml.contains("Далеко"));
    }

    @Test
    public void staleGuideHasNothingCoveringNow() throws Exception {
        long now = System.currentTimeMillis();
        long day = 24 * 3600_000L;
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"one\"><display-name>Один</display-name></channel>\n"
                        + "<programme start=\"" + ts(now - 5 * day) + "\" stop=\""
                        + ts(now - 5 * day + 3600_000L) + "\" channel=\"one\">"
                        + "<title>Позавчера</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        byLowerId.put("one", "One.ru");
        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId,
                new HashMap<String, String>(), new HashMap<Integer, String>(),
                new HashSet<String>(), new HashMap<String, String>(),
                new HashMap<String, String>(), now);

        // Nothing written at all, and certainly nothing for "now": the caller
        // must reject this address and try the next one.
        assertEquals(0, res.programmes);
        assertEquals(0, res.covering);
    }

    @Test
    public void ignoresAmbiguousNamesAndDuplicateTargets() throws Exception {
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"a\"><display-name>Дубликат</display-name></channel>\n"
                        + "<channel id=\"b\"><display-name>Дубликат</display-name></channel>\n"
                        + "<channel id=\"c\"><display-name>Цель</display-name></channel>\n"
                        + "<channel id=\"d\"><display-name>Цель</display-name></channel>\n"
                        + "<programme start=\"1\" channel=\"a\"><title>A</title></programme>\n"
                        + "<programme start=\"2\" channel=\"b\"><title>B</title></programme>\n"
                        + "<programme start=\"3\" channel=\"c\"><title>C</title></programme>\n"
                        + "<programme start=\"4\" channel=\"d\"><title>D</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        Map<String, String> byName = new HashMap<String, String>();
        byName.put("дубликат", "Dup.ru");
        byName.put("цель", "Target.ru");
        Set<String> ambiguous = new HashSet<String>();
        ambiguous.add("дубликат");
        Map<String, String> titles = new HashMap<String, String>();
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId, byName,
                new HashMap<Integer, String>(), ambiguous, titles, idMap,
                System.currentTimeMillis());

        String xml = read(out);
        // The ambiguous name matches nothing; the second "Цель" is suppressed
        // because one playlist channel must not receive two guides.
        assertEquals(1, res.programmes);
        assertEquals(1, idMap.size());
        assertEquals("Target.ru", idMap.get("c"));
        assertFalse(xml.contains("Dup.ru"));
        assertTrue(xml.contains("<title>C</title>"));
    }

    @Test
    public void truncatedGuideKeepsCompletedProgrammes() throws Exception {
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"one\"><display-name>Один</display-name></channel>\n"
                        + "<programme start=\"1\" channel=\"one\"><title>Есть</title></programme>\n"
                        + "<programme start=\"2\" channel=\"one\"><title>Обрыв");

        Map<String, String> byLowerId = new HashMap<String, String>();
        byLowerId.put("one", "One.ru");
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId,
                new HashMap<String, String>(), new HashMap<Integer, String>(),
                new HashSet<String>(), new HashMap<String, String>(), idMap,
                System.currentTimeMillis());

        String xml = read(out);
        assertEquals(1, res.programmes);
        assertTrue(res.truncated);
        assertTrue(xml.contains("<title>Есть</title>"));
        assertFalse(xml.contains("Обрыв"));
        assertTrue(xml.endsWith("</tv>\n"));
    }

    @Test
    public void xmltvTimestampsUseTheirOwnOffset() throws Exception {
        java.util.Calendar cal = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("UTC"), Locale.US);
        long utc = EpgManager.xmltvMillis(cal, "20261114090000 +0000");
        long moscow = EpgManager.xmltvMillis(cal, "20261114120000 +0300");
        assertEquals(utc, moscow);
        assertEquals(-1, EpgManager.xmltvMillis(cal, "nonsense"));
        assertEquals(-1, EpgManager.xmltvMillis(cal, "1"));
    }

    @Test
    public void mergePassOnlyFillsTheGapsTheBaseGuideLeft() throws Exception {
        long now = System.currentTimeMillis();
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"one\"><display-name>Первый</display-name></channel>\n"
                        + "<channel id=\"two\"><display-name>Второй</display-name></channel>\n"
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"one\"><title>Есть</title></programme>\n"
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"two\"><title>Новое</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        byLowerId.put("one", "One.ru");
        Map<String, String> byName = new HashMap<String, String>();
        byName.put("второй", "Two.ru");
        Map<String, String> titles = new HashMap<String, String>();
        titles.put("Two.ru", "Второй");
        Set<String> covered = new HashSet<String>();
        covered.add("One.ru");
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId, byName,
                null, new HashMap<Integer, String>(), new HashSet<String>(),
                new HashSet<String>(), titles, covered, idMap, now);

        String xml = read(out);
        assertEquals(1, res.programmes);
        assertEquals(1, idMap.size());
        assertEquals("Two.ru", idMap.get("two"));
        assertTrue(xml.contains("<title>Новое</title>"));
        assertFalse(xml.contains("<title>Есть</title>"));
        assertFalse(xml.contains("One.ru\""));
    }

    @Test
    public void looseNamesMatchGuidePrefixes() throws Exception {
        long now = System.currentTimeMillis();
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"55\"><display-name>Телеканал Звезда</display-name></channel>\n"
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"55\"><title>Новости</title>"
                        + "</programme>\n"
                        + "</tv>\n");

        Map<String, String> byName = new HashMap<String, String>();
        byName.put("звезда", "Zvezda.ru");
        Map<String, String> byNameAlt = new HashMap<String, String>();
        byNameAlt.put("звезда", "Zvezda.ru");
        Map<String, String> titles = new HashMap<String, String>();
        titles.put("Zvezda.ru", "Звезда");
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out,
                new HashMap<String, String>(), byName, byNameAlt,
                new HashMap<Integer, String>(), new HashSet<String>(), new HashSet<String>(),
                titles, null, idMap, now);

        assertEquals(1, res.programmes);
        assertEquals("Zvezda.ru", idMap.get("55"));
    }

    @Test
    public void mergeFilesJoinsTwoGuidesIntoOneDocument() throws Exception {
        File base = new File(dir, "base.xml");
        File extra = new File(dir, "extra.xml");
        write(base, "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<tv generator-info-name=\"IPTV Collector\">\n"
                + "  <channel id=\"One.ru\"><display-name>Первый</display-name></channel>\n"
                + "  <programme start=\"1\" channel=\"One.ru\"><title>A</title></programme>\n"
                + "</tv>\n");
        write(extra, "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<tv generator-info-name=\"IPTV Collector\">\n"
                + "  <channel id=\"Two.ru\"><display-name>Второй</display-name></channel>\n"
                + "  <programme start=\"2\" channel=\"Two.ru\"><title>B</title></programme>\n"
                + "</tv>\n");
        File out2 = new File(dir, "merged.xml");
        assertTrue(EpgManager.mergeFiles(base, extra, out2));
        String xml = read(out2);
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
        assertTrue(xml.contains("<channel id=\"One.ru\">"));
        assertTrue(xml.contains("<channel id=\"Two.ru\">"));
        assertTrue(xml.contains("<title>A</title>"));
        assertTrue(xml.contains("<title>B</title>"));
        assertEquals(1, xml.split("</tv>").length - 1);
        assertTrue(xml.trim().endsWith("</tv>"));
    }

    @Test
    public void guideIconsAreReportedForMatchedChannels() throws Exception {
        long now = System.currentTimeMillis();
        writeGuide(guide, false,
                "<tv>\n"
                        + "<channel id=\"one\"><display-name>Первый</display-name>"
                        + "<icon src=\"http://epg.one/img/146.png\"/></channel>\n"
                        + "<programme start=\"" + ts(now - 600_000L) + "\" stop=\""
                        + ts(now + 600_000L) + "\" channel=\"one\"><title>П</title></programme>\n"
                        + "</tv>\n");

        Map<String, String> byLowerId = new HashMap<String, String>();
        byLowerId.put("one", "One.ru");
        Map<String, String> titles = new HashMap<String, String>();
        Map<String, String> idMap = new HashMap<String, String>();

        EpgManager.GuideResult res = EpgManager.writeGuide(guide, out, byLowerId,
                new HashMap<String, String>(), null, new HashMap<Integer, String>(),
                new HashSet<String>(), new HashSet<String>(), titles, null, idMap, now);

        assertEquals("http://epg.one/img/146.png", res.icons.get("One.ru"));
        assertTrue(res.targets.contains("One.ru"));
    }

    private static String ts(long millis) {
        return XMLTV.format(new Date(millis));
    }

    private static void writeGuide(File file, boolean gzip, String text) throws IOException {
        OutputStream raw = new FileOutputStream(file);
        try {
            OutputStream out = gzip ? new GZIPOutputStream(raw) : raw;
            out.write(text.getBytes(StandardCharsets.UTF_8));
            if (gzip) {
                out.close();
                raw = null;
            }
        } finally {
            if (raw != null) {
                raw.close();
            }
        }
    }

    private static void write(File file, String text) throws IOException {
        FileOutputStream raw = new FileOutputStream(file);
        try {
            raw.write(text.getBytes(StandardCharsets.UTF_8));
        } finally {
            raw.close();
        }
    }

    private static String read(File file) throws IOException {
        byte[] data = new byte[(int) file.length()];
        java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(file));
        try {
            in.readFully(data);
        } finally {
            in.close();
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void delete(File f) {
        if (f == null) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                delete(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
