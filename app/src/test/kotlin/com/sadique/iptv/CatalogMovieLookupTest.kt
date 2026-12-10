package com.sadique.iptv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CatalogMovieLookupTest {
    @Test fun publicMoviePlayerUsesTheSelectedMovieAndAValidatedSlug() {
        val link = MovieBox.publicMoviePlayerUrl("6830503706115863056", "")
        assertEquals("https://mzfi.me/spa/videoPlayPage/movies/drishyam-the-conclusion-hindi-MGbxtakMz88" +
            "?id=6830503706115863056&detailSe=&detailEp=&lang=en&type=%2Fmovie%2Fdetail", link)
        assertNull(MovieBox.publicMoviePlayerUrl("123", "https://another.example/path"))
        assertNull(MovieBox.publicMoviePlayerUrl("invalid", "movie-title"))
    }

    @Test fun movieFilesUseValidParentAndQualityUrlsAndSkipEpisodes() {
        val rows = org.json.JSONArray("""[
            {"resolutionList":[{"downloadUrl":"https://example.org/720.mp4","resolution":720}]},
            {"downloadUrl":"https://example.org/1080.mp4","resolution":1080,
             "resolutionList":[{"url":"https://example.org/notice.mp4"}]},
            {"downloadUrl":"https://example.org/notice.mp4","url":"https://example.org/movie.mp4"},
            {"resourceLink":"magnet:invalid"},
            {"se":1,"ep":2,"resolutionList":[{"url":"https://example.org/episode.mp4"}]}
        ]""")
        val box = MovieBox(RuntimeEnvironment.getApplication())
        assertEquals(listOf("https://example.org/720.mp4", "https://example.org/1080.mp4",
            "https://example.org/movie.mp4"), box.movieDetectorStreams(rows).map { it.url })
    }

    @Test fun drishyamCardOpensTheHindiConclusionEdition() {
        val catalog = RuntimeEnvironment.getApplication().assets.open("discovery/provider-catalog.json")
            .bufferedReader().use { JSONObject(it.readText()) }
        val rows = catalog.getJSONObject("netflixNewMovie").getJSONArray("edges")
        val film = (0 until rows.length()).map {
            rows.getJSONObject(it).getJSONObject("node").getJSONObject("content")
        }.single { it.getString("title") == "Drishyam: The Conclusion" }
        assertEquals(2026, film.getInt("originalReleaseYear"))
        assertEquals("6830503706115863056", ProviderCatalog.knownMovieBoxId("jw:" + film.getString("fullPath")))
        assertNull(ProviderCatalog.knownMovieBoxId("jw:/pk/movie/drishyam-2-2022"))
    }

    @Test fun catalogLookupReadsMixedRowsAndCanCheckTitlesWithOmittedAvailability() {
        val page = JSONObject("""{
            "results": [
                {"subjects":[{"subjectId":"101","title":"First","hasResource":true}]},
                {"subject":{"subjectId":"102","title":"Second","releaseDate":"","year":2026},"hasResource":1},
                {"subjectId":"103","title":"Third"},
                {"subjectId":"104","title":"Fourth","hasResource":false}
            ],
            "items":[{"subjectId":"101","title":"First","hasResource":true}]
        }""")
        val box = MovieBox(RuntimeEnvironment.getApplication())
        val browse = box.parseSearchPage(page, pakistaniOnly = false, catalogLookup = false)
        assertEquals(listOf("101", "102"), browse.map { it.subjectId })
        assertEquals("2026", browse.last().year)
        val lookup = box.parseSearchPage(page, pakistaniOnly = false, catalogLookup = true)
        assertEquals(listOf("101", "102", "103"), lookup.map { it.subjectId })
    }
}
