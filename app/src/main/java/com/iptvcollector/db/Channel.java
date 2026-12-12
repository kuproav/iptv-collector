package com.iptvcollector.db;

/** Channel row with its preferred stream URL (for convenience). */
public final class Channel {
    public long id;
    public String dedupKey = "";
    public String name = "";
    public String tvgId = "";
    public String tvgIdBase = "";
    public String tvgName = "";
    public String logo = "";
    public String group = "";
    public String category = "other";
    public String language = "";
    public String epgId = "";
    public int status; // 0 unknown, 1 ok, 2 unavailable, 3 disabled
    public long preferredStreamId;
    public long lastOk;
    public long lastFail;
    public int failStreak;
    public long lastCheck;
    public long created;
    public long updated;
    public long sourceId;
    /** Stable playlist position, 1-based; 0 = not placed yet. */
    public int slot;
    /** Order inside its category from the curated catalogue; 0 = unranked. */
    public int priority;
    /** Member of the editorial catalogue: validated first. */
    public int curated;
    /** Foreign channel placed into a domestic category (sport/docu), sorted last. */
    public int isForeign;

    // joined fields
    public long streamId;
    public String streamUrl = "";
    public int streamFailStreak;
    public int streamStatus;
    /** Vertical resolution of the preferred stream, 0 when unknown. */
    public int streamHeight;
    /** Measured response time of the preferred stream, 0 when unknown. */
    public long streamLatency;
    /** When the preferred stream last answered successfully. */
    public long streamLastOk;
}
