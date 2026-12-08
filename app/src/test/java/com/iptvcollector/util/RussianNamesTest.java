package com.iptvcollector.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RussianNamesTest {

    @Test
    public void knownChannelsGetCyrillicNames() {
        assertEquals("Первый канал", RussianNames.apply("Channel One (Russia) (1080p)"));
        assertEquals("НТВ", RussianNames.apply("NTV (Russia) (576p)"));
        assertEquals("РЕН ТВ", RussianNames.apply("REN TV (576p)"));
        assertEquals("Звезда", RussianNames.apply("Zvezda (1080p)"));
        assertEquals("Матч ТВ", RussianNames.apply("Match TV"));
        assertEquals("ТВ Центр", RussianNames.apply("TV Centr"));
        assertEquals("Пятый канал", RussianNames.apply("5 Kanal"));
        assertEquals("Мир", RussianNames.apply("Mir"));
    }

    @Test
    public void qualityMarkersAndBracketsAreIgnored() {
        assertEquals(RussianNames.apply("TNT"), RussianNames.apply("TNT (Russia) (1080p)"));
        assertEquals("ТНТ", RussianNames.apply("TNT (Russia) (1080p)"));
        assertEquals("Карусель", RussianNames.apply("Karusel (576p)"));
    }


    @Test
    public void federalNamesPublishedInLatinAreMapped() {
        assertEquals("\u041f\u044f\u0442\u044b\u0439 \u043a\u0430\u043d\u0430\u043b",
                RussianNames.apply("Channel 5 (Russia) (576p)"));
        assertEquals("\u041a\u0430\u0440\u0443\u0441\u0435\u043b\u044c",
                RussianNames.apply("Carousel (1080p)"));
        assertEquals("\u0420\u043e\u0441\u0441\u0438\u044f 24",
                RussianNames.apply("Russia-24 HD (1080p)"));
        assertEquals("Channel 5 International",
                RussianNames.apply("Channel 5 International"));
    }

    @Test
    public void unknownAndCyrillicNamesAreUnchanged() {
        assertEquals("Some Foreign Channel", RussianNames.apply("Some Foreign Channel"));
        assertEquals("Первый канал", RussianNames.apply("Первый канал"));
        assertEquals("", RussianNames.apply(""));
        assertEquals("", RussianNames.apply(null));
    }

    @Test
    public void hasReportsKnownMappings() {
        assertTrue(RussianNames.has("Channel One"));
        assertFalse(RussianNames.has("Some Foreign Channel"));
        assertFalse(RussianNames.has(null));
        assertTrue(RussianNames.size() > 20);
    }

    @Test
    public void foreignNamesakesAreNotRenamed() {
        // "NTV" is a common short name: only the Russian one is НТВ
        assertEquals("NTV", RussianNames.apply("NTV", "NTV.al"));
        assertEquals("TNT", RussianNames.apply("TNT", "TNT.us"));
        assertEquals("НТВ", RussianNames.apply("NTV", "NTV.ru"));
        assertEquals("НТВ", RussianNames.apply("NTV", "NTV.ru@HD"));
        assertEquals("НТВ", RussianNames.apply("NTV", ""));
        // and the first pass is reversed for channels already renamed
        assertEquals("NTV", RussianNames.restoreForeign("НТВ", "NTV.tr"));
        assertEquals("TNT", RussianNames.restoreForeign("ТНТ", "TNT.us"));
        assertEquals("Первый канал США",
                RussianNames.restoreForeign("Первый канал", "ChannelOne.us"));
        assertEquals("НТВ", RussianNames.restoreForeign("НТВ", "NTV.ru"));
    }

    @Test
    public void renamedLatinNamesMatchFederalAliases() {
        // categorization runs after the rename, so these must be federal
        assertTrue(Federal.isFederal(RussianNames.apply("Domashniy (Russia) (1080p)")));
        assertTrue(Federal.isFederal(RussianNames.apply("5 Kanal")));
        assertTrue(Federal.isFederal(RussianNames.apply("Zvezda (1080p)")));
        assertTrue(Federal.isFederal(RussianNames.apply("Muz TV")));
    }
}
