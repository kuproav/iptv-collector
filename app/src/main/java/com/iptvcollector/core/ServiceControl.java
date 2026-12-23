package com.iptvcollector.core;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import com.iptvcollector.service.CollectorService;

/** Starts / stops the foreground collector service safely on API 23..34. */
public final class ServiceControl {

    private ServiceControl() {
    }

    public static void start(Context c) {
        Config.setEnabled(c, true);
        NetworkJob.ensure(c);
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_START);
            startService(c, i);
        } catch (Throwable t) {
            Log.w("IPTVCollector", "start service failed: " + t);
            Scheduler.scheduleRestart(c);
        }
    }

    public static void stop(Context c) {
        Config.setEnabled(c, false);
        NetworkJob.cancel(c);
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_STOP);
            c.startService(i);
        } catch (Throwable ignored) {
        }
        Scheduler.cancel(c);
    }

    public static void updateNow(Context c) {
        Config.setEnabled(c, true);
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_UPDATE_NOW);
            startService(c, i);
        } catch (Throwable t) {
            Log.w("IPTVCollector", "update service failed: " + t);
        }
    }

    /** Validates only the editorial catalogue and rebuilds the playlist. */
    public static void checkCurated(Context c) {
        Config.setEnabled(c, true);
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_CHECK_CURATED);
            startService(c, i);
        } catch (Throwable t) {
            Log.w("IPTVCollector", "curated check service failed: " + t);
        }
    }

    /** Rebuilds the playlist from what is already known. */
    public static void rebuildPlaylist(Context c) {
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_REBUILD);
            startService(c, i);
        } catch (Throwable t) {
            Log.w("IPTVCollector", "rebuild failed: " + t);
        }
    }

    public static void tick(Context c) {
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_TICK);
            startService(c, i);
        } catch (Throwable t) {
            Log.w("IPTVCollector", "tick failed: " + t);
            Scheduler.scheduleRestart(c);
        }
    }

    public static void restartServer(Context c) {
        try {
            Intent i = new Intent(c, CollectorService.class);
            i.setAction(CollectorService.ACTION_RESTART_HTTP);
            startService(c, i);
        } catch (Throwable ignored) {
        }
    }

    private static void startService(Context c, Intent i) {
        if (Build.VERSION.SDK_INT >= 26) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }
}
