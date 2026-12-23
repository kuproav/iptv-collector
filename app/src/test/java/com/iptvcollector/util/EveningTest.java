package com.iptvcollector.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

public class EveningTest {

    private static final TimeZone MSK = TimeZone.getTimeZone("Europe/Moscow");

    private static long at(int day, int hour, int minute) {
        Calendar c = Calendar.getInstance(MSK);
        c.clear();
        c.set(2026, Calendar.DECEMBER, day, hour, minute);
        return c.getTimeInMillis();
    }

    @Test
    public void primeTimeIsLocal() {
        assertFalse(Evening.is(at(23, 18, 59), MSK));
        assertTrue(Evening.is(at(23, 19, 0), MSK));
        assertTrue(Evening.is(at(23, 22, 59), MSK));
        assertFalse(Evening.is(at(23, 23, 0), MSK));
        // 20:00 in Moscow is 17:00 in London
        assertFalse(Evening.is(at(23, 20, 0), TimeZone.getTimeZone("Europe/London")));
    }

    @Test
    public void dailyCheckMovesToTheEvening() {
        assertEquals(at(23, 20, 0), Evening.nextCheck(at(23, 11, 0), 24, MSK));
        assertEquals(at(24, 20, 0), Evening.nextCheck(at(23, 20, 3), 24, MSK));
        assertEquals(at(24, 20, 0), Evening.nextCheck(at(23, 20, 0), 24, MSK));
    }

    @Test
    public void otherIntervalsKeepTheirRhythm() {
        assertEquals(at(23, 17, 0), Evening.nextCheck(at(23, 11, 0), 6, MSK));
        assertEquals(at(23, 20, 0), Evening.nextCheck(at(23, 17, 0), 6, MSK));
        assertEquals(at(24, 20, 0), Evening.nextCheck(at(23, 11, 0), 48, MSK));
    }
}
