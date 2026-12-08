package com.iptvcollector.db;

/** Individual stream URL belonging to a channel. */
public final class Stream {
    public long id;
    public long channelId;
    public long sourceId;
    public String url = "";
    public String urlKey = "";
    public int status; // 0 untested, 1 ok, 2 failed
    public long lastOk;
    public long lastFail;
    public int failStreak;
    public long lastChecked;
    public long latencyMs;
    public String contentType = "";
    public boolean hls;
    /** Vertical resolution in pixels: measured from HLS or guessed from the name. */
    public int height;
    public boolean active = true;
}
