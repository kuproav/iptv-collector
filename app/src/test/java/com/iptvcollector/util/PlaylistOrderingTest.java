package com.iptvcollector.util;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Slot ordering rules: federal twenty first, then category groups, no gaps. */
public class PlaylistOrderingTest {

    private static PlaylistOrdering.Row row(long id, String name, String category, int slot) {
        return new PlaylistOrdering.Row(id, name, category, slot);
    }

    @Test
    public void federalTwentyComeFirstInApprovedOrder() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "ТНТ", Categories.ENTERTAINMENT, 0));
        input.add(row(2, "НТВ", Categories.ENTERTAINMENT, 0));
        input.add(row(3, "Первый канал", Categories.ENTERTAINMENT, 0));
        input.add(row(4, "Discovery", Categories.EDU_DOC, 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Первый канал", out.get(0).name);
        assertEquals("НТВ", out.get(1).name);
        assertEquals("ТНТ", out.get(2).name);
        assertEquals("Discovery", out.get(3).name);
        assertEquals(1, out.get(0).newSlot);
        assertEquals(4, out.get(3).newSlot);
    }

    @Test
    public void federalOrderIsApprovedEvenWhenSlotsSayOtherwise() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Матч ТВ", "ru_federal", 5));
        input.add(row(2, "Первый канал", "ru_federal", 9));
        input.add(row(3, "НТВ", "ru_federal", 1));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Первый канал", out.get(0).name);
        assertEquals("Матч ТВ", out.get(1).name);
        assertEquals("НТВ", out.get(2).name);
    }

    @Test
    public void extraFederalFollowTheTwenty() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Карусель", "ru_federal", 0));
        input.add(row(2, "Че", "ru_federal", 0));
        input.add(row(3, "Первый канал", "ru_federal", 0));
        input.add(row(4, "Ю", "ru_federal", 3));
        input.add(row(5, "НТВ", "ru_federal", 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Первый канал", out.get(0).name); // approved order
        assertEquals("НТВ", out.get(1).name);
        assertEquals("Карусель", out.get(2).name);
        assertEquals("Ю", out.get(3).name);           // extra federal, slotted
        assertEquals("Че", out.get(4).name);          // new extra federal appended
    }

    @Test
    public void categoryRankGroupsTheRest() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Спорт 1", "sports", 0));
        input.add(row(2, "Новости", "ru_news", 0));
        input.add(row(3, "Кино", "movies", 0));
        input.add(row(4, "Музыка", "music", 0));
        input.add(row(5, "Хобби", "other", 0));
        input.add(row(6, "Мульт", "kids", 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Кино", out.get(0).name);
        assertEquals("Музыка", out.get(1).name);
        assertEquals("Мульт", out.get(2).name);
        assertEquals("Спорт 1", out.get(3).name);
        assertEquals("Новости", out.get(4).name);
        assertEquals("Хобби", out.get(5).name);
    }

    @Test
    public void qualityStreamsDoNotBreakTheShelves() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(new PlaylistOrdering.Row(1, "Астрахань 24", "ru_regional", 0, false, true));
        input.add(row(2, "Кино", "movies", 0));
        input.add(row(3, "Спорт", "sports", 0));
        input.add(new PlaylistOrdering.Row(4, "Москва 24", "ru_news", 0, false, true));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Кино", out.get(0).name);        // shelves stay solid
        assertEquals("Спорт", out.get(1).name);
        assertEquals("Москва 24", out.get(2).name);
        assertEquals("Астрахань 24", out.get(3).name); // local is last anyway
    }

    @Test
    public void slottedChannelsKeepRelativeOrderAndNewOnesAppend() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        // "Мульт" was placed in the previous generation; "Мульт 2" is new
        input.add(row(1, "Мульт 2", "kids", 0));
        input.add(row(2, "Детский", "kids", 12));
        input.add(row(3, "Мульт", "kids", 5));
        input.add(row(4, "Первый канал", "ru_federal", 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Первый канал", out.get(0).name);
        assertEquals("Мульт", out.get(1).name);     // keeps its old relative place
        assertEquals("Детский", out.get(2).name);
        assertEquals("Мульт 2", out.get(3).name);   // new channel appended
    }

    @Test
    public void slotsAreRenumberedWithoutGaps() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "НТВ", "ru_federal", 40));
        input.add(row(2, "Кино", "movies", 100));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals(1, out.get(0).newSlot);
        assertEquals(2, out.get(1).newSlot);
        for (int i = 0; i < out.size(); i++) {
            assertEquals(i + 1, out.get(i).newSlot);
        }
    }

    @Test
    public void hiddenCategoriesRankLast() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Царьград", Categories.RELIGION, 0));
        input.add(row(2, "News World", Categories.INTERNATIONAL, 0));
        input.add(row(3, "НТВ", "ru_federal", 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("НТВ", out.get(0).name);
        assertEquals("News World", out.get(1).name);
        assertEquals("Царьград", out.get(2).name);
    }

    @Test
    public void foreignChannelsSitAtTheEndOfTheirCategory() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        // foreign sport, even with an older earned slot, must follow Russian sport
        input.add(new PlaylistOrdering.Row(1, "Eurosport 1", Categories.SPORTS, 3, true));
        input.add(new PlaylistOrdering.Row(2, "Спорт 1", Categories.SPORTS, 9, false));
        List<PlaylistOrdering.Row> sports = PlaylistOrdering.order(input);
        assertEquals("Спорт 1", sports.get(0).name);
        assertEquals("Eurosport 1", sports.get(1).name);

        // same rule inside the docu category
        input = new ArrayList<PlaylistOrdering.Row>();
        input.add(new PlaylistOrdering.Row(3, "Discovery", Categories.EDU_DOC, 2, true));
        input.add(new PlaylistOrdering.Row(4, "Наука", Categories.EDU_DOC, 8, false));
        List<PlaylistOrdering.Row> docs = PlaylistOrdering.order(input);
        assertEquals("Наука", docs.get(0).name);
        assertEquals("Discovery", docs.get(1).name);
    }

    @Test
    public void rutubeMirrorsStayInsideTheirShelf() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Новости", "ru_news", 5));
        input.add(new PlaylistOrdering.Row(2, "Кино", "movies", 6, false, true));
        input.add(row(3, "Спорт", "sports", 7));
        input.add(row(4, "Первый канал", "ru_federal", 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Первый канал", out.get(0).name);
        assertEquals("Кино", out.get(1).name);      // its own shelf, not lifted
        assertEquals("Спорт", out.get(2).name);
        assertEquals("Новости", out.get(3).name);
    }

    @Test
    public void cataloguePriorityOrdersInsideTheShelf() {
        PlaylistOrdering.Row second = row(1, "Второй", Categories.MUSIC, 0);
        second.priority = 2;
        PlaylistOrdering.Row first = row(2, "Первый", Categories.MUSIC, 0);
        first.priority = 1;
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(second);
        input.add(row(3, "Новости", Categories.RU_NEWS, 0));
        input.add(first);
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Первый", out.get(0).name);
        assertEquals("Второй", out.get(1).name);
        assertEquals("Новости", out.get(2).name);
    }

    @Test
    public void krasnodarKraiEndsTheList() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Краснодар", Categories.RU_KUBAN, 0));
        input.add(row(2, "Новости", Categories.RU_NEWS, 0));
        input.add(row(3, "Кино", Categories.MOVIES, 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Кино", out.get(0).name);
        assertEquals("Новости", out.get(1).name);
        assertEquals("Краснодар", out.get(2).name);
    }

    @Test
    public void requestedShelfOrder() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Новости", Categories.RU_NEWS, 0));
        input.add(row(2, "Путешествия", Categories.TRAVEL, 0));
        input.add(row(3, "Наука", Categories.EDU_DOC, 0));
        input.add(row(4, "Спорт", Categories.SPORTS, 0));
        input.add(row(5, "Детское", Categories.KIDS, 0));
        input.add(row(6, "Музыка", Categories.MUSIC, 0));
        input.add(row(7, "Развлечения", Categories.ENTERTAINMENT, 0));
        input.add(row(8, "Смотрим", Categories.SMOTRIM, 0));
        input.add(row(9, "Кино", Categories.MOVIES, 0));
        input.add(row(10, "НТВ Хит", Categories.NTV, 0));
        input.add(row(11, "Краснодар", Categories.RU_KUBAN, 0));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        String[] expected = {"Кино", "Смотрим", "НТВ Хит", "Развлечения", "Музыка",
                "Детское", "Спорт", "Наука", "Путешествия", "Новости", "Краснодар"};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], out.get(i).name);
        }
    }

    @Test
    public void federalChannelsKeepTheirOrderEvenWithoutRutube() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Че", "ru_federal", 0));
        input.add(row(2, "Ю", "ru_federal", 3));
        input.add(new PlaylistOrdering.Row(3, "Кино", "movies", 0, false, true));
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(input);
        assertEquals("Ю", out.get(0).name);          // federal block stays first
        assertEquals("Че", out.get(1).name);
        assertEquals("Кино", out.get(2).name);
    }

    @Test
    public void emptyInputIsSafe() {
        List<PlaylistOrdering.Row> out = PlaylistOrdering.order(new ArrayList<PlaylistOrdering.Row>());
        assertTrue(out.isEmpty());
        out = PlaylistOrdering.order(null);
        assertTrue(out.isEmpty());
    }

    @Test
    public void stableAcrossRuns() {
        List<PlaylistOrdering.Row> input = new ArrayList<PlaylistOrdering.Row>();
        input.add(row(1, "Карусель", "ru_federal", 0));
        input.add(row(2, "Кино ТВ", "movies", 7));
        input.add(row(3, "Первый канал", "ru_federal", 0));
        List<PlaylistOrdering.Row> a = PlaylistOrdering.order(input);
        List<PlaylistOrdering.Row> b = PlaylistOrdering.order(PlaylistOrdering.order(input));
        for (int i = 0; i < a.size(); i++) {
            assertEquals(a.get(i).name, b.get(i).name);
            assertEquals(a.get(i).newSlot, b.get(i).newSlot);
        }
    }
}
