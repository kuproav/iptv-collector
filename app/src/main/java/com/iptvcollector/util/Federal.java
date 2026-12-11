package com.iptvcollector.util;

import java.util.ArrayList;
import java.util.List;

/**
 * The approved anchor list of 20 Russian federal channels, in the exact order
 * they must occupy the first 20 playlist slots. Pure Java, unit-testable.
 *
 * Names from public playlists vary wildly ("Матч ТВ", "МАТЧ!", "Первый канал HD",
 * "ТВ-3", "ТВ3"), so matching compares Text.nameKey() of the channel name
 * against a per-slot alias set: brackets and quality markers are already
 * stripped by nameKey, and punctuation becomes spaces.
 */
public final class Federal {

    private static final String[][] SLOTS = {
            // 1 Первый канал
            {"первый канал", "первый", "1 канал", "канал один", "channel one",
                    "первый канал орт", "орт", "ORT"},
            // 2 Россия 1
            {"россия 1", "россия", "russia 1"},
            // 3 Матч ТВ
            {"матч тв", "матч", "match tv", "матч", "match"},
            // 4 НТВ
            {"нтв", "ntv"},
            // 5 Пятый канал
            {"пятый канал", "пятый"},
            // 6 Россия К (Культура)
            {"россия к", "культура", "россия культура", "russia k"},
            // 7 Россия 24
            {"россия 24", "russia 24"},
            // 8 Карусель
            {"карусель", "karusel"},
            // 9 ОТР
            {"отр", "otr", "общественное телевидение россии", "общественное телевидение"},
            // 10 ТВ Центр
            {"тв центр", "твц", "tv center", "tv centr"},
            // 11 РЕН ТВ
            {"рен тв", "рен", "rentv", "ren tv"},
            // 12 СТС
            {"стс", "sts"},
            // 13 Домашний
            {"домашний", "domashny"},
            // 14 ТВ-3 (latin "TV3" is a Baltic channel — not aliased)
            {"тв 3", "тв3", "tv 3"},
            // 15 Пятница!
            {"пятница", "friday"},
            // 16 Звезда
            {"звезда", "zvezda"},
            // 17 Мир
            {"мир", "mir"},
            // 18 ТНТ
            {"тнт", "tnt"},
            // 19 2x2
            {"2x2", "2х2"},
            // 20 МУЗ-ТВ
            {"муз тв", "музтв", "muz tv", "muztv"},
    };

    /** Country hints that disqualify a name from the federal twenty. */
    private static final String[] FOREIGN_HINTS = {
            "lithuania", "latvia", "estonia", "ukraine", "poland", "georgia",
            "armenia", "azerbaijan", "moldova", "bulgaria", "romania", "serbia",
            "croatia", "slovenia", "hungary", "czech", "slovakia", "turkey",
            "t\u00fcrkiye", "kazakhstan", "uzbekistan"
    };

    /**
     * iptv-org encodes the channel itself in the tvg-id and the feed variant
     * in an "@" suffix: "Mir.ru@SD", "Mir.ru@HD", "Mir.ru@Plus2",
     * "Mir.ru@Kazakhstan", "Carousel.ru@Plus4". tvgIdBase() drops the suffix,
     * and ChannelDao dedups by that base, so all variants share one row and
     * the last imported one used to decide the category. The names of the
     * timeshift feeds ("Mir +2", "Carousel +4") do not match the federal
     * aliases, which silently moved «Мир» to "international" and hid it from
     * the playlist and the health queue. The id therefore wins over the name.
     */
    private static final String[][] TVG_IDS = {
            {"channelone.ru", "1tv.ru", "ort.ru"},              // Первый канал
            {"russia1.ru", "russia.ru", "vgtrk.ru"},            // Россия 1
            {"matchtv.ru", "match.ru"},                         // Матч ТВ
            {"ntv.ru"},                                         // НТВ
            {"5kanal.ru", "fifthchannel.ru", "5tv.ru"},         // Пятый канал
            {"russiak.ru", "kultura.ru", "culture.ru"},         // Россия К
            {"russia24.ru"},                                    // Россия 24
            {"carousel.ru", "karusel.ru"},                      // Карусель
            {"otr.ru"},                                         // ОТР
            {"tvcenter.ru", "tvc.ru"},                          // ТВ Центр
            {"rentv.ru"},                                       // РЕН ТВ
            {"sts.ru"},                                         // СТС
            {"domashniy.ru"},                                   // Домашний
            {"tv3.ru"},                                         // ТВ-3
            {"friday.ru"},                                      // Пятница!
            {"zvezda.ru", "tvzvezda.ru"},                       // Звезда
            {"mir.ru", "mirtv.ru"},                             // Мир
            {"tnt.ru"},                                         // ТНТ
            {"2x2.ru"},                                         // 2x2
            {"muztv.ru"},                                       // МУЗ-ТВ
    };

    /** Normalized aliases, built once. */
    private static final List<List<String>> ALIASES = buildAliases();

    private Federal() {
    }

    private static List<List<String>> buildAliases() {
        List<List<String>> out = new ArrayList<List<String>>(SLOTS.length);
        for (String[] slot : SLOTS) {
            List<String> keys = new ArrayList<String>(slot.length);
            for (String s : slot) {
                keys.add(Text.nameKey(s));
            }
            out.add(keys);
        }
        return out;
    }

    /** @return the approved slot index 0..19 for this channel name, or -1. */
    public static int indexOf(String channelName) {
        String key = Text.nameKey(channelName);
        if (key.isEmpty()) {
            return -1;
        }
        String raw = Text.lower(channelName);
        for (String hint : FOREIGN_HINTS) {
            if (raw.contains(hint)) {
                return -1;
            }
        }
        for (int i = 0; i < ALIASES.size(); i++) {
            for (String alias : ALIASES.get(i)) {
                if (alias.equals(key)) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * Country-aware lookup: a tvg-id that names another country disqualifies
     * the channel. Public playlists reuse short names ("NTV" is broadcast in
     * Albania, Turkey and Canada too), so the name alone is not enough.
     */
    public static int indexOf(String channelName, String tvgId) {
        if (isForeignCountry(tvgId)) {
            return -1;
        }
        int byId = slotByTvgId(tvgId);
        if (byId >= 0) {
            return byId;
        }
        return indexOf(channelName);
    }

    /**
     * Slot by the tvg-id's base ("Mir.ru@Kazakhstan" → "mir.ru"), or -1.
     * The id survives name mangling of timeshift feeds ("Mir +2",
     * "Carousel +4"), so it is the reliable half of the pair.
     */
    public static int slotByTvgId(String tvgId) {
        String base = Text.lower(Text.tvgIdBase(tvgId));
        if (base.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < TVG_IDS.length; i++) {
            for (String id : TVG_IDS[i]) {
                if (id.equals(base)) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** True when the tvg-id carries a two-letter country suffix other than .ru. */
    public static boolean isForeignCountry(String tvgId) {
        String cc = Text.tvgCountry(tvgId);
        return !cc.isEmpty() && !"ru".equals(cc);
    }

    /** True when the channel belongs to the approved federal twenty. */
    public static boolean isFederal(String channelName) {
        return indexOf(channelName) >= 0;
    }

    /**
     * True when the name is the first (canonical) alias of its federal slot:
     * "Россия К" yes, "Россия Культура" no. Used to prefer the approved
     * spelling when two copies of a federal channel are merged.
     */
    public static boolean isPrimaryAlias(String channelName) {
        int slot = indexOf(channelName);
        return slot >= 0 && ALIASES.get(slot).get(0).equals(Text.nameKey(channelName));
    }

    /** Number of anchor channels (20). */
    public static int size() {
        return SLOTS.length;
    }
}
