package com.iptvcollector.health;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Placeholder detection: a still frame with silence is not television. */
public class StreamCheckerTest {

    @Test
    public void stillFrameWithSilenceIsDetected() {
        // "отсутствует подписка" card: 28 KB for a 4 s segment = 57 kbit/s
        assertTrue(StreamChecker.looksStatic(28764, 4.0));
        // a 25 s geoblock segment of 60 KB = 19 kbit/s
        assertTrue(StreamChecker.looksStatic(61440, 25.0));
    }

    @Test
    public void realChannelsAreNotStatic() {
        // 360p live: ~1 Mbit/s
        assertFalse(StreamChecker.looksStatic(510044, 4.0));
        // radio with a logo: ~576 kbit/s
        assertFalse(StreamChecker.looksStatic(217516, 3.02));
        // 1080p
        assertFalse(StreamChecker.looksStatic(900000, 4.0));
    }

    @Test
    public void unknownDurationOrSizeIsNotAJudgement() {
        assertFalse(StreamChecker.looksStatic(0, 4.0));
        assertFalse(StreamChecker.looksStatic(1000, 0));
        assertFalse(StreamChecker.looksStatic(-5, -1));
    }

    @Test
    public void throughputIgnoresConnectionSetup() {
        int sample = 256 * 1024;
        // «Мир» as measured on the TX5: 256 KB in 260 ms total, ~100 ms of it
        // the name lookup and TCP connect. The payload rate is ~13 Mbit/s, not
        // the 8 Mbit/s the whole request time suggests.
        long rate = StreamChecker.throughputBps(sample, 260, 100);
        assertTrue("rate should exceed 12 Mbit/s, was " + rate, rate > 12_000_000L);
        // Without a header measurement (0) the whole request time is used.
        long raw = StreamChecker.throughputBps(sample, 260, 0);
        assertTrue(raw < rate);
        // A guard against a negative or zero duration.
        assertTrue(StreamChecker.throughputBps(sample, 0, 0) > 0);
        assertTrue(StreamChecker.throughputBps(sample, 100, 400) > 0);
    }

    @Test
    public void stutteringIsJudgedByLoadingTime() {
        assertFalse(StreamChecker.stutters(0.12, false));
        assertFalse(StreamChecker.stutters(0.81, false));
        assertTrue(StreamChecker.stutters(1.44, false));
        // recently caught: the same margin is no longer enough
        assertTrue(StreamChecker.stutters(0.81, true));
        assertFalse(StreamChecker.stutters(0.38, true));
    }

    @Test
    public void newestSegmentsCoverTheAskedTime() {
        String pl = "#EXTM3U\n#EXTINF:5.0,\na.ts\n#EXTINF:6,\nb.ts\n#EXTINF:7.0,\nc.ts\n";
        java.util.List<Hls.MediaInfo> two = Hls.newestSegments(pl, "http://h/x/i.m3u8", 12, 3);
        assertTrue(two.size() == 2);
        assertTrue(two.get(0).url.equals("http://h/x/b.ts"));
        assertTrue(two.get(1).durationSec == 7.0);
        assertTrue(Hls.newestSegments(pl, "http://h/x/i.m3u8", 100, 3).size() == 3);
        assertTrue(Hls.newestSegments("#EXTM3U\n", "http://h/", 12, 3).isEmpty());
    }
}
