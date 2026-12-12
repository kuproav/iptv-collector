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
 * <pre>category	name	alias1|alias2	priority</pre>
 *
 * <p>Matching uses {@link ChannelNames#identity} on the current channel name,
 * with the tvg-id country/time-shift variant cut off so a mirror keeps its
 * entry. Spelling differences ("History" vs "History (United States)") are
 * bridged by the alias column, not guessed. Pure parsing (no Android) so it is
 * unit-testable.</p>
 */
public final class CuratedCatalogue {

    /** One registry row: shelf, display title and order inside the shelf. */
    public static final class Entry {
        public final String category;
        public final String name;
        public final int priority;

        Entry(String category, String name, int priority) {
            this.category = category;
            this.name = name;
            this.priority = priority;
        }
    }

    private static final String ASSET = "curated.tsv";

    private final Map<String, Entry> byKey = new HashMap<String, Entry>();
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
            Entry entry = new Entry(category, name, priority);
            out.entries.add(entry);
            out.put(name, entry);
            if (parts.length > 2) {
                for (String alias : parts[2].split("\\|")) {
                    if (!alias.trim().isEmpty()) {
                        out.put(alias, entry);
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
     * health check instead of waiting for the general queue.
     */
    private static String buildSignature(List<Entry> entries) {
        int h = 17;
        for (Entry e : entries) {
            h = h * 31 + e.name.hashCode();
            h = h * 31 + e.category.hashCode();
            h = h * 31 + e.priority;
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
            Entry entry = match(ch.name);
            if (entry == null) {
                continue;
            }
            // A foreign feed that happens to share a Russian name ("NTV"
            // from Albania) must not take the federal or Krasnodar slot.
            if (ch.isForeign != 0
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

    private void put(String name, Entry entry) {
        String key = baseKey(name);
        if (!key.isEmpty()) {
            byKey.put(key, entry);
        }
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
