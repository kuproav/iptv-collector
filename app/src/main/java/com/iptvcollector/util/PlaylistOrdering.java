package com.iptvcollector.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Stable slot ordering for the playlist. Pure Java, unit-testable.
 *
 * Rules:
 * 1) the approved federal twenty come first, in the approved order;
 * 2) other federal channels (category ru_federal) follow them;
 * 3) the rest are grouped by category rank; inside a group channels follow
 *    the editorial priority from the catalogue, then keep their relative
 *    order and alphabetically for the rest;
 * 4) the final order is renumbered 1..N, so positions never have gaps when
 *    channels appear or disappear.
 */
public final class PlaylistOrdering {

    /** Minimal row description; the caller maps rows back to channels. */
    public static final class Row {
        public long id;
        public String name = "";
        public String category = "";
        /** Slot persisted from the previous generation; 0 = not placed yet. */
        public int slot;
        /** Foreign channel inside a domestic category: ordered after Russians. */
        public boolean foreign;
        /** Stream is a Rutube CDN mirror: promoted right after the federal twenty. */
        public boolean quality;
        /** Order inside the category from the curated catalogue (0 = unranked). */
        public int priority;
        /** Slot after ordering, 1-based. */
        public int newSlot;

        public Row(long id, String name, String category, int slot) {
            this(id, name, category, slot, false, false);
        }

        public Row(long id, String name, String category, int slot, boolean foreign) {
            this(id, name, category, slot, foreign, false);
        }

        public Row(long id, String name, String category, int slot, boolean foreign,
                   boolean quality) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.category = category == null ? "" : category;
            this.slot = slot;
            this.foreign = foreign;
            this.quality = quality;
        }
    }

    private PlaylistOrdering() {
    }

    /** @return the same rows reordered in-place order; newSlot filled 1..N. */
    public static List<Row> order(List<Row> input) {
        List<Row> out = new ArrayList<Row>();
        if (input != null) {
            out.addAll(input);
        }
        Collections.sort(out, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                int fa = Federal.indexOf(a.name);
                int fb = Federal.indexOf(b.name);
                if (fa >= 0 || fb >= 0) {
                    if (fa < 0) {
                        return 1;
                    }
                    if (fb < 0) {
                        return -1;
                    }
                    if (fa != fb) {
                        return fa < fb ? -1 : 1;
                    }
                    return nameCompare(a, b);
                }
                // Channels are grouped into solid editorial shelves: the
                // registry already guarantees a working stream per channel, so
                // promoting Rutube/VK feeds would split "Кино" or "Музыка"
                // into two distant blocks.
                int ra = Categories.rank(a.category);
                int rb = Categories.rank(b.category);
                if (ra != rb) {
                    return ra < rb ? -1 : 1;
                }
                // Russian channels first, foreign ones (sport, nature, travel)
                // at the end of their category
                if (a.foreign != b.foreign) {
                    return a.foreign ? 1 : -1;
                }
                // Editorial order inside the shelf: the registry puts the top
                // brand first instead of sorting channels alphabetically.
                if (a.priority != b.priority) {
                    return a.priority < b.priority ? -1 : 1;
                }
                // keep the previously earned position; unplaced go last
                boolean as = a.slot > 0;
                boolean bs = b.slot > 0;
                if (as != bs) {
                    return as ? -1 : 1;
                }
                if (as && a.slot != b.slot) {
                    return a.slot < b.slot ? -1 : 1;
                }
                return nameCompare(a, b);
            }

            private int nameCompare(Row a, Row b) {
                int c = Text.nameKey(a.name).compareTo(Text.nameKey(b.name));
                if (c != 0) {
                    return c;
                }
                return a.id < b.id ? -1 : (a.id > b.id ? 1 : 0);
            }
        });
        for (int i = 0; i < out.size(); i++) {
            out.get(i).newSlot = i + 1;
        }
        return out;
    }
}
