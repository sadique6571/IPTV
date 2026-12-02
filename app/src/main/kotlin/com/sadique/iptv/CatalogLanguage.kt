package com.sadique.iptv

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** JustWatch sometimes omits audio tracks. Match TMDB's original language by exact title ID. */
internal class CatalogLanguage(private val context: Context) {
    private val known by lazy {
        context.assets.open("discovery/original-languages.json").bufferedReader().use { JSONObject(it.readText()) }
    }
    private val cache = context.getSharedPreferences("catalog_original_language", Context.MODE_PRIVATE)

    fun isHindiOriginal(node: JSONObject, content: JSONObject, verifyNew: Boolean, checked: MutableSet<String>): Boolean {
        val id = content.optJSONObject("externalIds")?.optString("tmdbId")?.toLongOrNull() ?: return false
        val kind = if (node.optString("objectType") == "SHOW") "tv" else "movie"
        val key = "$kind/$id"
        if (known.has(key)) return known.optString(key) == "Hindi"
        cache.getString(key, null)?.let { return it == "Hindi" }
        // A daily refresh must stay bounded on slower TVs. Failed requests can be retried.
        if (!verifyNew || checked.size >= 12 || !checked.add(key)) return false
        val language = runCatching { originalLanguage(key) }.getOrNull() ?: return false
        cache.edit().putString(key, language).apply()
        return language == "Hindi"
    }

    private fun originalLanguage(key: String): String? {
        val conn = URL("https://www.themoviedb.org/$key?language=en-US").openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 3000
            conn.readTimeout = 4000
            conn.setRequestProperty("Accept-Language", "en-US")
            conn.inputStream.bufferedReader().useLines { lines ->
                lines.mapNotNull { languageField.find(it)?.groupValues?.get(1)?.trim() }.firstOrNull()
            }
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        val languageField = Regex("""Original Language</bdi></strong>\s*([^<]+)</p>""")
    }
}
