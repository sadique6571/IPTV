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
    data class Feed(val picks: List<MovieBox.Movie>, val releases: List<MovieBox.Movie>, val all: List<MovieBox.Movie>)
    private val prefs = context.getSharedPreferences("provider_catalog_pk_hindi_v1", Context.MODE_PRIVATE)

    private val languages = CatalogLanguage(context)

    fun saved(): Feed {
        val cached = prefs.getString("feed", null)
        if (cached != null) runCatching { return parse(JSONObject(cached)) }
        return context.assets.open("discovery/provider-catalog.json").bufferedReader().use { parse(JSONObject(it.readText())) }
    }

    fun refresh(): Feed? {
        if (System.currentTimeMillis() - prefs.getLong("updated", 0) in 0 until 86_400_000L) return null
        val query = context.assets.open("discovery/provider-catalog.graphql").bufferedReader().use { it.readText() }
        val data = request(query)
        val sections = listOf("netflixPicks", "primePicks", "netflixNew", "primeNew", "hindiAudio")
        if (sections.any { prefix -> listOf("Movie", "Show").any { kind ->
                data.optJSONObject(prefix + kind)?.optJSONArray("edges").let { it == null || it.length() == 0 }
            } }) return null
        val feed = parse(data, verifyNew = true)
        if (feed.picks.isEmpty() || feed.releases.isEmpty() || feed.all.none { it.isSeries } || feed.all.all { it.isSeries }) return null
        prefs.edit().putString("feed", data.toString()).putLong("updated", System.currentTimeMillis()).apply()
        return feed
    }

    private fun parse(data: JSONObject, verifyNew: Boolean = false): Feed {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val checked = mutableSetOf<String>()
        fun section(key: String): List<MovieBox.Movie> {
            val providers = when {
                key.startsWith("netflix") -> setOf("nfx")
                key.startsWith("prime") -> setOf("prv")
                else -> setOf("nfx", "prv")
            }
            return nodes(data.optJSONObject(key)) { node, content ->
                val offers = node.optJSONArray("offers") ?: return@nodes false
                val subscriptions = (0 until offers.length()).mapNotNull { offers.optJSONObject(it) }.filter {
                    it.optJSONObject("package")?.optString("shortName") in providers && it.optString("monetizationType") == "FLATRATE"
                }
                subscriptions.isNotEmpty() && (subscriptions.any { offer ->
                    val audio = offer.optJSONArray("audioLanguages")
                    audio != null && (0 until audio.length()).any { audio.optString(it) == "hi" }
                } || (providers.size == 1 && languages.isHindiOriginal(node, content, verifyNew, checked)))
            }.filter { datePattern.matches(it.releaseDate) && it.releaseDate <= today }
        }
        fun pool(group: String) = listOf("netflix", "prime").flatMap { provider ->
            listOf("Movie", "Show").flatMap { kind -> section(provider + group + kind) }
        }.distinctBy { it.subjectId }.sortedWith(newestFirst)
        val fresh = pool("New")
        val popular = (pool("Picks") + section("hindiAudioMovie") + section("hindiAudioShow"))
            .distinctBy { it.subjectId }.sortedWith(newestFirst)
        val all = (fresh + popular).distinctBy { it.subjectId }.sortedWith(newestFirst)
        val releases = all.take(24)
        val releaseIds = releases.mapTo(HashSet()) { it.subjectId }
        return Feed(popular.filterNot { it.subjectId in releaseIds }.take(22), releases, all)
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

    private fun nodes(connection: JSONObject?, eligible: ((JSONObject, JSONObject) -> Boolean)? = null): List<MovieBox.Movie> {
        val edges = connection?.optJSONArray("edges") ?: return emptyList()
        return buildList {
            for (i in 0 until edges.length()) {
                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                val c = node.optJSONObject("content") ?: continue
                val path = c.optString("fullPath")
                val title = c.optString("title")
                if (!validPath.matches(path) || title.isBlank() || MovieBox.blockedCatalogTitle(title)) continue
                val genres = c.optJSONArray("genres") ?: JSONArray()
                val genreCodes = (0 until genres.length()).mapNotNull { genres.optJSONObject(it)?.optString("shortName") }.toSet()
                if (genreCodes.any { it in blockedGenres } || eligible?.invoke(node, c) == false) continue
                val image = c.optString("posterUrl").takeIf { it.startsWith("/poster/") }
                    ?.replace("{profile}", "s332")?.replace("{format}", "webp")
                add(MovieBox.Movie("jw:$path", title, c.optString("originalReleaseYear"),
                    image?.let { "https://images.justwatch.com$it" }.orEmpty(),
                    isHindi = eligible != null, isSeries = node.optString("objectType") == "SHOW",
                    releaseDate = c.optString("originalReleaseDate"), genres = genreCodes))
            }
        }
    }

    private fun request(query: String, variables: JSONObject = JSONObject()): JSONObject {
        val conn = URL("https://apis.justwatch.com/graphql").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 4500
            conn.readTimeout = 12000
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
        private val newestFirst = compareByDescending<MovieBox.Movie> { it.releaseDate }.thenBy { it.title }.thenBy { it.subjectId }
        private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        private val validPath = Regex("/pk/(movie|tv-show)/[a-zA-Z0-9_%.-]+")
        private val blockedGenres = setOf("adult", "erotic", "xxx")
        // The catalogue and MovieBox use different identifiers for the same edition.
        fun knownMovieBoxId(id: String): String? = when (id) {
            "jw:/pk/movie/drishyam-the-conclusion" -> "6830503706115863056"
            else -> null
        }

        fun watchPage(id: String): String? = id.removePrefix("jw:").takeIf { id.startsWith("jw:") && validPath.matches(it) }
            ?.let { "https://www.justwatch.com$it" }
    }
}
