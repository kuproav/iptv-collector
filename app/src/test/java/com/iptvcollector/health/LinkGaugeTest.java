package com.iptvcollector.health;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LinkGaugeTest {

    private static LinkGauge filled(long usual, long bps) {
        LinkGauge g = new LinkGauge(usual);
        for (int i = 0; i < 6; i++) {
            g.note(bps, 1000 + i);
        }
        return g;
    }

    @Test
    public void busyOnlyWhenEveryStreamIsFarBelowUsual() {
        LinkGauge g = filled(50_000_000L, 5_000_000L);
        assertTrue(g.busy(2000));
        g.note(40_000_000L, 2001);              // one fast stream: the line is fine
        assertFalse(g.busy(2002));
    }

    @Test
    public void silentWithoutEnoughEvidence() {
        assertFalse(filled(0, 5_000_000L).busy(2000));
        assertFalse(filled(50_000_000L, 5_000_000L).busy(200_000L));
        LinkGauge g = new LinkGauge(50_000_000L);
        g.note(1_000_000L, 1000);
        assertFalse(g.busy(1001));
    }

    @Test
    public void usualSpeedFadesSlowly() {
        assertEquals(40_000_000L, filled(50_000_000L, 5_000_000L).usualAfter());
        assertEquals(60_000_000L, filled(50_000_000L, 60_000_000L).usualAfter());
    }
}
