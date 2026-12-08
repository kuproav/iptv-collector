package com.iptvcollector.playlist;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PlaylistBuilderTest {

    private static PlaylistBuilder.Item item(String name, String tvgId, String group,
                                             String url, String language, int rank) {
        PlaylistBuilder.Item i = new PlaylistBuilder.Item();
        i.name = name;
        i.tvgId = tvgId;
        i.group = group;
        i.url = url;
        i.language = language;
        i.categoryRank = rank;
        return i;
    }

    @Test
    public void writesHeaderWithEpgUrl() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("Первый", "one.ru", "Российские федеральные", "http://h/1", "ru", 0));
        String text = PlaylistBuilder.build(items, "http://127.0.0.1:8765/epg.xml");
        assertTrue(text.startsWith("#EXTM3U url-tvg=\"http://127.0.0.1:8765/epg.xml\""));
        assertTrue(text.contains("tvg-id=\"one.ru\""));
        assertTrue(text.contains("group-title=\"Российские федеральные\",Первый"));
        assertTrue(text.endsWith("http://h/1\n"));
    }

    @Test
    public void writesPlainHeaderWithoutEpg() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("Ch", "", "", "http://h/1", "", 5));
        String text = PlaylistBuilder.build(items, "");
        assertTrue(text.startsWith("#EXTM3U\n"));
    }

    @Test
    public void deduplicatesSameUrl() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("A", "a", "G", "http://HOST/x", "", 0));
        items.add(item("B", "b", "G", "http://host/x", "", 0));
        String text = PlaylistBuilder.build(items, "");
        assertEquals(1, occurrences(text, "#EXTINF"));
    }

    @Test
    public void deduplicatesSameNameInsideGroupButKeepsOtherGroups() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("Первый HD", "a", "Федеральные", "http://h/1", "ru", 0));
        items.add(item("Первый", "a2", "Федеральные", "http://h/2", "ru", 0));
        items.add(item("Первый", "a3", "Другие", "http://h/3", "ru", 0));
        String text = PlaylistBuilder.build(items, "");
        assertEquals(2, occurrences(text, "#EXTINF"));
    }

    @Test
    public void skipsInvalidItems() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("", "", "", "http://h/1", "", 0));
        items.add(item("Local", "", "", "file:///tmp/x", "", 0));
        items.add(item("Ok", "", "", "http://h/2", "", 0));
        String text = PlaylistBuilder.build(items, "");
        assertEquals(1, occurrences(text, "#EXTINF"));
        assertTrue(text.contains(",Ok"));
    }

    @Test
    public void escapesQuotesAndNewlinesInAttributes() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        PlaylistBuilder.Item it = item("Name", "id", "Group \"X\"", "http://h/1", "", 0);
        it.tvgName = "Bad\nName";
        items.add(it);
        String text = PlaylistBuilder.build(items, "");
        assertEquals(1, occurrences(text, "#EXTINF"));
        assertTrue(text.contains("group-title=\"Group  X\""));
        assertTrue(text.contains("tvg-name=\"Bad Name\""));
        int lines = text.split("\n").length;
        assertEquals(3, lines);
    }

    @Test
    public void usesFallbackGroup() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("Ch", "", "", "http://h/1", "", 0));
        String text = PlaylistBuilder.build(items, "");
        assertTrue(text.contains("group-title=\"Другие\""));
    }

    @Test
    public void sortsByCategoryThenRussianThenName() {
        List<PlaylistBuilder.Item> items = new ArrayList<PlaylistBuilder.Item>();
        items.add(item("Zed", "", "", "http://h/z", "en", 8));
        items.add(item("Альфа", "", "", "http://h/a", "ru", 8));
        items.add(item("Beta", "", "", "http://h/b", "en", 0));
        List<PlaylistBuilder.Item> sorted = PlaylistBuilder.sort(items);
        assertEquals("Beta", sorted.get(0).name);
        assertEquals("Альфа", sorted.get(1).name);
        assertEquals("Zed", sorted.get(2).name);
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        int at = 0;
        while ((at = haystack.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }
}
