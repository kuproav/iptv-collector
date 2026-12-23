package com.iptvcollector.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class HiddenChannelsTest {

    private static final List<String> KIDS = Arrays.asList("Gulli", "Мульт", "О!");

    @Test
    public void shelfHidesEveryChannelIncludingFutureOnes() {
        HiddenChannels h = HiddenChannels.parse("");
        h.hideShelf("kids");
        assertTrue(h.hides("kids", "Gulli"));
        assertTrue(h.hides("kids", "Канал из следующей версии"));
        assertFalse(h.hides("movies", "TV1000"));
    }

    @Test
    public void oneChannelComesBackFromAHiddenShelf() {
        HiddenChannels h = HiddenChannels.parse("");
        h.hideShelf("kids");
        h.showChannel("kids", "Мульт", KIDS);
        assertFalse(h.hides("kids", "Мульт"));
        assertTrue(h.hides("kids", "Gulli"));
        assertTrue(h.hides("kids", "О!"));
    }

    @Test
    public void showingTheShelfClearsSingleChannelsToo() {
        HiddenChannels h = HiddenChannels.parse("");
        h.hideChannel("Gulli");
        h.hideChannel("TV1000");
        h.hideShelf("kids");
        h.showShelf("kids", KIDS);
        assertFalse(h.hides("kids", "Gulli"));
        assertTrue(h.hides("movies", "TV1000"));
    }

    @Test
    public void survivesStorage() {
        HiddenChannels h = HiddenChannels.parse("");
        h.hideShelf("sports");
        h.hideChannel("Матч! Футбол 1");
        HiddenChannels back = HiddenChannels.parse(h.serialize());
        assertEquals(h.serialize(), back.serialize());
        assertTrue(back.hides("sports", "NHL"));
        assertTrue(back.hides("x", "Матч! Футбол 1"));
        assertTrue(HiddenChannels.parse("junk\n\ns \n").isEmpty());
    }
}
