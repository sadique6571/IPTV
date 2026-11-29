package com.sadique.iptv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Public JustWatch discovery metadata, limited to the Netflix and Prime Video catalogs in Pakistan. */
internal class ProviderCatalog(private val context: Context) {
    data class Feed(val picks: List<MovieBox.Movie>, val releases: List<MovieBox.Movie>)
    private val prefs = context.getSharedPreferences("provider_catalog_pk", Context.MODE_PRIVATE)

    fun saved(): Feed {
        val cached = prefs.getString("feed", null)
        if (cached != null) runCatching { return parse(JSONObject(cached)) }
        return context.assets.open("discovery/provider-catalog.json").bufferedReader().use { parse(JSONObject(it.readText())) }
    }

    fun refresh(): Feed? {
        if (System.currentTimeMillis() - prefs.getLong("updated", 0) in 0 until 86_400_000L) return null
        val query = context.assets.open("discovery/provider-catalog.graphql").bufferedReader().use { it.readText() }
        val data = request(query)
        val sections = listOf("netflixPicks", "primePicks", "netflixNew", "primeNew")
        if (sections.any { prefix -> listOf("Movie", "Show").any { kind -> nodes(data.optJSONObject(prefix + kind)).isEmpty() } }) return null
        val feed = parse(data)
        if (feed.picks.isEmpty() || feed.releases.isEmpty()) return null
        prefs.edit().putString("feed", data.toString()).putLong("updated", System.currentTimeMillis()).apply()
        return feed
    }

    private fun parse(data: JSONObject): Feed {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        fun section(key: String) = nodes(data.optJSONObject(key)).filter {
            it.releaseDate.isNotEmpty() && it.releaseDate <= today
        }
        fun alternate(a: List<MovieBox.Movie>, b: List<MovieBox.Movie>) = buildList {
            for (i in 0 until maxOf(a.size, b.size)) {
                a.getOrNull(i)?.let(::add)
                b.getOrNull(i)?.let(::add)
            }
        }.distinctBy { it.subjectId }
        fun mix(key: String, newest: Boolean): List<MovieBox.Movie> {
            fun byType(kind: String): List<MovieBox.Movie> {
                val list = section(key + kind)
                return if (newest) list.sortedByDescending { it.releaseDate } else list
            }
            return alternate(byType("Movie"), byType("Show"))
        }
        val regional = alternate(mix("netflixRegional", false), mix("primeRegional", false))
        val popular = alternate(mix("netflixPicks", false), mix("primePicks", false))
        val picks = alternate(regional, popular).take(22)
        val ids = picks.mapTo(HashSet()) { it.subjectId }
        val fresh = alternate(mix("netflixNew", true), mix("primeNew", true))
            .filter { it.subjectId !in ids }.take(24)
        return Feed(picks, fresh)
    }

    /** Only reuse artwork for the exact title and type. Ambiguous remakes need a year. */
    fun poster(title: String, series: Boolean, year: String): String? {
        val term = movieSearchTerm(title)
        val query = """query Artwork(${'$'}term: String!) {
          popularTitles(country: PK, first: 20, filter: {searchQuery: ${'$'}term}) {
            edges { node { objectType ... on MovieOrShow { content(country: PK, language: en) {
              title originalReleaseYear originalReleaseDate posterUrl fullPath genres { shortName }
            } } } }
          }
        }"""
        val movies = nodes(request(query, JSONObject().put("term", term)).optJSONObject("popularTitles"))
        val matcher = MovieTitleSearch(term)
        return movies.filter { it.isSeries == series && matcher.relevance(it.title) == 5 &&
            (year.isBlank() || it.year == year) }.distinctBy { it.subjectId }.singleOrNull()?.posterUrl
    }

    private fun nodes(connection: JSONObject?): List<MovieBox.Movie> {
        val edges = connection?.optJSONArray("edges") ?: return emptyList()
        return buildList {
            for (i in 0 until edges.length()) {
                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                val c = node.optJSONObject("content") ?: continue
                val path = c.optString("fullPath")
                val title = c.optString("title")
                if (!validPath.matches(path) || title.isBlank() || MovieBox.blockedCatalogTitle(title)) continue
                val genres = c.optJSONArray("genres") ?: JSONArray()
                if ((0 until genres.length()).any { genres.optJSONObject(it)?.optString("shortName") in blockedGenres }) continue
                val image = c.optString("posterUrl").takeIf { it.startsWith("/poster/") }
                    ?.replace("{profile}", "s332")?.replace("{format}", "webp")
                add(MovieBox.Movie("jw:$path", title, c.optString("originalReleaseYear"),
                    image?.let { "https://images.justwatch.com$it" }.orEmpty(),
                    isSeries = node.optString("objectType") == "SHOW", releaseDate = c.optString("originalReleaseDate")))
            }
        }
    }

    private fun request(query: String, variables: JSONObject = JSONObject()): JSONObject {
        val conn = URL("https://apis.justwatch.com/graphql").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 4500
            conn.readTimeout = 7000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(JSONObject().put("query", query).put("variables", variables).toString().toByteArray()) }
            if (conn.responseCode != 200) throw IOException("Catalog HTTP ${conn.responseCode}")
            val json = conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            return json.optJSONObject("data") ?: throw IOException("Catalog unavailable")
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private val validPath = Regex("/pk/(movie|tv-show)/[a-zA-Z0-9_%.-]+")
        private val blockedGenres = setOf("adult", "erotic", "xxx")
        fun watchPage(id: String): String? = id.removePrefix("jw:").takeIf { id.startsWith("jw:") && validPath.matches(it) }
            ?.let { "https://www.justwatch.com$it" }
    }
}
