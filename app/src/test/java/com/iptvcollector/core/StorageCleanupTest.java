package com.iptvcollector.core;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StorageCleanupTest {

    @Test
    public void purgeRemovesOnlyStaleCacheFiles() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"),
                "iptvc-cleanup-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        File old = new File(dir, "epg_download.tmp");
        File fresh = new File(dir, "playlist.tmp");
        write(old);
        write(fresh);
        long now = System.currentTimeMillis();
        assertTrue(old.setLastModified(now - 10 * 3600_000L));

        int removed = StorageCleanup.purge(dir, now - 6 * 3600_000L);

        assertEquals(1, removed);
        assertFalse(old.exists());
        assertTrue(fresh.exists());
    }

    private static void write(File file) throws Exception {
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(new byte[]{1, 2, 3});
        } finally {
            out.close();
        }
    }
}
