package com.sadique.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TamashaChannelsTest {
    @Test fun addsOnlyUniqueNonPremiumTamashaChannelsAndKeepsIndianEntertainmentOut() {
        val rows = """
            [
              {"name":"A Plus","slug":"a-plus-live","free":"1"},
              {"name":"Set Entertainment","slug":"set-entertainment","free":"1"},
              {"name":"Premium News","slug":"premium-news","free":"0"},
              {"name":"BBC News","slug":"bbc-news","free":"1"}
            ]
        """.trimIndent()

        val channels = TamashaChannels.parse(rows, setOf("A Plus"))

        assertEquals(listOf("BBC News"), channels.map { it.name })
        assertEquals("Tamasha", channels.single().group)
        assertTrue(channels.single().url.endsWith("bbc-news"))
    }
}
