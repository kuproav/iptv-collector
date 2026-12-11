package com.iptvcollector.util;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Russian display names for channels that public playlists publish in Latin.
 *
 * iptv-org writes every Russian channel in Latin script ("Channel One",
 * "NTV", "REN TV"), although the channel itself is Russian and viewers expect
 * its native name. This table maps the normalized Latin name to the Cyrillic
 * one; anything not in the table keeps the source spelling.
 *
 * Lookups use {@link Text#nameKey(String)}, so quality markers and bracket
 * suffixes are ignored: "Channel One (Russia) (1080p)" → "channel one".
 * Pure Java, unit-testable.
 */
public final class RussianNames {

    /** Normalized Latin name → official Russian display name. */
    private static final String[][] MAP = {
            // approved federal twenty
            {"channel one", "Первый канал"},
            {"1 channel", "Первый канал"},
            {"channel 5", "Пятый канал"},
            {"russia 1", "Россия 1"},
            {"rossiya 1", "Россия 1"},
            {"russia", "Россия 1"},
            {"rossiya", "Россия 1"},
            {"match tv", "Матч ТВ"},
            {"match", "Матч ТВ"},
            {"match football", "Матч Футбол"},
            {"match premier", "Матч Премьер"},
            {"ntv", "НТВ"},
            {"pyaty kanal", "Пятый канал"},
            {"pyatyy kanal", "Пятый канал"},
            {"5 kanal", "Пятый канал"},
            {"russia k", "Россия К"},
            {"rossiya k", "Россия К"},
            {"russia 24", "Россия 24"},
            {"rossiya 24", "Россия 24"},
            {"karusel", "Карусель"},
            {"carousel", "Карусель"},
            {"otr", "ОТР"},
            {"tv centr", "ТВ Центр"},
            {"tv center", "ТВ Центр"},
            {"ren tv", "РЕН ТВ"},
            {"sts", "СТС"},
            {"domashny", "Домашний"},
            {"domashniy", "Домашний"},
            {"tv 3", "ТВ-3"},
            {"friday", "Пятница!"},
            {"zvezda", "Звезда"},
            {"mir", "Мир"},
            {"tnt", "ТНТ"},
            {"muz tv", "МУЗ-ТВ"},
            {"muztv", "МУЗ-ТВ"},
            // close relatives and popular Russian channels
            {"mir 24", "Мир 24"},
            {"moscow 24", "Москва 24"},
            {"moskva 24", "Москва 24"},
            {"360", "360°"},
            {"izvestia", "Известия"},
            {"izvestiya", "Известия"},
            {"govorit moskva", "Говорит Москва"},
            {"crimea 24", "Крым 24"},
            {"astrahan 24", "Астрахань 24"},
            {"don 24", "Дон 24"},
            {"sochi24", "Сочи 24"},
            {"sochi 24", "Сочи 24"},
            {"rtr planeta", "РТР Планета"},
            {"tolk", "Толк"},
            {"millet", "Миллет"},
            {"krik tv", "Крик ТВ"},
            {"dozhd", "Дождь"},
            {"dozhd tv", "Дождь"},
            {"balabol", "Балабол"},
            {"pes", "Пёс"},
            {"shef", "Шеф"},
            {"ntv hit", "НТВ Хит"},
            {"ntv series", "НТВ Сериалы"},
            {"ntv sledstviye veli", "НТВ Следствие вели"},
            {"kvn tv", "КВН ТВ"},
            {"zvezda plus", "Звезда Плюс"},
            // channels that public lists publish in Latin while the provider
            // publishes them in Cyrillic; without these the same channel came
            // to the playlist twice under two scripts
            {"subbota", "Суббота!"},
            {"суббота", "Суббота!"},
            {"пятница", "Пятница!"},
            {"prodvizhenie", "Продвижение"},
            {"smotrim 100 klassika", "Смотрим 100% Классика"},
            {"smotrim 100 lyubov", "Смотрим 100% Любовь"},
            {"smotrim 100 muzhskoe", "Смотрим 100% Мужское"},
            {"smotrim 100 fakty", "Смотрим 100% Факты"},
            {"smotrim 100 prazdnik", "Смотрим 100% Праздник"},
            {"smotrim 100 detskoe", "Смотрим 100% Детское"},
            {"smotrim 100 gorkogo", "Смотрим 100% Горького"},
            {"vesti fm", "Вести ФМ"},
            {"kavkaz 24", "Кавказ 24"},
            {"maidan", "Майдан"},
            {"sankt peterburg", "Санкт-Петербург"},
            {"samara gis", "Самара-Гис"},
            {"tavriya", "Таврия"},
            {"tonus", "Тонус"},
            {"volga", "Волга"},
            {"bashkortostan 24", "Башкортостан 24"},
            {"belgorod 24", "Белгород 24"},
            {"volgograd 24", "Волгоград 24"},
            {"yakutiya 24", "Якутия 24"},
            {"arhyz 24", "Архыз 24"},
    };

    private static final Map<String, String> BY_KEY = build();

    /** Every Cyrillic name we can produce, for safe reversal. */
    private static final java.util.Set<String> VALUES = buildValues();

    private RussianNames() {
    }

    private static java.util.Set<String> buildValues() {
        java.util.Set<String> out = new java.util.HashSet<String>();
        for (String[] pair : MAP) {
            out.add(pair[1]);
        }
        return out;
    }

    private static Map<String, String> build() {
        Map<String, String> out = new LinkedHashMap<String, String>(MAP.length * 2);
        for (String[] pair : MAP) {
            out.put(Text.nameKey(pair[0]), pair[1]);
        }
        return out;
    }

    /**
     * @return the Russian display name when the channel is known, otherwise
     *         the original name unchanged (never null).
     */
    public static String apply(String name) {
        if (name == null || name.isEmpty()) {
            return name == null ? "" : name;
        }
        String mapped = BY_KEY.get(Text.nameKey(name));
        return mapped == null ? name : mapped;
    }

    /**
     * Country-aware rename: a tvg-id naming another country keeps the source
     * spelling. Public playlists use the same short names worldwide ("NTV" is
     * also an Albanian, Turkish and Canadian channel), so renaming by name
     * alone would drag foreign channels into the Russian federal block.
     */
    public static String apply(String name, String tvgId) {
        if (Federal.isForeignCountry(tvgId)) {
            return name == null ? "" : name;
        }
        return apply(name);
    }

    /** True when this spelling is one of the Cyrillic names we produce. */
    public static boolean isRussianOutput(String name) {
        return name != null && VALUES.contains(name);
    }

    /**
     * Undoes a rename that should not have happened: when the tvg-id names a
     * foreign country and the current name is one of our Cyrillic output
     * names, the original short Latin name is recovered from the tvg-id.
     */
    public static String restoreForeign(String name, String tvgBase) {
        if (!Federal.isForeignCountry(tvgBase) || !isRussianOutput(name)) {
            return name;
        }
        String base = Text.tvgIdBase(tvgBase);
        int dot = base.lastIndexOf('.');
        String local = dot > 0 ? base.substring(0, dot) : base;
        if (local.isEmpty()) {
            return name;
        }
        if ("channelone".equalsIgnoreCase(local)) {
            // ChannelOne.us is the US edition, never the Russian channel
            return "Первый канал США";
        }
        return local;
    }

    /** True when a Russian display name exists for this spelling. */
    public static boolean has(String name) {
        return name != null && BY_KEY.containsKey(Text.nameKey(name));
    }

    /** Number of known mappings, for tests and diagnostics. */
    public static int size() {
        return BY_KEY.size();
    }
}
