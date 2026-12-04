package com.sadique.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieSearchTest {
    @Test fun pakistaniDramaLeadsRelatedResultsAndLeavesInternationalShowsSearchable() {
        val drama = MovieBox.Movie("pkd:dar-e-nijaat", "Dar-e-Nijaat", "2026", isSeries = true, channelName = "ARY Digital")
        val same = MovieBox.Movie("12", "Dar E Nijaat [Urdu]", "2026", isSeries = true)
        val foreign = MovieBox.Movie("13", "Dar [Hindi]", "2026", isHindi = true, isSeries = true)
        val unrelated = MovieBox.Movie("14", "Another series", isSeries = true)
        val candidates = listOf(foreign, same, drama, unrelated)
        assertEquals(listOf(drama, foreign, unrelated), MovieTitleSearch("Dar").rankForBrowse(candidates))
        assertEquals(drama, MovieTitleSearch("ARY Digital").rankForBrowse(candidates).first())
        assertEquals(unrelated, MovieTitleSearch("Another series").rankForBrowse(candidates).first())
    }

    @Test fun scheduleOnlyAddsScriptedDomesticShowsFromPakistaniBroadcasters() {
        val network = org.json.JSONObject().put("name", "ARY Digital").put("country", org.json.JSONObject().put("code", "PK"))
        val show = org.json.JSONObject().put("id", 1).put("name", "Drama").put("type", "Scripted")
            .put("language", "Urdu").put("network", network).put("premiered", "2025-03-01")
        assertEquals("ARY Digital", PakistaniDramas.scheduledDrama(show)?.channelName)
        assertEquals(null, PakistaniDramas.scheduledDrama(show.put("type", "Reality")))
        assertEquals(null, PakistaniDramas.scheduledDrama(show.put("type", "Scripted").put("language", "Turkish")))
        network.getJSONObject("country").put("code", "IN")
        assertEquals(null, PakistaniDramas.scheduledDrama(show.put("language", "Urdu")))
    }

    @Test fun browseListsRelevantHindiReleasesNewestFirst() {
        val original = MovieBox.Movie("original", "Body Guard", "2026")
        val older = MovieBox.Movie("older", "The Body [Hindi]", "2019", isHindi = true)
        val newer = MovieBox.Movie("newer", "The Body Guard [Hindi]", "2025", isHindi = true)
        val unrelated = MovieBox.Movie("unrelated", "A Different Film [Hindi]", "2026", isHindi = true)
        val search = MovieTitleSearch("Body Guard")
        assertEquals(listOf(newer, older, original, unrelated), search.rankForBrowse(listOf(original, older, newer, unrelated)))
    }

    @Test fun prefersHindiForTheSameTitleButKeepsAnExactOriginalAboveRelatedTitles() {
        val original = MovieBox.Movie("original", "The Body [English]")
        val hindi = MovieBox.Movie("hindi", "The Body [Hindi]", isHindi = true)
        val related = MovieBox.Movie("related", "The Body Guard [Hindi]", isHindi = true)
        val search = MovieTitleSearch("The Body Hindi Dubbed")
        assertEquals(listOf(hindi, original, related), search.rank(listOf(related, original, hindi, hindi)))
        assertEquals(listOf(original, related), search.rank(listOf(related, original)))
    }

    @Test fun recognizesMisspellingsTransposedLettersAndPartialTitles() {
        assertEquals(CLOSE_TITLE_MATCH, MovieTitleSearch("Avengrs").relevance("Avengers [Hindi]"))
        assertEquals(CLOSE_TITLE_MATCH, MovieTitleSearch("The Boddy").relevance("Body [Hindi]"))
        assertEquals(CLOSE_TITLE_MATCH, MovieTitleSearch("The Bpdy").relevance("The Body"))
        assertEquals(CLOSE_TITLE_MATCH, MovieTitleSearch("Avnegers").relevance("Avengers"))
        assertTrue(MovieTitleSearch("Mission Impossible: Fallout").relevance("Mission Impossible") > 0)
        assertEquals(0, MovieTitleSearch("Mission Impossible: Fallout").relevance("Mission Mars"))
    }

    @Test fun sortsEquallyRelevantTitlesByNewestReleaseAfterHindiPreference() {
        val hindi = MovieBox.Movie("hindi", "The Body [Hindi]", "2019", isHindi = true)
        val old = MovieBox.Movie("old", "The Body", "2024")
        val early = MovieBox.Movie("early", "The Body", "2026", releaseDate = "2026-02-14")
        val late = MovieBox.Movie("late", "The Body", "2026", releaseDate = "2026-09-03")
        val undated = MovieBox.Movie("undated", "The Body")
        val related = MovieBox.Movie("related", "The Body Guard", "2026", isHindi = true)
        val search = MovieTitleSearch("The Body")
        assertEquals(
            listOf(hindi, late, early, old, undated, related),
            search.rank(listOf(old, undated, related, early, late, hindi)),
        )
    }

    @Test fun identifiesLanguageTagsRatherThanWordsInTheMovieTitle() {
        assertTrue(isHindiMovieTitle("The Body [Hindi]"))
        assertTrue(isHindiMovieTitle("The Body - Hindi Dubbed"))
        assertTrue(isHindiMovieTitle("The Body (हिंदी)"))
        assertFalse(isHindiMovieTitle("Hindi Medium"))
    }
}
