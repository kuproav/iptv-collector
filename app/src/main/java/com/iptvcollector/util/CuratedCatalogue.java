package com.iptvcollector.util;

import android.content.Context;

import com.iptvcollector.core.Logx;
import com.iptvcollector.db.Channel;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Editorial channel catalogue: the only channels that reach the playlist.
 *
 * <p>Public lists bring thousands of feeds, most of them foreign, dead or
 * duplicated. Filtering them by keywords cannot produce a watchable package,
 * so the household's lineup is a plain text registry shipped in the APK:
 * one line per channel with its shelf, the canonical title, optional aliases
 * and the order inside the shelf. A channel from any source is shown only
 * when its identity is in the registry; everything else stays in the database
 * (history, candidates) but never reaches the player.</p>
 *
 * <p>Line format, tab separated, {@code #} starts a comment:</p>
 * <pre>category	name	alias1|alias2	priority	tvg-id1|tvg-id2</pre>
 *
 * <p>The last column is optional. Matching tries the channel title first
 * (with the {@link ChannelNames#identity} normalization and the alias column),
 * then the {@code tvg-id} base: iptv-org publishes "Channel One (Russia)" and
 * "STS (576p)" where the registry says "Первый канал" and "СТС", and the id
 * ("ChannelOne.ru", "STS.ru") survives every spelling of the title. Pure
 * parsing (no Android) so it is unit-testable.</p>
 */
public final class CuratedCatalogue {

    /** One registry row: shelf, display title and order inside the shelf. */
    public static final class Entry {
        public final String category;
        public final String name;
        public final int priority;
        /** Normalized keys (title, aliases, tvg-ids) for the fingerprint. */
        private final List<String> keys;

        Entry(String category, String name, int priority, List<String> keys) {
            this.category = category;
            this.name = name;
            this.priority = priority;
            this.keys = keys;
        }
    }

    private static final String ASSET = "curated.tsv";

    private final Map<String, Entry> byKey = new HashMap<String, Entry>();
    private final Map<String, Entry> byTvg = new HashMap<String, Entry>();
    private final List<Entry> entries = new ArrayList<Entry>();
    private int malformed;
    private String signature = "";

    private CuratedCatalogue() {
    }

    /** Loads the bundled registry; an empty result means "no filtering". */
    public static CuratedCatalogue load(Context context) {
        CuratedCatalogue out = new CuratedCatalogue();
        InputStream in = null;
        BufferedReader reader = null;
        try {
            in = context.getAssets().open(ASSET);
            reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            List<String> lines = new ArrayList<String>();
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
            out = parse(lines);
        } catch (Throwable t) {
            Logx.w("curated", "Каталог недоступен: " + t.getClass().getSimpleName());
        } finally {
            close(reader);
            close(in);
        }
        return out;
    }

    /** Parses registry lines; public for unit tests. */
    public static CuratedCatalogue parse(List<String> lines) {
        CuratedCatalogue out = new CuratedCatalogue();
        if (lines == null) {
            return out;
        }
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 2) {
                out.malformed++;
                continue;
            }
            String category = parts[0].trim();
            String name = parts[1].trim();
            if (name.isEmpty() || !Categories.isKnown(category)) {
                out.malformed++;
                continue;
            }
            int priority = 0;
            if (parts.length > 3) {
                try {
                    priority = Integer.parseInt(parts[3].trim());
                } catch (NumberFormatException ignored) {
                    priority = 0;
                }
            }
            List<String> keys = new ArrayList<String>(4);
            Entry entry = new Entry(category, name, priority, keys);
            out.entries.add(entry);
            out.put(name, entry, keys);
            if (parts.length > 2) {
                for (String alias : parts[2].split("\\|")) {
                    if (!alias.trim().isEmpty()) {
                        out.put(alias, entry, keys);
                    }
                }
            }
            if (parts.length > 4) {
                for (String id : parts[4].split("\\|")) {
                    String key = tvgKey(id);
                    if (!key.isEmpty()) {
                        out.byTvg.put(key, entry);
                        keys.add("tvg:" + key);
                    }
                }
            }
        }
        out.signature = buildSignature(out.entries);
        return out;
    }

    /**
     * Stable fingerprint of the registry. The collector stores it and, when it
     * changes after an APK update, re-queues the catalogue channels for a
     * health check instead of waiting for the general queue. Aliases and
     * tvg-ids are part of it: a release that only teaches the registry a new
     * spelling must still re-check the channels it can now recognize.
     */
    private static String buildSignature(List<Entry> entries) {
        int h = 17;
        for (Entry e : entries) {
            h = h * 31 + e.name.hashCode();
            h = h * 31 + e.category.hashCode();
            h = h * 31 + e.priority;
            for (String key : e.keys) {
                h = h * 31 + key.hashCode();
            }
        }
        return entries.size() + ":" + Integer.toHexString(h);
    }

    /** @return fingerprint of the parsed registry (stable across runs). */
    public String signature() {
        return signature;
    }

    public boolean active() {
        return !entries.isEmpty();
    }

    /** Registry rows in file order. */
    public List<Entry> entries() {
        return new ArrayList<Entry>(entries);
    }

    public int size() {
        return entries.size();
    }

    public int malformed() {
        return malformed;
    }

    /** @return the registry row for a channel title, or null when it is not curated. */
    public Entry match(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return byKey.get(baseKey(name));
    }

    /**
     * Title first, then the tvg-id base. "STS (576p)" with tvg-id "STS.ru@SD"
     * reaches the "СТС" row even when the title normalization alone would not.
     */
    public Entry match(String name, String tvgIdBase) {
        Entry entry = match(name);
        if (entry != null) {
            return entry;
        }
        String key = tvgKey(tvgIdBase);
        return key.isEmpty() ? null : byTvg.get(key);
    }

    /**
     * Keeps only curated channels and applies the registry's shelf, title and
     * order. Rows that are not in the registry are dropped from the playlist
     * but stay in the database; the check queue and the guide keep working.
     */
    public List<Channel> apply(List<Channel> rows) {
        List<Channel> out = new ArrayList<Channel>(rows == null ? 0 : rows.size());
        if (rows == null) {
            return out;
        }
        for (Channel ch : rows) {
            Entry entry = match(ch.name, ch.tvgIdBase);
            if (entry == null) {
                continue;
            }
            // A foreign feed that happens to share a Russian name ("NTV" from
            // Albania, "Channel One" from the USA) must not take the federal or
            // Krasnodar slot. The name alone cannot tell them apart, so the
            // tvg-id country is checked as well as the stored flag.
            boolean foreign = ch.isForeign != 0 || Federal.isForeignCountry(ch.tvgIdBase);
            if (foreign
                    && (Categories.RU_FEDERAL.equals(entry.category)
                    || Categories.RU_KUBAN.equals(entry.category))) {
                continue;
            }
            ch.category = entry.category;
            ch.name = entry.name;
            ch.priority = entry.priority;
            out.add(ch);
        }
        return out;
    }

    private void put(String name, Entry entry, List<String> keys) {
        String key = baseKey(name);
        if (!key.isEmpty() && !byKey.containsKey(key)) {
            byKey.put(key, entry);
            keys.add(key);
        }
    }

    /**
     * Normalized tvg-id base: "STS.ru@SD" → "sts.ru", "2x2.ru" → "2x2.ru".
     * Empty for ids that cannot identify a channel.
     */
    static String tvgKey(String tvgId) {
        String base = Text.lower(Text.tvgIdBase(Text.trim(tvgId)));
        if (base.isEmpty() || !Text.isUsableTvgId(base)) {
            return "";
        }
        return base;
    }

    /**
     * Identity without the feed variant: matches "History (United States)"
     * with "History" while keeping "Россия 1" and "Россия 1 +2" apart.
     */
    static String baseKey(String name) {
        String key = ChannelNames.identity(Text.trim(name), "");
        int bar = key.indexOf('|');
        return bar < 0 ? key : key.substring(0, bar);
    }

    private static void close(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }
}
