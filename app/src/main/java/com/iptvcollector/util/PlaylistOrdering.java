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
 * 3) the rest are grouped by category rank; inside a group channels that
 *    already have a slot keep their relative order, unplaced (slot 0)
 *    channels are appended after them alphabetically;
 * 4) a quality stream (Rutube/VK/NTV CDN) is promoted ahead of the other
 *    channels after the federal twenty, except for local channels, which stay
 *    at the very end of the list whatever their stream quality is;
 * 5) the final order is renumbered 1..N, so positions never have gaps when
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
                // Quality mirrors (Rutube/VK/NTV) are the streams that actually
                // hold 720p+ and survive the health check, so outside the
                // federal block they take the earliest free slots. Local
                // channels are excluded: they always go last.
                boolean af = Categories.RU_FEDERAL.equals(a.category);
                boolean bf = Categories.RU_FEDERAL.equals(b.category);
                boolean ar = Categories.RU_REGIONAL.equals(a.category);
                boolean br = Categories.RU_REGIONAL.equals(b.category);
                if (!af && !bf && !ar && !br && a.quality != b.quality) {
                    return a.quality ? -1 : 1;
                }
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
