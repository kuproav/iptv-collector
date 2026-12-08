package com.iptvcollector.util;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BackoffTest {

    @Test
    public void doublesAndCaps() {
        assertEquals(1000, Backoff.delayMs(0, 1000, 60000));
        assertEquals(2000, Backoff.delayMs(1, 1000, 60000));
        assertEquals(8000, Backoff.delayMs(3, 1000, 60000));
        assertEquals(60000, Backoff.delayMs(20, 1000, 60000));
        assertEquals(1000, Backoff.delayMs(-5, 1000, 60000));
    }

    @Test
    public void jitterStaysWithinQuarter() {
        Random random = new Random(42);
        for (int i = 0; i < 100; i++) {
            long value = Backoff.jitter(1000, random);
            assertTrue(value >= 1000 && value <= 1250);
        }
        assertEquals(0, Backoff.jitter(0, random));
        assertEquals(0, Backoff.jitter(-1, random));
    }

    @Test
    public void requiresThresholdFailures() {
        assertFalse(Backoff.shouldMarkUnavailable(0, 3));
        assertFalse(Backoff.shouldMarkUnavailable(2, 3));
        assertTrue(Backoff.shouldMarkUnavailable(3, 3));
        assertTrue(Backoff.shouldMarkUnavailable(4, 3));
        assertTrue(Backoff.shouldMarkUnavailable(3, 0));
    }

    @Test
    public void retryDueForNewAndOldChecks() {
        long now = 10_000_000L;
        assertTrue(Backoff.isRetryDue(0, now, 3600_000L));
        assertFalse(Backoff.isRetryDue(now - 1000, now, 3600_000L));
        assertTrue(Backoff.isRetryDue(now - 3600_000L, now, 3600_000L));
    }
}
