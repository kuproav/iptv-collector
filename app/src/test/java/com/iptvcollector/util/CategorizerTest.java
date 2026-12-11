package com.iptvcollector.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CategorizerTest {

    @Test
    public void recognisesFederalChannels() {
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("Первый канал", "", "ru"));
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("НТВ", "Общие", "ru"));
    }

    @Test
    public void latinRussianMarkedChannelsStayRussian() {
        // iptv-org encodes the country in the tvg-id domain suffix
        assertEquals(Categories.SPORTS,
                Categorizer.categorize("Match Football", "Sports", "ru", "MatchTV.ru"));
        assertEquals(Categories.ENTERTAINMENT,
                Categorizer.categorize("Zagadochnye Istoryi", "", "", "ZagadochnyeIstoryi.ru"));
        assertEquals(Categories.MOVIES,
                Categorizer.categorize("Kinomania", "Movies", "ru", "Kinomania.ru"));
        // and in the channel name
        assertEquals(Categories.ENTERTAINMENT,
                Categorizer.categorize("Dozhd TV (Russia)", "", "ru"));
    }

    @Test
    public void newsBeatsFederal() {
        assertEquals(Categories.RU_NEWS,
                Categorizer.categorize("Россия 24", "", "ru"));
        // latin-named foreign news goes to international, not to russian news
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("Euronews", "News", ""));
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("BBC News Africa", "News", "ru"));
    }

    @Test
    public void sportsAnyLanguage() {
        assertEquals(Categories.SPORTS,
                Categorizer.categorize("Матч ТВ", "", "ru"));
        // foreign sports channels join the sport category (ordered last)
        assertEquals(Categories.SPORTS,
                Categorizer.categorize("Eurosport 1", "", "en"));
        assertTrue(Categorizer.isForeign("Eurosport 1", "", "en", ""));
    }

    @Test
    public void kidsAndMusic() {
        assertEquals(Categories.KIDS, Categorizer.categorize("Карусель", "", "ru"));
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("Cartoon Network", "", "en"));
        assertEquals(Categories.MUSIC, Categorizer.categorize("Муз-ТВ", "", "ru"));
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("MTV Hits", "", "en"));
    }

    @Test
    public void foreignCountryTvgIdBeatsCyrillicName() {
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("НТВ", "", "ru", "NTV.al"));
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("NTV", "News", "ru", "NTV.tr"));
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("ТНТ", "", "ru", "TNT.us"));
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("НТВ", "", "ru", "NTV.ru"));
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("НТВ", "", "ru", "NTV.ru@HD"));
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("НТВ", "", "ru", ""));
        assertTrue(Categorizer.isForeign("NTV", "News", "ru", "NTV.al"));
        assertFalse(Categorizer.isForeign("НТВ", "", "ru", "NTV.ru"));
    }

    @Test
    public void moviesAndDocumentaries() {
        assertEquals(Categories.MOVIES, Categorizer.categorize("Кино ТВ", "", "ru"));
        // foreign nature / science channels join the docu category
        assertEquals(Categories.EDU_DOC,
                Categorizer.categorize("Discovery Channel", "", ""));
        assertEquals(Categories.EDU_DOC,
                Categorizer.categorize("Animal Planet", "", "en"));
        // foreign travel channels get their own shelf since 0.7.0
        assertEquals(Categories.TRAVEL,
                Categorizer.categorize("Travel Channel", "", "en"));
    }

    @Test
    public void blacklistedChannelsAreDropped() {
        assertTrue(Categorizer.isBlacklisted("City Eden", ""));
        assertTrue(Categorizer.isBlacklisted("CITY EDEN HD", "Documentary"));
        assertFalse(Categorizer.isBlacklisted("Eden TV", ""));
        assertFalse(Categorizer.isBlacklisted("Первый канал", ""));
    }

    @Test
    public void junkEducationalAndArabChannelsAreDropped() {
        assertTrue(Categorizer.isBlacklisted("DLTV 10 (1080p)", ""));
        assertTrue(Categorizer.isBlacklisted("dltv 1", ""));
        assertTrue(Categorizer.isBlacklisted("EBS 1TV (400p)", ""));
        assertTrue(Categorizer.isBlacklisted("EBS Plus 2", ""));
        assertTrue(Categorizer.isBlacklisted("Al Arabiya Programs", ""));
        assertTrue(Categorizer.isBlacklisted("Al-Hiwar TV", ""));
        // prefixes only: these are legitimate channels
        assertFalse(Categorizer.isBlacklisted("EBSCO TV", "")); // no exact EBS word
        assertFalse(Categorizer.isBlacklisted("Первый канал", ""));
        assertFalse(Categorizer.isBlacklisted("СТС", ""));
    }

    @Test
    public void latinRussianFederalNamesAreStillRecognized() {
        // the categorizer consults the Federal anchor list, so Latin spellings
        // are recognized even before ChannelDao.upsert promotes them
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("Ren TV", "", "ru"));
        assertTrue(Federal.isFederal("Ren TV"));
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("Первый канал", "", "ru"));
    }

    @Test
    public void regionalOnlyForRussian() {
        assertEquals(Categories.RU_REGIONAL,
                Categorizer.categorize("Тюменское время", "", "ru"));
        assertEquals(Categories.INTERNATIONAL,
                Categorizer.categorize("Regional TV", "", ""));
    }

    @Test
    public void smotrimChannelsFormOneShelf() {
        assertEquals(Categories.SMOTRIM,
                Categorizer.categorize("Смотрим 100% Классика", "Кино", "ru"));
        assertEquals(Categories.SMOTRIM,
                Categorizer.categorize("Смотрим 100% Детское", "Детские", "ru"));
        assertEquals(Categories.SMOTRIM,
                Categorizer.categorize("Смотрим 100% Факты", "Документальные", "ru"));
    }

    @Test
    public void ntvFamilyFormsOneShelfButFederalNtvStaysFederal() {
        assertEquals(Categories.NTV,
                Categorizer.categorize("НТВ Сериалы", "Кино", "ru"));
        assertEquals(Categories.NTV,
                Categorizer.categorize("НТВ Следствие вели", "Развлечения", "ru"));
        assertEquals(Categories.NTV,
                Categorizer.categorize("НТВ Хит", "Музыка", "ru"));
        assertEquals(Categories.RU_FEDERAL,
                Categorizer.categorize("НТВ", "Общие", "ru"));
    }

    @Test
    public void krasnodarKraiIsItsOwnBlock() {
        assertEquals(Categories.RU_KUBAN,
                Categorizer.categorize("Кубань 24", "", "ru"));
        assertEquals(Categories.RU_KUBAN,
                Categorizer.categorize("Краснодар HD", "", "ru"));
        assertEquals(Categories.RU_KUBAN,
                Categorizer.categorize("Прибой ТВ Спорт", "", "ru"));
        assertEquals(Categories.RU_KUBAN,
                Categorizer.categorize("Сочи 24", "", "ru"));
        assertEquals(Categories.RU_KUBAN,
                Categorizer.categorize("Каскад ТВ", "", "ru"));
    }

    @Test
    public void fallsBackToEntertainmentForRussian() {
        assertEquals(Categories.ENTERTAINMENT, Categorizer.categorize("Любимое ТВ", "", "ru"));
    }

    @Test
    public void detectsLanguageFromCyrillicAndSource() {
        assertEquals("ru", Categorizer.detectLanguage("Первый", "", ""));
        assertEquals("ru", Categorizer.detectLanguage("Channel", "",
                "https://iptv-org.github.io/iptv/languages/rus.m3u"));
        assertEquals("ru", Categorizer.detectLanguage("Channel", "Русские", ""));
        assertEquals("", Categorizer.detectLanguage("Channel", "General", "http://x/y.m3u"));
    }

    @Test
    public void religiousChannelsGetTheirOwnCategory() {
        assertEquals(Categories.RELIGION, Categorizer.categorize("Царьград", "", "ru"));
        assertEquals(Categories.RELIGION, Categorizer.categorize("СПАС", "Общие", "ru"));
        assertEquals(Categories.RELIGION, Categorizer.categorize("Радость моя", "", "ru"));
        assertEquals(Categories.RELIGION, Categorizer.categorize("Союз", "Религия", "ru"));
        assertEquals(Categories.RELIGION, Categorizer.categorize("Some Channel", "Religious", "en"));
    }

    @Test
    public void newsChannelWithSimilarNameIsNotReligious() {
        // "Союзный" is a news channel; the broad "союз" keyword must not fire
        assertEquals(Categories.RU_NEWS,
                Categorizer.categorize("Союзный", "Новости", "ru"));
    }

    @Test
    public void categoryTitlesAndRanksAreStable() {
        assertEquals("Российские федеральные", Categories.title(Categories.RU_FEDERAL));
        assertEquals(0, Categories.rank(Categories.RU_FEDERAL));
        // requested order: films, music, kids, sport, then everything else,
        // local channels at the very end
        assertEquals(1, Categories.rank(Categories.MOVIES));
        assertEquals(2, Categories.rank(Categories.SMOTRIM));
        assertEquals(3, Categories.rank(Categories.NTV));
        assertEquals(4, Categories.rank(Categories.ENTERTAINMENT));
        assertEquals(5, Categories.rank(Categories.MUSIC));
        assertEquals(6, Categories.rank(Categories.KIDS));
        assertEquals(7, Categories.rank(Categories.SPORTS));
        assertEquals(9, Categories.rank(Categories.TRAVEL));
        assertEquals(10, Categories.rank(Categories.RU_NEWS));
        assertEquals(13, Categories.rank(Categories.RELIGION));
        assertEquals(14, Categories.rank(Categories.RU_REGIONAL));
        assertEquals(15, Categories.rank(Categories.RU_KUBAN));
        assertEquals("Смотрим", Categories.title(Categories.SMOTRIM));
        assertEquals("НТВ", Categories.title(Categories.NTV));
        assertEquals("Путешествия", Categories.title(Categories.TRAVEL));
        assertEquals("Краснодар и край", Categories.title(Categories.RU_KUBAN));
        assertEquals("Религия", Categories.title(Categories.RELIGION));
        assertEquals(99, Categories.rank("unknown"));
        assertTrue(Categories.isKnown(Categories.KIDS));
        assertFalse(Categories.isKnown("nope"));
        assertEquals("Другие", Categories.title(null));
    }
}
