package com.sadique.iptv

internal data class Channel(
    val name: String,
    val group: String,
    val url: String,
    val web: Boolean = false,
    val country: String = "",
    val languages: Set<String> = emptySet(),
    val logo: String = "",
    val tamashaSlug: String = "",
    val fallbackUrl: String = "",
    val tamashaPrimary: Boolean = false,
) {
    fun logoCandidates(builtIn: List<Channel>, remote: Map<String, String>): List<String> {
        // Imported playlists often spell the same broadcaster differently
        // ("Geo Entertainment HD", "Geo Entertainment (Pakistan)", etc.).
        // Exact name matching left those rows with no bundled logo even when
        // the channel was already in the verified catalogue.
        val bySlug = builtIn.firstOrNull {
            tamashaSlug.isNotBlank() && it.tamashaSlug.equals(tamashaSlug, ignoreCase = true)
        }?.logo.orEmpty()
        val normalized = normalizedLogoName(name)
        val alias = logoAliases[normalized] ?: normalized
        val byName = builtIn.firstOrNull {
            val candidate = normalizedLogoName(it.name)
            candidate == normalized || candidate == alias || logoAliases[candidate] == normalized
        }?.logo.orEmpty()

        // A bundled logo is dependable offline, while the original playlist
        // URL and Tamasha's live artwork remain fallbacks for other channels.
        return listOf(logo.takeIf { it.startsWith("asset:") }.orEmpty(), bySlug, byName,
            logo, remote[tamashaSlug].orEmpty()).filter { it.isNotBlank() }.distinct()
    }

    private fun normalizedLogoName(value: String): String {
        var key = value.lowercase().replace(Regex("[^a-z0-9]+"), "")
        for (suffix in listOf("pakistan", "official", "live", "hd", "sd")) {
            if (key.endsWith(suffix) && key.length > suffix.length) key = key.dropLast(suffix.length)
        }
        return logoAliases[key] ?: key
    }

    private val logoAliases = mapOf(
        "greentv" to "greenentertainment",
        "greentventertainment" to "greenentertainment",
        "geotv" to "geoentertainment",
        "humtelevision" to "humtv",
        "asports" to "asportshd",
        "asportstv" to "asportshd",
        "cartoonnetwork" to "cartoonnetworkpakistan",
    )

    /** Stable identity for favorites / recent / last-channel lookups. */
    val key: String get() = name + "\u0000" + url
}
