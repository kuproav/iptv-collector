package com.iptvcollector.core;

/** Process-local service state shared between service and UI. */
public final class ServiceState {

    private static volatile boolean running;
    private static volatile long startedAt;
    private static volatile String phase = "";

    private ServiceState() {
    }

    public static void setRunning(boolean value) {
        running = value;
        if (value) {
            startedAt = System.currentTimeMillis();
        }
    }

    public static boolean isRunning() {
        return running;
    }

    public static long startedAt() {
        return startedAt;
    }

    public static void setPhase(String p) {
        phase = p == null ? "" : p;
    }

    public static String phase() {
        return phase;
    }
}
