package com.iptvcollector.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AtomicFilesTest {

    private File dir;

    @Before
    public void setUp() throws Exception {
        dir = File.createTempFile("iptv-atomic", "");
        assertTrue(dir.delete());
        assertTrue(dir.mkdirs());
    }

    @After
    public void tearDown() {
        deleteRecursively(dir);
    }

    @Test
    public void writesTextAndKeepsPreviousAsBackup() {
        File target = new File(dir, "playlist.m3u");
        File backup = new File(dir, "playlist.backup.m3u");

        assertTrue(AtomicFiles.writeText(target, "#EXTM3U\none\n", backup));
        assertEquals("#EXTM3U\none\n", AtomicFiles.readUtf8(target, 1024));

        assertTrue(AtomicFiles.writeText(target, "#EXTM3U\ntwo\n", backup));
        assertEquals("#EXTM3U\ntwo\n", AtomicFiles.readUtf8(target, 1024));
        assertEquals("#EXTM3U\none\n", AtomicFiles.readUtf8(backup, 1024));
        assertFalse(new File(target.getPath() + ".tmp").exists());
    }

    @Test
    public void createsMissingParentDirectories() {
        File target = new File(new File(dir, "a/b/c"), "f.txt");
        assertTrue(AtomicFiles.writeText(target, "x", null));
        assertEquals("x", AtomicFiles.readUtf8(target, 10));
    }

    @Test
    public void publishesPreparedTemporaryFile() throws Exception {
        File target = new File(dir, "epg.xml");
        File backup = new File(dir, "epg.backup.xml");
        File first = new File(dir, "first.tmp");
        assertTrue(AtomicFiles.writeText(first, "<tv>one</tv>", null));
        assertTrue(AtomicFiles.publish(first, target, backup));

        File second = new File(dir, "second.tmp");
        assertTrue(AtomicFiles.writeText(second, "<tv>two</tv>", null));
        assertTrue(AtomicFiles.publish(second, target, backup));

        assertEquals("<tv>two</tv>", AtomicFiles.readUtf8(target, 1024));
        assertEquals("<tv>one</tv>", AtomicFiles.readUtf8(backup, 1024));
    }

    @Test
    public void refusesEmptyPublish() {
        File target = new File(dir, "epg.xml");
        File empty = new File(dir, "empty.tmp");
        assertFalse(AtomicFiles.publish(empty, target, null));
        assertFalse(target.exists());
    }

    @Test
    public void readUtf8RespectsLimitAndMissingFile() {
        File f = new File(dir, "big.txt");
        assertTrue(AtomicFiles.writeText(f, "abcdefghij", null));
        assertEquals("abcde", AtomicFiles.readUtf8(f, 5));
        assertEquals("", AtomicFiles.readUtf8(new File(dir, "missing"), 10));
    }

    private static void deleteRecursively(File f) {
        if (f == null) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        f.delete();
    }
}
