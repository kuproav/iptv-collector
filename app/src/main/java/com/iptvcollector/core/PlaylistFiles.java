package com.iptvcollector.core;

import android.content.Context;

import java.io.File;

/** Canonical file locations inside the app's private storage. */
public final class PlaylistFiles {

    private PlaylistFiles() {
    }

    public static File playlist(Context c) {
        return new File(c.getFilesDir(), "playlist.m3u");
    }

    public static File playlistBackup(Context c) {
        return new File(c.getFilesDir(), "playlist.backup.m3u");
    }

    public static File epg(Context c) {
        return new File(c.getFilesDir(), "epg.xml");
    }

    public static File epgBackup(Context c) {
        return new File(c.getFilesDir(), "epg.backup.xml");
    }

    public static File cacheDir(Context c) {
        File dir = new File(c.getFilesDir(), "cache");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }
}
