package com.iptvcollector.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TextAndUrlsTest {

    @Test
    public void nameKeyRemovesQualityAndBrackets() {
        assertEquals("первый", Text.nameKey("Первый HD (1080p)"));
        assertEquals("360 news", Text.nameKey("360° News [HEVC]"));
        assertEquals("тнт", Text.nameKey("ТНТ 4K"));
    }

    @Test
    public void nameKeyFoldsYo() {
        assertEquals(Text.nameKey("Ёлка ТВ"), Text.nameKey("Елка ТВ"));
    }


    @Test
    public void stripMarkersDropsCircledProviderMarks() {
        assertEquals("\u041d\u0422\u0412", Text.stripMarkers("\u041d\u0422\u0412 \u24c8"));
        assertEquals("\u041c\u0443\u0437-\u0422\u0412",
                Text.stripMarkers("\u041c\u0443\u0437-\u0422\u0412 \u24c8"));
        assertEquals("\u041d\u0422\u0412 \u0425\u0438\u0442",
                Text.stripMarkers("\u041d\u0422\u0412 \u0425\u0438\u0442"));
        assertEquals("2x2", Text.stripMarkers("2x2"));
        assertEquals("", Text.stripMarkers(null));
    }

    @Test
    public void tvgIdBaseStripsQualitySuffix() {
        assertEquals("360.ru", Text.tvgIdBase("360.ru@SD"));
        assertEquals("one.ru", Text.tvgIdBase(" one.ru "));
        assertEquals("", Text.tvgIdBase(null));
    }

    @Test
    public void usableTvgIdRejectsPlaceholders() {
        assertTrue(Text.isUsableTvgId("one.ru"));
        assertFalse(Text.isUsableTvgId("none"));
        assertFalse(Text.isUsableTvgId("null"));
        assertFalse(Text.isUsableTvgId("0"));
        assertFalse(Text.isUsableTvgId("  "));
    }

    @Test
    public void attrSanitizesAndTruncates() {
        String cleaned = Text.attr("a \"\n b");
        assertFalse(cleaned.contains("\""));
        assertFalse(cleaned.contains("\n"));
        assertTrue(cleaned.startsWith("a"));
        assertTrue(cleaned.endsWith("b"));
        assertEquals(512, Text.attr(repeat('x', 900)).length());
    }

    @Test
    public void oneLineTruncatesWithEllipsis() {
        assertEquals("abc…", Text.oneLine("abcdef", 3));
        assertEquals("a b", Text.oneLine("a\nb", 10));
    }

    @Test
    public void acceptsOnlyHttpUrls() {
        assertTrue(Urls.isHttp("http://example.com/a.m3u8"));
        assertTrue(Urls.isHttp("HTTPS://example.com/a"));
        assertFalse(Urls.isHttp("file:///tmp/a.m3u8"));
        assertFalse(Urls.isHttp("javascript:alert(1)"));
        assertFalse(Urls.isHttp("http://exa mple.com/a"));
        assertFalse(Urls.isHttp("http://"));
        assertFalse(Urls.isHttp(""));
        assertFalse(Urls.isHttp("http://" + repeat('a', 2100) + ".com/"));
    }

    @Test
    public void urlKeyNormalizesHostOnly() {
        assertEquals("http://example.com/Path/Case", Urls.key("http://Example.COM/Path/Case#frag"));
        assertEquals(Urls.key("http://h/x"), Urls.key("http://h/x"));
    }

    @Test
    public void resolvesRelativeReferences() {
        assertEquals("http://a/b/d.m3u8",
                Urls.resolve("http://a/b/c.m3u8", "d.m3u8"));
        assertEquals("http://a/d.m3u8",
                Urls.resolve("http://a/b/c.m3u8", "/d.m3u8"));
        assertEquals("http://cdn/d.m3u8",
                Urls.resolve("http://a/b/c.m3u8", "//cdn/d.m3u8"));
        assertEquals("https://x/y", Urls.resolve("http://a/b", "https://x/y"));
    }

    @Test
    public void detectsHlsByUrlOrContentType() {
        assertTrue(Urls.looksHls("http://h/a.m3u8", ""));
        assertTrue(Urls.looksHls("http://h/a", "application/vnd.apple.mpegurl"));
        assertFalse(Urls.looksHls("http://h/a.ts", "video/mp2t"));
    }

    @Test
    public void detectsRutubeStreams() {
        assertTrue(Urls.isRutube("https://bl.rutube.ru/livestream/abc/index.m3u8?e=1&s=2"));
        assertTrue(Urls.isRutube(
                "https://river-3-370.rtbcdn.ru/stream/x.m9.rutube.ru/60Ro/576p_stream.m3u8"));
        assertFalse(Urls.isRutube("http://rtb.drmplay.tv/12345"));
        assertFalse(Urls.isRutube("http://example.com/live/index.m3u8"));
        assertFalse(Urls.isRutube(null));
        assertFalse(Urls.isRutube("  "));
    }

    @Test
    public void detectsOfficialQualityStreams() {
        assertTrue(Urls.isVk(
                "https://vkvsd69.okcdn.ru/hls/2124851513890.m3u8/sig/abc/srcIp/1.2.3.4"));
        assertTrue(Urls.isVk("https://vk1-19.vkuser.net/video.m3u8?srcIp=1.2.3.4"));
        assertFalse(Urls.isVk("https://example.com/live/index.m3u8"));
        assertTrue(Urls.isQualityStream("https://cdn.ntv.ru/ntv0/index.m3u8"));
        assertTrue(Urls.isQualityStream("https://bl.rutube.ru/livestream/abc/index.m3u8"));
        assertFalse(Urls.isQualityStream("http://31.148.5.241/kanal_1/index.m3u8"));
        assertFalse(Urls.isQualityStream(null));
    }

    @Test
    public void detectsPlaceholderRedirects() {
        assertTrue(Urls.isPlaceholder("https://stream8.cinerama.uz/blocked/index.m3u8"));
        assertTrue(Urls.isPlaceholder("https://cdn.example/geoblocked/index.m3u8"));
        assertTrue(Urls.isPlaceholder("https://cdn.example/noaccess/playlist.m3u8"));
        assertTrue(Urls.isPlaceholder("https://limehd.cdnvideo.ru/streaming/lock/banner_423/"
                + "index.m3u8?e=1798093029&md5=km6d"));
        assertFalse(Urls.isPlaceholder("https://cdn.example/live/index.m3u8"));
        assertFalse(Urls.isPlaceholder("https://cdn.example/blockbuster/index.m3u8"));
        assertFalse(Urls.isPlaceholder("https://cdn.example/sherlock/index.m3u8"));
        assertFalse(Urls.isPlaceholder("https://blocked.example/live/index.m3u8"));
        assertFalse(Urls.isPlaceholder(null));
    }

    @Test
    public void streamKeyIgnoresSignedTokens() {
        assertEquals(
                Urls.streamKey("https://bl.rutube.ru/livestream/abc/index.m3u8?s=one&e=111&scheme=https"),
                Urls.streamKey("https://bl.rutube.ru/livestream/abc/index.m3u8?s=two&e=222&scheme=https"));
        assertEquals(
                Urls.streamKey("https://vkvsd69.okcdn.ru/hls/123.m3u8/sig/aaa/srcIp/1.1.1.1/expires/1/video.m3u8?p=1"),
                Urls.streamKey("https://vkvsd69.okcdn.ru/hls/123.m3u8/sig/bbb/srcIp/2.2.2.2/expires/2/video.m3u8?p=2"));
        assertEquals("https://cdn.ntv.ru/ntv0/index.m3u8",
                Urls.streamKey("https://cdn.ntv.ru/ntv0/index.m3u8"));
    }

    @Test
    public void detectsTimeShiftStreams() {
        assertTrue(Urls.isTimeShift(
                "https://stream.smotrim.ru/hls2/russia1_plus1/playlist_5.m3u8"));
        assertTrue(Urls.isTimeShift(
                "https://stream.smotrim.ru/hls2/russia_k_dubl2/playlist_5.m3u8"));
        assertTrue(Urls.isTimeShift(
                "https://streaming.thestream.cyou/live/210-req_offset_28000000.m3u8"));
        assertFalse(Urls.isTimeShift("http://live.15plusmg.ru/memfs/a.m3u8"));
        assertFalse(Urls.isTimeShift("https://stream.plustv.by/plustv/playlist.m3u8"));
        assertFalse(Urls.isTimeShift("https://example.com/plus/index.m3u8"));
        assertFalse(Urls.isTimeShift("https://example.com/live/index.m3u8"));
        assertFalse(Urls.isTimeShift(null));
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
