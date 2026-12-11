package com.sadique.iptv

/** The 30 Tamasha channels selected for the General category. */
internal object TamashaChannels {
    data class Definition(val name: String, val slug: String, val oldUrl: String = "")

    val requested = listOf(
        Definition("Green Entertainment", "green-entertainment", "https://live.msnetworks.net/green-tv/master.m3u8"),
        Definition("Geo Entertainment", "geo-entertainment-live", "http://175.107.244.52:4456/play/a06h/index.m3u8"),
        Definition("Hum TV", "hum-tv-live", "https://g4wlkwx8l23a-hls-live.5centscdn.com/HUM/271ddf829afeece44d8732757fba1a66.sdp/playlist_dvr.m3u8"),
        Definition("ARY Digital", "ary-digital-live", "https://live.msnetworks.net/ary-digital/master.m3u8"),
        Definition("Aan TV", "aan-tv", "https://live.msnetworks.net/aan-tv/master.m3u8"),
        Definition("A Plus", "a-plus-live", "https://cdn4.mjunoon.tv:8087/streamtest/118H/chunks.m3u8"),
        Definition("Aur Life HD", "aur-life-hd", "https://live.msnetworks.net/aur-life/master.m3u8"),
        Definition("LTN Family", "LTN-Family-live", "https://cdn4.mjunoon.tv:8087/streamtest/158-2M/chunks.m3u8"),
        Definition("Aaj Entertainment", "aaj-entertainment-live", "http://175.107.244.52:4456/play/a02z"),
        Definition("InPlus Pakistan", "inplus-pakistan", "https://live.msnetworks.net/in-plus/master.m3u8"),
        Definition("ARY Zindagi", "ary-zindagi-live", "http://103.86.132.58:9981/stream/channelid/2101709770"),
        Definition("Express Entertainment", "express-entertainment-live", "https://live.msnetworks.net/express-ent/master.m3u8"),
        Definition("Hum Sitaray", "hum-sitaray-live", "https://live.msnetworks.net/hum-sitaray/master.m3u8"),
        Definition("PTV Home", "ptv-home", "https://live.msnetworks.net/ptv-home/master.m3u8"),
        Definition("ARY News", "ary-news"),
        Definition("Tamasha Women", "tamasha-women"),
        Definition("Tamasha Life HD", "tamasha-life-hd"),
        Definition("Paigham TV", "paigham-tv", "https://samitaorigin.tangotv.in/PAIGAMTV/SAMITAORIGIN/index.m3u8"),
        Definition("Geo News", "geo-news-live", "https://live.msnetworks.net/geo-news/master.m3u8"),
        Definition("Discovery Channel", "discovery-channel-live"),
        Definition("Minimax", "minimax"),
        Definition("TV One", "tv-one-live", "https://cdn4.mjunoon.tv:8087/streamtest/129H/chunks.m3u8"),
        Definition("Madani Channel", "madani-channel-live", "https://streaming.madanichannel.tv/static/streaming-playlists/hls/b9790f10-cb0d-4e30-82bf-84a756234e58/master.m3u8"),
        Definition("Baby TV", "baby-tv-live"),
        Definition("Discover Pakistan", "discover-pakistan-live", "https://livecdn.live247stream.com/discoverpakistan/web/playlist.m3u8"),
        Definition("Animal Planet", "animal-planet"),
        Definition("A1 TV", "a1-tv-live"),
        Definition("Play TV", "play-tv-live"),
        Definition("8XM", "8xm-live", "https://vodzong.mjunoon.tv:8087/streamtest/8XM-131/playlist.m3u8"),
        Definition("Jalwa TV", "jalwa-tv-live", "https://vodzong.mjunoon.tv:8087/streamtest/JalwaTV-135/live/135M/chunks.m3u8"),
    )

    private val bySlug = requested.associateBy { it.slug }
    private val legacyTamashaNames = mapOf(
        "aur-life-hd" to "Aur Life HD",
        "paigham-tv" to "Paigham TV",
        "madani-channel-live" to "Madani Channel",
    )

    fun definition(slug: String): Definition? = bySlug[slug]
    fun canonicalName(slug: String): String? = bySlug[slug]?.name ?: legacyTamashaNames[slug]
    /** Tamasha is the primary source ONLY when there is no old feed
     * for the channel (9 of the 30 are Tamasha-only). Where an old
     * feed exists it plays first — Tamasha is slower on some networks —
     * and Tamasha is the fallback. */
    fun isPrimary(slug: String): Boolean = slug == "green-entertainment" || bySlug[slug]?.oldUrl.isNullOrBlank()
    fun fallback(slug: String): String {
        val def = bySlug[slug] ?: return ""
        if (slug == "green-entertainment") return def.oldUrl
        return if (def.oldUrl.isBlank()) "" else "tamasha://$slug"
    }
}
