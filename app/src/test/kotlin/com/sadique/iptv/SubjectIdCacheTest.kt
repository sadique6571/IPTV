package com.sadique.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubjectIdCacheTest {
    @Test fun keyKeepsLanguageTagSoHindiAndEnglishDoNotCollide() {
        val hindi = SubjectIdCache.cacheKey("The Body [Hindi]", "2019", false)
        val english = SubjectIdCache.cacheKey("The Body [English]", "2019", false)
        val series = SubjectIdCache.cacheKey("The Body [Hindi]", "2019", true)
        assertTrue(hindi != english)
        assertTrue(hindi != series)
        assertEquals(hindi, SubjectIdCache.cacheKey("the body [hindi]", "2019", false))
    }

    @Test fun putGetAndEvictRoundTrip() {
        val cache = SubjectIdCache()
        assertNull(cache.get("The Body [Hindi]", "2019", false))
        cache.put("The Body [Hindi]", "2019", false, "5100125613793370728")
        assertEquals("5100125613793370728", cache.get("The Body [Hindi]", "2019", false))
        cache.evict("The Body [Hindi]", "2019", false)
        assertNull(cache.get("The Body [Hindi]", "2019", false))
    }

    @Test fun oldestEntriesEvictedPastTheCap() {
        val cache = SubjectIdCache(maxSize = 3)
        cache.put("A", "2020", false, "1")
        cache.put("B", "2020", false, "2")
        cache.put("C", "2020", false, "3")
        cache.put("D", "2020", false, "4")
        assertEquals(3, cache.snapshot().size)
        assertNull(cache.get("A", "2020", false))
        assertEquals("4", cache.get("D", "2020", false))
    }

    @Test fun jsonRoundTripPreservesEntries() {
        val cache = SubjectIdCache()
        cache.put("The Body [Hindi]", "2019", false, "5100125613793370728")
        cache.put("Spider-Man", "2026", false, "7092118814179346392")
        val restored = SubjectIdCache()
        restored.restore(SubjectIdCache.fromJson(SubjectIdCache.toJson(cache.snapshot())))
        assertEquals("5100125613793370728", restored.get("The Body [Hindi]", "2019", false))
        assertEquals("7092118814179346392", restored.get("Spider-Man", "2026", false))
    }

    @Test fun corruptJsonRestoresEmpty() {
        assertTrue(SubjectIdCache.fromJson("not json at all").isEmpty())
        assertTrue(SubjectIdCache.fromJson("").isEmpty())
    }
}
