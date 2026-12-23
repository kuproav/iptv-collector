package com.iptvcollector.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SchedulerTest {

    @Test
    public void unscheduledTimesAreIgnored() {
        assertEquals(300L, Scheduler.earliest(500L, 300L, 400L, 0L));
        assertEquals(100L, Scheduler.earliest(500L, 300L, 400L, 100L));
        assertEquals(0L, Scheduler.earliest(0L, 0L));
    }
}
