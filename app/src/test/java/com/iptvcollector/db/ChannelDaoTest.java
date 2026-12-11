package com.iptvcollector.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.iptvcollector.m3u.M3uEntry;

import org.junit.Test;

/**
 * Identity keys must be computed from the name the row actually stores.
 * Computing them from the raw Latin spelling made a re-import create a second,
 * streamless channel next to the Cyrillic one.
 */
public class ChannelDaoTest {

    private static M3uEntry entry(String name, String tvgId) {
        M3uEntry e = new M3uEntry();
        e.name = name;
        e.tvgId = tvgId;
        return e;
    }

    @Test
    public void latinAndCyrillicSpellingsShareOneKey() {
        assertEquals(ChannelDao.dedupKey(entry("Crimea 24 [Not 24/7]", "Crimea24.ru@SD")),
                ChannelDao.dedupKey(entry("Крым 24", "Crimea24.ru")));
        assertEquals(ChannelDao.dedupKey(entry("РБК (1080p)", "RBKTV.ru")),
                ChannelDao.dedupKey(entry("РБК", "RBKTV.ru")));
    }

    @Test
    public void timeShiftKeepsItsOwnKey() {
        assertNotEquals(ChannelDao.dedupKey(entry("Россия 1", "Russia1.ru")),
                ChannelDao.dedupKey(entry("Россия 1 (+1)", "Russia1.ru")));
    }

    @Test
    public void genericNamesAreRejected() {
        assertTrue(ChannelDao.dedupKey(entry("TV", "")).isEmpty());
    }
}
