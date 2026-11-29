package com.sadique.iptv

import android.content.Context
import android.widget.ImageView

/** Recover legacy saved posters or dead image links without blocking browsing or playback. */
internal fun MainActivity.recoverPoster(view: ImageView, failed: String, id: String, title: String, series: Boolean, year: String) {
    val prefs = getSharedPreferences("movie_artwork", Context.MODE_PRIVATE)
    posterWorker.execute {
        if (id in posterMisses) return@execute
        var alternate = prefs.getString(id, null)?.takeUnless { it == failed }
        if (alternate == null) {
            val details = if (id.all(Char::isDigit) && year.isBlank())
                runCatching { posterMetadata.details(id).movie }.getOrNull() else null
            alternate = details?.posterUrl?.takeIf { it.isNotBlank() && it != failed }
                ?: runCatching { providerCatalog.poster(title, series, details?.year.orEmpty().ifEmpty { year }) }
                    .getOrNull()?.takeIf { it.isNotBlank() && it != failed }
        }
        if (alternate.isNullOrBlank()) { posterMisses += id; return@execute }
        val url = alternate
        prefs.edit().putString(id, url).apply()
        runOnUiThread {
            if (!isDestroyed && view.tag == failed) LogoLoader.load(this, url, view, 320, background = true) {
                prefs.edit().remove(id).apply()
            }
        }
    }
}
