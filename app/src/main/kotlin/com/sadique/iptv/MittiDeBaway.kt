package com.sadique.iptv

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.net.HttpURLConnection
import java.net.URL

/** Official Green TV episode catalogue. Videos stay on Green TV's YouTube player. */
internal class MittiDeBawayStore(context: Context) {
    data class Episode(val number: Int, val videoId: String, val date: String = "")

    private val prefs = context.getSharedPreferences("mitti_de_baway", Context.MODE_PRIVATE)
    @Volatile private var list = merge(BUNDLED, readSaved())

    fun episodes(): List<Episode> = list
    fun episode(number: Int): Episode? = list.firstOrNull { it.number == number }

    fun position(number: Int): Pair<Long, Long> =
        (prefs.getLong("pos_$number", 0L) to prefs.getLong("dur_$number", 0L))

    fun savePosition(number: Int, positionMs: Long, durationMs: Long) {
        if (number <= 0 || positionMs < 0 || durationMs <= 0) return
        prefs.edit().putLong("pos_$number", positionMs.coerceAtMost(durationMs))
            .putLong("dur_$number", durationMs).apply()
    }

    /** A throttled official YouTube channel RSS check; failed requests keep the bundled list. */
    @Synchronized fun refreshIfDue(): Boolean {
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_check", 0L) < CHECK_INTERVAL_MS) return false
        prefs.edit().putLong("last_check", now).apply()
        val connection = URL("https://www.youtube.com/feeds/videos.xml?channel_id=$CHANNEL_ID")
            .openConnection() as HttpURLConnection
        val additions = try {
            connection.connectTimeout = 4500
            connection.readTimeout = 6000
            connection.setRequestProperty("User-Agent", "IPTV/2.0 (Android)")
            connection.inputStream.use(::readFeed)
        } finally { connection.disconnect() }
        val updated = merge(list, additions)
        if (updated == list) return false
        list = updated
        val saved = JSONArray()
        updated.forEach { saved.put(JSONObject().put("n", it.number).put("id", it.videoId).put("date", it.date)) }
        prefs.edit().putString("episodes", saved.toString()).apply()
        return true
    }

    private fun readSaved(): List<Episode> = runCatching {
        val rows = JSONArray(prefs.getString("episodes", "[]"))
        (0 until rows.length()).mapNotNull { i ->
            rows.optJSONObject(i)?.let { Episode(it.optInt("n"), it.optString("id"), it.optString("date")) }
        }
    }.getOrDefault(emptyList())

    private fun readFeed(input: java.io.InputStream): List<Episode> {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(input, "UTF-8")
        val result = mutableListOf<Episode>()
        var event = parser.eventType
        var videoId = ""
        var title = ""
        var date = ""
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "entry") {
                videoId = ""; title = ""; date = ""
            } else if (event == XmlPullParser.START_TAG) {
                when (parser.name.substringAfter(':')) {
                    "videoId" -> videoId = parser.nextText().trim()
                    "title" -> title = parser.nextText().trim()
                    "published" -> date = parser.nextText().take(10)
                }
            } else if (event == XmlPullParser.END_TAG && parser.name == "entry") {
                // Green TV also publishes teasers titled with the episode
                // number; those are not full episodes and must not appear as
                // playable entries in the series list.
                val number = if (PROMOTIONAL_TITLE.containsMatchIn(title)) null
                    else EPISODE_TITLE.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (number != null && number > 0 && videoId.matches(VIDEO_ID)) {
                    result += Episode(number, videoId, date)
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun merge(first: List<Episode>, second: List<Episode>) =
        (first + second).filter { it.number > 0 && it.videoId.matches(VIDEO_ID) }
            .distinctBy { it.number }.sortedBy { it.number }

    companion object {
        const val SUBJECT_ID = "green:mitti-de-baway"
        const val POSTER = "https://i.ytimg.com/vi/P4zyZAl30To/hqdefault.jpg"
        const val CHANNEL_ID = "UCF2ltLX1dnPa6-L1paPaMzw"
        private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        private val EPISODE_TITLE = Regex("(?i)mitti\\s+de\\s+baway\\b[\\s|:—–-]*(?:episode|ep\\.?)[\\s#.:_-]*0*(\\d+)")
        private val PROMOTIONAL_TITLE = Regex("(?i)\\b(teaser|promo|trailer|first look|behind the scenes|ost)\\b")
        private val BUNDLED = listOf(
            Episode(1, "P4zyZAl30To", "2026-09-23"), Episode(2, "sEms255DVP8", "2026-09-24"),
            Episode(3, "uWYuQN7kc1I", "2026-09-30"), Episode(4, "6kITzssrw-g", "2026-10-01"),
            Episode(5, "-kB2fiiVslc", "2026-10-07"), Episode(6, "ptDYBfgtUiE", "2026-10-08"),
            Episode(7, "RbIzLXj8jX0", "2026-10-14"), Episode(8, "dgV7wo5hcqE", "2026-10-15"),
            Episode(9, "w5mgqV7uoc0", "2026-10-21"), Episode(10, "X_pQL6wtoy0", "2026-10-22"),
            Episode(11, "Kf2sbyyKaZs", "2026-10-28"), Episode(12, "nemL6kplRlc", "2026-10-29"),
            Episode(13, "UFGwY9o1dm8", "2026-11-04"), Episode(14, "sZN5J633c5M", "2026-11-05"),
            Episode(15, "A3LjSCworSg", "2026-11-11"), Episode(16, "aW8j09SyRVk", "2026-11-12"),
            Episode(17, "e6JvNMtkCkk", "2026-11-18"), Episode(18, "nIpsJ6Po_gs", "2026-11-19"),
            Episode(19, "md6BXFVVmrg", "2026-11-25"), Episode(20, "8WUSYVjWYUM", "2026-11-26"),
            Episode(21, "APtuFJH0hgU", "2026-12-02"), Episode(22, "ZZXlcWxVg1U", "2026-12-03"),
        )
    }
}

/** TV Shows begins with the requested drama and its complete episode list. */
internal fun MainActivity.renderMittiDeBawaySection() {
    val previousFocus = movieResults.findFocus()?.let { movieBrowsePosition(it) }
    movieResults.removeAllViews()
    movieStatus.text = "Pakistani dramas · Mitti De Baway · ${mittiDeBawayStore.episodes().size} episodes"
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = rowBackground(false)
    }
    header.addView(posterTile(MittiDeBawayStore.POSTER, "Mitti De Baway", subjectId = MittiDeBawayStore.SUBJECT_ID,
        isSeries = true, imageSize = dp(82)), LinearLayout.LayoutParams(dp(82), dp(62)))
    val title = column().apply {
        addView(label("Mitti De Baway", 17, textColor).apply { setTypeface(null, android.graphics.Typeface.BOLD) })
        addView(label("Green TV · Urdu · English CC · 1080p when available", 12, muted))
        addView(label("Episodes update automatically when Green TV publishes a new one", 11, muted))
    }
    header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    movieResults.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    movieResults.addView(sectionLabel("All Episodes"))

    val rows = mutableListOf<View>()
    for (episode in mittiDeBawayStore.episodes().asReversed()) {
        val (savedPosition, savedDuration) = mittiDeBawayStore.position(episode.number)
        val progress = if (savedDuration > 0) (savedPosition * 100 / savedDuration).toInt().coerceIn(0, 100) else 0
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            id = View.generateViewId()
            tag = "mitti-episode:${episode.number}"
            isFocusable = true
            isClickable = true
            minimumHeight = dp(56)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = rowBackground(false)
            setOnFocusChangeListener { _, focus -> if (!isTv) animateFocusScale(this, focus) }
            setOnClickListener {
                val (latestPosition, latestDuration) = mittiDeBawayStore.position(episode.number)
                val latestProgress = if (latestDuration > 0)
                    (latestPosition * 100 / latestDuration).toInt().coerceIn(0, 100) else 0
                val resumeAt = if (latestProgress in 1..94) latestPosition else 0L
                playMittiEpisode(episode, resumeAt)
            }
            contentDescription = "Mitti De Baway episode ${episode.number}" +
                if (progress in 1..94) ", resume ${formatTime(savedPosition)}" else ""
        }
        row.addView(label("E${episode.number}", 15, textColor).apply {
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(54), -2))
        val details = column()
        val action = when {
            progress in 1..94 -> "Resume from ${formatTime(savedPosition)}"
            progress >= 95 -> "Watched · play again"
            else -> "Full episode · English CC · up to 1080p"
        }
        details.addView(label("Episode ${episode.number}  ·  ${episode.date.ifBlank { "Green TV" }}", 14, textColor))
        details.addView(label(action, 11, muted))
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            this.progress = progress
            progressTintList = android.content.res.ColorStateList.valueOf(cyan)
            visibility = if (progress > 0) View.VISIBLE else View.GONE
        }
        details.addView(bar, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(3) })
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        row.addView(label("▶", 16, cyan).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(34), -2))
        rows += row
        movieResults.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(5)
        })
    }
    if (isTv) {
        rows.forEachIndexed { index, row ->
            row.nextFocusUpId = rows.getOrNull(index - 1)?.id ?: firstMoviesTabChipId()
            row.nextFocusDownId = rows.getOrNull(index + 1)?.id ?: rows.lastOrNull()?.id ?: row.id
        }
        linkMoviesTabFocus()
    }
    val otherShows = dramaCatalog.shows.filterNot { it.subjectId == "pkd:mitti-de-baway" }
    if (otherShows.isNotEmpty()) {
        movieResults.addView(sectionLabel("More Pakistani Dramas"), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(12)
        })
        val grid = addMovieGrid(otherShows.latestFirst(), rows.lastOrNull() ?: moviesTabRow.findViewWithTag(moviesTab))
        if (isTv && rows.isNotEmpty() && grid.childCount > 0) {
            rows.last().nextFocusDownId = grid.getChildAt(0).id
        }
    }
    if (previousFocus != null) restoreMovieBrowseFocus(previousFocus)
    refreshMittiEpisodesInBackground()
}

internal fun MainActivity.refreshMittiEpisodesInBackground() {
    mainHandler.removeCallbacks(mittiFeedRefreshRunnable)
    mainHandler.postDelayed(mittiFeedRefreshRunnable, 6 * 60 * 60 * 1000L)
    if (mittiEpisodeRefreshPending) return
    mittiEpisodeRefreshPending = true
    Thread({
        val changed = runCatching { mittiDeBawayStore.refreshIfDue() }.getOrDefault(false)
        runOnUiThread {
            mittiEpisodeRefreshPending = false
            if (changed && moviesOpen && moviesTab == MoviesTab.SHOWS && playingMittiEpisode == null) {
                renderMittiDeBawaySection()
            }
        }
    }, "mitti-episode-feed").apply { isDaemon = true; start() }
}

/** Start one official Green TV embed in the app player, restoring the selected episode's position. */
internal fun MainActivity.playMittiEpisode(episode: MittiDeBawayStore.Episode, positionMs: Long = 0L) {
    saveMovieProgress()
    movieResumeRequest++
    stopPlayback()
    movieEnded = false
    selected = null
    val movie = MovieBox.Movie(
        subjectId = MittiDeBawayStore.SUBJECT_ID,
        title = "Mitti De Baway",
        year = "2026",
        posterUrl = MittiDeBawayStore.POSTER,
        isSeries = true,
        channelName = "Green TV",
    )
    playingMovie = movie
    playingMittiEpisode = episode
    currentPlayTitle = movie.title
    playingEpisodeSeason = 1
    playingEpisodeEpisode = episode.number
    playingSeriesSeasons = emptyList()
    playingMovieUrl = "yt-mitti:${episode.videoId}"
    playingMovieHeaders = emptyMap()
    savedMoviePosition = positionMs
    ytPositionMs = positionMs
    ytDurationMs = 0L
    ytIsPlaying = true
    ytSeekOnReadyMs = positionMs
    seekable = true
    movieProgressTick = 0
    videoOptions = emptyList()
    selectedVideoIndex = -1
    currentMovieStreams = emptyList()
    currentSubtitle = null
    playingDubs = emptyList()
    subtitlesEnabled = true
    status.text = "Green TV se episode load ho raha hai…"
    playPauseButton.setImageResource(R.drawable.ic_pause)
    updateFavoriteButton()
    applyControlVisibility()
    setMovieMeta(movie, 1, episode.number)
    playEmbed("yt-mitti:${episode.videoId}", loop = false)
    updateBrowseVisibility()
    updateMiniPlayerLayout()
    startSeekUpdates()
    showPlayerControls()
    if (isTv) applyFullScreen(true)
    else if (fullScreen) applyFullScreen(true)
    if (isTv || isLandscape) playPauseButton.requestFocus()
}

internal fun MainActivity.moviePositionMs(): Long =
    if (playingMittiEpisode != null) ytPositionMs else playerController?.position() ?: 0L

internal fun MainActivity.movieDurationMs(): Long =
    if (playingMittiEpisode != null) ytDurationMs else playerController?.duration() ?: 0L

internal fun MainActivity.seekMittiTo(positionMs: Long) {
    val duration = ytDurationMs
    ytPositionMs = positionMs.coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
    web?.evaluateJavascript("window.iptvPlayer && window.iptvPlayer.seekTo(${ytPositionMs / 1000.0}, true)", null)
}

internal fun MainActivity.setMittiCaptionState(enabled: Boolean) {
    val command = if (enabled) {
        "window.iptvPlayer && window.iptvPlayer.setOption('captions','track',{languageCode:'en'})"
    } else {
        "window.iptvPlayer && window.iptvPlayer.setOption('captions','track',{})"
    }
    web?.evaluateJavascript(command, null)
}

internal fun MainActivity.onMittiEmbedReady() {
    if (playingMittiEpisode == null) return
    status.text = ""
    val ytQuality = when (mittiQuality) {
        "1080p" -> "hd1080"
        "720p" -> "hd720"
        "480p" -> "large"
        else -> "default"
    }
    web?.evaluateJavascript("window.iptvPlayer && window.iptvPlayer.setPlaybackQuality('$ytQuality')", null)
    setMittiCaptionState(subtitlesEnabled)
    val resumeAt = ytSeekOnReadyMs ?: 0L
    ytSeekOnReadyMs = null
    if (resumeAt > 0) mainHandler.postDelayed({ seekMittiTo(resumeAt) }, 700)
    seekable = true
    startSeekUpdates()
    applyControlVisibility()
}

internal fun MainActivity.onMittiEmbedState(state: Int) {
    if (playingMittiEpisode == null) return
    ytIsPlaying = state == 1
    playPauseButton.setImageResource(if (ytIsPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    if (state == 0) onMittiEpisodeEnded()
    else {
        if (ytIsPlaying) status.text = ""
        applyControlVisibility()
    }
}

internal fun MainActivity.onMittiEmbedTime(positionSeconds: Double, durationSeconds: Double) {
    if (playingMittiEpisode == null || !positionSeconds.isFinite() || !durationSeconds.isFinite()) return
    ytPositionMs = (positionSeconds * 1000).toLong().coerceAtLeast(0L)
    ytDurationMs = (durationSeconds * 1000).toLong().coerceAtLeast(0L)
}

internal fun MainActivity.onMittiEpisodeEnded() {
    val episode = playingMittiEpisode ?: return
    if (movieEnded) return
    movieStore.markEpisodeWatched(MittiDeBawayStore.SUBJECT_ID, 1, episode.number)
    saveMovieProgress(ended = true)
    movieStore.removeContinue(MittiDeBawayStore.SUBJECT_ID)
    movieEnded = true
    if (upNextShownFor != null && mittiDeBawayStore.episode(episode.number + 1) != null) {
        hideUpNextCard()
        playAdjacentEpisode(1)
        return
    }
    ytIsPlaying = false
    seekable = false
    stopSeekUpdates()
    hideUpNextCard()
    status.text = "Episode ${episode.number} khatam ho gaya."
    playPauseButton.setImageResource(R.drawable.ic_play)
    applyControlVisibility()
    if (moviesOpen && moviesTab == MoviesTab.SHOWS) renderMittiDeBawaySection()
}
