package com.sadique.iptv

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.LruCache
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/**
 * MovieBox movie + series resolver (v2.0.27 adds series).
 *
 * MovieBox is an aggregator: it hosts nothing, it resolves a playable file
 * per title at play time. Its links are signed and expire within hours, so
 * they can never sit in a static M3U file — this client resolves them live,
 * the way the MovieBox app itself does, using the same signed API the
 * open-source MovieBox-TUI client (mesamirh/MovieBox-Tui, v0.1.29)
 * documents. Flow verified live from this sandbox 2026-11-18 (visitor
 * login, search, play-info, details/resourceDetectors).
 *
 * How a movie becomes playable:
 *  1. Visitor login (no account) → JWT, valid 7 days, kept in prefs.
 *  2. Search → subjects (movies + series with hasResource only; adult
 *     and CAM titles filtered out).
 *  3. Details → dubs (Hindi is usually a separate subject), subtitles,
 *     resourceDetectors (the real signed mp4 files, one per resolution).
 *  4. play-info/v2 → DASH manifest (decoded from the signCookie policy) or
 *     a direct file; resource list + resource-position/v2 recovers files
 *     whose listing link is only the placeholder clip.
 *  5. The old resource/play-info endpoints often return a 22-second
 *     "upgrade" placeholder clip (macdn.aoneroom.com/other/…mp4) — those
 *     URLs are filtered out everywhere (isDeprecationNoticeUrl).
 *
 * All requests are signed (HMAC-MD5 x-tr-signature, x-client-token,
 * x-client-build) and rotate across 7 hosts with backoff on 429. All
 * signing/endpoint code lives in this one file, so an API change is a
 * one-file fix.
 *
 * Only HttpURLConnection + org.json + javax.crypto — no new dependency.
 * Every method here is blocking: callers must run it off the main thread.
 */
internal class MovieBox(context: Context) {

    data class Movie(
        val subjectId: String = "",
        val title: String = "",
        val year: String = "",
        val posterUrl: String = "",
        val isHindi: Boolean = false,
        val isSeries: Boolean = false,
        val releaseDate: String = "",
        val genres: Set<String> = emptySet(),
        val channelName: String = "",
    )

    /** One season of a series, with its episodes (titles when the API gives them). */
    data class Season(
        val number: Int,
        val name: String = "",
        val episodes: List<EpisodeRef> = emptyList(),
    ) {
        val episodeCount: Int get() = episodes.size
    }

    data class EpisodeRef(val number: Int, val title: String = "")

    data class Dub(val subjectId: String, val language: String, val label: String)

    data class Subtitle(val name: String, val url: String, val subRipFallback: Boolean = false)

    data class Details(
        val movie: Movie,
        val description: String = "",
        val rating: String = "",
        val director: String = "",
        val stars: String = "",
        val durationSec: Long = 0,
        val genres: List<String> = emptyList(),
        val dubs: List<Dub> = emptyList(),
        val subtitles: List<Subtitle> = emptyList(),
        internal val detectors: JSONArray? = null,
        // Web player slug (last segment of detailUrl, e.g.
        // "the-body-hindi-AMlsju1DK46") — the H5 play endpoint needs
        // it in the Referer header.
        val detailPath: String = "",
        val listedSeasons: List<Season> = emptyList(),
    )

    data class CaptionLookup(val streamId: String, val subjectId: String, val detailPath: String)

    data class MovieStream(
        val url: String,
        val resolution: Int = 0,
        val codec: String = "",
        val sizeBytes: Long = 0,
        val durationSec: Long = 0,
        val headers: Map<String, String> = emptyMap(),
        val isDash: Boolean = false,
        // Play-response stream id (H5 / play-info) — the caption
        // endpoint keys subtitles by it. Empty for detector/resource
        // streams, which have no play id.
        val id: String = "",
        // English subtitle (.srt) URL for this episode/title, fetched
        // from the caption endpoint at resolve time (empty = none).
        val subtitleUrl: String = "",
        val captionLookup: CaptionLookup? = null,
    ) {
        val label: String get() = if (resolution > 0) "${resolution}p" else "Auto"
    }

    /** A title the app refuses to show (adult or CAM). */
    class BlockedException(message: String) : IOException(message)

    private class AuthException(message: String) : IOException(message)
    private class ApiException(message: String) : IOException(message)
    private class HostsExhaustedException(message: String) : IOException(message)

    private val prefs: SharedPreferences =
        context.getSharedPreferences("moviebox", Context.MODE_PRIVATE)
    private val deviceId: String = prefs.getString(KEY_DEVICE_ID, null)
        ?: randomHex(32).also { prefs.edit().putString(KEY_DEVICE_ID, it).apply() }
    private val gaid: String = prefs.getString(KEY_GAID, null)
        ?: randomUuid().also { prefs.edit().putString(KEY_GAID, it).apply() }
    private val spoofedIp: String = randomSpoofedIp()
    // Written from the parallel-fetch pool as well as the caller's thread:
    // volatile so a host/token picked on one thread is visible to the next.
    @Volatile
    private var activeHostIdx = 0
    @Volatile
    private var cachedToken: String? = null

    // Title → subjectId cache: opening details for a home-feed (jw:)
    // movie first searches MovieBox for the title (up to 6 calls), then
    // loads details. The subjectId never changes, so once a title has
    // matched, later opens skip the search entirely (details only).
    // Persisted in the same prefs so it survives restarts.
    private val subjectCache = SubjectIdCache().also { cache ->
        cache.restore(SubjectIdCache.fromJson(prefs.getString(KEY_SUBJECT_CACHE, "").orEmpty()))
    }

    internal fun cachedSubjectId(title: String, year: String, isSeries: Boolean): String? =
        subjectCache.get(title, year, isSeries)

    internal fun cacheSubjectId(title: String, year: String, isSeries: Boolean, subjectId: String) {
        if (subjectId.isBlank()) return
        subjectCache.put(title, year, isSeries, subjectId)
        saveSubjectCache()
    }

    internal fun evictSubjectId(title: String, year: String, isSeries: Boolean) {
        subjectCache.evict(title, year, isSeries)
        saveSubjectCache()
    }

    private fun saveSubjectCache() {
        prefs.edit().putString(KEY_SUBJECT_CACHE, SubjectIdCache.toJson(subjectCache.snapshot())).apply()
    }

    // Details cache: the details response is re-fetched on every episode
    // and resume load, costing a full round on a slow route. The signed
    // detector URLs inside it live for hours, so a 10-minute in-memory
    // copy is safe — and it is never persisted (a restart re-fetches).
    private val detailsCache = LinkedHashMap<String, Pair<Details, Long>>()

    private fun cachedDetails(subjectId: String): Details? {
        synchronized(detailsCache) {
            val (details, at) = detailsCache[subjectId] ?: return null
            if (System.currentTimeMillis() - at > DETAILS_CACHE_TTL_MS) {
                detailsCache.remove(subjectId)
                return null
            }
            return details
        }
    }

    /** Seasons for a series, on the shared fetch pool — resumeMovie
     * starts this before resolving streams so the two run together. */
    internal fun seasonsAsync(subjectId: String): Future<List<Season>> =
        movieBoxFetchPool.submit(Callable<List<Season>> { seasons(subjectId) })

    // ---- Public API (all blocking) ----

    fun search(
        query: String,
        knownTitles: List<Movie>,
        catalogLookup: Boolean = false,
        onFirstPage: ((List<Movie>) -> Unit)? = null,
    ): List<Movie> {
        val term = movieSearchTerm(query)
        val matcher = MovieTitleSearch(term)
        val knownMatches = knownTitles.filter { matcher.browseRelevance(it) > 0 }
        if (knownMatches.isNotEmpty()) onFirstPage?.invoke(knownMatches)
        val all = mutableListOf<Movie>()
        // Pages 1..3 in parallel: on a slow route three sequential calls
        // cost 3x one call's latency; in parallel they cost ~1x. A page
        // that fails contributes nothing; if every page fails and there
        // is no known match, the first error is thrown, as before.
        val (pages, pageError) = fetchAllParallel((1..3).map { page ->
            {
                val results = searchPage(term, page, catalogLookup = catalogLookup)
                if (page == 1 && onFirstPage != null) onFirstPage(matcher.rank(results + knownMatches))
                results
            }
        })
        pages.filterNotNull().forEach { all += it }
        if (all.isEmpty() && knownMatches.isEmpty() && pageError != null) throw pageError
        val hasCloseMatch = (all + knownMatches).any { matcher.relevance(it.title) >= CLOSE_TITLE_MATCH }
        val needsRelated = onFirstPage != null && (all + knownMatches).none {
            it.isHindi && matcher.relevance(it.title) in 1..4
        }
        if (!hasCloseMatch || needsRelated) {
            // The related-term supplements are independent too — fetch
            // them together, but only keep results up to the first one
            // that yields a close match, as the old sequential loop did.
            val (supplements, _) = fetchAllParallel(matcher.relatedTerms().map { related ->
                { searchSupplement(related, catalogLookup) }
            })
            for (supplement in supplements) {
                val related = supplement.orEmpty().filter { matcher.relevance(it.title) > 0 }
                all += related
                if (!needsRelated && related.any { matcher.relevance(it.title) >= CLOSE_TITLE_MATCH }) break
            }
        }
        val closest = matcher.rank(all + knownMatches).firstOrNull()
            ?.takeIf { matcher.relevance(it.title) == CLOSE_TITLE_MATCH }
        val hindiTerm = movieSearchTerm(closest?.title ?: term)
        if (hindiTerm.isNotBlank() && !hindiTerm.equals("hindi", ignoreCase = true) &&
            (all + knownMatches).none { it.isHindi && matcher.relevance(it.title) >= CLOSE_TITLE_MATCH }) {
            all += searchSupplement("$hindiTerm Hindi", catalogLookup).filter { matcher.relevance(it.title) > 0 }
        }
        return matcher.rank(all + knownMatches)
    }

    private fun searchSupplement(query: String, catalogLookup: Boolean): List<Movie> = try {
        searchPage(query, 1, catalogLookup = catalogLookup)
    } catch (_: IOException) {
        emptyList()
    }

    internal fun searchPakistaniShows(query: String, page: Int): List<Movie> = try {
        searchPage(query, page, pakistaniOnly = true)
    } catch (_: IOException) {
        emptyList()
    }

    private fun searchPage(query: String, page: Int, pakistaniOnly: Boolean = false, catalogLookup: Boolean = false): List<Movie> {
        val body = JSONObject().apply {
            put("keyword", query)
            put("page", page)
            put("perPage", 15)
            put("subjectType", if (pakistaniOnly) 2 else 0)
        }.toString()
        val data = request("POST", "$BASE/subject-api/search/v2", body)
        return parseSearchPage(data, pakistaniOnly, catalogLookup)
    }

    internal fun parseSearchPage(data: JSONObject, pakistaniOnly: Boolean, catalogLookup: Boolean): List<Movie> {
        val movies = mutableListOf<Movie>()
        fun addItem(item: JSONObject) {
            val raw = item.optJSONObject("subject") ?: item
            val availability = if (raw.isNull("hasResource")) item.opt("hasResource") else raw.opt("hasResource")
            val movie = parseSearchMovie(raw, availability, catalogLookup) ?: return
            if (!pakistaniOnly || PakistaniDramas.accepts(movie,
                    stringList(raw, "countryName", "country", "countries"),
                    stringList(raw, "audioLanguage", "language", "lanName"))) movies += movie
        }
        for (key in listOf("results", "subjects", "items", "list")) {
            val rows = data.optJSONArray(key) ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val group = row.optJSONArray("subjects")
                if (group == null) addItem(row)
                else for (j in 0 until group.length()) group.optJSONObject(j)?.let(::addItem)
            }
        }
        return movies.distinctBy { it.subjectId }
    }

    fun details(subjectId: String, refresh: Boolean = false): Details {
        if (!refresh) cachedDetails(subjectId)?.let { return it }
        val fresh = loadDetails(subjectId)
        synchronized(detailsCache) {
            detailsCache[subjectId] = fresh to System.currentTimeMillis()
            while (detailsCache.size > MAX_DETAILS_CACHE) detailsCache.remove(detailsCache.keys.first())
        }
        return fresh
    }

    private fun loadDetails(subjectId: String): Details {
        val data = request("GET", "$BASE/subject-api/get?subjectId=${urlEncode(subjectId)}", null)
        val subject = data.optJSONObject("subject") ?: data
        val listedSeasons = listOfNotNull(data.optJSONObject("resource"), subject.optJSONObject("resource"), data, subject)
            .firstNotNullOfOrNull { parseSeasons(it).takeIf { rows -> rows.isNotEmpty() } }.orEmpty()
        val defaultType = if (listedSeasons.isNotEmpty() || subjectId == PakistaniDramas.darENijaat.subjectId) 2L else 1L
        val stype = subject.optLong("subjectType", subject.optLong("stype", defaultType))
        val title = subject.optString("title", "Unknown")
        val genres = stringList(subject, "genre", "genres")
        if (genres.any { isAdultGenre(it) }) {
            throw BlockedException("Ye title dikhaya nahi ja sakta.")
        }
        if (isAdultTitle(title) || isCamTitle(title)) {
            throw BlockedException("Ye title dikhaya nahi ja sakta.")
        }
        val dubs = mutableListOf<Dub>()
        val dubsArr = subject.optJSONArray("dubs")
        if (dubsArr != null) {
            for (i in 0 until dubsArr.length()) {
                val d = dubsArr.optJSONObject(i) ?: continue
                val dubId = idString(d, "subjectId", "id").orEmpty()
                if (dubId.isEmpty()) continue
                val language = d.optString("lanName", d.optString("language", d.optString("lang", "Unknown")))
                val label = d.optString("title", d.optString("name", language))
                dubs += Dub(dubId, language, label)
            }
        }
        val detectors = data.optJSONArray("resourceDetectors")
            ?: subject.optJSONArray("resourceDetectors")
        val subtitles = parseSubtitles(detectors)
        val ratingRaw = subject.opt("imdbRatingValue") ?: subject.opt("rating")
        val rating = when (ratingRaw) {
            is Number -> String.format(Locale.US, "%.1f", ratingRaw.toDouble())
            is String -> ratingRaw
            else -> ""
        }
        val poster = posterUrl(subject)
        // Web player slug (last segment of detailUrl) — the H5 play
        // endpoint used by the web player requires it in the Referer.
        val detailPath = subject.optString("detailUrl", "")
            .substringAfterLast("/").substringBefore("?").trim()
        return Details(
            movie = Movie(
                subjectId = idString(subject, "subjectId", "id") ?: subjectId,
                title = title,
                year = extractYear(subject.optString("releaseDate", subject.optString("year", ""))),
                posterUrl = poster.orEmpty(),
                isHindi = hasHindiAudio(subject, title),
                isSeries = stype == 2L,
                releaseDate = subject.optString("releaseDate"),
            ),
            description = subject.optString("description", subject.optString("intro", "")),
            rating = rating,
            director = subject.optString("director", ""),
            stars = subject.optString("stars", ""),
            durationSec = longValue(subject, "duration"),
            genres = genres,
            dubs = dubs,
            subtitles = subtitles,
            detectors = detectors,
            detailPath = detailPath,
            listedSeasons = listedSeasons,
        )
    }

    /**
     * Resolves playable streams for a movie, best first: resourceDetectors
     * (real signed mp4s) → play-info/v2 (DASH or direct) → resource list
     * with placeholder recovery → H5 play endpoint (the web player's
     * resolver, exactly like series step 5). Movie file requests carry
     * the detail-page Referer, like series — the file CDN refuses
     * requests without one. Entries whose length wildly mismatches the
     * known runtime are dropped when better options exist.
     */
    fun streams(details: Details): List<MovieStream> {
        val found = mutableListOf<MovieStream>()
        val seen = mutableSetOf<String>()
        fun add(stream: MovieStream) {
            if (stream.url.isEmpty() || !stream.url.startsWith("http")) return
            if (isDeprecationNoticeUrl(stream.url)) return
            if (!seen.add(stream.url)) return
            found += stream
        }
        // 1. resourceDetectors — the real signed mp4 files (primary source).
        for (stream in movieDetectorStreams(details.detectors, movieFileReferer(details))) add(stream)
        // 2 + 3 + 4 in parallel — play-info/v2, the resource list and
        // the H5 play endpoint are independent; sequentially they cost
        // 3x one call's latency. Keep the play-info ID even when a
        // detector provides the same video URL.
        val playInfoFuture = movieBoxFetchPool.submit(Callable<List<MovieStream>> { collectPlayInfoStreams(details) })
        val resourceFuture = movieBoxFetchPool.submit(Callable<List<MovieStream>> { collectResourceStreams(details) })
        // H5 play endpoint (the web player's resolver) as a real
        // fallback, exactly like series — v2.0.62: it used to run only
        // when every mobile source failed, but Drishyam's mobile
        // files all fail while still being listed, so H5 never got a
        // chance and every retry was exhausted. Now its files are
        // merged as alternates, so the player falls through to them
        // when the mobile files fail. Runs in parallel, so it adds no
        // latency; a failure returns an empty list.
        val h5Future = if (details.detailPath.isNotBlank()) {
            movieBoxFetchPool.submit(Callable<List<MovieStream>> { h5PlayStreams(details.movie.subjectId, 0, 0, details.detailPath) })
        } else {
            null
        }
        val playInfoStreams = awaitFutureOrNull(playInfoFuture).orEmpty()
        val resourceStreams = awaitFutureOrNull(resourceFuture).orEmpty()
        val h5Streams = h5Future?.let { awaitFutureOrNull(it) }.orEmpty()
        for (stream in playInfoStreams) add(stream)
        for (stream in resourceStreams) add(stream)
        for (stream in h5Streams) add(stream)
        if (found.isEmpty()) return emptyList()
        val runtime = details.durationSec
        val matched = if (runtime > 0) {
            found.filter { it.durationSec <= 0 || (it.durationSec * 2 >= runtime && it.durationSec * 2 <= runtime * 3) }
        } else {
            found
        }
        val usable = if (matched.isNotEmpty()) matched else found
        // Caption lookup from any resolved stream with a play id
        // (play-info or H5) — detectors carry no id, so they are skipped.
        val lookup = captionLookupFor(found, details)
        val captioned = usable.map { it.copy(captionLookup = lookup) }
        return captioned.sortedWith(
            compareByDescending<MovieStream> { it.resolution }
                .thenBy { it.isDash } // direct mp4 before DASH at the same resolution
                .thenByDescending { it.sizeBytes },
        )
    }

    /** play-info/v2 streams for a movie. Best-effort: a failure returns
     * whatever was collected so far (usually empty) — the caller merges
     * it with the other sources, as the old inline block did. */
    private fun collectPlayInfoStreams(details: Details): List<MovieStream> {
        val out = mutableListOf<MovieStream>()
        // Detail-page Referer for the file requests (v2.0.62): the
        // hardcoded STREAM_REFERER was refused for Drishyam, so every
        // play-info file failed and the movie never played.
        val referer = movieFileReferer(details)
        try {
            val playInfo = request(
                "GET",
                "$BASE/subject-api/play-info/v2?subjectId=${urlEncode(details.movie.subjectId)}",
                null,
            )
            val playStreams = playInfo.optJSONArray("streams")
            if (playStreams != null) {
                val displayRes = playInfo.optString("displayResolutions", "")
                for (i in 0 until playStreams.length()) {
                    parsePlayInfoStream(playStreams.optJSONObject(i), displayRes, referer)?.let { out += it }
                }
            }
        } catch (_: IOException) {
            // Best-effort fallback — detectors may already have files.
        }
        return out
    }

    /** Resource-list streams for a movie (+ recovery for placeholder links).
     * Best-effort, as above. */
    private fun collectResourceStreams(details: Details): List<MovieStream> {
        val out = mutableListOf<MovieStream>()
        val referer = movieFileReferer(details)
        try {
            val resData = request(
                "GET",
                "$BASE/subject-api/resource?subjectId=${urlEncode(details.movie.subjectId)}&page=1&perPage=20",
                null,
            )
            val items = resData.optJSONArray("list")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (longValue(item, "se") != 0L || longValue(item, "ep") != 0L) continue
                    val parsed = parseDetectorItem(item, referer)
                    if (parsed != null) {
                        out += parsed
                        continue
                    }
                    // Placeholder link — try to recover the real file.
                    val link = item.optString("resourceLink", item.optString("url", "")).orEmpty()
                    val resourceId = idString(item, "resourceId", "id").orEmpty()
                    if (resourceId.isEmpty() || !isDeprecationNoticeUrl(link)) continue
                    recoverResource(
                        details.movie.subjectId,
                        resourceId,
                        link,
                        longValue(item, "resolution").toInt(),
                        item.optString("codecName", item.optString("codec", "")),
                        longValue(item, "size"),
                        referer = referer,
                    )?.let { out += it }
                }
            }
        } catch (_: IOException) {
            // Best-effort fallback — return what was collected so far.
        }
        return out
    }

    private val captionCache = LruCache<String, Pair<String, Long>>(48)

    /**
     * English subtitle (.srt) for one resolved stream, from the web
     * player's caption endpoint — the same source the website's own
     * player uses (verified live 2026-11-23: The Body S1E1 returns 9
     * captions incl. English). No signing is needed. Returns the
     * subtitle file URL, or null when the title has no English
     * caption (e.g. Overgeared) or the call fails — CC then stays
     * off, as before. The signed URL expires in ~7 days, so it is
     * resolved fresh at resolve time, like the video streams.
     */
    internal fun englishCaptionUrl(lookup: CaptionLookup): String? {
        val (streamId, subjectId, detailPath) = lookup
        // Caption host is vidiomoviebox.xyz, not themoviebox.xyz:
        // themoviebox.xyz resets connections on some networks (the
        // user's browser got ERR_CONNECTION_RESET for it), so the
        // caption fetch always failed there ("Retry"). vidiomoviebox.xyz
        // already serves the H5 play endpoint and answers the caption
        // endpoint with the same English tracks.
        val url = "https://vidiomoviebox.xyz/wefeed-h5api-bff/subject/caption" +
            "?format=MP4&id=${urlEncode(streamId)}&subjectId=${urlEncode(subjectId)}" +
            "&detailPath=${urlEncode(detailPath)}"
        captionCache.get(url)?.let { (cached, timestamp) ->
            if (SystemClock.elapsedRealtime() - timestamp < DETAILS_CACHE_TTL_MS) return cached
        }
        val text = run {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                // Generous timeouts: this fetch is deferred (it runs on
                // a background worker after playback starts), so a longer
                // wait costs nothing — and it lets a slow caption fetch
                // on a slow route succeed instead of timing out on retry.
                connection.connectTimeout = 10000
                connection.readTimeout = 30000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty(
                    "X-Client-Info",
                    "{\"timezone\":\"${java.util.TimeZone.getDefault().id}\"}",
                )
                connection.setRequestProperty("Referer", detailPageUrl(subjectId, detailPath))
                if (connection.responseCode !in 200..299) throw IOException("Caption request failed")
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }
        val captions = try {
            JSONObject(text).optJSONObject("data")?.optJSONArray("captions")
        } catch (error: org.json.JSONException) {
            throw IOException("Invalid caption response", error)
        } ?: return null
        for (i in 0 until captions.length()) {
            val cap = captions.optJSONObject(i) ?: continue
            if (!isEnglishCaption(cap.optString("lan")) && !isEnglishCaption(cap.optString("lanName"))) continue
            val capUrl = cap.optString("url", "").orEmpty()
            if (capUrl.startsWith("https://") || capUrl.startsWith("http://")) {
                captionCache.put(url, capUrl to SystemClock.elapsedRealtime())
                return capUrl
            }
        }
        return null
    }

    /**
     * Attaches the English caption URL to resolved streams. Captions
     * are per-episode — the same subtitles for every quality of the
     * episode — so one caption call for the first stream with an id
     * is enough, and the URL is shared across that title's streams
     * (detector/resource streams have no play id of their own).
     * Best-effort: any failure returns the streams unchanged.
     */
    // ---- Parsing ----

    private fun posterUrl(subject: JSONObject): String {
        fun image(value: Any?): String? {
            val raw = when (value) {
                is String -> value
                is JSONObject -> listOf("url", "thumbnail", "thumbnailUrl", "src").firstNotNullOfOrNull { image(value.opt(it)) }
                else -> null
            }?.trim() ?: return null
            return when {
                raw.startsWith("https://") || raw.startsWith("http://") -> raw
                raw.startsWith("//") -> "https:$raw"
                else -> null
            }
        }
        return listOf("cover", "coverUrl", "poster", "posterUrl", "pic", "thumbnail", "image")
            .firstNotNullOfOrNull { image(subject.opt(it)) }.orEmpty()
    }

    internal fun parseSearchMovie(s: JSONObject?): Movie? =
        parseSearchMovie(s, s?.opt("hasResource"), false)

    private fun parseSearchMovie(s: JSONObject?, availability: Any?, catalogLookup: Boolean): Movie? {
        if (s == null) return null
        val id = idString(s, "subjectId", "id").orEmpty()
        if (id.isEmpty()) return null
        // Movies (subjectType 1) and series (subjectType 2) both show;
        // anything else (shorts, games) is not a title this app plays.
        val stype = s.optLong("subjectType", s.optLong("stype", 1))
        if (stype != 1L && stype != 2L) return null
        // A catalogue detail lookup can confirm a missing flag when the user opens the title.
        // Browsing still requires an affirmative flag. Explicitly unavailable titles stay out.
        val eligible = when (availability) {
            null, JSONObject.NULL -> catalogLookup
            else -> availability.toString().equals("true", ignoreCase = true) || availability.toString() == "1"
        }
        if (!eligible) return null
        val title = s.optString("title", s.optString("name", "")).orEmpty()
        if (title.isEmpty()) return null
        if (isCamTitle(title) || isAdultTitle(title)) return null
        val genres = stringList(s, "genre", "genres")
        if (genres.any { isAdultGenre(it) }) return null
        val year = listOf("releaseDate", "year", "releaseInfo")
            .firstNotNullOfOrNull { key -> extractYear(s.optString(key)).takeIf { it.isNotEmpty() } }.orEmpty()
        val poster = posterUrl(s)
        return Movie(
            subjectId = id,
            title = title,
            year = year,
            posterUrl = poster.orEmpty(),
            isHindi = hasHindiAudio(s, title),
            isSeries = stype == 2L,
            releaseDate = s.optString("releaseDate"),
        )
    }

    private fun hasHindiAudio(subject: JSONObject, title: String): Boolean =
        isHindiMovieTitle(title) || listOf("audioLanguage", "language", "lanName").any { key ->
            stringList(subject, key).any { language ->
                language.equals("Hindi", ignoreCase = true) || language.equals("hi", ignoreCase = true) ||
                    language.equals("hin", ignoreCase = true) || language == "हिंदी" || language == "हिन्दी"
            }
        }

    /** Referer for movie file requests: the detail page, exactly like
     * series — the file CDN refuses requests without one. Null when the
     * title has no detail slug (headers then stay User-Agent only). */
    private fun movieFileReferer(details: Details): String? =
        if (details.detailPath.isBlank()) null
        else detailPageUrl(details.movie.subjectId, details.detailPath)

    /** File-request headers: User-Agent always, plus the detail-page
     * Referer when we have one (the file CDN refuses bare requests). */
    private fun fileHeaders(referer: String?): Map<String, String> =
        if (referer.isNullOrBlank()) mapOf("User-Agent" to USER_AGENT)
        else mapOf("User-Agent" to USER_AGENT, "Referer" to referer)

    internal fun movieDetectorStreams(detectors: JSONArray?, referer: String? = null): List<MovieStream> = buildList {
        if (detectors == null) return@buildList
        for (i in 0 until detectors.length()) {
            val row = detectors.optJSONObject(i) ?: continue
            if (longValue(row, "se") != 0L || longValue(row, "ep") != 0L ||
                isCamTitle(row.optString("title") + " " + row.optString("fileName"))) continue
            val versions = row.optJSONArray("resolutionList")
            if (versions != null) for (j in 0 until versions.length()) {
                parseDetectorItem(versions.optJSONObject(j), referer)?.let { add(it) }
            }
            parseDetectorItem(row, referer)?.let { add(it) }
        }
    }

    private fun parseDetectorItem(item: JSONObject?, referer: String? = null): MovieStream? {
        if (item == null) return null
        // Movies are se 0 / ep 0; skip anything else.
        if (longValue(item, "se") != 0L || longValue(item, "ep") != 0L) return null
        val url = sequenceOf("downloadUrl", "url", "resourceLink").map { item.optString(it).trim() }
            .firstOrNull { (it.startsWith("https://") || it.startsWith("http://")) && !isDeprecationNoticeUrl(it) }
            ?: return null
        val title = item.optString("title") + " " + item.optString("fileName")
        if (isCamTitle(title)) return null
        return MovieStream(
            url = url,
            resolution = longValue(item, "resolution").toInt().takeIf { it > 0 }
                ?: resolutionFromSourceLink(item.optString("resourceLink")),
            codec = item.optString("codecName", item.optString("codec", "")),
            sizeBytes = longValue(item, "size").takeIf { it > 0 } ?: longValue(item, "firstSize"),
            durationSec = longValue(item, "duration"),
            headers = fileHeaders(referer),
        )
    }

    internal fun parseResourceItem(item: JSONObject, referer: String? = null): MovieStream? {
        val url = item.optString("resourceLink", item.optString("url", "")).orEmpty()
        if (url.isEmpty() || isDeprecationNoticeUrl(url)) return null
        val title = item.optString("fileName", item.optString("title", "")).orEmpty()
        if (isCamTitle(title)) return null
        return MovieStream(
            url = url,
            resolution = longValue(item, "resolution").toInt(),
            codec = item.optString("codecName", item.optString("codec", "")),
            sizeBytes = longValue(item, "size"),
            durationSec = longValue(item, "duration"),
            headers = fileHeaders(referer),
        )
    }

    internal fun parsePlayInfoStream(stream: JSONObject?, displayResolutions: String, referer: String? = null): MovieStream? {
        if (stream == null) return null
        val signCookie = stream.optString("signCookie", "").orEmpty()
        val streamUrl = stream.optString("url", "").orEmpty()
        val manifest = resolveDashManifest(signCookie)
        val (url, isDash) = when {
            manifest != null -> manifest to true
            !isDeprecationNoticeUrl(streamUrl) && streamUrl.startsWith("http") -> streamUrl to false
            else -> return null
        }
        val resolutions = stream.optString("resolutions", displayResolutions).orEmpty()
            .split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
        val maxRes = resolutions.maxOrNull() ?: 1080
        // The file CDN refuses bare requests: send the detail-page
        // Referer when the caller has one (movies, v2.0.62 — the
        // hardcoded STREAM_REFERER was refused for Drishyam and the
        // movie never played). Series pass nothing and keep the old
        // STREAM_REFERER, which already works for them.
        val headers = mutableMapOf("Referer" to (referer ?: STREAM_REFERER), "User-Agent" to USER_AGENT)
        if (signCookie.isNotEmpty()) {
            val cleanCookie = signCookie.trimEnd(';').split(';')
                .map { it.trim() }.filter { it.isNotEmpty() }.joinToString("; ")
            headers["Cookie"] = cleanCookie
        }
        return MovieStream(
            url = url,
            resolution = maxRes,
            codec = stream.optString("codecName", stream.optString("codec", "")),
            sizeBytes = longValue(stream, "size"),
            durationSec = longValue(stream, "duration"),
            headers = headers,
            isDash = isDash,
            id = stream.optString("id", "").orEmpty(),
        )
    }

    internal fun recoverResource(
        subjectId: String,
        resourceId: String,
        failUrl: String,
        origResolution: Int,
        origCodec: String,
        origSize: Long,
        season: Int = 0,
        episode: Int = 0,
        referer: String? = null,
    ): MovieStream? {
        val query = listOf(
            "subjectId" to subjectId,
            "resourceId" to resourceId,
            "failUrl" to failUrl,
            "failCode" to "404",
            "resourceNum" to "0",
            "isVip" to "true",
        ).joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }
        val data = try {
            request("GET", "$BASE/subject-api/resource-position/v2?$query", null)
        } catch (_: IOException) {
            return null
        }
        val items = data.optJSONArray("list") ?: return null
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (idString(item, "resourceId", "id").orEmpty() != resourceId) continue
            // Movies are se 0 / ep 0; an episode recovery must match
            // the requested season/episode instead (the old hardcoded
            // 0/0 check rejected every episode recovery).
            if (longValue(item, "se").toInt() != season ||
                longValue(item, "ep").toInt() != episode
            ) continue
            val url = item.optString("resourceLink", item.optString("url", "")).orEmpty()
            if (url.isEmpty() || isDeprecationNoticeUrl(url)) continue
            if (!url.startsWith("http")) continue
            val res = longValue(item, "resolution").toInt()
            return MovieStream(
                url = url,
                // The recovered item may not repeat the metadata — keep the
                // original release's resolution/codec/size as fallback.
                resolution = if (res > 0) res else origResolution,
                codec = item.optString("codecName", item.optString("codec", origCodec)),
                sizeBytes = longValue(item, "size").takeIf { it > 0 } ?: origSize,
                durationSec = longValue(item, "duration"),
                headers = fileHeaders(referer),
            )
        }
        return null
    }

    private fun parseSubtitles(detectors: JSONArray?): List<Subtitle> {
        if (detectors == null) return emptyList()
        val seen = mutableSetOf<String>()
        val out = mutableListOf<Subtitle>()
        for (i in 0 until detectors.length()) {
            val captions = detectors.optJSONObject(i)?.optJSONArray("extCaptions") ?: continue
            for (j in 0 until captions.length()) {
                val cap = captions.optJSONObject(j) ?: continue
                val url = cap.optString("url", "").orEmpty()
                if (url.isEmpty() || "aa348f2541d13ffe" in url) continue
                val size = longValue(cap, "size")
                if (size in 1..50) continue
                val name = cap.optString("lanName", cap.optString("lan", "Unknown"))
                if (name.equals("in", ignoreCase = true) && size <= 100) continue
                if (!seen.add(url)) continue
                out += Subtitle(name, url)
            }
        }
        return out
    }

    // ---- DASH manifest from a signed cookie ----

    private fun resolveDashManifest(signCookie: String): String? {
        for (part in signCookie.split(";")) {
            val trimmed = part.trim()
            val urlPrefixIdx = trimmed.indexOf("urlprefix=")
            if (urlPrefixIdx >= 0) {
                val prefixPart = trimmed.substring(urlPrefixIdx + "urlprefix=".length)
                val b64Token = prefixPart.substringBefore(':').trim()
                val normalized = b64Token.map { when (it) { '-' -> '+'; '_' -> '/'; else -> it } }
                    .joinToString("")
                val decoded = decodeBase64Padded(normalized) ?: continue
                toDashMpd(String(decoded, Charsets.UTF_8))?.let { return it }
            }
            if (trimmed.startsWith("CloudFront-Policy=")) {
                val policyRaw = trimmed.substring("CloudFront-Policy=".length).trim()
                val normalized = policyRaw.map {
                    when (it) { '-' -> '+'; '_' -> '='; '~' -> '/'; else -> it }
                }.joinToString("")
                val decoded = decodeBase64Padded(normalized) ?: continue
                val resource = try {
                    JSONObject(String(decoded, Charsets.UTF_8))
                        .optJSONArray("Statement")?.optJSONObject(0)?.optString("Resource", "")
                } catch (_: Exception) {
                    null
                }.orEmpty()
                if (resource.isNotEmpty()) toDashMpd(resource)?.let { return it }
            }
        }
        return null
    }

    private fun toDashMpd(urlStr: String): String? {
        val base = urlStr.trimEnd('*').trimEnd('/')
        if (base.isEmpty()) return null
        if (!base.startsWith("http://") && !base.startsWith("https://")) return null
        if ("/dash/" !in base) return null
        return "$base/index.mpd"
    }

    private fun decodeBase64Padded(s: String): ByteArray? {
        return try {
            val padded = s + "=".repeat((4 - s.length % 4) % 4)
            Base64.decode(padded, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // ---- Filters ----

    /**
     * The 22-second "upgrade" placeholder clip the old endpoints return
     * instead of the real file. Three known file hashes, the notice name,
     * and the whole macdn /other/ directory are placeholders.
     */
    internal fun isDeprecationNoticeUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return "1c7de0bd3393702d9191801f15f88f8d" in lower ||
            "9a0461bc39da389663bf3dbb17091d3f" in lower ||
            "b164fbfb4347792950bdfbfb563d39d9" in lower ||
            "/notice.mp4" in lower ||
            ("macdn.aoneroom.com" in lower && "/other/" in lower)
    }

    internal fun isCamTitle(title: String): Boolean = CAM_TITLE_REGEX.containsMatchIn(title)

    private fun isAdultTitle(title: String): Boolean = ADULT_TITLE_REGEX.containsMatchIn(title)

    private fun isAdultGenre(genre: String): Boolean {
        val g = genre.lowercase(Locale.US).trim()
        return g in ADULT_GENRES || "adult" in g || "erotic" in g || "porn" in g
    }

    // ---- Session (visitor JWT, 7 days) ----

    private fun loadSession(): Boolean {
        val token = prefs.getString(KEY_TOKEN, null).orEmpty()
        if (token.isBlank()) return false
        val exp = prefs.getLong(KEY_TOKEN_EXP, 0)
        val created = prefs.getLong(KEY_TOKEN_CREATED, 0)
        val now = System.currentTimeMillis() / 1000
        val valid = if (exp > 0) now + 60 < exp else now < created + 7 * 24 * 3600
        if (!valid) return false
        cachedToken = token
        return true
    }

    private fun saveSession(token: String) {
        val exp = parseJwtExp(token)
        val now = System.currentTimeMillis() / 1000
        prefs.edit()
            .putString(KEY_TOKEN, token)
            .putLong(KEY_TOKEN_EXP, exp)
            .putLong(KEY_TOKEN_CREATED, now)
            .apply()
        cachedToken = token
    }

    private fun clearSession() {
        cachedToken = null
        prefs.edit()
            .remove(KEY_TOKEN).remove(KEY_TOKEN_EXP).remove(KEY_TOKEN_CREATED)
            .apply()
    }

    private fun ensureToken(): String {
        if (cachedToken.isNullOrBlank() && !loadSession()) {
            val data = requestHosts("POST", "$BASE/user-api/visitor-login", "{}", null)
            val token = data.optString("token").orEmpty()
            if (token.isBlank()) throw IOException("MovieBox login failed: no token.")
            saveSession(token)
        }
        return cachedToken!!
    }

    private fun parseJwtExp(token: String): Long {
        return try {
            val parts = token.split(".")
            if (parts.size < 2) return 0
            val payload = String(Base64.decode(parts[1], Base64.URL_SAFE), Charsets.UTF_8)
            JSONObject(payload).optLong("exp", 0)
        } catch (_: Exception) {
            0
        }
    }

    // ---- Signed requests with host rotation ----

    internal fun request(method: String, path: String, body: String?): JSONObject {
        val token = ensureToken()
        try {
            return requestHosts(method, path, body, token)
        } catch (e: AuthException) {
            // Bad/expired token (HTTP 401 or API code 441) — one fresh login.
            clearSession()
            return requestHosts(method, path, body, ensureToken())
        } catch (e: HostsExhaustedException) {
            // A dead token can look like dead hosts (every host 403s) — one
            // fresh login before giving up.
            clearSession()
            return requestHosts(method, path, body, ensureToken())
        }
    }

    private fun requestHosts(
        method: String,
        path: String,
        body: String?,
        token: String?,
    ): JSONObject {
        val startIdx = activeHostIdx
        var backoffMs = 50L
        var lastError: String? = null
        for (i in HOSTS.indices) {
            if (i > 0) {
                Thread.sleep(backoffMs)
                backoffMs = 50L
            }
            val idx = (startIdx + i) % HOSTS.size
            val url = HOSTS[idx] + path
            try {
                val (status, headers, text) = httpCall(method, url, body, token)
                absorbXUser(headers)
                if (status in RETRY_STATUSES) {
                    activeHostIdx = (idx + 1) % HOSTS.size
                    if (status == 429) {
                        backoffMs = headers["retry-after"]?.toLongOrNull()
                            ?.let { (it * 1000).coerceAtMost(3000) } ?: 400L
                    }
                    lastError = "HTTP $status"
                    continue
                }
                if (status == 401) throw AuthException("HTTP 401")
                if (status !in 200..299) throw ApiException("MovieBox HTTP $status")
                activeHostIdx = idx
                val json = JSONObject(text)
                val code = json.optInt("code", 0)
                if (code == 441) throw AuthException("API code 441")
                if (code != 0) throw ApiException("MovieBox error $code: ${json.optString("message")}")
                return json.optJSONObject("data") ?: json
            } catch (e: AuthException) {
                throw e
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                lastError = e.message
                activeHostIdx = (idx + 1) % HOSTS.size
                continue
            } catch (e: Exception) {
                // Bad JSON from this host — try the next one.
                lastError = e.message
                activeHostIdx = (idx + 1) % HOSTS.size
                continue
            }
        }
        throw HostsExhaustedException("MovieBox: all hosts failed ($lastError)")
    }

    private fun httpCall(
        method: String,
        url: String,
        body: String?,
        token: String?,
    ): Triple<Int, Map<String, String>, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 8000
        connection.readTimeout = 15000
        connection.instanceFollowRedirects = true
        for ((key, value) in signedHeaders(method, url, body, token)) {
            connection.setRequestProperty(key, value)
        }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val status = connection.responseCode
        val headers = connection.headerFields.entries
            .filter { it.key != null }
            .associate { it.key.lowercase(Locale.US) to (it.value.firstOrNull().orEmpty()) }
        val text = try {
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            stream?.use { readCapped(it, MAX_RESPONSE_BYTES) }.orEmpty()
        } catch (_: IOException) {
            ""
        } finally {
            connection.disconnect()
        }
        return Triple(status, headers, text)
    }

    private fun absorbXUser(headers: Map<String, String>) {
        val raw = headers["x-user"].orEmpty()
        if (raw.isEmpty()) return
        val token = try {
            JSONObject(raw).optString("token", "")
        } catch (_: Exception) {
            ""
        }
        if (token.isNotEmpty() && token != cachedToken) saveSession(token)
    }

    private fun readCapped(stream: InputStream, maxBytes: Int): String {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (out.size() + count > maxBytes) {
                out.write(buffer, 0, (maxBytes - out.size()).coerceAtLeast(0))
                break
            }
            out.write(buffer, 0, count)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    // ---- Request signing (single place — an API change is a one-file fix) ----

    private fun signedHeaders(
        method: String,
        url: String,
        body: String?,
        token: String?,
    ): Map<String, String> {
        val ts = System.currentTimeMillis()
        val clientToken = "$ts,${md5Hex(ts.toString().reversed().toByteArray(Charsets.UTF_8))}"
        val buildTag = buildTag(ts)
        val signature = sign(method, url, body, ts)
        val headers = mutableMapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "Connection" to "keep-alive",
            "x-client-token" to clientToken,
            "x-tr-signature" to signature,
            "x-client-build" to buildTag,
            "x-client-info" to clientInfoJson(buildTag),
            "x-client-status" to "0",
            "x-forwarded-for" to spoofedIp,
        )
        if (!token.isNullOrBlank()) headers["Authorization"] = "Bearer $token"
        return headers
    }

    private fun clientInfoJson(buildTag: String): String =
        "{\"package_name\":\"com.community.oneroom\",\"version_name\":\"3.0.03.0529.03\"," +
            "\"version_code\":50020044,\"os\":\"android\",\"os_version\":\"11\",\"install_ch\":\"ps\"," +
            "\"device_id\":\"$deviceId\",\"install_store\":\"ps\",\"gaid\":\"$gaid\",\"brand\":\"Redmi\"," +
            "\"model\":\"2201117TY\",\"system_language\":\"en\",\"net\":\"NETWORK_WIFI\",\"region\":\"US\"," +
            "\"timezone\":\"Asia/Kolkata\",\"sp_code\":\"40401\",\"X-Play-Mode\":\"2\"," +
            "\"X-Client-Build\":\"$buildTag\"}"

    private fun sign(method: String, url: String, body: String?, ts: Long): String {
        val canonical = canonicalString(method, url, body, ts)
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(SECRET_BYTES, "HmacMD5"))
        val sig = Base64.encodeToString(
            mac.doFinal(canonical.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP,
        )
        return "$ts|2|$sig"
    }

    private fun canonicalString(method: String, url: String, body: String?, ts: Long): String {
        val (path, query) = try {
            val uri = URI(url)
            uri.rawPath.orEmpty() to uri.rawQuery.orEmpty()
        } catch (_: Exception) {
            url to ""
        }
        val sorted = sortedQuery(query)
        val canonicalUrl = if (sorted.isEmpty()) path else "$path?$sorted"
        val (bodyHash, bodyLength) = if (body != null) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val truncated = if (bytes.size > 102400) bytes.copyOf(102400) else bytes
            md5Hex(truncated) to bytes.size.toString()
        } else {
            "" to ""
        }
        return listOf(
            method.uppercase(Locale.US),
            "application/json",
            "application/json",
            bodyLength,
            ts.toString(),
            bodyHash,
            canonicalUrl,
        ).joinToString("\n")
    }

    private fun sortedQuery(rawQuery: String): String {
        if (rawQuery.isEmpty()) return ""
        return rawQuery.split("&").mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq < 0) return@mapNotNull null
            urlDecode(part.substring(0, eq)) to urlDecode(part.substring(eq + 1))
        }.sortedBy { it.first }.joinToString("&") { (k, v) -> "$k=$v" }
    }

    private fun buildTag(ts: Long): String {
        val stamp = "${ts / 1000}${String.format(Locale.US, "%03d", ts % 1000)}000${Random.nextInt(1000)}"
        val hash = md5Hex((CERT_SHA256 + "oneroom" + stamp).toByteArray(Charsets.UTF_8))
        return "$stamp.$hash"
    }

    private fun md5Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return digest.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
    }

    // ---- Small helpers ----

    internal fun idString(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = when (val raw = obj.opt(key)) {
                is String -> raw
                is Number -> raw.toString()
                else -> continue
            }
            if (value.isNotEmpty()) return value
        }
        return null
    }

    internal fun longValue(obj: JSONObject, key: String): Long {
        if (!obj.has(key) || obj.isNull(key)) return 0
        return when (val raw = obj.opt(key)) {
            is Number -> raw.toLong()
            is String -> raw.toLongOrNull() ?: 0
            else -> 0
        }
    }

    private fun stringList(obj: JSONObject, vararg keys: String): List<String> {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val arr = obj.optJSONArray(key)
            if (arr != null) {
                val out = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").orEmpty()
                    if (value.isNotEmpty()) out += value
                }
                return out
            }
            val str = obj.optString(key, "").orEmpty()
            if (str.isNotEmpty()) return str.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
        return emptyList()
    }

    private fun extractYear(value: String): String =
        Regex("(19|20)\\d\\d").find(value)?.value.orEmpty()

    private fun resolutionFromSourceLink(link: String): Int {
        val upper = link.uppercase(Locale.US)
        var idx = upper.indexOf('P')
        while (idx >= 0) {
            var start = idx
            while (start > 0 && upper[start - 1].isDigit()) start--
            val digits = upper.substring(start, idx)
            if (digits.length in 3..4) return digits.toIntOrNull() ?: 0
            idx = upper.indexOf('P', idx + 1)
        }
        return 0
    }

    internal fun urlEncode(value: String): String = try {
        URLEncoder.encode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun urlDecode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun randomHex(len: Int): String {
        val chars = "0123456789abcdef"
        return (1..len).map { chars[Random.nextInt(16)] }.joinToString("")
    }

    private fun randomUuid(): String =
        "${randomHex(8)}-${randomHex(4)}-${randomHex(4)}-${randomHex(4)}-${randomHex(12)}"

    private fun randomSpoofedIp(): String {
        val prefixes = arrayOf(
            "103.241", "49.36", "117.195", "106.198", "122.162",
            "157.32", "182.70", "103.58", "27.60", "59.90",
        )
        return "${prefixes[Random.nextInt(prefixes.size)]}.${Random.nextInt(1, 254)}.${Random.nextInt(1, 254)}"
    }

    companion object {
        private const val STREAM_REFERER = "https://sportslive.wine"
        private const val CERT_SHA256 =
            "03d4b741632d136bc23e2de4c6adcdb7712f1980b619c183221801730bbd0410"
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val KEY_TOKEN = "mb_token"
        private const val KEY_TOKEN_EXP = "mb_token_exp"
        private const val KEY_TOKEN_CREATED = "mb_token_created"
        private const val KEY_DEVICE_ID = "mb_device_id"
        private const val KEY_GAID = "mb_gaid"
        private const val KEY_SUBJECT_CACHE = "mb_subject_cache"
        private const val DETAILS_CACHE_TTL_MS = 10L * 60 * 1000
        private const val MAX_DETAILS_CACHE = 20
        private val HOSTS = arrayOf(
            "https://api6.aoneroom.com",
            "https://api5.aoneroom.com",
            "https://api4.aoneroom.com",
            "https://api4sg.aoneroom.com",
            "https://api3.aoneroom.com",
            "https://api6sg.aoneroom.com",
            "https://api.inmoviebox.com",
        )
        private val RETRY_STATUSES = setOf(403, 406, 407, 429, 500, 502, 503, 504)
        // HMAC-MD5 key, from the canonical MovieBox-TUI client
        // (mesamirh/MovieBox-Tui) — the same 30-byte secret in both repos.
        private val SECRET_BYTES = byteArrayOf(
            0xef.toByte(), 0xa8.toByte(), 0x91.toByte(), 0x97.toByte(),
            0x4e.toByte(), 0xec.toByte(), 0xd3.toByte(), 0x14.toByte(),
            0x8d.toByte(), 0xf6.toByte(), 0x3a.toByte(), 0xa6.toByte(),
            0x11.toByte(), 0x60.toByte(), 0x2d.toByte(), 0xef.toByte(),
            0xd1.toByte(), 0x01.toByte(), 0x25.toByte(), 0x9b.toByte(),
            0xa5.toByte(), 0x21.toByte(), 0x02.toByte(), 0x2c.toByte(),
            0x57.toByte(), 0xae.toByte(), 0x05.toByte(), 0x66.toByte(),
            0xbd.toByte(), 0x8e.toByte(),
        )
        fun blockedCatalogTitle(title: String) = CAM_TITLE_REGEX.containsMatchIn(title) || ADULT_TITLE_REGEX.containsMatchIn(title)

        private val ADULT_GENRES =
            setOf("adult", "erotic", "erotica", "porn", "pornography", "xxx", "hentai")
        private val CAM_TITLE_REGEX = Regex(
            "(?i)\\b(cam|hdcam|hdts|hd-ts|camrip|cam-rip|tsrip|telesync|telecine|hdtc|predvd)\\b" +
                "|\\bhd\\s*-?\\s*cam\\b",
        )
        private val ADULT_TITLE_REGEX = Regex(
            "(?i)\\b(xxx|porn|porno|erotic|erotica|hentai)\\b|\\bsex\\s+tape\\b|18\\+",
        )
    }
}

/** Shared pool for parallel MovieBox fetches (search pages, play-info +
 * resource list, episode resource pages). One pool for every MovieBox
 * instance — the app holds two — so at most 4 fetch threads exist. */
internal val movieBoxFetchPool: ExecutorService = Executors.newFixedThreadPool(4)

/** Runs the given fetches in parallel on [movieBoxFetchPool] and returns
 * their results in order, plus the first IOException if any fetch failed.
 * A failed fetch contributes null — callers decide whether that is an
 * error (search throws when every page failed and nothing is known).
 * An interrupted wait is reported as an IOException so callers' existing
 * catch blocks handle it. */
internal fun <T> fetchAllParallel(tasks: List<() -> T>): Pair<List<T?>, IOException?> {
    val futures = tasks.map { task -> movieBoxFetchPool.submit(Callable<T> { task() }) }
    val results = mutableListOf<T?>()
    var firstError: IOException? = null
    for (future in futures) {
        try {
            results += future.get()
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is IOException) {
                if (firstError == null) firstError = cause
                results += null
            } else if (cause is RuntimeException) {
                throw cause
            } else {
                results += null
            }
        } catch (_: CancellationException) {
            results += null
        } catch (e: InterruptedException) {
            for (pending in futures) pending.cancel(true)
            Thread.currentThread().interrupt()
            throw IOException("Interrupted", e)
        }
    }
    return results to firstError
}

/** Awaits one fetch-pool future with fetchAllParallel's per-task rule:
 * an IOException inside the task contributes null instead of failing
 * the whole resolve. */
internal fun <T> awaitFutureOrNull(future: Future<T>): T? {
    return try {
        future.get()
    } catch (e: ExecutionException) {
        if (e.cause is RuntimeException) throw e.cause as RuntimeException
        null
    } catch (_: CancellationException) {
        null
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("Interrupted", e)
    }
}

internal fun captionLookupFor(streams: List<MovieBox.MovieStream>, details: MovieBox.Details): MovieBox.CaptionLookup? {
    val id = streams.firstOrNull { it.id.isNotBlank() && it.id != "null" }?.id ?: return null
    if (details.detailPath.isBlank()) return null
    return MovieBox.CaptionLookup(id, details.movie.subjectId, details.detailPath)
}


/** In-memory title → subjectId map with a size cap (oldest evicted first).
 * The key keeps the language tag — "The Body [Hindi]" and "[English]"
 * are different subjects — so it must NOT use movieSearchTerm, which
 * strips language tags. Pure logic, no Context, so it is unit-testable. */
internal class SubjectIdCache(private val maxSize: Int = 100) {
    private val map = LinkedHashMap<String, String>()

    @Synchronized
    fun get(title: String, year: String, isSeries: Boolean): String? =
        map[cacheKey(title, year, isSeries)]

    @Synchronized
    fun put(title: String, year: String, isSeries: Boolean, subjectId: String) {
        map[cacheKey(title, year, isSeries)] = subjectId
        while (map.size > maxSize) map.remove(map.keys.first())
    }

    @Synchronized
    fun evict(title: String, year: String, isSeries: Boolean) {
        map.remove(cacheKey(title, year, isSeries))
    }

    @Synchronized
    fun snapshot(): Map<String, String> = map.toMap()

    @Synchronized
    fun restore(entries: Map<String, String>) {
        map.clear()
        for ((key, value) in entries) {
            if (map.size >= maxSize) break
            if (key.isNotEmpty() && value.isNotEmpty()) map[key] = value
        }
    }

    companion object {
        fun cacheKey(title: String, year: String, isSeries: Boolean): String {
            val normalized = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
            return "$normalized|$year|${if (isSeries) "series" else "movie"}"
        }

        fun toJson(entries: Map<String, String>): String = JSONObject(entries).toString()

        fun fromJson(text: String): Map<String, String> {
            if (text.isBlank()) return emptyMap()
            return try {
                val json = JSONObject(text)
                val out = LinkedHashMap<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = json.optString(key, "")
                    if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
                }
                out
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }
}

// Top-level (package) scope: MovieBoxFeeds / MovieBoxSeries use these bare.
// Companion-object members are NOT visible bare from extension functions in
// other files (CI: unresolved references). Private consts stay in the companion.
internal const val BASE = "/wefeed-mobile-bff"
internal const val USER_AGENT =
    "com.community.oneroom/50020044 (Linux; U; Android 11; en_US; " +
        "2201117TY; Build/RP1A.200720.011; Cronet/135.0.7012.3)"

/**
 * Detail-page URL of a title — the Referer a phone browser sends
 * when its <video> element fetches a file (series file requests)
 * and when the web player loads captions. Shared so the format
 * stays identical everywhere.
 */
internal fun detailPageUrl(subjectId: String, detailPath: String): String =
    "https://themoviebox.xyz/movies/$detailPath?id=$subjectId&type=/movie/detail&detailSe=&detailEp=&lang=en"
