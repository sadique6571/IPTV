package com.sadique.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class TamashaChannelsTest {
    @Test fun keepsRequestedThirtyChannelsInOrderAndPreservesGeoFallback() {
        val channels = TamashaChannels.requested

        assertEquals(30, channels.size)
        assertEquals(30, channels.map { it.slug }.distinct().size)
        assertEquals("Green Entertainment", channels.first().name)
        assertEquals("Geo Entertainment", channels[1].name)
        assertEquals("A Plus", channels[5].name)
        assertNotNull(TamashaChannels.definition("geo-entertainment-live"))
        assertFalse(TamashaChannels.isPrimary("geo-entertainment-live"))
        assertEquals("tamasha://geo-entertainment-live", TamashaChannels.fallback("geo-entertainment-live"))
        assertEquals(
            "http://175.107.244.52:4456/play/a06h/index.m3u8",
            TamashaChannels.definition("geo-entertainment-live")?.oldUrl,
        )
    }
}
