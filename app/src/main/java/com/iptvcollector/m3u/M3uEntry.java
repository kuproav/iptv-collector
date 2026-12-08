package com.iptvcollector.m3u;

import java.util.LinkedHashMap;
import java.util.Map;

/** One parsed playlist entry. Pure data object, no Android dependencies. */
public final class M3uEntry {

    public String name = "";
    public String tvgId = "";
    public String tvgName = "";
    public String logo = "";
    public String group = "";
    public String url = "";
    public int lineNumber;
    public final Map<String, String> extra = new LinkedHashMap<String, String>();

    public M3uEntry() {
    }

    public M3uEntry(String name, String tvgId, String group, String url) {
        this.name = name;
        this.tvgId = tvgId;
        this.group = group;
        this.url = url;
    }

    public String displayName() {
        if (name != null && !name.trim().isEmpty()) {
            return name.trim();
        }
        if (tvgName != null && !tvgName.trim().isEmpty()) {
            return tvgName.trim();
        }
        return "";
    }

    public String get(String key) {
        if (key == null) {
            return "";
        }
        String k = key.toLowerCase(java.util.Locale.ROOT);
        if ("tvg-id".equals(k)) {
            return tvgId;
        }
        if ("tvg-name".equals(k)) {
            return tvgName;
        }
        if ("tvg-logo".equals(k)) {
            return logo;
        }
        if ("group-title".equals(k)) {
            return group;
        }
        String v = extra.get(k);
        return v == null ? "" : v;
    }

    @Override
    public String toString() {
        return name + " [" + tvgId + "] " + url;
    }
}
