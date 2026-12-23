package com.iptvcollector.util;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Prime time in the box's own time zone. Free servers are overloaded exactly
 * when people watch, so the daily check runs then and a stream caught
 * stuttering in the evening can only be cleared in the evening.
 */
public final class Evening {

    /** Prime time: 19:00 to 22:59. */
    static final int FROM_HOUR = 19;
    static final int TO_HOUR = 23;
    /** The daily check starts at this hour. */
    static final int CHECK_HOUR = 20;
    private static final long HOUR_MS = 3600_000L;

    private Evening() {
    }

    public static boolean is(long ms) {
        return is(ms, TimeZone.getDefault());
    }

    static boolean is(long ms, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(ms);
        int h = c.get(Calendar.HOUR_OF_DAY);
        return h >= FROM_HOUR && h < TO_HOUR;
    }

    /**
     * When the next full check is due.
     *
     * @param hours the configured interval; 24 means "every evening", a
     *              shorter one keeps its rhythm but never skips an evening
     */
    public static long nextCheck(long done, int hours) {
        return nextCheck(done, hours, TimeZone.getDefault());
    }

    static long nextCheck(long done, int hours, TimeZone tz) {
        long from = done + Math.max(0, hours - 24) * HOUR_MS;
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(from);
        c.set(Calendar.HOUR_OF_DAY, CHECK_HOUR);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= from) {
            c.add(Calendar.DAY_OF_MONTH, 1);
        }
        long evening = c.getTimeInMillis();
        return hours < 24 ? Math.min(evening, done + hours * HOUR_MS) : evening;
    }
}
