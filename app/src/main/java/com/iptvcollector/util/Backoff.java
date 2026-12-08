package com.iptvcollector.util;

import java.util.Random;

/** Retry / exponential backoff helpers (pure, deterministic core). */
public final class Backoff {

    private Backoff() {
    }

    /** Base * 2^attempt, capped. attempt starts at 0. */
    public static long delayMs(int attempt, long baseMs, long maxMs) {
        if (attempt < 0) {
            attempt = 0;
        }
        long delay = baseMs;
        for (int i = 0; i < attempt && delay < maxMs; i++) {
            delay *= 2;
        }
        return Math.min(delay, maxMs);
    }

    /** Adds up to 25% jitter so many channels do not retry in lockstep. */
    public static long jitter(long delayMs, Random random) {
        if (delayMs <= 0) {
            return 0;
        }
        long extra = (long) (delayMs * 0.25 * random.nextDouble());
        return delayMs + extra;
    }

    /** A channel is only marked unavailable after this many separate failures. */
    public static boolean shouldMarkUnavailable(int failStreak, int threshold) {
        int t = threshold <= 0 ? 3 : threshold;
        return failStreak >= t;
    }

    public static boolean isRetryDue(long lastCheckedMs, long nowMs, long retryIntervalMs) {
        return lastCheckedMs <= 0 || nowMs - lastCheckedMs >= retryIntervalMs;
    }
}
