package com.iptvcollector.m3u;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Parser behaviour against real-world playlist quirks. */
public class M3uParserTest {

    private static final class Collect implements M3uParser.Listener {
        final List<M3uEntry> entries = new ArrayList<M3uEntry>();

        @Override
        public void onEntry(M3uEntry entry) {
            entries.add(entry);
        }
    }

    private static Collect parse(String text) throws Exception {
        Collect c = new Collect();
        new M3uParser().parse(new StringReader(text), c);
        return c;
    }

    @Test
    public void parsesAttributesAndUrlTvg() throws Exception {
        String text = "#EXTM3U url-tvg=\"http://epg.example/x.xml\"\n"
                + "#EXTINF:-1 tvg-id=\"one.ru\" tvg-name=\"One\" tvg-logo=\"http://l/1.png\""
                + " group-title=\"Новости\",One Channel\n"
                + "http://host/one.m3u8\n";
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new StringReader(text), c);

        assertEquals(1, r.entries);
        assertEquals("http://epg.example/x.xml", r.urlTvg);
        M3uEntry e = c.entries.get(0);
        assertEquals("One Channel", e.name);
        assertEquals("one.ru", e.tvgId);
        assertEquals("One", e.tvgName);
        assertEquals("http://l/1.png", e.logo);
        assertEquals("Новости", e.group);
        assertEquals("http://host/one.m3u8", e.url);
    }

    @Test
    public void keepsCommasInsideDisplayName() throws Exception {
        Collect c = parse("#EXTM3U\n#EXTINF:-1,News, Weather\nhttp://h/a\n");
        assertEquals(1, c.entries.size());
        assertEquals("News, Weather", c.entries.get(0).name);
    }

    @Test
    public void ignoresCommasInsideQuotedAttributes() throws Exception {
        Collect c = parse("#EXTM3U\n"
                + "#EXTINF:-1 tvg-name=\"A, B\" group-title=\"X, Y\",Real Name\n"
                + "http://h/a\n");
        M3uEntry e = c.entries.get(0);
        assertEquals("Real Name", e.name);
        assertEquals("A, B", e.tvgName);
        assertEquals("X, Y", e.group);
    }

    @Test
    public void allowsUnquotedAttributeValues() throws Exception {
        Collect c = parse("#EXTM3U\n#EXTINF:-1 tvg-id=abc group-title=Sport,Ch\nhttp://h/a\n");
        M3uEntry e = c.entries.get(0);
        assertEquals("abc", e.tvgId);
        assertEquals("Sport", e.group);
    }

    @Test
    public void skipsEntryWithoutUrl() throws Exception {
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new StringReader(
                "#EXTM3U\n#EXTINF:-1,No URL\n#EXTINF:-1,Has URL\nhttp://h/ok\n"), c);
        assertEquals(1, r.entries);
        assertEquals(1, r.skipped);
        assertEquals("Has URL", c.entries.get(0).name);
    }

    @Test
    public void skipsBareUrlsAndNonHttpSchemes() throws Exception {
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new StringReader(
                "#EXTM3U\nhttp://h/bare\n#EXTINF:-1,Local\nfile:///tmp/x.m3u8\n"), c);
        assertEquals(0, r.entries);
        assertEquals(2, r.skipped);
    }

    @Test
    public void acceptsRutubePlaceholderFromBuiltinList() throws Exception {
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new StringReader(
                "#EXTM3U\n#EXTINF:-1 tvg-name=\"Матч ТВ\",Матч ТВ\n"
                        + "rutube://11bbbec75a2ceb8cf446ad16813c6eec\n"), c);
        assertEquals(1, r.entries);
        assertEquals("rutube://11bbbec75a2ceb8cf446ad16813c6eec", c.entries.get(0).url);
    }

    @Test
    public void supportsExtGrp() throws Exception {
        Collect c = parse("#EXTM3U\n#EXTGRP:Мои каналы\n#EXTINF:-1,Ch\nhttp://h/a\n");
        assertEquals("Мои каналы", c.entries.get(0).group);
    }

    @Test
    public void detectsHlsMasterPlaylist() throws Exception {
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new StringReader(
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=900000\n"
                        + "http://h/low.m3u8\n"), c);
        assertTrue(r.looksLikeHls);
        assertEquals(0, r.entries);
    }

    @Test
    public void detectsHtmlPage() throws Exception {
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new StringReader(
                "<!DOCTYPE html><html><body>no playlist</body></html>"), c);
        assertTrue(r.looksLikeHtml);
        assertEquals(0, r.entries);
    }

    @Test
    public void readsUtf8BomAndCrlf() throws Exception {
        byte[] body = ("\uFEFF#EXTM3U\r\n#EXTINF:-1,Первый канал\r\nhttp://h/1\r\n")
                .getBytes("UTF-8");
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new ByteArrayInputStream(body), c);
        assertEquals(1, r.entries);
        assertEquals("Первый канал", c.entries.get(0).name);
        assertEquals("UTF-8", r.charset);
    }

    @Test
    public void fallsBackToWindows1251() throws Exception {
        String text = "#EXTM3U\r\n#EXTINF:-1,Первый канал\r\nhttp://h/1\r\n";
        byte[] body = text.getBytes(Charset.forName("windows-1251"));
        Collect c = new Collect();
        M3uParser.ParseResult r = new M3uParser().parse(new ByteArrayInputStream(body), c);
        assertEquals("windows-1251", r.charset.toLowerCase(java.util.Locale.ROOT));
        assertEquals("Первый канал", c.entries.get(0).name);
    }

    @Test
    public void acceptsPlaylistWithoutHeader() throws Exception {
        Collect c = parse("#EXTINF:-1,Ch\nhttp://h/a\n");
        assertEquals(1, c.entries.size());
    }

    @Test
    public void ignoresEmptyAndCommentLines() throws Exception {
        Collect c = parse("#EXTM3U\n\n# some comment\n#EXTINF:-1,\n   \nhttp://h/a\n");
        assertEquals(0, c.entries.size());
    }

    @Test
    public void trimsWhitespaceAroundUrl() throws Exception {
        Collect c = parse("#EXTM3U\n#EXTINF:-1,Ch\n   http://h/a?x=1   \n");
        assertEquals("http://h/a?x=1", c.entries.get(0).url);
    }

    @Test
    public void reportsMalformedAttributeWithoutCrashing() throws Exception {
        Collect c = parse("#EXTM3U\n#EXTINF:-1 tvg-id group-title=\"G\",Ch\nhttp://h/a\n");
        assertEquals(1, c.entries.size());
        assertEquals("Ch", c.entries.get(0).name);
        assertFalse(c.entries.get(0).url.isEmpty());
    }
}
