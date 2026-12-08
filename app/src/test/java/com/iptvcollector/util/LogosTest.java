package com.iptvcollector.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Logo policy: blocked hosts, cacheable URLs and logos.json lookup. */
public class LogosTest {

    @Test
    public void imgurIsBlockedWhereverItAppears() {
        assertTrue(Logos.isBlocked("https://i.imgur.com/RUSX0rX.png"));
        assertTrue(Logos.isBlocked("http://imgur.com/a/1"));
        assertTrue(Logos.isBlocked("https://cdn.imgur.com/x.png"));
        assertFalse(Logos.isBlocked("https://upload.wikimedia.org/w.png"));
        assertFalse(Logos.isBlocked(""));
        assertFalse(Logos.isBlocked(null));
    }

    @Test
    public void onlyRasterHttpImagesAreCacheable() {
        assertTrue(Logos.cacheable("https://ru.epg.one/img/146.png"));
        assertTrue(Logos.cacheable("https://cdn2-static.ntv.ru/home/promo/1.jpg"));
        assertTrue(Logos.cacheable("http://example.org/logo.webp"));
        assertFalse(Logos.cacheable("https://example.org/logo.svg"));
        assertFalse(Logos.cacheable("https://i.imgur.com/x.png"));
        assertFalse(Logos.cacheable("ftp://example.org/x.png"));
        assertFalse(Logos.cacheable(""));
    }

    @Test
    public void keysAreStableAndUrlSafe() {
        assertEquals("c0", Logos.keyFor(0));
        assertEquals("c2s", Logos.keyFor(100));
        assertEquals(Logos.keyFor(123456789L), Logos.keyFor(123456789L));
        assertTrue(Logos.keyFor(-1).startsWith("c-"));
        assertTrue(Logos.validKey(Logos.keyFor(100)));
        assertFalse(Logos.validKey("../etc"));
        assertFalse(Logos.validKey("x1"));
        assertFalse(Logos.validKey("c1f;drop"));
        assertFalse(Logos.validKey(""));
    }

    @Test
    public void localUrlCarriesTheChannelName() {
        String url = Logos.localUrl("http://127.0.0.1:8765", 42L, "Первый канал");
        assertTrue(url.startsWith("http://127.0.0.1:8765/logo/c" + Long.toString(42, 36) + "?n="));
        assertTrue(url.contains("%D0%9F") || url.contains("%D0%9f"));
        String bare = Logos.localUrl("http://127.0.0.1:8765", 42L, "");
        assertFalse(bare.contains("?"));
    }

    @Test
    public void alternativeInJsonSkipsImgurAndVectorFormats() {
        String json = "["
                + "{\"channel\":\"A.ru\",\"url\":\"https://i.imgur.com/x.png\",\"format\":\"png\"},"
                + "{\"channel\":\"A.ru\",\"url\":\"https://good.org/a.svg\",\"format\":\"svg\"},"
                + "{\"channel\":\"A.ru\",\"url\":\"https://good.org/a.png\",\"format\":\"png\"},"
                + "{\"channel\":\"B.ru\",\"url\":\"https://only.org/b.svg\",\"format\":\"svg\"}"
                + "]";
        assertEquals("https://good.org/a.png", Logos.alternativeInJson(json, "A.ru"));
        assertEquals("", Logos.alternativeInJson(json, "B.ru"));
        assertEquals("", Logos.alternativeInJson(json, "Missing.ru"));
        assertEquals("", Logos.alternativeInJson("", "A.ru"));
    }

    @Test
    public void jsonFieldsSurviveEscapes() {
        String json = "{\"channel\":\"C\\u0026D.ru\",\"url\":\"https://h/\\\"q\\\".png\","
                + "\"format\":\"png\"}";
        assertEquals("C&D.ru", Logos.jsonStringField(json, "channel"));
        assertEquals("https://h/\"q\".png", Logos.jsonStringField(json, "url"));
    }

    @Test
    public void indexInJsonKeepsFirstWorkingLogoPerChannel() {
        String json = "["
                + "{\"channel\":\"A.ru\",\"url\":\"https://i.imgur.com/x.png\",\"format\":\"png\"},"
                + "{\"channel\":\"A.ru\",\"url\":\"https://good.org/a.png\",\"format\":\"png\"},"
                + "{\"channel\":\"B.ru\",\"url\":\"https://good.org/b.svg\",\"format\":\"svg\"},"
                + "{\"channel\":\"C.ru\",\"url\":\"https://good.org/c.png\",\"format\":\"png\"}"
                + "]";
        java.util.Map<String, String> index = Logos.indexInJson(json);
        assertEquals(2, index.size());
        assertEquals("https://good.org/a.png", index.get("A.ru"));
        assertEquals("https://good.org/c.png", index.get("C.ru"));
        assertTrue(Logos.indexInJson("").isEmpty());
        assertTrue(Logos.indexInJson(null).isEmpty());
    }
}
