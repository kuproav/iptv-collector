package com.iptvcollector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Which failed checks may be blamed on the box's own link. Only these are
 * held back while the internet probe fails; a server's own verdict (404, an
 * HTML page, a still frame) is always recorded.
 */
public class LinkDownReasonTest {

    @Test
    public void timeoutsAndSocketErrorsAreSuspect() {
        assertTrue(CollectorEngine.looksLikeLinkDown("timeout"));
        assertTrue(CollectorEngine.looksLikeLinkDown("io:ConnectException Network is unreachable"));
        assertTrue(CollectorEngine.looksLikeLinkDown("segment-timeout"));
        assertTrue(CollectorEngine.looksLikeLinkDown("segment-io:SocketException reset"));
        assertTrue(CollectorEngine.looksLikeLinkDown("variant-timeout"));
    }

    @Test
    public void serverVerdictsAreNot() {
        assertFalse(CollectorEngine.looksLikeLinkDown("http-404"));
        assertFalse(CollectorEngine.looksLikeLinkDown("segment-http-403"));
        assertFalse(CollectorEngine.looksLikeLinkDown("variant-404"));
        assertFalse(CollectorEngine.looksLikeLinkDown("html-page"));
        assertFalse(CollectorEngine.looksLikeLinkDown("static:60kbps"));
        assertFalse(CollectorEngine.looksLikeLinkDown("slow:900<2000"));
        assertFalse(CollectorEngine.looksLikeLinkDown("system-tls"));
        assertFalse(CollectorEngine.looksLikeLinkDown(""));
        assertFalse(CollectorEngine.looksLikeLinkDown(null));
    }
}
