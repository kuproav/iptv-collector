package com.iptvcollector.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class GuideNamesTest {

    @Test
    public void dropsResolutionTags() {
        assertEquals("Россия-24", GuideNames.forMatch("Россия-24 (1080p)"));
        assertEquals("2x2", GuideNames.forMatch("2x2 (576p)"));
        assertEquals("Drive", GuideNames.forMatch("Drive (576i)"));
        assertEquals("Channel-16", GuideNames.forMatch("Channel-16 (406p)"));
        assertEquals("360° News", GuideNames.forMatch("360° News (1080p)"));
    }

    @Test
    public void dropsAvailabilityNotes() {
        assertEquals("RT Arabic", GuideNames.forMatch("RT Arabic (1080p) [Geo-blocked]"));
        assertEquals("Kino 1 (Russia)", GuideNames.forMatch("Kino 1 (Russia) [Not 24/7]"));
    }

    @Test
    public void dropsQualityTailOnlyWhenNameWasTagged() {
        assertEquals("Premialnoe", GuideNames.forMatch("Premialnoe HD (1080p)"));
        assertEquals("Nashe", GuideNames.forMatch("Nashe HD (576p)"));
        assertEquals("Channel 8 Krasnoyarsk", GuideNames.forMatch("Channel 8 Krasnoyarsk HD (1080p)"));
        // Without another tag the quality word may be part of the name.
        assertEquals("Home 4K", GuideNames.forMatch("Home 4K"));
        assertEquals("НТВ HD", GuideNames.forMatch("НТВ HD"));
    }

    @Test
    public void keepsPlainNames() {
        assertEquals("Первый канал", GuideNames.forMatch("Первый канал"));
        assertEquals("Кино 1", GuideNames.forMatch("Кино 1"));
        assertEquals("Illusion+", GuideNames.forMatch("Illusion+"));
        assertEquals("Kino 1 (Russia)", GuideNames.forMatch("Kino 1 (Russia)"));
    }

    @Test
    public void handlesEmptyInput() {
        assertEquals("", GuideNames.forMatch(null));
        assertEquals("", GuideNames.forMatch(""));
        assertEquals("", GuideNames.forMatch("   "));
        assertEquals("НТВ", GuideNames.forMatch("  НТВ  "));
    }
}
