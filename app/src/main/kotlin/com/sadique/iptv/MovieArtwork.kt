package com.sadique.iptv

import android.content.Context
import android.widget.ImageView

/** Recover legacy saved posters or dead image links without blocking browsing or playback. */
internal fun MainActivity.recoverPoster(view: ImageView, failed: String, id: String, title: String, series: Boolean, year: String) {
    val prefs = getSharedPreferences("movie_artwork", Context.MODE_PRIVATE)
    posterWorker.execute {
        if (id in posterMisses) return@execute
        val movieBoxDrama = dramaCatalog.shows.any { it.subjectId == id }
        val cacheKey = if (movieBoxDrama) "moviebox:$id" else id
        var alternate = prefs.getString(cacheKey, null)?.takeUnless { it == failed }
        if (alternate == null) {
            val details = if (id.all(Char::isDigit) && (year.isBlank() || movieBoxDrama))
                runCatching { posterMetadata.details(id).movie }.getOrNull() else null
            alternate = details?.posterUrl?.takeIf { it.isNotBlank() && it != failed }
                ?: if (movieBoxDrama) null else runCatching { providerCatalog.poster(title, series, details?.year.orEmpty().ifEmpty { year }) }
                    .getOrNull()?.takeIf { it.isNotBlank() && it != failed }
        }
        if (alternate.isNullOrBlank()) { posterMisses += id; return@execute }
        val url = alternate
        prefs.edit().putString(cacheKey, url).apply()
        runOnUiThread {
            if (!isDestroyed && view.tag == failed) LogoLoader.load(this, url, view, if (isTv) 600 else 320, background = true) {
                prefs.edit().remove(cacheKey).apply()
            }
        }
    }
}
