package com.iptvcollector.core;

import static org.junit.Assert.assertEquals;

import com.iptvcollector.db.Channel;
import com.iptvcollector.playlist.PlaylistBuilder;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Rules that decide which entries of the finished playlist survive: the same
 * URL twice, the same (group, name) twice, and the same federal slot twice.
 */
public class PlaylistGeneratorDedupeTest {

    private static PlaylistBuilder.Item item(String name, String group, String url) {
        PlaylistBuilder.Item it = new PlaylistBuilder.Item();
        it.name = name;
        it.group = group;
        it.url = url;
        return it;
    }

    @Test
    public void oneEntryPerFederalSlot() {
        // The real case: «Россия К» from the built-in list (1080p) and «Россия
        // Культура HD» from DRM Play (1080p, faster) occupy slot 5.
        PlaylistBuilder.Item sd = item("Россия К", "Федеральные", "http://a.example/k.m3u8");
        sd.federalSlot = 5;
        sd.height = 576;
        PlaylistBuilder.Item hd = item("Россия Культура HD", "Федеральные", "http://b.example/k.m3u8");
        hd.federalSlot = 5;
        hd.height = 1080;

        List<PlaylistBuilder.Item> in = new ArrayList<PlaylistBuilder.Item>();
        in.add(sd);
        in.add(hd);

        List<PlaylistBuilder.Item> out = PlaylistGenerator.uniqueItems(in);
        assertEquals(1, out.size());
        assertEquals("Россия Культура HD", out.get(0).name);
    }

    @Test
    public void differentFederalSlotsBothStay() {
        PlaylistBuilder.Item one = item("Первый канал", "Федеральные", "http://a.example/1.m3u8");
        one.federalSlot = 0;
        PlaylistBuilder.Item two = item("Россия 1", "Федеральные", "http://b.example/2.m3u8");
        two.federalSlot = 1;

        List<PlaylistBuilder.Item> in = new ArrayList<PlaylistBuilder.Item>();
        in.add(one);
        in.add(two);

        assertEquals(2, PlaylistGenerator.uniqueItems(in).size());
    }

    @Test
    public void timeshiftFeedFoldsIntoTheSameEntry() {
        // Bracketed suffixes are dropped by Text.nameKey, so «Пятый канал (+4)»
        // and «Пятый канал» are already the same entry before the federal rule
        // can see them: one channel, one line.
        PlaylistBuilder.Item live = item("Пятый канал", "Федеральные", "http://a.example/5.m3u8");
        live.federalSlot = 4;
        PlaylistBuilder.Item shift = item("Пятый канал (+4)", "Федеральные", "http://b.example/5.m3u8");

        List<PlaylistBuilder.Item> in = new ArrayList<PlaylistBuilder.Item>();
        in.add(live);
        in.add(shift);

        assertEquals(1, PlaylistGenerator.uniqueItems(in).size());
    }

    @Test
    public void distinctNamesWithoutAFederalSlotBothStay() {
        PlaylistBuilder.Item a = item("Кинопоказ", "Кино", "http://a.example/1.m3u8");
        PlaylistBuilder.Item b = item("Кинопремьера", "Кино", "http://b.example/2.m3u8");

        List<PlaylistBuilder.Item> in = new ArrayList<PlaylistBuilder.Item>();
        in.add(a);
        in.add(b);

        assertEquals(2, PlaylistGenerator.uniqueItems(in).size());
    }

    @Test
    public void duplicateUrlAndNameAreDropped() {
        List<PlaylistBuilder.Item> in = new ArrayList<PlaylistBuilder.Item>();
        in.add(item("Мир", "Федеральные", "http://a.example/mir.m3u8"));
        in.add(item("Мир", "Федеральные", "http://a.example/mir.m3u8"));
        in.add(item("Мир", "Федеральные", "http://b.example/mir.m3u8"));
        assertEquals(1, PlaylistGenerator.uniqueItems(in).size());
    }

    @Test
    public void mergesTheSameChannelFromTwoSources() {
        Channel publicCopy = channel(1, "Дон 24", "Don24.ru", "ru_news",
                "http://a.example/don.m3u8", 720, 200);
        Channel provider = channel(2, "ДОН 24 HD", "don-24", "ru_regional",
                "http://b.example/don.m3u8", 1080, 300);

        List<Channel> out = PlaylistGenerator.mergeDuplicates(
                Arrays.asList(publicCopy, provider));

        assertEquals(1, out.size());
        assertEquals("http://b.example/don.m3u8", out.get(0).streamUrl);
        assertEquals("ru_regional", out.get(0).category);
        assertEquals("Дон 24", out.get(0).name);
    }

    @Test
    public void latinAndCyrillicCopiesMergeWithTheBetterStreamAndName() {
        Channel latin = channel(1, "Smotrim 100% Klassika (1080p)", "Smotrim100Klassika.ru",
                "movies", "http://a.example/k.m3u8", 1080, 100);
        Channel cyrillic = channel(2, "Смотрим 100% Классика", "",
                "movies", "http://b.example/k.m3u8", 720, 100);

        List<Channel> out = PlaylistGenerator.mergeDuplicates(
                Arrays.asList(latin, cyrillic));

        assertEquals(1, out.size());
        assertEquals("http://a.example/k.m3u8", out.get(0).streamUrl);
        assertEquals("Смотрим 100% Классика", out.get(0).name);
        assertEquals("Smotrim100Klassika.ru", out.get(0).tvgIdBase);
    }

    @Test
    public void timeShiftAndSemanticParenthesesAreNotMerged() {
        Channel live = channel(1, "Россия К", "RussiaK.ru", "ru_federal",
                "http://a.example/live.m3u8", 1080, 100);
        Channel shift = channel(2, "Россия К (+2)", "", "ru_federal",
                "http://b.example/shift.m3u8", 1080, 100);
        Channel sever = channel(3, "Север", "Sever.ru", "entertainment",
                "http://a.example/sever.m3u8", 720, 100);
        Channel naryan = channel(4, "Север (Нарьян-Мар)", "sever", "ru_regional",
                "http://b.example/naryan.m3u8", 720, 100);

        List<Channel> out = PlaylistGenerator.mergeDuplicates(
                Arrays.asList(live, shift, sever, naryan));

        assertEquals(4, out.size());
    }

    private static Channel channel(long id, String name, String tvgId, String category,
                                   String url, int height, long latency) {
        Channel ch = new Channel();
        ch.id = id;
        ch.name = name;
        ch.tvgId = tvgId;
        ch.tvgIdBase = tvgId;
        ch.category = category;
        ch.streamUrl = url;
        ch.streamHeight = height;
        ch.streamLatency = latency;
        ch.status = 1;
        return ch;
    }
}
