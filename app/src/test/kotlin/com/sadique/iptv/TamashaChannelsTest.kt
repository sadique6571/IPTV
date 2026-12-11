package com.sadique.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TamashaChannelsTest {
    @Test fun requestedHasThirtyChannelsInUserOrderWithFallbacks() {
        val requested = TamashaChannels.requested
        assertEquals(30, requested.size)
        assertEquals(
            listOf(
                "Green Entertainment", "Geo Entertainment", "Hum TV", "ARY Digital",
                "Aan TV", "A Plus", "Aur Life HD", "LTN Family", "Aaj Entertainment",
                "InPlus Pakistan", "ARY Zindagi", "Express Entertainment", "Hum Sitaray",
                "PTV Home", "ARY News", "Tamasha Women", "Tamasha Life HD", "Paigham TV",
                "Geo News", "Discovery Channel", "Minimax", "TV One", "Madani Channel",
                "Baby TV", "Discover Pakistan", "Animal Planet", "A1 TV", "Play TV",
                "8XM", "Jalwa TV",
            ),
            requested.map { it.name },
        )
        assertEquals(30, requested.map { it.slug }.toSet().size)
        // The 9 new channels have no old link, so no fallback.
        val noFallback = setOf(
            "ary-news", "tamasha-women", "tamasha-life-hd", "discovery-channel-live",
            "minimax", "baby-tv-live", "animal-planet", "a1-tv-live", "play-tv-live",
        )
        assertEquals(noFallback, requested.filter { it.oldUrl.isBlank() }.map { it.slug }.toSet())
        // Every other channel keeps its old link as its primary feed.
        // Old link first where one exists (Tamasha is slower on some
        // networks); Tamasha is the fallback. The 9 Tamasha-only
        // channels have no old link, so Tamasha stays primary.
        assertFalse(TamashaChannels.isPrimary("geo-entertainment-live"))
        assertEquals("tamasha://geo-entertainment-live", TamashaChannels.fallback("geo-entertainment-live"))
        assertTrue(TamashaChannels.isPrimary("green-entertainment"))
        assertEquals(TamashaChannels.definition("green-entertainment")!!.oldUrl, TamashaChannels.fallback("green-entertainment"))
        assertTrue(TamashaChannels.isPrimary("ary-news"))
        assertEquals("", TamashaChannels.fallback("ary-news"))
    }
}
