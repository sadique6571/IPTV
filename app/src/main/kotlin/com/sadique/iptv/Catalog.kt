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
        val local = if (logo.startsWith("asset:")) logo else builtIn.firstOrNull {
            (tamashaSlug.isNotEmpty() && it.tamashaSlug == tamashaSlug) || it.name.equals(name, ignoreCase = true)
        }?.logo.orEmpty()
        return listOf(local, logo, remote[tamashaSlug].orEmpty()).filter { it.isNotBlank() }.distinct()
    }

    /** Stable identity for favorites / recent / last-channel lookups. */
    val key: String get() = name + "\u0000" + url
}
