package com.sadique.iptv

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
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
        if (now - prefs.getLong("last_check", 0L) < REFRESH_INTERVAL_MS) return false
        if (now - prefs.getLong("last_attempt", 0L) < RETRY_INTERVAL_MS) return false
        // A failed request must retry soon instead of delaying episodes
        // for another full refresh interval.
        prefs.edit().putLong("last_attempt", now).apply()
        val connection = URL("https://www.youtube.com/feeds/videos.xml?channel_id=$CHANNEL_ID")
            .openConnection() as HttpURLConnection
        val additions = try {
            connection.connectTimeout = 4500
            connection.readTimeout = 6000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "IPTV/2.0 (Android)")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.inputStream.use(::readFeed)
        } finally { connection.disconnect() }
        // last_check records a successful response, not just an attempt.
        prefs.edit().putLong("last_check", now).apply()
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
        const val REFRESH_INTERVAL_MS = 60 * 60 * 1000L
        const val POLL_INTERVAL_MS = 15 * 60 * 1000L
        private const val RETRY_INTERVAL_MS = POLL_INTERVAL_MS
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

/** TV Shows begins with one card for the requested Pakistani drama. */
internal fun MainActivity.renderMittiDeBawaySection() {
    val previousFocus = movieResults.findFocus()?.let { movieBrowsePosition(it) }
    movieResults.removeAllViews()
    val episodes = mittiDeBawayStore.episodes()
    movieStatus.text = "Pakistani dramas · ${episodes.size} episodes"
    movieResults.addView(sectionLabel("Pakistani Dramas"))
    val mitti = mittiMovie()
    val shows = listOf(mitti) + dramaCatalog.shows.filterNot {
        titleKey(it.title) == titleKey(mitti.title)
    }.latestFirst()
    addMovieGrid(shows, moviesTabRow.findViewWithTag(moviesTab))
    linkMoviesTabFocus()
    if (previousFocus != null) restoreMovieBrowseFocus(previousFocus)
    refreshMittiEpisodesInBackground()
}

internal fun MainActivity.mittiMovie() = MovieBox.Movie(
    subjectId = MittiDeBawayStore.SUBJECT_ID,
    title = "Mitti De Baway",
    year = "2026",
    posterUrl = MittiDeBawayStore.POSTER,
    isSeries = true,
    channelName = "Green TV",
)

/** Opens the drama like a normal series, with its episodes in ascending order. */
internal fun MainActivity.openMittiDeBawayDetails() {
    movieResumeRequest++
    movieStreamsRequest++
    movieSeasonsRequest++
    movieDetailsRequest++
    moviesTab = MoviesTab.SHOWS
    markChipByTag(moviesTabRow, moviesTab)
    currentPlayTitle = "Mitti De Baway"
    selectedDubId = MittiDeBawayStore.SUBJECT_ID
    currentMovieStreams = emptyList()
    currentSeriesSeasons = emptyList()
    selectedSeason = 1
    selectedEpisode = 0
    selectedQuality = 0
    movieDetailsRendered = true
    initialDetailsFocusPending = false
    val movie = mittiMovie()
    currentMovieDetails = MovieBox.Details(
        movie = movie,
        description = "Green TV ka Urdu drama. Official full episodes English subtitles ke saath chalte hain.",
        genres = listOf("Pakistani Drama"),
    )
    movieDetailsTitle.text = movie.title
    movieDetailsMeta.text = "2026 · Green TV · Urdu · English CC · 1080p when available"
    movieDetailsDesc.text = currentMovieDetails?.description.orEmpty()
    movieDetailsDesc.maxLines = 3
    movieDetailsDesc.visibility = View.GONE
    movieDetailsMoreButton.visibility = View.GONE
    showEpisodeArtwork(movie.posterUrl)
    movieDetailsPoster.removeAllViews()
    movieDetailsPoster.addView(posterTile(movie.posterUrl, movie.title, subjectId = movie.subjectId,
        isSeries = true, year = movie.year, fitEntirePoster = true))
    movieDetailsPoster.visibility = View.VISIBLE
    movieSeasonRow.removeAllViews()
    movieSeasonLabel.text = "Season 1"
    movieSeasonLabel.visibility = View.GONE
    movieSeasonScroll.visibility = View.GONE
    movieEpisodeColumn.removeAllViews()
    val episodes = mittiDeBawayStore.episodes().sortedBy { it.number }
    movieEpisodeLabel.text = "Episodes · ${episodes.size}"
    movieEpisodeLabel.visibility = View.VISIBLE
    movieEpisodeColumn.visibility = View.VISIBLE

    val saved = movieStore.continueWatching().firstOrNull {
        it.subjectId == MittiDeBawayStore.SUBJECT_ID
    }
    movieResumeButton.visibility = if (saved == null) View.GONE else View.VISIBLE
    if (saved != null) {
        movieResumeButton.text = saved.actionLabel
        movieResumeButton.isEnabled = true
        movieResumeButton.setOnClickListener { resumeMovie(saved) }
    }
    val playEpisode = episodes.firstOrNull { it.number == mittiFocusEpisode } ?: episodes.firstOrNull()
    moviePlayButton.text = "Play E${playEpisode?.number ?: 1}"
    moviePlayButton.isEnabled = episodes.isNotEmpty()
    moviePlayButton.setOnClickListener {
        mittiDeBawayStore.episode(mittiFocusEpisode)?.let { playMittiEpisode(it, restart = true) }
    }
    movieDownloadButton.visibility = View.GONE
    movieDetailsStatus.text = ""
    updateMovieFavButton()

    val request = movieDetailsRequest
    val previousFocus = currentFocus
    val keepActionFocus = previousFocus != null && moviesDetailsPane.hasFocus() &&
        previousFocus.parent === moviePlayButton.parent
    val grid = column()
    movieEpisodeColumn.addView(grid, LinearLayout.LayoutParams(-1, -2))
    val tiles = episodes.map { mittiEpisodeTile(it) }
    var columns = 0
    fun fitGrid(width: Int) {
        if (width <= 0 || request != movieDetailsRequest || grid.parent !== movieEpisodeColumn) return
        val count = (width / dp(if (isTv) 90 else 83)).coerceAtLeast(1)
        if (count == columns) return
        val restore = grid.hasFocus() || columns == 0 && !keepActionFocus
        columns = count
        for (i in 0 until grid.childCount) (grid.getChildAt(i) as LinearLayout).removeAllViews()
        grid.removeAllViews()
        val bands = tiles.chunked(count)
        for (band in bands) {
            val row = LinearLayout(this).apply { weightSum = count.toFloat() }
            band.forEach { tile ->
                row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        if (isTv) {
            linkMovieBands(bands, moviePlayButton)
            linkMovieDetailsActions()
            if (restore && moviesOpen && moviesDetailsPane.isShown) {
                val target = grid.findViewWithTag<View>("mitti-episode:$mittiFocusEpisode")
                (target ?: tiles.firstOrNull())?.requestFocus()
            }
        }
    }
    grid.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
        grid.post { fitGrid(right - left) }
    }
    showMoviesDetails()
    grid.post { fitGrid(grid.width) }
}

private fun MainActivity.mittiEpisodeTile(episode: MittiDeBawayStore.Episode): View {
    val (position, duration) = mittiDeBawayStore.position(episode.number)
    val percent = if (duration > 0) (position * 100 / duration).toInt().coerceIn(0, 100) else 0
    return column().apply {
        id = View.generateViewId()
        tag = "mitti-episode:${episode.number}"
        isFocusable = true
        isClickable = true
        gravity = Gravity.CENTER
        minimumHeight = dp(if (isTv) 36 else 48)
        setPadding(dp(5), dp(3), dp(5), dp(3))
        background = rowBackground(false)
        contentDescription = "Episode ${episode.number}, $percent percent watched"
        addView(label("E${episode.number} · $percent%", if (isTv) 13 else 12, textColor).apply {
            gravity = Gravity.CENTER
            isSingleLine = true
        })
        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = percent
            progressTintList = android.content.res.ColorStateList.valueOf(cyan)
        }, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(2) })
        setOnFocusChangeListener { _, focused ->
            if (focused) {
                mittiFocusEpisode = episode.number
                moviePlayButton.text = "Play E${episode.number}"
                linkMovieDetailsActions()
            }
        }
        setOnClickListener {
            mittiFocusEpisode = episode.number
            moviePlayButton.text = "Play E${episode.number}"
            val (resume, length) = if (playingMittiEpisode == episode && ytDurationMs > 0)
                ytPositionMs to ytDurationMs else mittiDeBawayStore.position(episode.number)
            if (resume > 0 && resume < length) {
                AlertDialog.Builder(this@mittiEpisodeTile).setTitle("Episode ${episode.number}")
                    .setItems(arrayOf("Resume · ${formatTime(resume)}", "Shuru se", "YouTube par kholein")) { _, choice ->
                        when (choice) {
                            0 -> playMittiEpisode(episode, resume)
                            1 -> playMittiEpisode(episode, restart = true)
                            2 -> openMittiOnYouTube(episode, resume)
                        }
                    }.show()
            } else playMittiEpisode(episode, restart = true)
        }
    }
}

private fun MainActivity.openMittiOnYouTube(episode: MittiDeBawayStore.Episode, position: Long) {
    val link = Uri.parse("https://www.youtube.com/watch?v=${episode.videoId}&t=${position / 1000}s")
    try {
        startActivity(Intent(Intent.ACTION_VIEW, link))
    } catch (_: ActivityNotFoundException) {
        toast("YouTube ya browser available nahi hai.")
    }
}

internal fun MainActivity.offerMittiYouTubeFallback() {
    val episode = playingMittiEpisode ?: return
    if (isFinishing || isDestroyed || stoppedForBackground || mittiErrorShown) return
    mittiErrorShown = true
    AlertDialog.Builder(this).setTitle("Episode ${episode.number}")
        .setMessage("App mein video nahi chal saki. YouTube par kholein?")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("YouTube") { _, _ ->
            if (playingMittiEpisode == episode) openMittiOnYouTube(episode, ytPositionMs)
        }.show()
}

internal fun MainActivity.refreshMittiEpisodesInBackground() {
    mainHandler.removeCallbacks(mittiFeedRefreshRunnable)
    mainHandler.postDelayed(mittiFeedRefreshRunnable, MittiDeBawayStore.POLL_INTERVAL_MS)
    if (mittiEpisodeRefreshPending) return
    mittiEpisodeRefreshPending = true
    Thread({
        val changed = runCatching { mittiDeBawayStore.refreshIfDue() }.getOrDefault(false)
        runOnUiThread {
            mittiEpisodeRefreshPending = false
            if (changed && moviesOpen && moviesTab == MoviesTab.SHOWS && playingMittiEpisode == null) {
                if (moviesDetailsPane.isShown && currentMovieDetails?.movie?.subjectId == MittiDeBawayStore.SUBJECT_ID) {
                    openMittiDeBawayDetails()
                } else renderMittiDeBawaySection()
            }
        }
    }, "mitti-episode-feed").apply { isDaemon = true; start() }
}

/** Start one official Green TV embed in the app player, restoring the selected episode's position. */
internal fun MainActivity.playMittiEpisode(episode: MittiDeBawayStore.Episode, positionMs: Long = 0L, restart: Boolean = false) {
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
    mittiFocusEpisode = episode.number
    mittiErrorShown = false
    if (restart) {
        val duration = mittiDeBawayStore.position(episode.number).second
        mittiDeBawayStore.savePosition(episode.number, 0L, duration)
        if (movieStore.continueWatching().any { it.subjectId == movie.subjectId && it.episode == episode.number }) {
            movieStore.removeContinue(movie.subjectId)
        }
    }
    currentPlayTitle = movie.title
    playingEpisodeSeason = 1
    playingEpisodeEpisode = episode.number
    playingSeriesSeasons = emptyList()
    playingMovieUrl = "yt-mitti:${episode.videoId}"
    playingMovieHeaders = emptyMap()
    ytPositionMs = positionMs
    ytDurationMs = 0L
    ytIsPlaying = true
    mittiPlayerReady = false
    mittiSeekSequence = 0
    ytSeekOnReadyMs = positionMs
    seekable = true
    movieProgressTick = 0
    videoOptions = emptyList()
    selectedVideoIndex = -1
    currentMovieStreams = emptyList()
    currentSubtitle = null
    playingDubs = emptyList()
    mittiQuality = if (dataSaver) "720p" else "1080p"
    subtitlesEnabled = true
    status.text = "Green TV se episode load ho raha hai…"
    playPauseButton.setImageResource(R.drawable.ic_pause)
    updateFavoriteButton()
    applyControlVisibility()
    setMovieMeta(movie, 1, episode.number)
    playEmbed("yt-mitti:${episode.videoId}", loop = false)
    val session = playbackRequest
    mainHandler.postDelayed({
        if (session == playbackRequest && !mittiPlayerReady) offerMittiYouTubeFallback()
    }, 20_000L)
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
    ytSeekOnReadyMs = ytPositionMs
    if (!mittiPlayerReady) return
    val sequence = ++mittiSeekSequence
    web?.evaluateJavascript("window.mittiSeek($sequence, ${ytPositionMs / 1000.0})", null)
    ytSeekOnReadyMs = null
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
    mittiPlayerReady = true
    ytSeekOnReadyMs?.let { seekMittiTo(it) }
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
        if (ytIsPlaying) {
            status.text = ""
            scheduleHideControls()
        } else if (state == 2) {
            showPlayerControls()
        }
        applyControlVisibility()
    }
}

internal fun MainActivity.onMittiEmbedTime(positionSeconds: Double, durationSeconds: Double, sequence: Int) {
    if (playingMittiEpisode == null || !mittiPlayerReady || sequence != mittiSeekSequence ||
        !positionSeconds.isFinite() || !durationSeconds.isFinite() || durationSeconds <= 0) return
    ytPositionMs = (positionSeconds * 1000).toLong().coerceAtLeast(0L)
    ytDurationMs = (durationSeconds * 1000).toLong().coerceAtLeast(0L)
}

internal fun MainActivity.onMittiEpisodeEnded() {
    val episode = playingMittiEpisode ?: return
    if (movieEnded) return
    movieStore.markEpisodeWatched(MittiDeBawayStore.SUBJECT_ID, 1, episode.number)
    if (ytDurationMs > 0L) ytPositionMs = ytDurationMs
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
