package com.iptvcollector.core;

import com.iptvcollector.net.Net;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Sets the system clock from an HTTP Date header.
 *
 * <p>The box has no RTC battery and some home networks block NTP (UDP 123), so
 * after a cold boot the clock falls back to the build date and every HTTPS app
 * fails its certificate check with "no internet". The collector already runs
 * on boot and the device grants root through /system/bin/su, so it can correct
 * the clock as soon as the network is up, without NTP.</p>
 */
public final class TimeSync {

    /** Plain HTTP on purpose: a wrong clock breaks HTTPS verification. */
    private static final String[] URLS = {
            "http://api.browser.yandex.ru/generate_204",
            "http://connectivitycheck.gstatic.com/generate_204",
            "http://www.google.com/generate_204",
            "http://example.com/"
    };

    private static final long MIN_SHIFT_MS = 60_000L;
    private static final long RETRY_MS = 2 * 60_000L;
    private static long lastAttempt;

    private TimeSync() {
    }

    public static void run() {
        long now = System.currentTimeMillis();
        if (now - lastAttempt < RETRY_MS) {
            return;
        }
        lastAttempt = now;
        for (String url : URLS) {
            long server = parse(fetchDate(url));
            if (server <= 0) {
                continue;
            }
            long local = System.currentTimeMillis();
            long diff = server - local;
            if (Math.abs(diff) < MIN_SHIFT_MS) {
                return;
            }
            long epoch = server / 1000L;
            if (setClock(epoch)) {
                Logx.i("time", "Время выставлено по HTTP (" + url + "): сдвиг "
                        + (diff / 1000) + " с");
            } else {
                Logx.w("time", "Не удалось выставить время через su");
            }
            return;
        }
        Logx.w("time", "Не удалось получить время по HTTP");
    }

    private static String fetchDate(String url) {
        Net.Response r = Net.fetch(url, null, 8000, 8000, 64 * 1024, null);
        return r.ok() ? r.dateHeader : "";
    }

    private static long parse(String header) {
        if (header == null || header.isEmpty()) {
            return -1;
        }
        try {
            SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("GMT"));
            Date d = f.parse(header.trim());
            return d == null ? -1 : d.getTime();
        } catch (Exception e) {
            return -1;
        }
    }

    private static boolean setClock(long epochSeconds) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{
                    "/system/bin/su", "0", "date", "@" + epochSeconds});
            return p.waitFor() == 0;
        } catch (Throwable t) {
            Logx.w("time", "su: " + t.getClass().getSimpleName());
            return false;
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }
}
