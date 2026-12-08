package com.iptvcollector.db;

/** Playlist source row. */
public final class Source {
    public long id;
    public String url = "";
    public String kind = "m3u"; // m3u | html | github_repo | builtin | drmplay
    public String name = "";
    public boolean enabled = true;
    public String etag = "";
    public String lastModified = "";
    public long lastFetch;
    public long lastSuccess;
    public String lastError = "";
    public int failCount;
    public int channelCount;
    public int priority = 100;
    public boolean auto;
    public String parentUrl = "";

    public String displayName() {
        if (name != null && !name.trim().isEmpty()) {
            return name.trim();
        }
        return url;
    }
}
