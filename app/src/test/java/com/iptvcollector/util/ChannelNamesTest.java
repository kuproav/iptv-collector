package com.iptvcollector.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Merging and display rules for channel names across playlists. */
public class ChannelNamesTest {

    @Test
    public void sameChannelInTwoSpellingsHasOneIdentity() {
        assertEquals(ChannelNames.identity("Дон 24", "Don24.ru@SD"),
                ChannelNames.identity("ДОН 24 HD", "don-24"));
        assertEquals(ChannelNames.identity("Смотрим 100% Классика", ""),
                ChannelNames.identity("Smotrim 100% Klassika (1080p)", "Smotrim100Klassika.ru@SD"));
        assertEquals(ChannelNames.identity("Subbota! (1080p)", "Subbota.ru@SD"),
                ChannelNames.identity("Суббота HD", ""));
        assertEquals(ChannelNames.identity("Матч ТВ", ""),
                ChannelNames.identity("Match TV", "MatchTV.ru@HD"));
        assertEquals(ChannelNames.identity("Санкт-Петербург", "sankt-peterburg"),
                ChannelNames.identity("Sankt-Peterburg (576p)", "SanktPeterburg.ru"));
    }

    @Test
    public void federalChannelsMergeAcrossSpellings() {
        assertEquals(ChannelNames.identity("Россия К", ""),
                ChannelNames.identity("Россия Культура HD", ""));
        assertEquals(ChannelNames.identity("Матч ТВ", ""),
                ChannelNames.identity("Match TV", "MatchTV.ru@HD"));
        assertEquals("fed:0", ChannelNames.identity("Первый канал", "ChannelOne.ru@HD"));
        assertEquals("fed:15", ChannelNames.identity("Звезда HD", ""));
    }

    @Test
    public void shiftNamesAreRecognised() {
        assertTrue(ChannelNames.isShiftName("Россия 1 (+1)"));
        assertTrue(ChannelNames.isShiftName("Пятый канал (+4)"));
        assertTrue(ChannelNames.isShiftName("Россия 1 +1"));
        assertFalse(ChannelNames.isShiftName("Звезда Плюс"));
        assertFalse(ChannelNames.isShiftName("Europa Plus TV"));
    }

    @Test
    public void timeShiftFeedsStaySeparate() {
        assertNotEquals(ChannelNames.identity("Россия К", ""),
                ChannelNames.identity("Россия К (+2)", ""));
        assertNotEquals(ChannelNames.identity("Россия 1", ""),
                ChannelNames.identity("Россия 1 +1", ""));
        assertNotEquals(ChannelNames.identity("Пятый канал", ""),
                ChannelNames.identity("Пятый канал (+4)", ""));
    }

    @Test
    public void semanticParenthesesAndCountriesKeepChannelsApart() {
        assertNotEquals(ChannelNames.identity("Север", "Sever.ru@SD"),
                ChannelNames.identity("Север (Нарьян-Мар)", "sever"));
        assertNotEquals(ChannelNames.identity("Discovery Channel (Italy)", "DiscoveryChannel.it@HD"),
                ChannelNames.identity("Discovery Channel (Hungary)", "DiscoveryChannel.hu@SD"));
        assertNotEquals(ChannelNames.identity("NTV", "NTV.al"),
                ChannelNames.identity("НТВ", "NTV.ru"));
    }

    @Test
    public void displayDropsQualityAndAvailabilityTags() {
        assertEquals("Звезда", ChannelNames.display("Звезда HD", ""));
        assertEquals("ТНТ4", ChannelNames.display("ТНТ4 HD", ""));
        assertEquals("RT Arabic", ChannelNames.display("RT Arabic (1080p) [Geo-blocked]", ""));
        assertEquals("Shanson TV", ChannelNames.display("Shanson TV SD (576p)", ""));
        assertEquals("VIVA Russia", ChannelNames.display("VIVA Russia HD", ""));
        assertEquals("Home 4K", ChannelNames.display("Home 4K", ""));
        assertEquals("Суббота!", ChannelNames.display("Subbota! (1080p)", ""));
        assertEquals("Смотрим 100% Классика", ChannelNames.display("Smotrim 100% Klassika (1080p)", ""));
    }

    @Test
    public void betterNameWinsForTheViewer() {
        assertTrue(ChannelNames.score("Дон 24", "") > ChannelNames.score("ДОН 24 HD", ""));
        assertTrue(ChannelNames.score("Россия К", "") > ChannelNames.score("Россия Культура HD", ""));
        // A known Latin spelling is translated for display, so both copies of
        // the Smotrim channel show the same Russian name.
        assertEquals(ChannelNames.display("Смотрим 100% Классика", ""),
                ChannelNames.display("Smotrim 100% Klassika (1080p)", ""));
    }

    @Test
    public void regionalAndNewsCategoriesBeatEntertainment() {
        assertEquals(Categories.RU_REGIONAL,
                ChannelNames.preferredCategory(Categories.RU_REGIONAL, Categories.ENTERTAINMENT));
        assertEquals(Categories.RU_NEWS,
                ChannelNames.preferredCategory(Categories.ENTERTAINMENT, Categories.RU_NEWS));
        assertEquals(Categories.EDU_DOC,
                ChannelNames.preferredCategory(Categories.MOVIES, Categories.EDU_DOC));
    }

    @Test
    public void federalSpellingIsRecognised() {
        assertTrue(Federal.isPrimaryAlias("Россия К"));
        assertFalse(Federal.isPrimaryAlias("Россия Культура HD"));
        assertTrue(Federal.isPrimaryAlias("Первый канал"));
    }
}
