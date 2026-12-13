package com.iptvcollector.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.iptvcollector.db.Channel;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Editorial catalogue parsing, matching and application. */
public class CuratedCatalogueTest {

    private static CuratedCatalogue catalogue() {
        List<String> lines = new ArrayList<String>(Arrays.asList(
                "# shelf, name, aliases, order",
                "",
                "ru_federal\tПервый канал\t\t1",
                "movies\tКино\tHistory (United States)|History\t2",
                "ru_kuban\tКраснодар\tКраснодар HD\t1",
                "broken line without tabs",
                "unknown\tКанал\t\t1"));
        return CuratedCatalogue.parse(lines);
    }

    @Test
    public void parsesValidRowsAndCountsMalformed() {
        CuratedCatalogue c = catalogue();
        assertTrue(c.active());
        assertEquals(3, c.size());
        assertEquals(2, c.malformed());
    }

    @Test
    public void matchesCanonicalNameAliasAndFederalSlot() {
        CuratedCatalogue c = catalogue();
        assertNotNull(c.match("Первый канал"));
        assertNotNull(c.match("Краснодар HD"));
        assertNotNull(c.match("History (United States)"));
        assertNotNull(c.match("History"));
        assertNull(c.match("Дискавери"));
    }

    @Test
    public void appliesCanonicalNameCategoryAndOrder() {
        Channel ch = new Channel();
        ch.name = "Краснодар HD";
        ch.category = "other";
        Channel junk = new Channel();
        junk.name = "Индийский канал";
        List<Channel> out = catalogue().apply(Arrays.asList(ch, junk));
        assertEquals(1, out.size());
        assertEquals("Краснодар", out.get(0).name);
        assertEquals(Categories.RU_KUBAN, out.get(0).category);
        assertEquals(1, out.get(0).priority);
    }

    @Test
    public void foreignFeedDoesNotTakeAFederalSlot() {
        Channel ch = new Channel();
        ch.name = "Первый канал";
        ch.isForeign = 1;
        assertTrue(catalogue().apply(Arrays.asList(ch)).isEmpty());
        // The stored flag is not always set: a foreign tvg-id is enough.
        Channel first = new Channel();
        first.name = "Первый канал";
        first.tvgIdBase = "channelone.us";
        assertTrue(catalogue().apply(Arrays.asList(first)).isEmpty());
    }

    @Test
    public void matchesByTvgIdWhenTheTitleStaysLatin() {
        // iptv-org publishes "STS (576p)" and "Channel One (Russia)"; the
        // registry says "СТС" and "Первый канал". The tvg-id bridges the two.
        CuratedCatalogue c = CuratedCatalogue.parse(Arrays.asList(
                "ru_federal\tСТС\tSTS\t12\tSTS.ru",
                "ru_federal\tПервый канал\t\t1\tChannelOne.ru|1tv.ru"));
        assertNotNull(c.match("STS (576p)", "sts.ru"));
        assertNotNull(c.match("Совсем другое имя", "STS.ru@SD"));
        assertNotNull(c.match("Channel One (Russia) (1080p)", "channelone.ru"));
        assertNotNull(c.match("STS", ""));
        assertNull(c.match("Неизвестный канал", "unknown.ru"));
    }

    @Test
    public void tvgIdColumnChangesTheSignature() {
        CuratedCatalogue without = CuratedCatalogue.parse(Arrays.asList(
                "ru_federal\tСТС\t\t12"));
        CuratedCatalogue with = CuratedCatalogue.parse(Arrays.asList(
                "ru_federal\tСТС\t\t12\tSTS.ru"));
        assertNotEquals(without.signature(), with.signature());
    }

    @Test
    public void appliesShelfToAChannelRecognizedByTvgId() {
        Channel ch = new Channel();
        ch.name = "STS (576p)";
        ch.tvgIdBase = "sts.ru";
        ch.category = "other";
        List<Channel> out = CuratedCatalogue.parse(Arrays.asList(
                "ru_federal\tСТС\t\t12\tSTS.ru")).apply(Arrays.asList(ch));
        assertEquals(1, out.size());
        assertEquals("СТС", out.get(0).name);
        assertEquals(Categories.RU_FEDERAL, out.get(0).category);
    }

    @Test
    public void emptyOrNullInputIsNotActive() {
        assertTrue(!CuratedCatalogue.parse(null).active());
        assertTrue(!CuratedCatalogue.parse(new ArrayList<String>()).active());
    }

    @Test
    public void signatureIsStableAndChangesWithTheRegistry() {
        CuratedCatalogue a = catalogue();
        assertEquals(a.signature(), catalogue().signature());
        CuratedCatalogue b = CuratedCatalogue.parse(Arrays.asList(
                "ru_federal\tПервый канал\t\t1",
                "movies\tКино\t\t2"));
        assertNotEquals(a.signature(), b.signature());
        assertTrue(!b.signature().isEmpty());
    }
}
