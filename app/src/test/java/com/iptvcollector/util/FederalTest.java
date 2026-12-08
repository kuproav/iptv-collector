package com.iptvcollector.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The approved federal twenty must be recognized in all common spellings. */
public class FederalTest {

    @Test
    public void recognisesAllTwentyInCanonicalForm() {
        String[] names = {
                "Первый канал", "Россия 1", "Матч ТВ", "НТВ", "Пятый канал",
                "Россия К", "Россия 24", "Карусель", "ОТР", "ТВ Центр",
                "РЕН ТВ", "СТС", "Домашний", "ТВ-3", "Пятница!",
                "Звезда", "Мир", "ТНТ", "2x2", "МУЗ-ТВ",
        };
        for (int i = 0; i < names.length; i++) {
            assertEquals("slot " + (i + 1) + " for " + names[i], i, Federal.indexOf(names[i]));
        }
        assertEquals(20, Federal.size());
    }

    @Test
    public void recognisesCommonVariants() {
        assertEquals(0, Federal.indexOf("Первый канал HD"));
        assertEquals(0, Federal.indexOf("ПЕРВЫЙ КАНАЛ"));
        assertEquals(0, Federal.indexOf("Первый"));
        assertEquals(1, Federal.indexOf("Россия"));
        assertEquals(1, Federal.indexOf("Россия 1 HD"));
        assertEquals(2, Federal.indexOf("МАТЧ!"));
        assertEquals(2, Federal.indexOf("Матч"));
        assertEquals(3, Federal.indexOf("НТВ HD"));
        assertEquals(8, Federal.indexOf("ОТР HD"));
        assertEquals(10, Federal.indexOf("Рен ТВ"));
        assertEquals(13, Federal.indexOf("ТВ3"));
        assertEquals(13, Federal.indexOf("ТВ-3"));
        assertEquals(13, Federal.indexOf("TV-3"));
        // baltic TV3 is a different channel
        assertEquals(-1, Federal.indexOf("TV3"));
        assertEquals(-1, Federal.indexOf("TV3 (Lithuania)"));
        assertEquals(14, Federal.indexOf("Пятница"));
        assertEquals(18, Federal.indexOf("2х2")); // Cyrillic х
        assertEquals(19, Federal.indexOf("МУЗ ТВ"));
        assertEquals(19, Federal.indexOf("Муз-ТВ"));
    }

    @Test
    public void doesNotMatchSimilarButDifferentChannels() {
        assertEquals(-1, Federal.indexOf("МИР 24"));
        assertEquals(-1, Federal.indexOf("Матч! Боец"));
        assertEquals(-1, Federal.indexOf("Матч Премьер"));
        assertEquals(-1, Federal.indexOf("ТНТ4"));
        assertEquals(-1, Federal.indexOf("СТС Love"));
        assertEquals(-1, Federal.indexOf("Россия РТР"));
        assertEquals(-1, Federal.indexOf(""));
        assertEquals(-1, Federal.indexOf(null));
    }

    @Test
    public void isFederalAgreesWithIndexOf() {
        assertTrue(Federal.isFederal("НТВ"));
        assertFalse(Federal.isFederal("Eurosport"));
    }

    @Test
    public void foreignCountryTvgIdDisqualifiesNamesakes() {
        // "NTV" is also broadcast in Albania, Turkey, Bangladesh and Canada
        assertTrue(Federal.isForeignCountry("NTV.al"));
        assertTrue(Federal.isForeignCountry("NTV.tr@SD"));
        assertTrue(Federal.isForeignCountry("TNT.us"));
        assertEquals(-1, Federal.indexOf("НТВ", "NTV.al"));
        assertEquals(-1, Federal.indexOf("ТНТ", "TNT.us"));
        assertEquals(-1, Federal.indexOf("Первый канал", "ChannelOne.us"));
        // country-free and Russian ids keep the federal slot
        assertEquals(3, Federal.indexOf("НТВ", "NTV.ru"));
        assertEquals(3, Federal.indexOf("НТВ", "NTV.ru@HD"));
        assertEquals(3, Federal.indexOf("НТВ", "NTV"));
        assertFalse(Federal.isForeignCountry("NTV.ru"));
        assertFalse(Federal.isForeignCountry("NTV"));
    }

    @Test
    public void tvgIdKeepsTimeshiftFeedsFederal() {
        // iptv-org publishes the same channel as several feeds under one
        // tvg-id base; the timeshift names do not match any alias, and the
        // last imported variant used to hide «Мир» and «Карусель».
        assertEquals(16, Federal.indexOf("Mir (720p)", "Mir.ru@SD"));
        assertEquals(16, Federal.indexOf("Mir +2 (540p)", "Mir.ru@Plus2"));
        assertEquals(16, Federal.indexOf("Mir Kazakhstan (576p)", "Mir.ru@Kazakhstan"));
        assertEquals(7, Federal.indexOf("Carousel (1080p)", "Carousel.ru@SD"));
        assertEquals(7, Federal.indexOf("Carousel +4 (720p)", "Carousel.ru@Plus4"));
        assertEquals(16, Federal.slotByTvgId("Mir.ru"));
        assertEquals(16, Federal.slotByTvgId("mir.ru@HD"));
        assertEquals(-1, Federal.slotByTvgId("Mir24.ru"));
        assertEquals(-1, Federal.slotByTvgId(""));
        // a foreign namesake still loses even with a federal-ish name
        assertEquals(-1, Federal.indexOf("НТВ", "NTV.al"));
    }
}
