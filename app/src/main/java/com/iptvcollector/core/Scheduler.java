package com.iptvcollector.core;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.database.sqlite.SQLiteDatabase;

import com.iptvcollector.db.Db;
import com.iptvcollector.db.KvDao;
import com.iptvcollector.receiver.AlarmReceiver;

/**
 * AlarmManager based scheduling (API 23 compatible). A single alarm for the
 * earliest due task is re-armed after every run; START_STICKY and the boot
 * receiver provide recovery if the process is killed.
 */
public final class Scheduler {

    private static final int REQUEST_CODE = 1001;

    private Scheduler() {
    }

    public static long nextDue(Context c) {
        try {
            SQLiteDatabase db = Db.get(c).getReadableDatabase();
            long a = KvDao.getLong(db, CollectorEngine.KV_NEXT_REFRESH, 0);
            long b = KvDao.getLong(db, CollectorEngine.KV_NEXT_VALIDATE, 0);
            long d = KvDao.getLong(db, CollectorEngine.KV_NEXT_RETRY, 0);
            long e = KvDao.getLong(db, CollectorEngine.KV_NEXT_EPG, 0);
            return earliest(a, b, d, Config.epgEnabled(c) ? e : 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Earliest of the given times; 0 means "not scheduled". The guide's time
     * must be passed as 0 while the guide is off: nothing moves it forward
     * then, and an overdue time re-armed the alarm every minute (0.8.3-0.8.4).
     */
    static long earliest(long... times) {
        long min = 0;
        for (long v : times) {
            if (v > 0 && (min == 0 || v < min)) {
                min = v;
            }
        }
        return min;
    }

    public static void scheduleNext(Context c) {
        if (!Config.enabled(c)) {
            cancel(c);
            return;
        }
        long next = nextDue(c);
        long now = System.currentTimeMillis();
        if (next <= 0) {
            next = now + 60_000L;
        }
        long when = Math.max(next, now + 30_000L);
        // avoid absurd far-future alarms (clock changes)
        if (when > now + 7L * 24 * 3600_000L) {
            when = now + 3600_000L;
        }
        scheduleAt(c, when);
    }

    public static void scheduleAt(Context c, long atMs) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            PendingIntent pi = pending(c);
            long delay = Math.max(1000, atMs - System.currentTimeMillis());
            long trigger = SystemClock.elapsedRealtime() + delay;
            try {
                // API 23+: survives Doze without exact-alarm permission.
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
            } catch (Throwable t) {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi);
            }
            Config.putLong(c, Config.KEY_LAST_ALARM, atMs);
            Logx.i("schedule", "Следующий запуск через " + (delay / 60000) + " мин");
        } catch (Throwable t) {
            Logx.w("schedule", "Не удалось поставить будильник: " + t.getClass().getSimpleName());
        }
    }

    public static void scheduleRestart(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 5 * 60 * 1000L, pending(c));
        } catch (Throwable ignored) {
        }
    }

    public static void cancel(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.cancel(pending(c));
            }
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent pending(Context c) {
        Intent intent = new Intent(c, AlarmReceiver.class);
        intent.setAction(AlarmReceiver.ACTION_TICK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(c, REQUEST_CODE, intent, flags);
    }
}
