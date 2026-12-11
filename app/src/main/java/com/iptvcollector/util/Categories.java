package com.iptvcollector.util;

import java.util.ArrayList;
import java.util.List;

/** Canonical channel categories, Russian display titles and stable ordering. */
public final class Categories {

    public static final String RU_FEDERAL = "ru_federal";
    public static final String RU_REGIONAL = "ru_regional";
    public static final String RU_NEWS = "ru_news";
    public static final String MOVIES = "movies";
    public static final String ENTERTAINMENT = "entertainment";
    public static final String EDU_DOC = "edu_doc";
    public static final String KIDS = "kids";
    public static final String MUSIC = "music";
    public static final String SPORTS = "sports";
    public static final String TRAVEL = "travel";
    public static final String RU_KUBAN = "ru_kuban";
    public static final String INTERNATIONAL = "international";
    public static final String OTHER = "other";
    public static final String RELIGION = "religion";

    public static final class Def {
        public final String key;
        public final String title;
        public final int rank;

        Def(String key, String title, int rank) {
            this.key = key;
            this.title = title;
            this.rank = rank;
        }
    }

    private static final List<Def> ALL = new ArrayList<Def>();

    static {
        // Playlist order requested by the household: the federal twenty first,
        // then the quality block (handled by PlaylistOrdering), then films,
        // music, kids and sport, and only at the very end the local channels —
        // even when a local stream is a good one.
        ALL.add(new Def(RU_FEDERAL, "Российские федеральные", 0));
        ALL.add(new Def(MOVIES, "Кино и сериалы", 1));
        ALL.add(new Def(MUSIC, "Музыка", 2));
        ALL.add(new Def(KIDS, "Детские", 3));
        ALL.add(new Def(SPORTS, "Спорт", 4));
        ALL.add(new Def(RU_NEWS, "Российские новости", 5));
        ALL.add(new Def(ENTERTAINMENT, "Развлечения", 6));
        ALL.add(new Def(EDU_DOC, "Познавательное и документальное", 7));
        ALL.add(new Def(TRAVEL, "Путешествия", 8));
        ALL.add(new Def(INTERNATIONAL, "Зарубежные", 9));
        ALL.add(new Def(OTHER, "Другие", 10));
        ALL.add(new Def(RELIGION, "Религия", 11));
        ALL.add(new Def(RU_REGIONAL, "Российские региональные", 12));
        ALL.add(new Def(RU_KUBAN, "Краснодар и край", 13));
    }

    private Categories() {
    }

    public static List<Def> all() {
        return ALL;
    }

    public static String title(String key) {
        for (Def d : ALL) {
            if (d.key.equals(key)) {
                return d.title;
            }
        }
        return "Другие";
    }

    public static int rank(String key) {
        for (Def d : ALL) {
            if (d.key.equals(key)) {
                return d.rank;
            }
        }
        return 99;
    }

    public static boolean isKnown(String key) {
        for (Def d : ALL) {
            if (d.key.equals(key)) {
                return true;
            }
        }
        return false;
    }
}
