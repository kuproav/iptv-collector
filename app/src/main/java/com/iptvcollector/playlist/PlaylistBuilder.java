package com.iptvcollector.playlist;

import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Builds the consolidated M3U document. Pure Java, unit-testable. */
public final class PlaylistBuilder {

    public static final class Item {
        public String name = "";
        public String tvgId = "";
        public String tvgName = "";
        public String logo = "";
        public String group = "";
        public String url = "";
        public String language = "";
        public int categoryRank;
        public int sortIndex;
        /** Vertical resolution, used only to prefer the better duplicate. */
        public int height;
        /** Measured response time, 0 when unknown; breaks equal-height ties. */
        public long latencyMs;
        /** Failure streak of the stream; breaks remaining ties. */
        public int failStreak;
        /** When the stream last answered; the freshest one wins the last tie. */
        public long lastOk;
        /**
         * Federal slot 0..19 when the entry is one of the twenty federal
         * channels, else -1. The playlist keeps exactly one entry per slot:
         * the same channel imported from two sources under different names
         * ("Россия К" from the built-in list, "Россия Культура HD" from DRM
         * Play) otherwise filled two positions of the federal block.
         */
        public int federalSlot = -1;

        public Item() {
        }
    }

    private PlaylistBuilder() {
    }

    /**
     * @param epgUrl optional local XMLTV URL advertised through url-tvg
     * @return complete M3U text, never null
     */
    public static String build(List<Item> items, String epgUrl) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        if (!Text.isBlank(epgUrl)) {
            String epg = Text.attr(epgUrl);
            sb.append("#EXTM3U url-tvg=\"").append(epg).append("\" x-tvg-url=\"")
                    .append(epg).append("\"\n");
        } else {
            sb.append("#EXTM3U\n");
        }
        Set<String> seenUrls = new HashSet<String>();
        Set<String> seenNames = new HashSet<String>();
        if (items != null) {
            for (Item it : items) {
                if (it == null || Text.isBlank(it.name) || !Urls.isHttp(it.url)) {
                    continue;
                }
                String urlKey = Urls.key(it.url);
                if (!seenUrls.add(urlKey)) {
                    continue;
                }
                String name = Text.attr(it.name);
                if (name.isEmpty()) {
                    continue;
                }
                String group = Text.attr(it.group);
                if (group.isEmpty()) {
                    group = "Другие";
                }
                // Keep one entry per channel name inside a group: protects the
                // player from duplicate labels without hiding genuinely different URLs.
                if (!seenNames.add(group + "|" + Text.nameKey(name))) {
                    continue;
                }
                sb.append("#EXTINF:-1");
                String tvgId = Text.attr(it.tvgId);
                String tvgName = Text.attr(Text.isBlank(it.tvgName) ? name : it.tvgName);
                String logo = Text.attr(it.logo);
                if (!tvgId.isEmpty()) {
                    sb.append(" tvg-id=\"").append(tvgId).append('"');
                }
                sb.append(" tvg-name=\"").append(tvgName).append('"');
                if (!logo.isEmpty()) {
                    sb.append(" tvg-logo=\"").append(logo).append('"');
                }
                sb.append(" group-title=\"").append(group).append("\",")
                        .append(name).append('\n');
                // HTTP(S) only; never emit local files or custom schemes.
                sb.append(it.url.trim()).append('\n');
            }
        }
        return sb.toString();
    }

    /** Stable ordering: category rank, Russian first, then name. */
    public static List<Item> sort(List<Item> items) {
        List<Item> copy = new ArrayList<Item>(items.size());
        for (Item it : items) {
            if (it != null) {
                copy.add(it);
            }
        }
        java.util.Collections.sort(copy, new java.util.Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                if (a.categoryRank != b.categoryRank) {
                    return a.categoryRank < b.categoryRank ? -1 : 1;
                }
                boolean ar = "ru".equals(a.language);
                boolean br = "ru".equals(b.language);
                if (ar != br) {
                    return ar ? -1 : 1;
                }
                int c = Text.nameKey(a.name).compareTo(Text.nameKey(b.name));
                if (c != 0) {
                    return c;
                }
                return a.url.compareTo(b.url);
            }
        });
        return copy;
    }
}
