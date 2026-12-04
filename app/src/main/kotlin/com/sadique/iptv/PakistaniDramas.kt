package com.sadique.iptv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal class PakistaniDramas(context: Context) {
    private val prefs = context.getSharedPreferences("pakistani_tv_dramas", Context.MODE_PRIVATE)
    private val bundled = context.assets.open("discovery/pakistani-dramas.json").bufferedReader().use {
        readTitles(JSONArray(it.readText()))
    }
    @Volatile var shows = merge(bundled, runCatching {
        readTitles(JSONArray(prefs.getString("shows", "[]")))
    }.getOrDefault(emptyList()))
        private set

    /** One small national schedule request a day. A missing listing never removes a known drama. */
    fun refresh(): Boolean {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Karachi")
        }.format(Date())
        if (prefs.getString("day", "") == day) return false
        val connection = URL("https://api.tvmaze.com/schedule?country=PK&date=$day").openConnection() as HttpURLConnection
        val schedule = try {
            connection.connectTimeout = 3000
            connection.readTimeout = 4500
            connection.inputStream.bufferedReader().use { JSONArray(it.readText()) }
        } finally { connection.disconnect() }
        val additions = (0 until schedule.length()).mapNotNull {
            schedule.optJSONObject(it)?.optJSONObject("show")?.let(::scheduledDrama)
        }
        val updated = merge(shows, additions)
        val entries = JSONArray()
        updated.filter { it.subjectId.startsWith("pkmaze:") }.forEach {
            entries.put(JSONObject().put("id", it.subjectId).put("title", it.title).put("year", it.year)
                .put("premiered", it.releaseDate).put("channel", it.channelName).put("poster", it.posterUrl))
        }
        prefs.edit().putString("day", day).putString("shows", entries.toString()).apply()
        if (updated == shows) return false
        shows = updated
        return true
    }

    companion object {
        private val dramaSlug = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        private val channels = setOf("ARY Digital", "HUM TV", "Geo Entertainment", "Green Entertainment",
            "Express Entertainment", "LTN Family", "PTV Home", "TV One", "A Plus", "Aan TV",
            "Aaj Entertainment", "ARY Zindagi", "HUM Sitaray")
        private val languages = setOf("Urdu", "Punjabi", "Sindhi", "Pashto", "Balochi", "Saraiki")

        fun page(id: String): String? = when {
            id.startsWith("pkd:") -> id.substringAfter(':').takeIf(dramaSlug::matches)?.let { "https://dramas.pk/drama/$it/" }
            id.startsWith("pkmaze:") -> id.substringAfter(':').toLongOrNull()?.takeIf { it > 0 }?.let { "https://www.tvmaze.com/shows/$it" }
            else -> null
        }

        internal fun scheduledDrama(show: JSONObject): MovieBox.Movie? {
            val network = show.optJSONObject("network") ?: return null
            if (network.optJSONObject("country")?.optString("code") != "PK" ||
                show.optString("type") != "Scripted" || show.optString("language") !in languages) return null
            val channel = channels.firstOrNull { it.equals(network.optString("name"), true) } ?: return null
            val id = show.optLong("id")
            val title = show.optString("name").trim()
            val date = show.optString("premiered")
            if (id <= 0 || title.isEmpty() || !date.matches(Regex("""\d{4}-\d{2}-\d{2}""")) ||
                MovieBox.blockedCatalogTitle(title)) return null
            val poster = show.optJSONObject("image")?.optString("medium").orEmpty().takeIf { it.startsWith("https://") }.orEmpty()
            return MovieBox.Movie("pkmaze:$id", title, date.take(4), poster, isSeries = true, releaseDate = date, channelName = channel)
        }

        private fun readTitles(rows: JSONArray): List<MovieBox.Movie> = buildList {
            for (i in 0 until rows.length()) {
                val r = rows.optJSONObject(i) ?: continue
                val id = r.optString("id")
                val title = r.optString("title")
                val channel = r.optString("channel")
                if (page(id) == null || channel !in channels || title.isBlank() || MovieBox.blockedCatalogTitle(title)) continue
                add(MovieBox.Movie(id, title, r.optString("year"), r.optString("poster"), isSeries = true,
                    releaseDate = r.optString("premiered"), channelName = channel))
            }
        }

        private fun merge(known: List<MovieBox.Movie>, incoming: List<MovieBox.Movie>) =
            (known + incoming).distinctBy { it.subjectId }
                .distinctBy { Triple(titleKey(it.title), it.year, it.channelName) }.latestFirst()
    }
}

internal fun catalogPage(id: String): String? = PakistaniDramas.page(id) ?: ProviderCatalog.watchPage(id)
