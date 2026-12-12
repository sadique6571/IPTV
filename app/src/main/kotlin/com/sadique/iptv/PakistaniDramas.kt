package com.sadique.iptv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Only MovieBox subjects belong in this catalogue. Old schedule IDs are read by the
 * details screen solely to migrate favorites from earlier builds. */
internal class PakistaniDramas(context: Context) {
    private val prefs = context.getSharedPreferences("moviebox_pk_series_v1", Context.MODE_PRIVATE)
    @Volatile var shows = (readCache() + darENijaat).distinctBy { it.subjectId }.sortedByDescending { it.subjectId == darENijaat.subjectId || it.title.contains("[Urdu]", true) }.distinctBy { titleKey(it.title) to it.year }.latestFirst()
        private set

    @Synchronized fun refresh(box: MovieBox): Boolean {
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("success", 0) in 0 until 6 * 60 * 60_000L ||
            now - prefs.getLong("attempt", 0) in 0 until 2 * 60_000L) return false
        prefs.edit().putLong("attempt", now).apply()
        val fresh = mutableListOf<MovieBox.Movie>()
        for (page in 1..2) fresh += box.searchPakistaniShows("Urdu", page)
        // Some native-language entries have no [Urdu] suffix. Look up a bounded
        // batch of shows from MovieBox's Hot Pakistan TV collection by name.
        val offset = prefs.getInt("offset", 0)
        repeat(4) { i ->
            val title = collection.keys.elementAt((offset + i) % collection.size)
            fresh += box.searchPakistaniShows(title, 1)
        }
        prefs.edit().putInt("offset", (offset + 4) % collection.size).apply()
        if (fresh.isEmpty()) return false
        val updated = (fresh + shows).distinctBy { it.subjectId }.sortedByDescending { it.subjectId == darENijaat.subjectId || it.title.contains("[Urdu]", true) }.distinctBy { titleKey(it.title) to it.year }.latestFirst()
        val rows = JSONArray()
        updated.forEach { m -> rows.put(JSONObject().put("id", m.subjectId).put("title", m.title)
            .put("poster", m.posterUrl).put("year", m.year).put("date", m.releaseDate).put("channel", m.channelName)) }
        prefs.edit().putLong("success", now).putString("rows", rows.toString()).apply()
        if (shows == updated) return false
        shows = updated
        return true
    }

    private fun readCache() = runCatching {
        val rows = JSONArray(prefs.getString("rows", "[]"))
        (0 until rows.length()).mapNotNull { i ->
            val row = rows.getJSONObject(i)
            val id = row.getString("id").takeIf { it.isNotBlank() && it.all(Char::isDigit) } ?: return@mapNotNull null
            MovieBox.Movie(id, row.getString("title"), row.optString("year"), row.optString("poster"),
                isSeries = true, releaseDate = row.optString("date"), channelName = row.optString("channel"))
        }
    }.getOrDefault(emptyList())

    fun legacyMatch(movie: MovieBox.Movie): MovieBox.Movie? =
        if (page(movie.subjectId) == null) null else shows.firstOrNull {
            titleKey(it.title) == titleKey(movie.title) && (movie.year.isBlank() || it.year == movie.year)
        }

    companion object {
        val darENijaat = MovieBox.Movie("4646055293233816640", "Dar E Nijaat [Urdu]", "2026",
            "https://pbcdnw.aoneroom.com/image/2026/07/16/7d1064646fac8ebcfc102677e7e97669.jpg",
            isSeries = true, releaseDate = "2026-08-01", channelName = "ARY Digital")

        private val collection = mapOf("Aik Aur Pakeezah" to "2026", "Doctor Bahu" to "2026",
            "Iblees" to "2026", "Dar E Nijaat" to "2026", "Be Rung" to "2024", "Jaan Nisar" to "2024",
            "Kabhi Main Kabhi Tum" to "2024", "Iqtidar" to "2024", "Sunn Mere Dil" to "2024",
            "Yahya" to "2024", "Duniyapur" to "2024", "Ishq Murshid" to "2023")

        fun accepts(movie: MovieBox.Movie, countries: List<String>, languages: List<String>): Boolean {
            if (!movie.isSeries || movie.subjectId.isEmpty() || !movie.subjectId.all(Char::isDigit) ||
                movie.title.contains("[Hindi]", true) || movie.title.contains("[English]", true)) return false
            val urdu = movie.title.contains("[Urdu]", true) || languages.any {
                it.equals("Urdu", true) || it.equals("ur", true) || it == "اردو"
            }
            val pk = countries.any { it.equals("PK", true) || it.equals("Pakistan", true) }
            val known = collection.any { (name, year) -> titleKey(movie.title) == titleKey(name) && movie.year == year }
            return pk && urdu || known && (urdu || languages.isEmpty())
        }

        fun page(id: String): String? = when {
            id.startsWith("pkd:") -> id.substringAfter(':').takeIf { it.matches(Regex("[a-z0-9-]+")) }?.let { "https://dramas.pk/drama/$it/" }
            id.startsWith("pkmaze:") -> id.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }?.let { "https://www.tvmaze.com/shows/$it" }
            else -> null
        }
    }
}

internal fun catalogPage(id: String): String? = PakistaniDramas.page(id) ?: ProviderCatalog.watchPage(id)
