package com.iptvcollector.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class QualityTest {

    @Test
    public void readsExplicitProgressiveHeight() {
        assertEquals(1080, Quality.fromName("Первый канал (1080p)"));
        assertEquals(720, Quality.fromName("Матч ТВ [720p]"));
        assertEquals(576, Quality.fromName("Bollywood HD (576p)"));
        assertEquals(2160, Quality.fromName("Кино 2160p"));
    }

    @Test
    public void readsCommonHdLabels() {
        assertEquals(2160, Quality.fromName("4K Nature"));
        assertEquals(2160, Quality.fromName("UHD Cinema"));
        assertEquals(1080, Quality.fromName("FHD Sport"));
        assertEquals(720, Quality.fromName("НТВ HD"));
        assertEquals(720, Quality.fromName("СТС HDTV"));
    }

    @Test
    public void ignoresFrameRatesAndUnknownNames() {
        assertEquals(0, Quality.fromName("НТВ"));
        assertEquals(0, Quality.fromName("24p Cinema"));
        assertEquals(0, Quality.fromName(""));
        assertEquals(0, Quality.fromName(null));
    }

    @Test
    public void parsesHlsResolution() {
        assertEquals(1080, Quality.fromResolution("1920x1080"));
        assertEquals(720, Quality.fromResolution("1280x720"));
        assertEquals(0, Quality.fromResolution(""));
        assertEquals(0, Quality.fromResolution("abc"));
    }

    @Test
    public void labelsAndHdThreshold() {
        assertEquals("1080p", Quality.label(1080));
        assertEquals("4K", Quality.label(2160));
        assertEquals("", Quality.label(0));
        assertTrue(Quality.isHd(720));
        assertFalse(Quality.isHd(576));
    }

    @Test
    public void prefersHigherResolutionOverEverythingElse() {
        // 1080p with a slow link beats 576p with an instant answer.
        assertTrue(Quality.isBetterStream(1080, 900, 0, 100, 576, 10, 0, 200));
        assertFalse(Quality.isBetterStream(576, 10, 0, 200, 1080, 900, 0, 100));
    }

    @Test
    public void prefersLowerLatencyAtEqualHeight() {
        assertTrue(Quality.isBetterStream(1080, 120, 0, 100, 1080, 400, 0, 100));
        assertFalse(Quality.isBetterStream(1080, 400, 0, 100, 1080, 120, 0, 100));
    }

    @Test
    public void unmeasuredLatencyLosesToMeasured() {
        assertTrue(Quality.isBetterStream(720, 800, 0, 0, 720, 0, 0, 0));
        assertFalse(Quality.isBetterStream(720, 0, 0, 0, 720, 800, 0, 0));
    }

    @Test
    public void breaksRemainingTiesByFailStreakThenFreshness() {
        // Same height, same latency: the stream that has not been failing wins.
        assertTrue(Quality.isBetterStream(720, 300, 0, 0, 720, 300, 2, 0));
        assertFalse(Quality.isBetterStream(720, 300, 3, 0, 720, 300, 1, 0));
        // Everything equal but the last success: fresher wins.
        assertTrue(Quality.isBetterStream(720, 300, 0, 500, 720, 300, 0, 100));
        assertFalse(Quality.isBetterStream(720, 300, 0, 100, 720, 300, 0, 500));
        // Fully identical: the incumbent stays (no swap).
        assertFalse(Quality.isBetterStream(720, 300, 0, 100, 720, 300, 0, 100));
    }
}
