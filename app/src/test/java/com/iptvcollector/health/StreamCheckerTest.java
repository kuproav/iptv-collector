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
}
