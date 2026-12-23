package com.iptvcollector.health;

/**
 * Tells an overloaded channel from an overloaded home line. In the evening
 * somebody may be watching or downloading; every stream then looks slow, and
 * judging the channels by it would empty the playlist. The best speed among
 * the recent checks is compared with the best speed this line usually shows.
 */
public final class LinkGauge {

    private static final long WINDOW_MS = 60_000L;
    private static final int MIN_SAMPLES = 5;
    /** Below this share of the usual speed the line itself is busy. */
    private static final double BUSY_SHARE = 0.4;

    private final long usual;
    private final long[] speeds = new long[32];
    private final long[] times = new long[32];
    private int next;
    private long best;

    /** @param usual best speed of the previous passes, bit/s; 0 = unknown */
    public LinkGauge(long usual) {
        this.usual = usual;
    }

    public synchronized void note(long bps, long now) {
        if (bps <= 0) {
            return;
        }
        speeds[next] = bps;
        times[next] = now;
        next = (next + 1) % speeds.length;
        best = Math.max(best, bps);
    }

    public synchronized boolean busy(long now) {
        int n = 0;
        long max = 0;
        for (int i = 0; i < speeds.length; i++) {
            if (speeds[i] > 0 && now - times[i] <= WINDOW_MS) {
                n++;
                max = Math.max(max, speeds[i]);
            }
        }
        return usual > 0 && n >= MIN_SAMPLES && max < usual * BUSY_SHARE;
    }

    /** Value to remember for the next pass; fades slowly if the line got worse. */
    public synchronized long usualAfter() {
        return Math.max(best, usual * 4 / 5);
    }
}
