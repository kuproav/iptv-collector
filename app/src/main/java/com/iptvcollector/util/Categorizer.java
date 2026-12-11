package com.iptvcollector.util;

import java.util.Locale;

/**
 * Maps playlist group-title / channel name to one of the fixed categories.
 * Keyword based, deliberately simple and deterministic. Russian channels get
 * priority; sports are categorized by sport keywords regardless of language.
 */
public final class Categorizer {

    private Categorizer() {
    }

    private static final String[] FEDERAL = {
            "первый канал", "первый hd", "1 канал", "россия 1", "россия-1", "россия 1 hd",
            "нтв", "тв центр", "твц", "пятый канал", "пятый", "россия к", "культура",
            "отр", "общественное телевидение", "звезда", "рен тв", "рен-тв", "стс",
            "тнт", "домашний", "тв-3", "тв3", "пятница", "мир", "360",
            "москва 24", "россия 24", "карусель"
    };

    /** Religious channels are hidden together with foreign ones by default. */
    private static final String[] RELIGION = {
            "царьград", "спас", "радость моя", "три ангела", "тбв", "музсоюз",
            "православн", "мусульман", "religion", "религи", "religi"
    };

    /**
     * Channels removed from the catalogue entirely: their streams are alive
     * (the checker passes) but every player shows a black screen.
     */
    private static final String[] BLACKLIST = {
            "city eden"
    };

    /**
     * Junk feeds the user never wants to see: the DLTV distance-learning
     * package, the Korean EBS educational channels and every channel whose
     * name starts with "Al " / "Al-" (Arab feeds imported by mistake).
     * Matching is by prefix so "EBS" does not catch unrelated names.
     */
    private static final String[] JUNK_PREFIXES = {
            "dltv", "ebs", "al ", "al-"
    };

    /** Travel content; a separate shelf since 0.7.0. */
    private static final String[] TRAVEL = {
            "travel", "путешеств", "tourism", "туризм", "voyage", "круиз", "cruise"
    };

    /**
     * The Smotrim (ВГТРК) FAST package: one brand, one shelf. Checked before
     * the genre keywords so "Смотрим 100% Детское" does not split off into
     * "Детские" and "Смотрим 100% Факты" into documentaries.
     */
    private static final String[] SMOTRIM = {
            "смотрим", "smotrim"
    };

    /**
     * NTV's digital family: «НТВ Сериалы», «НТВ Следствие вели», «НТВ Хит»,
     * «НТВ Право», «НТВ Стиль». Two-word patterns, so the federal «НТВ» itself
     * keeps its federal slot.
     */
    private static final String[] NTV_FAMILY = {
            "нтв сериал", "нтв следствие", "нтв хит", "нтв право", "нтв стиль",
            "ntv serial", "ntv hit", "ntv pravo"
    };

    /**
     * Krasnodar Krai: the only regional block the household watches. Checked
     * before sport/news, so "Прибой ТВ Спорт" and "Сочи 24" land here.
     */
    private static final String[] KUBAN = {
            "краснодар", "кубань", "сочи", "новороссийск", "анапа", "геленджик",
            "армавир", "туапсе", "майкоп", "адыге", "каскад", "прибой"
    };

    private static final String[] REGIONAL = {
            "регион", "regional", "област", "краев", "городск", "республикан",
            "тюмен", "сибирь", "урал", "крым", "татарстан", "башкортостан", "дагестан",
            "чечн", "сочи", "краснодар", "ростов", "самар", "казан", "екатеринбург",
            "новосибирск", "владивосток", "хабаровск", "иркутск", "омск", "пермь",
            "воронеж", "саратов", "тольятти", "нижний новгород", "волгоград"
    };

    private static final String[] NEWS = {
            "новост", "news", "россия 24", "москва 24", "известия", "euronews", "евроньюс", "bbc", "cnn",
            "рбк", "rbc", "reuters", "bloomberg", "телеканал 360 новости", "мир 24",
            "политика", "политик", "c-span", "france 24", "dw", "deutsche welle"
    };

    private static final String[] MOVIES = {
            "кино", "movie", "cinema", "фильм", "сериал", "series", "tv1000", "amedia",
            "premier", "премьер", "star cinema", "индийское кино", "боевик", "комедия кино",
            "detective", "детектив", "thriller", "триллер", "drama", "драма", "film"
    };

    private static final String[] ENTERTAINMENT = {
            "развлек", "entertainment", "comedy", "юмор", "тнт4", "тнт 4", "пятница!",
            "style", "fashion", "travel", "путешеств", "кухн", "food", "cooking", "авто",
            "auto", "shopping", "магазин", "lifestyle", "реалити", "reality", "game show",
            "тв шоу", "ток-шоу", "ток шоу", "ювелир", "охота", "рыбалка", "дача", "дом",
            "ремонт", "игра", "quiz"
    };

    private static final String[] EDU_DOC = {
            "документ", "documentary", "docu", "наука", "science", "history", "истор",
            "природ", "nature", "animal planet", "discovery", "national geographic",
            "nat geo", "просвещ", "образова", "education", "знание", "24 техно", "техно",
            "техника", "космос", "space", "медицин", "health", "здоров", "культур",
            "искусств", "театр", "опера", "лекторий", "универ", "экспедиц", "географ"
    };

    private static final String[] KIDS = {
            "детск", "kids", "children", "child", "мульт", "cartoon", "animation",
            "nickelodeon", "nick", "disney", "boomerang", "gulli", "карусель", "детский мир",
            "малыш", "baby", "toon", "семейн", "family"
    };

    private static final String[] MUSIC = {
            "музык", "music", "муз-тв", "муз тв", "mtv", "vh1", "bridge", "europa plus",
            "европа плюс", "радио", "radio", "hits", "хит", "clip", "клип", "dance",
            "танц", "rock", "рок", "jazz", "джаз", "ретро", "шансон", "лайк", "like fm"
    };

    private static final String[] SPORTS = {
            "спорт", "sport", "футбол", "football", "soccer", "матч", "match", "mma",
            "ufc", "box", "бокс", "hockey", "хоккей", "nba", "nfl", "mlb", "eurosport",
            "setanta", "tennis", "теннис", "basket", "баскет", "volley", "волейбол",
            "olympic", "олимп", "extreme", "экстрим", "гольф", "golf", "биатлон",
            "ski", "лыж", "борьба", "wrestling", "fight", "единоборств", "киберспорт",
            "esport", "starcraft", "dota", "cs:go"
    };

    private static final String[] INTERNATIONAL = {
            "international", "зарубеж", "foreign", "world", "europe", "usa", "uk", "germany",
            "france", "italy", "spain", "turkey", "arab", "asia", "india", "china", "japan",
            "korea", "poland", "ukraine", "belarus", "kazakh"
    };

    /**
     * @param name     channel display name
     * @param group    group-title as found in the playlist
     * @param language language code ("ru" for Russian) or empty when unknown
     */
    public static String categorize(String name, String group, String language) {
        return categorize(name, group, language, "");
    }

    /**
     * @param tvgId  tvg-id as found in the playlist; iptv-org encodes the
     *               channel country as a domain suffix (".ru", ".uk"…)
     */
    public static String categorize(String name, String group, String language, String tvgId) {
        String n = Text.lower(name);
        String g = Text.lower(group);
        String both = n + " | " + g;
        boolean cyr = Text.hasCyrillic(name) || Text.hasCyrillic(group);
        boolean foreignCountry = isForeignCountry(tvgId);
        boolean ru = !foreignCountry
                && ("ru".equals(language) || cyr || isMarkedRussian(name, tvgId));

        // religion first: DRM Play has a dedicated "Религия" group and these
        // channels must not leak into entertainment or news
        if (Text.containsAny(both, RELIGION)) {
            return Categories.RELIGION;
        }
        boolean foreign = isForeign(name, group, language, tvgId);
        if (Text.containsAny(both, SMOTRIM)) {
            return Categories.SMOTRIM;
        }
        if (Text.containsAny(both, NTV_FAMILY)) {
            return Categories.NTV;
        }
        if (!foreign && Text.containsAny(both, KUBAN)) {
            return Categories.RU_KUBAN;
        }
        // Latin-named channels are foreign even when the source playlist is
        // the "Russian language" feed (BBC, CNN, Al Jazeera…), unless the
        // playlist marks them as Russian: iptv-org does that via a ".ru"
        // tvg-id domain, names like "NTV (Russia)", or the federal aliases.
        if (foreign) {
            // Foreign sport, nature and travel channels are still useful and
            // join their own category (placed after the Russian ones).
            if (Text.containsAny(both, SPORTS)) {
                return Categories.SPORTS;
            }
            if (Text.containsAny(both, TRAVEL)) {
                return Categories.TRAVEL;
            }
            if (Text.containsAny(both, EDU_DOC)) {
                return Categories.EDU_DOC;
            }
            return Categories.INTERNATIONAL;
        }
        if (Text.containsAny(both, SPORTS)) {
            return Categories.SPORTS;
        }
        if (Text.containsAny(both, KIDS)) {
            return Categories.KIDS;
        }
        if (Text.containsAny(both, MUSIC)) {
            return Categories.MUSIC;
        }
        if (Text.containsAny(both, MOVIES)) {
            return Categories.MOVIES;
        }
        if (Text.containsAny(both, EDU_DOC)) {
            return Categories.EDU_DOC;
        }
        if (Text.containsAny(both, NEWS)) {
            return Categories.RU_NEWS;
        }
        if (ru) {
            if (Federal.indexOf(name, tvgId) >= 0 || matchesFederal(g)) {
                return Categories.RU_FEDERAL;
            }
            if (Text.containsAny(both, REGIONAL)) {
                return Categories.RU_REGIONAL;
            }
            if (Text.containsAny(both, INTERNATIONAL)) {
                return Categories.INTERNATIONAL;
            }
            if (Text.containsAny(g, "general", "общее", "основн", "разное", "разн")) {
                return Categories.ENTERTAINMENT;
            }
            return Categories.ENTERTAINMENT;
        }
        if (Text.containsAny(both, ENTERTAINMENT)) {
            return Categories.ENTERTAINMENT;
        }
        if (Text.containsAny(both, INTERNATIONAL)) {
            return Categories.INTERNATIONAL;
        }
        return Categories.INTERNATIONAL;
    }

    /** True when the playlist metadata explicitly marks the channel Russian. */
    public static boolean isMarkedRussian(String name, String tvgId) {
        String base = Text.lower(Text.tvgIdBase(tvgId));
        if (base.endsWith(".ru")) {
            return true;
        }
        return Text.containsAny(name, "russia", "russkiy", "rossiya");
    }

    /**
     * True when the channel is not Russian by any signal: no Cyrillic, no
     * Russian marker in the metadata and not one of the federal aliases.
     * Used both for categorization and for the "foreign" playlist ordering.
     */
    public static boolean isForeign(String name, String group, String language, String tvgId) {
        // a tvg-id country suffix is stronger evidence than the spelling: a
        // channel named "НТВ" with tvg-id NTV.al is not Russian television
        if (isForeignCountry(tvgId)) {
            return true;
        }
        boolean cyr = Text.hasCyrillic(name) || Text.hasCyrillic(group);
        return !cyr && !isMarkedRussian(name, tvgId) && Federal.indexOf(name) < 0;
    }

    /** True when the tvg-id names a country other than Russia. */
    public static boolean isForeignCountry(String tvgId) {
        return Federal.isForeignCountry(tvgId);
    }

    /** Channels removed from the catalogue entirely (dead picture for all players). */
    public static boolean isBlacklisted(String name, String group) {
        String both = Text.lower(name) + " | " + Text.lower(group);
        if (Text.containsAny(both, BLACKLIST)) {
            return true;
        }
        String n = Text.lower(name).trim();
        for (String prefix : JUNK_PREFIXES) {
            if (!n.startsWith(prefix)) {
                continue;
            }
            // "DLTV"/"EBS" are words: EBSCO TV must survive.
            int at = prefix.length();
            if (("dltv".equals(prefix) || "ebs".equals(prefix))
                    && n.length() > at && Character.isLetter(n.charAt(at))) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static boolean matchesFederal(String value) {
        String v = " " + value.replace('-', ' ') + " ";
        for (String f : FEDERAL) {
            String needle = " " + f + " ";
            if (v.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /** Rough language guess from name and playlist metadata. */
    public static String detectLanguage(String name, String group, String sourceUrl) {
        if (Text.hasCyrillic(name) || Text.hasCyrillic(group)) {
            return "ru";
        }
        String url = sourceUrl == null ? "" : sourceUrl.toLowerCase(Locale.ROOT);
        if (url.contains("/languages/rus") || url.contains("/countries/ru")
                || url.contains("russia") || url.contains("russian")) {
            return "ru";
        }
        if (Text.containsAny(group, "russian", "россия", "русск")) {
            return "ru";
        }
        if (Text.containsAny(group, "ukrain", "украин")) {
            return "uk";
        }
        if (Text.containsAny(group, "english", "usa", "uk", "american")) {
            return "en";
        }
        return "";
    }
}
