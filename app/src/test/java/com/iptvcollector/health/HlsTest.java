package com.iptvcollector.health;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HlsTest {

    private static final String MASTER = "#EXTM3U\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080\n"
            + "high/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=854x480\n"
            + "/low/index.m3u8\n"
            + "#EXT-X-STREAM-INF:BANDWIDTH=1500000\n"
            + "http://cdn/mid.m3u8\n";

    private static final String MEDIA = "#EXTM3U\n"
            + "#EXT-X-VERSION:3\n"
            + "#EXT-X-TARGETDURATION:6\n"
            + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
            + "#EXTINF:6.0,\nseg0.ts\n"
            + "#EXTINF:6.0,\nseg1.ts\n"
            + "#EXTINF:6.0,\nseg2.ts\n"
            + "#EXT-X-ENDLIST\n";

    @Test
    public void detectsPlaylistAndMaster() {
        assertTrue(Hls.isPlaylist(MASTER));
        assertTrue(Hls.isMaster(MASTER));
        assertFalse(Hls.isMaster(MEDIA));
        assertTrue(Hls.hasEndList(MEDIA));
    }

    @Test
    public void listsVariantsWithResolutionAndAbsoluteUrls() {
        List<Hls.Variant> variants = Hls.variants(MASTER, "http://h/master.m3u8");
        assertEquals(3, variants.size());
        assertEquals("http://h/high/index.m3u8", variants.get(0).url);
        assertEquals(5000000, variants.get(0).bandwidth);
        assertEquals("1920x1080", variants.get(0).resolution);
        assertEquals("http://h/low/index.m3u8", variants.get(1).url);
    }

    @Test
    public void picksLowestBandwidthVariant() {
        assertEquals("http://h/low/index.m3u8",
                Hls.firstVariant(MASTER, "http://h/master.m3u8"));
        assertNull(Hls.firstVariant("#EXTM3U\n", "http://h/m.m3u8"));
    }

    @Test
    public void picksMiddleSegment() {
        assertEquals("http://h/path/seg1.ts",
                Hls.firstSegment(MEDIA, "http://h/path/index.m3u8"));
        assertEquals("http://h/only.ts",
                Hls.firstSegment("#EXTM3U\n#EXTINF:1,\nonly.ts\n", "http://h/i.m3u8"));
        assertNull(Hls.firstSegment("#EXTM3U\n#EXT-X-ENDLIST\n", "http://h/i.m3u8"));
    }

    @Test
    public void mediaInfoReportsSegmentAndTotalDuration() {
        Hls.MediaInfo live = Hls.mediaInfo(MEDIA, "http://h/path/index.m3u8");
        assertEquals("http://h/path/seg1.ts", live.url);
        assertEquals(3, live.count);
        assertEquals(6.0, live.durationSec, 0.001);
        assertEquals(18.0, live.totalDurationSec, 0.001);

        // the geoblock placeholder: one 25 s still frame and ENDLIST
        String fake = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:25\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:25.133333,\n"
                + "https://block.example/geoblock0.ts\n#EXT-X-ENDLIST\n";
        Hls.MediaInfo stub = Hls.mediaInfo(fake, "https://h/playlist.m3u8");
        assertEquals(1, stub.count);
        assertEquals(25.133333, stub.totalDurationSec, 0.001);
        assertTrue(Hls.hasEndList(fake));
        assertTrue(stub.totalDurationSec < 60);
        assertNull(Hls.mediaInfo("", "http://h/").url);
    }

    @Test
    public void resolvesKeyUri() {
        assertEquals("http://h/path/key.bin",
                Hls.keyUri(MEDIA, "http://h/path/index.m3u8"));
        assertNull(Hls.keyUri("#EXTM3U\n", "http://h/i.m3u8"));
    }

    @Test
    public void readsHighestResolutionFromMaster() {
        assertEquals(1080, Hls.maxHeight(MASTER));
        assertEquals(0, Hls.maxHeight(MEDIA));
        assertEquals(0, Hls.maxHeight(""));
        assertEquals(720, Hls.maxHeight("#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1280x720\n"
                + "v.m3u8\n"));
    }

    @Test
    public void parsesQuotedAndUnquotedAttributes() {
        assertEquals("abc", Hls.attrValue("X=abc,YZ=1", "X"));
        assertEquals("a b", Hls.attrValue("X=\"a b\",Y=1", "X"));
        assertEquals(720, Hls.parseBandwidth("#EXT-X-STREAM-INF:BANDWIDTH=720,CODECS=\"a,b\""));
        assertEquals(0, Hls.parseBandwidth("#EXT-X-STREAM-INF:CODECS=\"a\""));
    }

    @Test
    public void inflatesGzippedPlaylistsAndKeepsPlainOnes() throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bos);
        gz.write(MEDIA.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        gz.close();

        String text = StreamChecker.playlistText(bos.toByteArray());
        assertTrue(Hls.isPlaylist(text));
        assertTrue(Hls.hasEndList(text));

        assertEquals(MEDIA, StreamChecker.playlistText(
                MEDIA.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals("", StreamChecker.playlistText(new byte[0]));
    }
}
