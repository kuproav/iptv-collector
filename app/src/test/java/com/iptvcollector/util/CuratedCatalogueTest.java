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
