package com.sadique.iptv

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray

internal object CricketEvents {
    const val category = "Cricket Events"
    private val slugPattern = Regex("[a-z0-9-]+")

    fun parse(text: String): List<Channel> {
        val rows = JSONArray(text)
        return (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val slug = row.getString("slug")
            val name = row.getString("name").trim()
            require(slug.matches(slugPattern) && name.isNotBlank())
            val logo = when (slug) {
                "acc-womens-u19-asia-cup-2026", "south-africa-vs-england-test-odi-series-202627",
                "icc-womens-champions-trophy-2027-schedule-reveal" -> "asset:logo_event_" + slug.replace('-', '_')
                else -> row.optString("logo").takeIf { it.startsWith("https://") } ?: "asset:logo_event_cricket"
            }
            Channel(name, category, "tamasha://$slug", logo = logo, tamashaSlug = slug, tamashaPrimary = true)
        }.distinctBy { it.url }
    }

    fun fetch(): List<Channel> {
        val connection = URL("https://raw.githubusercontent.com/sadique6571/IPTV-PC/main/assets/tamasha-events.json")
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3500
            connection.readTimeout = 3500
            check(connection.responseCode == 200)
            return connection.inputStream.use { parse(Playlist.read(it)) }
        } finally { connection.disconnect() }
    }
}
