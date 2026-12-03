package com.sadique.iptv

import org.json.JSONArray

internal object TamashaChannels {
    private val indianBroadcastChannels = setOf("setentertainment")

    fun key(name: String): String = name.lowercase()
        .replace(Regex("\\([^)]*\\)"), "")
        .replace(Regex("\\b(hd|sd|live|pakistan|urdu|television|tv|channel)\\b"), "")
        .replace(Regex("[^a-z0-9]"), "")

    fun parse(text: String, existingNames: Set<String> = emptySet()): List<Channel> {
        val existing = existingNames.mapTo(HashSet(), ::key)
        val rows = JSONArray(text)
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            val name = row.optString("name").trim()
            val slug = row.optString("slug")
            if (name.isBlank() || !slug.matches(Regex("[A-Za-z0-9-]+"))) return@mapNotNull null
            val key = key(name)
            if (key in indianBroadcastChannels || key in existing || row.optString("free") == "0") return@mapNotNull null
            val drawable = "logo_tamasha_" + slug.lowercase().replace(Regex("[^a-z0-9]"), "_")
            val logo = if (drawableResourceExists(drawable)) "asset:$drawable" else "asset:logo_event_cricket"
            Channel(name, "Tamasha", "tamasha://$slug", logo = logo)
        }.distinctBy { it.url }
    }

    private fun drawableResourceExists(name: String): Boolean = runCatching {
        R.drawable::class.java.getField(name)
        true
    }.getOrDefault(false)
}
