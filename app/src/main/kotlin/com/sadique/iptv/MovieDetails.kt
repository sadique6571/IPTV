package com.sadique.iptv

import android.app.Activity
import android.widget.PopupWindow
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Movie details, dubs, quality, streams, resume and Continue Watching saves.
 * Split out of MainActivity (v2.0.27) — bodies unchanged,
 * extension functions on MainActivity where the code touches activity state.
 */


/** Seeks the playing movie by a relative amount, clamped to its
 * length; the seek UI updates at once (the 500ms ticker catches up
 * after). */
internal fun MainActivity.seekMovieBy(deltaMs: Long) {
    val controller = playerController
    if (playingMittiEpisode != null) {
        if (!seekable) return
        val duration = ytDurationMs
        val target = (ytPositionMs + deltaMs).coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        seekMittiTo(target)
        showSeekIndicator(deltaMs)
        if (duration > 0) {
            seekBar.max = (duration / 1000).toInt()
            seekBar.progress = (target / 1000).toInt()
            updateMovieTimes(target, duration)
        }
        showPlayerControls()
        return
    }
    if (controller == null) return
    if (!seekable) return
    val duration = controller.duration()
    val target = if (duration > 0) {
        (controller.position() + deltaMs).coerceIn(0L, duration)
    } else {
        (controller.position() + deltaMs).coerceAtLeast(0L)
    }
    controller.seekTo(target)
    showSeekIndicator(deltaMs)
    if (duration > 0) {
        seekBar.max = (duration / 1000).toInt()
        seekBar.progress = (target / 1000).toInt()
        updateMovieTimes(target, duration)
    }
    showPlayerControls()
}


/** Resume a Continue Watching movie or series episode: the signed
 * stream URL is never stored (it expires within hours), so details +
 * streams are resolved fresh from the subjectId (and season/episode
 * for series), then it plays at the saved position — the same quality
 * as before when it is still available. */
internal fun MainActivity.resumeMovie(entry: MovieStore.ContinueEntry, fullscreenOnSuccess: Boolean = isTv) {
    if (entry.subjectId == MittiDeBawayStore.SUBJECT_ID) {
        val episode = mittiDeBawayStore.episode(entry.episode) ?: return
        val (savedPosition, savedDuration) = mittiDeBawayStore.position(episode.number)
        val position = savedPosition.takeIf { savedDuration > 0 && it < savedDuration } ?: entry.positionMs
        playMittiEpisode(episode, position)
        applyFullScreen(fullscreenOnSuccess)
        return
    }
    val startedAt = android.os.SystemClock.elapsedRealtime()
    val request = ++movieResumeRequest
    ensureMoviesView()
    val fromDetails = moviesOpen && moviesDetailsPane.isShown
    val message = if (fromDetails) movieDetailsStatus else movieStatus
    if (fromDetails) movieResumeButton.isEnabled = false else movieProgress.visibility = View.VISIBLE
    message.text = "Resume load ho raha hai…"
    imports.execute {
        try {
            val seasonsFuture = if (entry.isSeries) movieBox.seasonsAsync(entry.subjectId) else null
            val details = movieBox.details(entry.subjectId, refresh = !entry.isSeries)
            val streams = if (entry.isSeries) {
                movieBox.episodeStreams(details, entry.season, entry.episode)
            } else {
                movieBox.streams(details)
            }
            runOnUiThread {
                if (isDestroyed || request != movieResumeRequest) return@runOnUiThread
                movieProgress.visibility = View.GONE
                if (fromDetails) movieResumeButton.isEnabled = true
                // firstOrNull, never first(): an empty stream list used
                // to throw on the UI thread and crash the app.
                val stream = streams.firstOrNull { it.resolution == entry.quality }
                    ?: streams.firstOrNull()
                if (stream == null) {
                    message.text = "Resume nahi ho saka: koi playable link nahi mila."
                    status.text = message.text
                    return@runOnUiThread
                }
                if (!fromDetails) {
                    movieDetailsRendered = false
                    currentMovieDetails = details
                }
                currentPlayTitle = details.movie.title
                // Keep the resolved streams: the in-player quality
                // switcher offers these after a resume, same as after
                // picking a quality on the details screen.
                currentMovieStreams = streams
                selectedQuality = stream.resolution
                currentSubtitle = subtitleForStream(stream, details)
                playMovieStream(
                    // Stored Continue Watching titles can be blank
                    // (old entries); the details title is right here,
                    // so prefer it — a blank title left the top bar
                    // showing only the back arrow, no title.
                    details.movie.copy(title = entry.title.ifBlank { details.movie.title }),
                    stream.url, stream.headers, entry.positionMs,
                    episodeSeason = if (entry.isSeries) entry.season else 0,
                    episodeNumber = if (entry.isSeries) entry.episode else 0,
                    startedAt = startedAt,
                    dubs = details.audioDubs(),
                    seriesSeasons = currentSeriesSeasons.takeIf {
                        fromDetails && currentMovieDetails?.movie?.subjectId == entry.subjectId
                    }.orEmpty(),
                )
                applyFullScreen(fullscreenOnSuccess)
            }
            if (seasonsFuture != null) {
                val seasons = runCatching { awaitFutureOrNull(seasonsFuture) }.getOrNull().orEmpty()
                if (seasons.isNotEmpty()) runOnUiThread {
                    if (isDestroyed || request != movieResumeRequest ||
                        playingMovie?.subjectId != entry.subjectId
                    ) return@runOnUiThread
                    playingSeriesSeasons = seasons
                    if (currentMovieDetails?.movie?.subjectId == entry.subjectId) currentSeriesSeasons = seasons
                    applyControlVisibility()
                }
            }
        } catch (error: IOException) {
            runOnUiThread {
                if (isDestroyed || request != movieResumeRequest) return@runOnUiThread
                movieProgress.visibility = View.GONE
                if (fromDetails) movieResumeButton.isEnabled = true
                message.text = "Resume nahi ho saka. Dobara koshish karein."
                status.text = message.text
            }
        }
    }
}


/** Snapshot on the player thread; the store persists with SharedPreferences.apply(). */
internal fun MainActivity.saveMovieProgress(ended: Boolean = false) {
    val movie = playingMovie ?: return
    if (movie.subjectId.isEmpty() || movieEnded) return
    val controller = playerController
    if (controller == null && playingMittiEpisode == null) return
    val position = moviePositionMs()
    val duration = movieDurationMs()
    if (!ended && (duration <= 0 || position < MIN_SAVE_POSITION_MS)) return
    if (playingMittiEpisode != null && duration > 0) {
        mittiDeBawayStore.savePosition(playingEpisodeEpisode, position, duration)
    }
    val entry = MovieStore.ContinueEntry(
        subjectId = movie.subjectId,
        title = movie.title,
        posterUrl = movie.posterUrl,
        positionMs = position,
        durationMs = duration,
        quality = selectedQuality,
        updatedAt = System.currentTimeMillis(),
        season = playingEpisodeSeason,
        episode = playingEpisodeEpisode,
        isSeries = movie.isSeries,
    )
    val completed = ended || duration > 0 && position >= duration * 95 / 100
    movieStore.saveProgress(entry, completed, playingSeriesSeasons)
}


private fun MainActivity.setMovieDetailsAction(
    message: String,
    canPlay: Boolean = false,
    retry: (() -> Unit)? = null,
) {
    movieDetailsStatus.text = message
    val enabled = canPlay || retry != null
    if (!enabled && moviePlayButton.hasFocus()) movieFavButton.requestFocus()
    moviePlayButton.apply {
        text = if (retry != null) "Retry" else "Play"
        setCompoundDrawablesWithIntrinsicBounds(if (retry == null) R.drawable.ic_play else 0, 0, 0, 0)
        isEnabled = enabled
        setOnClickListener {
            if (retry != null) retry() else playSelectedMovie()
        }
    }
    if (!isTv && enabled && movieFavButton.hasFocus()) moviePlayButton.requestFocus()
    linkMovieDetailsActions()
}


private class CatalogTitleMissing : IOException("No matching catalog title")

internal fun MainActivity.openMovieDetails(movie: MovieBox.Movie, enterEpisodes: Boolean = false) {
    dramaCatalog.legacyMatch(movie)?.let { return openMovieDetails(it, enterEpisodes) }
    if (movie.subjectId == MittiDeBawayStore.SUBJECT_ID) {
        openMittiDeBawayDetails()
        return
    }
    initialDetailsFocusPending = isTv
    initialEpisodeFocus = enterEpisodes
    movieResumeRequest++
    movieStreamsRequest++
    movieSeasonsRequest++
    val request = ++movieDetailsRequest
    currentMovieDetails = null
    movieDetailsRendered = false
    currentMovieStreams = emptyList()
    currentPlayTitle = movie.title
    selectedDubId = movie.subjectId
    selectedQuality = 0
    currentSubtitle = null
    subtitlesEnabled = true
    movieDetailsTitle.text = movie.title
    movieDetailsMeta.text = ""
    renderMovieSynopsis("")
    movieResumeButton.visibility = View.GONE
    movieDownloadButton.visibility = View.VISIBLE
    movieDetailsPoster.removeAllViews()
    movieDetailsPoster.addView(posterTile(movie.posterUrl, movie.title, subjectId = movie.subjectId, isSeries = movie.isSeries, year = movie.year))
    movieDetailsPoster.visibility = View.VISIBLE
    movieSeasonRow.removeAllViews()
    movieEpisodeColumn.removeAllViews()
    movieSeasonLabel.visibility = View.GONE
    movieSeasonScroll.visibility = View.GONE
    movieEpisodeLabel.visibility = View.GONE
    movieEpisodeColumn.visibility = View.GONE
    selectedSeason = 0
    selectedEpisode = 0
    currentSeriesSeasons = emptyList()
    setMovieDetailsAction("Details load ho rahe hain…")
    updateMovieFavButton()
    movieDetailsScroll.scrollTo(0, 0)
    showMoviesDetails()
    imports.execute {
        try {
            val page = catalogPage(movie.subjectId)
            fun resolveCatalogMatch(): MovieBox.Movie {
                val matcher = MovieTitleSearch(movie.title)
                val candidates = movieBox.search(movie.title, emptyList(), catalogLookup = true).filter {
                    it.isSeries == movie.isSeries && matcher.relevance(it.title) == 5
                }
                if (movie.year.isBlank()) return candidates.singleOrNull() ?: throw CatalogTitleMissing()
                return candidates.firstOrNull { it.year == movie.year }
                    ?: candidates.singleOrNull()?.takeIf { it.year.isBlank() }
                    ?: throw CatalogTitleMissing()
            }
            val metadata = if (page == null) movieBox.details(movie.subjectId) else {
                val knownId = ProviderCatalog.knownMovieBoxId(movie.subjectId)
                val savedId = movieBox.cachedSubjectId(movie.title, movie.year, movie.isSeries)
                var lookupFailure: IOException? = null
                val cachedDetails = listOfNotNull(knownId, savedId).distinct().firstNotNullOfOrNull { id ->
                    try {
                        movieBox.details(id)
                    } catch (e: MovieBox.BlockedException) {
                        throw e
                    } catch (e: IOException) {
                        lookupFailure = e
                        if (id == savedId) movieBox.evictSubjectId(movie.title, movie.year, movie.isSeries)
                        null
                    }
                }
                cachedDetails ?: run {
                    val match = try {
                        resolveCatalogMatch()
                    } catch (missing: CatalogTitleMissing) {
                        throw lookupFailure ?: missing
                    }
                    movieBox.details(match.subjectId).also {
                        movieBox.cacheSubjectId(movie.title, movie.year, movie.isSeries, match.subjectId)
                    }
                }
            }
            val details = if (metadata.movie.posterUrl.isBlank() && movie.posterUrl.isNotBlank())
                metadata.copy(movie = metadata.movie.copy(posterUrl = movie.posterUrl)) else metadata
            runOnUiThread {
                if (isDestroyed || request != movieDetailsRequest) return@runOnUiThread
                if (details.movie.isSeries) showSeriesDetails(details) else showMovieDetails(details)
            }
        } catch (failure: IOException) {
            runOnUiThread {
                if (isDestroyed || request != movieDetailsRequest) return@runOnUiThread
                if (failure is MovieBox.BlockedException) {
                    setMovieDetailsAction(failure.message.orEmpty())
                    return@runOnUiThread
                }
                val page = catalogPage(movie.subjectId)
                if (page != null && failure is CatalogTitleMissing) {
                    setMovieDetailsAction("Is title ke streaming options dekhein.") {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(page)))
                        } catch (_: ActivityNotFoundException) { toast("Browser dastiyab nahi hai.") }
                    }
                    moviePlayButton.text = "Where to watch"
                    return@runOnUiThread
                }
                setMovieDetailsAction("Details load nahi ho sake. Dobara koshish karein.") {
                    openMovieDetails(movie, enterEpisodes)
                }
            }
        }
    }
}


internal fun MainActivity.showMovieDetails(details: MovieBox.Details) {
    currentMovieDetails = details
    movieDetailsRendered = true
    currentPlayTitle = details.movie.title
    selectedDubId = details.movie.subjectId
    updateMovieFavButton()
    movieDetailsTitle.text = details.movie.title
    val metaParts = mutableListOf<String>()
    if (details.movie.year.isNotEmpty()) metaParts += details.movie.year
    if (details.durationSec > 0) metaParts += formatDuration(details.durationSec)
    if (details.rating.isNotEmpty()) metaParts += "★ ${details.rating}"
    if (details.genres.isNotEmpty()) metaParts += details.genres.take(3).joinToString(", ")
    movieDetailsMeta.text = metaParts.joinToString(" · ")
    renderMovieDetailsExtra(details)
    loadMovieStreams()
}


/** Series details: same title/meta/description as a movie, but no
 * runtime (a series has no single length) and no upfront streams —
 * seasons load first, then the picked episode's streams. */
internal fun MainActivity.showSeriesDetails(details: MovieBox.Details) {
    currentMovieDetails = details
    movieDetailsRendered = true
    currentPlayTitle = details.movie.title
    selectedDubId = details.movie.subjectId
    updateMovieFavButton()
    movieDetailsTitle.text = details.movie.title
    val metaParts = mutableListOf<String>()
    if (details.movie.year.isNotEmpty()) metaParts += details.movie.year
    if (details.rating.isNotEmpty()) metaParts += "★ ${details.rating}"
    if (details.genres.isNotEmpty()) metaParts += details.genres.take(3).joinToString(", ")
    metaParts += "Series"
    movieDetailsMeta.text = metaParts.joinToString(" · ")
    renderMovieDetailsExtra(details)
    val subjectIds = details.audioDubs().map { it.subjectId }.toSet()
    val saved = movieStore.continueWatching().firstOrNull { it.subjectId in subjectIds }
    loadSeriesSeasons(preferredSeason = saved?.season ?: 0)
}

private fun MainActivity.renderMovieDetailsExtra(details: MovieBox.Details) {
    val synopsis = buildList {
        if (details.description.isNotBlank() &&
            !details.description.trim().equals(details.movie.title.trim(), ignoreCase = true)
        ) add(details.description)
        if (details.director.isNotBlank()) add("Director: ${details.director}")
        if (details.stars.isNotBlank()) add("Cast: ${details.stars}")
    }
    renderMovieSynopsis(synopsis.joinToString("\n\n"))
    refreshMovieResume(details)
}

private fun MainActivity.renderMovieSynopsis(text: String) {
    movieDetailsDesc.text = text
    movieDetailsDesc.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    movieDetailsDesc.maxLines = 3
    movieDetailsMoreButton.text = "More"
    movieDetailsMoreButton.visibility = View.GONE
    movieDetailsDesc.post { updateMovieSynopsisButton() }
}

internal fun MainActivity.updateMovieSynopsisButton() {
    val layout = movieDetailsDesc.layout ?: return
    val truncated = layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0
    val visible = movieDetailsDesc.visibility == View.VISIBLE &&
        (movieDetailsDesc.maxLines > 3 || truncated)
    movieDetailsMoreButton.visibility = if (visible) View.VISIBLE else View.GONE
    linkMovieDetailsActions()
}

internal fun MainActivity.refreshMovieResume(details: MovieBox.Details) {
    val subjects = details.audioDubs().map { it.subjectId }.toSet()
    val entry = movieStore.continueWatching().firstOrNull { it.subjectId in subjects }
    movieResumeButton.visibility = if (entry == null) View.GONE else View.VISIBLE
    movieResumeButton.isEnabled = true
    if (entry != null) {
        movieResumeButton.text = entry.actionLabel
        movieResumeButton.setOnClickListener { resumeMovie(entry) }
        if ((!isTv || initialDetailsFocusPending && !initialEpisodeFocus) && movieFavButton.hasFocus()) {
            movieResumeButton.requestFocus()
            initialDetailsFocusPending = false
        }
    }
    linkMovieDetailsActions()
}


internal fun MainActivity.markChipByTag(row: ViewGroup, tag: Any?) {
    for (i in 0 until row.childCount) {
        val child = row.getChildAt(i)
        when (child) {
            is Button -> {
                child.isSelected = child.tag == tag
                refreshFilterText(child)
            }
            // The episode grid nests its buttons inside row layouts.
            is ViewGroup -> markChipByTag(child, tag)
        }
    }
}


internal fun MainActivity.loadMovieStreams(refresh: Boolean = false) {
    val subjectId = selectedDubId ?: return
    // A series picks streams per episode, not per title — a dub switch
    // reloads that dub's seasons instead.
    if (currentMovieDetails?.movie?.isSeries == true) {
        loadSeriesSeasons(subjectId)
        return
    }
    val request = ++movieStreamsRequest
    currentMovieStreams = emptyList()
    selectedQuality = 0
    setMovieDetailsAction("Streams load ho rahe hain…")
    imports.execute {
        try {
            // A dub is a different subject with its own files — reuse the
            // details we already have when the original is selected.
            val details = currentMovieDetails?.takeIf { !refresh && it.movie.subjectId == subjectId }
                ?: movieBox.details(subjectId, refresh = refresh)
            val streams = movieBox.streams(details)
            runOnUiThread {
                if (isDestroyed || request != movieStreamsRequest) return@runOnUiThread
                if (currentMovieDetails?.movie?.subjectId == subjectId) currentMovieDetails = details
                currentPlayTitle = details.movie.title
                if (streams.isEmpty()) showMovieLookupFailure(subjectId, details.detailPath)
                else showMovieStreams(streams, "Is movie ka playable link nahi mila.") { loadMovieStreams(refresh = true) }
            }
        } catch (_: IOException) {
            runOnUiThread {
                if (isDestroyed || request != movieStreamsRequest) return@runOnUiThread
                val path = currentMovieDetails?.takeIf { it.movie.subjectId == subjectId }?.detailPath.orEmpty()
                showMovieLookupFailure(subjectId, path)
            }
        }
    }
}


private fun MainActivity.showMovieLookupFailure(subjectId: String, detailPath: String) {
    val page = MovieBox.publicMoviePlayerUrl(subjectId, detailPath)
    val message = "Is waqt app mein movie stream nahi mil saki."
    if (page == null) {
        setMovieDetailsAction(message) { loadMovieStreams(refresh = true) }
        return
    }
    setMovieDetailsAction(message) {
        android.app.AlertDialog.Builder(this)
            .setTitle(currentPlayTitle)
            .setItems(arrayOf("App mein dobara koshish karein", "MovieBox player browser mein kholein")) { _, choice ->
                if (choice == 0) loadMovieStreams(refresh = true)
                else try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(page)))
                } catch (_: ActivityNotFoundException) {
                    toast("Browser dastiyab nahi hai.")
                }
            }.show()
    }
    moviePlayButton.text = "Playback options"
}


/** Loads a series' seasons (for the selected dub when one is picked),
 * then shows the first season's episodes. */
internal fun MainActivity.loadSeriesSeasons(subjectId: String? = null, preferredSeason: Int = 0) {
    val id = subjectId ?: selectedDubId ?: return
    movieStreamsRequest++
    val request = ++movieSeasonsRequest
    currentSeriesSeasons = emptyList()
    selectedSeason = 0
    selectedEpisode = 0
    currentMovieStreams = emptyList()
    selectedQuality = 0
    movieSeasonRow.removeAllViews()
    movieEpisodeColumn.removeAllViews()
    setMovieDetailsAction("Seasons load ho rahe hain…")
    imports.execute {
        try {
            // Seasons need only the subjectId, so start them on the
            // fetch pool before details resolve — instead of paying for
            // them after.
            val seasonsFuture = movieBox.seasonsAsync(id)
            val details = currentMovieDetails?.takeIf { it.movie.subjectId == id } ?: movieBox.details(id)
            val seasons = try {
                seasonsFuture.get()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted", e)
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed || request != movieSeasonsRequest) return@runOnUiThread
                currentPlayTitle = details.movie.title
                val available = (seasons + details.listedSeasons).groupBy { it.number }
                    .toSortedMap().map { (number, entries) ->
                        MovieBox.Season(number, entries.first().name,
                            entries.flatMap { it.episodes }.distinctBy { it.number }.sortedBy { it.number })
                    }
                currentSeriesSeasons = available
                if (available.isEmpty()) {
                    setMovieDetailsAction("Is series ke seasons nahi mile.") {
                        loadSeriesSeasons(id, preferredSeason)
                    }
                    return@runOnUiThread
                }
                movieSeasonLabel.visibility = View.VISIBLE
                movieSeasonScroll.visibility = View.VISIBLE
                movieEpisodeLabel.visibility = View.VISIBLE
                movieEpisodeColumn.visibility = View.VISIBLE
                rebuildSeasonChips()
                selectSeason(available.firstOrNull { it.number == preferredSeason }?.number ?: available.first().number)
            }
        } catch (_: IOException) {
            runOnUiThread {
                if (isDestroyed || request != movieSeasonsRequest) return@runOnUiThread
                setMovieDetailsAction("Seasons load nahi ho sake.") { loadSeriesSeasons(id, preferredSeason) }
            }
        }
    }
}


internal fun MainActivity.rebuildSeasonChips() {
    movieSeasonRow.removeAllViews()
    for (season in currentSeriesSeasons) {
        val labelText = season.name.ifEmpty { "Season ${season.number}" }
        val chipView = chip(labelText) {
            if (selectedSeason != season.number) {
                selectSeason(season.number)
            }
        }
        compactMovieButton(chipView)
        chipView.tag = season.number
        chipView.isSelected = season.number == selectedSeason
        refreshFilterText(chipView)
        movieSeasonRow.addView(chipView, LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = dp(8)
        })
    }
}


internal fun MainActivity.selectSeason(number: Int) {
    movieStreamsRequest++
    selectedSeason = number
    markChipByTag(movieSeasonRow, number)
    showSeasonEpisodes(number)
}


internal fun MainActivity.showSeasonEpisodes(seasonNumber: Int, activeEpisode: Int = 0) {
    val season = currentSeriesSeasons.firstOrNull { it.number == seasonNumber } ?: return
    selectedEpisode = activeEpisode
    movieEpisodeColumn.removeAllViews()
    if (activeEpisode == 0) {
        currentMovieStreams = emptyList()
        selectedQuality = 0
    }
    val ids = currentMovieDetails?.audioDubs().orEmpty().map { it.subjectId }.toSet()
    val watched = ids.flatMap { movieStore.watchedEpisodes(it, seasonNumber) }.toSet()
    val saved = movieStore.continueWatching().firstOrNull { it.subjectId in ids && it.season == seasonNumber }
    val available = movieEpisodeColumn.width.takeIf { it > 0 }
        ?: (resources.displayMetrics.widthPixels - dp(96))
    val tvSlot = dp(100)
    val tvColumns = (available / tvSlot).coerceAtLeast(1)
    fun buildGrid(perRow: Int) {
        movieEpisodeColumn.removeAllViews()
        val bands = mutableListOf<List<View>>()
        for (chunk in season.episodes.chunked(perRow)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val buttons = chunk.map { ep ->
                val completed = ep.number.toString() in watched
                val item = seriesEpisodeRow(seasonNumber, ep, completed)
                val progress = if (completed) 0f else saved?.takeIf { it.episode == ep.number }?.progress
                    ?: ids.maxOfOrNull { movieStore.episodeProgress(it, seasonNumber, ep.number) } ?: 0f
                if (progress > 0f) {
                    // Percentage in the button text (v2.0.44): the thin
                    // overlay line that replaced it is too faint to see.
                    if (isTv) item.text = "E${ep.number} · ${(progress * 100).toInt()}%"
                    item.contentDescription = "Episode ${ep.number}, ${(progress * 100).toInt()} percent watched"
                }
                val width = if (isTv) minOf(tvSlot, available) - dp(6) else -2
                row.addView(item, LinearLayout.LayoutParams(width, if (isTv) dp(36) else -2).apply {
                    marginEnd = dp(if (isTv) 6 else 8)
                })
                item
            }
            bands += buttons
            movieEpisodeColumn.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(if (isTv) 4 else 8)
            })
        }
        if (isTv) {
            val seasons = (0 until movieSeasonRow.childCount).map(movieSeasonRow::getChildAt)
            linkMovieStrip(seasons)
            val seasonButton = movieSeasonRow.findViewWithTag<View>(seasonNumber) ?: movieFavButton
            linkMovieBands(bands, seasonButton)
            val firstEpisode = bands.firstOrNull()?.firstOrNull()?.id ?: View.NO_ID
            val resumeTarget = saved?.let { movieEpisodeColumn.findViewWithTag<View>(it.episode)?.id }
            for (button in seasons) button.nextFocusDownId = if (button === seasonButton) resumeTarget ?: firstEpisode else firstEpisode
            linkMovieDetailsActions()
        }
    }
    val perRow = if (isTv) tvColumns else 5
    buildGrid(perRow)
    if (isTv && initialEpisodeFocus && initialDetailsFocusPending && moviesDetailsPane.isShown) {
        val target = saved?.episode?.takeIf { n -> season.episodes.any { it.number == n } } ?: season.episodes.firstOrNull()?.number
        target?.let { movieEpisodeColumn.findViewWithTag<View>(it)?.requestFocus() }
        initialDetailsFocusPending = false
    }
    if (!isTv) {
        // Auto-fit (mobile): measure the REAL rendered button width
        // once laid out. The button's minimumWidth (56dp) is only a
        // floor — the rendered button is wider (10dp padding each
        // side + text), so the v2.0.5 maths assumed a 64dp slot and
        // counted 5 buttons where only 4 fit, cutting the 5th off
        // at the side (seen on 2.0.6). Measuring the first button
        // instead adapts to any device/font size. Only shrinks, and
        // only before an episode is picked.
        movieEpisodeColumn.post {
            val w = movieEpisodeColumn.width
            if (w > 0 && selectedEpisode == 0) {
                val firstRow = movieEpisodeColumn.getChildAt(0) as? LinearLayout
                val firstBtn = firstRow?.getChildAt(0)
                val slot = (firstBtn?.measuredWidth ?: 0) + dp(8)
                if (slot > 0) {
                    val fit = (w / slot).coerceIn(2, 5)
                    if (fit < perRow) buildGrid(fit)
                }
            }
        }
    }
    if (activeEpisode > 0) return
    if (season.episodes.isEmpty()) {
        setMovieDetailsAction("Is season ke episodes nahi mile.") {
            loadSeriesSeasons(preferredSeason = seasonNumber)
        }
    } else {
        setMovieDetailsAction("${season.episodes.size} episodes — episode chunein.")
    }
}


/** One episode button: a small number button in the grid (selected
 * state shows the picked episode). Tapping it loads that episode's
 * streams; the episode title shows in the status line instead. */
internal fun MainActivity.seriesEpisodeRow(seasonNumber: Int, ep: MovieBox.EpisodeRef, watched: Boolean): Button {
    // Watched tick + episode title in the button text (v2.0.44): the
    // overlay check that replaced it is too small to see on TV.
    val title = if (isTv) {
        val name = ep.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val marker = if (watched) "✓  " else ""
        "${marker}E${ep.number}$name"
    } else ep.number.toString()
    return episodeNumberButton(title) {
        if (selectedEpisode != ep.number || selectedSeason != seasonNumber || currentMovieStreams.isEmpty()) {
            selectedSeason = seasonNumber
            selectedEpisode = ep.number
            markChipByTag(movieEpisodeColumn, ep.number)
            loadEpisodeStreams()
        } else if (isTv && moviePlayButton.isEnabled) {
            moviePlayButton.performClick()
        }
    }.apply {
        if (isTv) {
            compactMovieButton(this)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textSize = 14f
        }
        contentDescription = listOf("Episode ${ep.number}", ep.title, if (watched) "watched" else "")
            .filter { it.isNotBlank() }.joinToString(", ")
        tag = ep.number
        isSelected = ep.number == selectedEpisode && seasonNumber == selectedSeason
        refreshFilterText(this)
    }
}


/** Loads the picked episode's streams, then the usual quality chips. */
internal fun MainActivity.loadEpisodeStreams() {
    val subjectId = selectedDubId ?: return
    val season = selectedSeason
    val episode = selectedEpisode
    if (season <= 0 || episode <= 0) return
    val request = ++movieStreamsRequest
    currentMovieStreams = emptyList()
    selectedQuality = 0
    val epTitle = currentSeriesSeasons.firstOrNull { it.number == season }
        ?.episodes?.firstOrNull { it.number == episode }?.title.orEmpty()
    setMovieDetailsAction(if (epTitle.isNotEmpty()) {
        "E$episode · $epTitle load ho raha hai…"
    } else {
        "Episode load ho raha hai…"
    })
    imports.execute {
        try {
            val details = currentMovieDetails?.takeIf { it.movie.subjectId == subjectId }
                ?: movieBox.details(subjectId)
            val streams = movieBox.episodeStreams(details, season, episode)
            runOnUiThread {
                if (isDestroyed || request != movieStreamsRequest) return@runOnUiThread
                showMovieStreams(streams, "Is episode ka playable link nahi mila.") {
                    loadEpisodeStreams()
                }
            }
        } catch (_: IOException) {
            runOnUiThread {
                if (isDestroyed || request != movieStreamsRequest) return@runOnUiThread
                setMovieDetailsAction("Episode stream load nahi ho saki.") { loadEpisodeStreams() }
            }
        }
    }
}


private fun MainActivity.showMovieStreams(
    streams: List<MovieBox.MovieStream>,
    emptyMessage: String,
    retry: () -> Unit,
) {
    currentMovieStreams = streams
    if (streams.isEmpty()) {
        setMovieDetailsAction(emptyMessage, retry = retry)
        return
    }
    val resolutions = streams.map { it.resolution }.filter { it > 0 }
        .distinct().sortedDescending()
    // Quality is picked in the player (Quality chip), not in the
    // details — there is no quality row here. Best quality is the
    // default; the in-player dialog can switch it while playing.
    selectedQuality = resolutions.firstOrNull() ?: 0
    // The file size again (v2.0.2 showed it, v2.0.4 lost it): the
    // best stream's size, e.g. "Stream ready hai · 282 MB — Play dabayein."
    val best = streams.firstOrNull { it.resolution == selectedQuality } ?: streams.first()
    val sizeText = if (best.sizeBytes > 0) " · ${formatSize(best.sizeBytes)}" else ""
    setMovieDetailsAction("Stream ready hai$sizeText — Play dabayein.", canPlay = true)
}


internal fun MainActivity.playSelectedMovie() {
    val details = currentMovieDetails ?: return
    val streams = currentMovieStreams
    if (streams.isEmpty()) return
    val stream = streams.firstOrNull { it.resolution == selectedQuality } ?: streams.first()
    // The played subject is the SELECTED DUB (a dub is a different
    // subject with its own files) — Continue Watching must resume the
    // same audio the user actually played, not the original.
    val played = details.movie.copy(
        subjectId = selectedDubId ?: details.movie.subjectId,
        title = currentPlayTitle,
    )
    // English CC for this title (null when it has no English subtitle,
    // so a previous title's subtitle never leaks into this one).
    currentSubtitle = subtitleForStream(stream, details)
    val isSeries = details.movie.isSeries
    playMovieStream(
        played, stream.url, stream.headers,
        episodeSeason = if (isSeries) selectedSeason else 0,
        episodeNumber = if (isSeries) selectedEpisode else 0,
        dubs = details.audioDubs(),
        seriesSeasons = currentSeriesSeasons.takeIf { isSeries }.orEmpty(),
    )
    if (isTv) applyFullScreen(true)
    showPlayerControls()
}


/**
 * Plays a resolved movie file in the main player, with the same setup
 * as [play] but without touching the channel store: no recent entry, no
 * last-channel, no favorite — the signed URL must not outlive this
 * session. Seek/pause/volume/speed/fullscreen all work through the
 * existing controls; movies are seekable, so the seek bar appears.
 */
internal fun MainActivity.playMovieStream(
    movie: MovieBox.Movie,
    url: String,
    headers: Map<String, String>,
    positionMs: Long = 0L,
    episodeSeason: Int = 0,
    episodeNumber: Int = 0,
    dubs: List<MovieBox.Dub> = emptyList(),
    autoplay: Boolean = true,
    startedAt: Long = android.os.SystemClock.elapsedRealtime(),
    seriesSeasons: List<MovieBox.Season> =
        if (playingMovie?.subjectId == movie.subjectId) playingSeriesSeasons else emptyList(),
) {
    clearLiveRecovery()
    audioRequest++
    playingDubs = dubs
    // A new movie replaces the old one — save the old movie's place
    // in Continue Watching before the player switches streams.
    saveMovieProgress()
    playingMittiEpisode = null
    movieProgressTick = 0
    stopWeb()
    selected = null
    playingMovie = movie
    // A blank title leaves the top bar showing only the back arrow.
    // The details API always has the real title ("The Body [Hindi]"
    // verified live). Fill it from whatever the app already knows
    // first (the details screen's title / the stored play title),
    // then fetch it in the background as a backstop. v2.0.14's fetch
    // only ran on the single-thread `imports` queue — a stuck task
    // ahead of it left the bar blank for the whole playback — and it
    // caught only IOException, so a parse failure also left it blank.
    // This one runs on its own thread and catches everything.
    // Playback itself never waits for any of this.
    if (movie.title.isBlank()) {
        val known = currentPlayTitle.ifBlank { currentMovieDetails?.movie?.title.orEmpty() }
        if (known.isNotBlank()) {
            playingMovie = movie.copy(title = known)
            currentPlayTitle = known
            topTitleLabel.text = topBarTitle()
        } else if (movie.subjectId.isNotBlank() && !url.startsWith("file:")) {
            fetchTopBarTitle(movie.subjectId)
        }
    }
    playingEpisodeSeason = episodeSeason
    playingEpisodeEpisode = episodeNumber
    playingSeriesSeasons = seriesSeasons
    playingMovieUrl = url
    playingMovieHeaders = headers
    movieEnded = false
    hideUpNextCard()
    // Use the title-filled copy when the blank-title heal ran above,
    // so the meta line shows the title too (not just the top bar).
    setMovieMeta(playingMovie ?: movie, episodeSeason, episodeNumber)
    playPauseButton.setImageResource(if (autoplay) R.drawable.ic_pause else R.drawable.ic_play)
    videoOptions = emptyList()
    selectedVideoIndex = -1
    seekable = false
    stopSeekUpdates()
    updateFavoriteButton()
    applyControlVisibility()
    markPlayingRow()
    status.text = "Connecting to stream…"
    // English CC for this title (currentSubtitle, set by the caller
    // from the title's details). An unusable URL (unknown subtitle
    // format) clears it so the CC button hides.
    val subtitleConfig = currentSubtitle?.let { subtitleConfigFor(it) }
    if (subtitleConfig == null) currentSubtitle = null
    playerController?.subtitlesEnabled = subtitlesEnabled
    // Fallback file: another resolved quality of the same episode/movie.
    // If the file server refuses the first URL (rate limit / dead link),
    // the player tries this one before giving up.
    val backups = currentMovieStreams.takeIf { streams -> streams.any { it.url == url } }
        .orEmpty().filter { it.url != url }.sortedByDescending {
            it.codec.contains("avc", true) || it.codec.contains("264")
        }
    playerController?.play(url, headers, movieAlternates = backups, subtitle = subtitleConfig,
        movieStartedAt = startedAt, startPositionMs = positionMs, autoplay = autoplay)
    captionTask?.cancel(true)
    captionRequest++
    captionLookup = currentMovieStreams.firstOrNull { it.url == url }?.captionLookup
    captionStatus = "English unavailable"
    if (subtitleConfig == null) loadMovieCaption()
    bringPlayerOverlaysToFront()
    showPlayerControls()
    // A movie hides the browse pane on side-by-side screens — focus
    // moves to the play/pause button, since the list is gone.
    updateBrowseVisibility()
    if (isTv || isLandscape) playPauseButton.requestFocus()
    // No next-episode prefetch (v2.0.5): resolving the next episode
    // while this one plays doubled requests to the file server and
    // helped trip its 429 rate limit. Next now resolves on demand
    // in playAdjacentEpisode, which already worked as the fallback.
}


/** One-shot background title fetch for the top bar (v2.0.16).
 * The play-time fill in [playMovieStream] only runs when the title
 * is blank at play start — three versions still showed a bare back
 * arrow on TV, so the title must be getting blanked (or the fetch
 * discarded) after play start, on a path the play-time code never
 * sees. This helper is also called from [applyControlVisibility]
 * whenever the bar is drawn with a blank title, so the title heals
 * at display time no matter which path blanked it. One attempt per
 * subject (guarded by [titleFetchSubject]); a failed or discarded
 * attempt clears the guard so the next controls toggle retries.
 * Playback never waits for any of this. */
internal fun MainActivity.fetchTopBarTitle(subjectId: String) {
    if (subjectId.isBlank() || subjectId == titleFetchSubject) return
    if (playingMovieUrl?.startsWith("file:") == true) return
    titleFetchSubject = subjectId
    Thread {
        try {
            val fetched = movieBox.details(subjectId)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (playingMovie?.subjectId != subjectId) {
                    // Another title took over mid-fetch; let its own
                    // heal run instead of stamping a stale title.
                    titleFetchSubject = ""
                    return@runOnUiThread
                }
                val title = fetched.movie.title
                if (title.isBlank()) {
                    titleFetchSubject = ""
                    return@runOnUiThread
                }
                playingMovie = playingMovie?.copy(title = title)
                currentPlayTitle = title
                currentMovieDetails = fetched
                topTitleLabel.text = topBarTitle()
            }
        } catch (_: Exception) {
            // Title stays blank; playback is unaffected. Clear the
            // guard so a later controls toggle retries once more.
            titleFetchSubject = ""
        }
    }.apply { name = "title-fetch"; isDaemon = true; start() }
}


/** Switches the playing movie/episode to another resolved quality,
 * resuming at the current position. Same mechanism as Play — the
 * signed URL is swapped and progress is saved first — so it works
 * for movies and series episodes alike. */
internal fun MainActivity.switchMovieQuality(resolution: Int) {
    val movie = playingMovie ?: return
    val stream = currentMovieStreams.firstOrNull { it.resolution == resolution } ?: return
    if (stream.url == playingMovieUrl) {
        selectedQuality = resolution
        return
    }
    selectedQuality = resolution
    currentSubtitle = subtitleForStream(stream, currentMovieDetails?.takeIf { it.movie.subjectId == movie.subjectId })
    val position = playerController?.position() ?: 0L
    playMovieStream(movie, stream.url, stream.headers, position, playingEpisodeSeason, playingEpisodeEpisode, playingDubs, playerController?.wantsPlayback == true)
}


/** English subtitle for CC (the user wants English only): the first
 * subtitle whose language name is English/en. */
internal fun List<MovieBox.Subtitle>.englishSubtitle(): MovieBox.Subtitle? =
    firstOrNull { isEnglishCaption(it.name) }

internal fun isEnglishCaption(language: String?): Boolean {
    val name = language.orEmpty().trim().lowercase().replace('_', '-')
    return name == "english" || name == "en" || name == "eng" ||
        name.startsWith("en-") || name.startsWith("english ")
}

internal fun MainActivity.hasMovieCaptions() =
    playingMittiEpisode != null || currentSubtitle != null || playerController?.englishCaptionOverride() != null

/** Subtitle for the stream about to play: the English caption fetched
 * for this episode/title at resolve time (first), else the title's
 * own subtitles (extCaptions). Null when neither has one — the CC
 * button then hides, as before. */
internal fun MainActivity.subtitleForStream(
    stream: MovieBox.MovieStream,
    details: MovieBox.Details?,
): MovieBox.Subtitle? =
    stream.subtitleUrl.takeIf { it.isNotEmpty() }?.let { MovieBox.Subtitle("English", it, subRipFallback = true) }
        ?: details?.takeUnless { it.movie.isSeries }?.subtitles?.englishSubtitle()


internal fun MainActivity.loadMovieCaption() {
    val lookup = captionLookup ?: return
    val request = ++captionRequest
    captionStatus = "Checking…"
    captionTask = captionWorker.submit {
        val result = try {
            Result.success(movieBox.englishCaptionUrl(lookup))
        } catch (error: IOException) {
            Result.failure(error)
        }
        runOnUiThread {
            if (isDestroyed || stoppedForBackground || playingMovie == null || request != captionRequest) return@runOnUiThread
            val subtitle = result.getOrNull()?.let { MovieBox.Subtitle("English", it, subRipFallback = true) }
            captionStatus = if (result.isFailure) "Retry" else "English unavailable"
            if (subtitle != null && playerController?.englishCaptionOverride() == null) {
                subtitleConfigFor(subtitle)?.let { config ->
                    if (playerController?.attachMovieCaption(config) == true) currentSubtitle = subtitle
                }
            }
            applyControlVisibility()
            playerMenu?.refresh()
        }
    }
}

/** CC on/off for the playing title (player CC button). */
internal fun MainActivity.toggleSubtitles() {
    if (playingMittiEpisode != null) {
        subtitlesEnabled = !subtitlesEnabled
        setMittiCaptionState(subtitlesEnabled)
        updateCCButton()
        showPlayerControls()
        return
    }
    if (!hasMovieCaptions()) return
    subtitlesEnabled = !subtitlesEnabled
    playerController?.applySubtitlesEnabled(subtitlesEnabled)
    updateCCButton()
    showPlayerControls()
}


/** CC button state: cyan while subtitles are on, white while off.
 * (No isInitialized guard: the button is created in onCreate with the
 * rest of the overlay, and this only runs while a movie plays — the
 * same invariant the Quality/Audio buttons already rely on. A
 * ::prop.isInitialized check only compiles inside the declaring
 * class, so it cannot live in this file.) */
internal fun MainActivity.updateCCButton() {
    // Demo UI: the CC chip is muted teal with WHITE text while
    // subtitles are on (the demo's CC is deep teal, not bright cyan),
    // a plain grey chip while off.
    movieCCButton.isSelected = hasMovieCaptions() && subtitlesEnabled
    movieCCButton.contentDescription =
        if (!hasMovieCaptions()) captionStatus else if (subtitlesEnabled) "English subtitles on" else "Subtitles off"
}

/** Subtitle sizes (sp) offered in the CC menu. Medium (20sp) is the
 * default — the old ExoPlayer default scaled with the view height
 * and was far too big on TV. */
internal val subtitleSizeOptions = listOf(16f to "Chhota", 20f to "Medium", 24f to "Bara")

/** The persisted subtitle size (sp) — the CC menu's choice, kept
 * across restarts. */
internal var MainActivity.subtitleSizeSp: Float
    get() = getSharedPreferences("iptv", Context.MODE_PRIVATE)
        .getFloat("subtitle_size_sp", 20f)
    set(value) {
        getSharedPreferences("iptv", Context.MODE_PRIVATE).edit()
            .putFloat("subtitle_size_sp", value).apply()
    }

/** The persisted subtitle background (black box behind the text) —
 * the demo look, on by default. Off is the PR #13 text-only look. */
internal var MainActivity.subtitleBackground: Boolean
    get() = getSharedPreferences("iptv", Context.MODE_PRIVATE)
        .getBoolean("subtitle_background", true)
    set(value) {
        getSharedPreferences("iptv", Context.MODE_PRIVATE).edit()
            .putBoolean("subtitle_background", value).apply()
    }

/** Small popup menu anchored ABOVE its button — CC, Quality, Audio
 * (Netflix/YouTube style): a compact neutral-black glass box just
 * big enough for its rows, never a half/full-screen sheet. Tap a row
 * to apply live and move the checkmark; the popup stays open until
 * the same button, Back or an outside tap dismisses it. The CC popup also carries
 * a live subtitle preview. Identical on TV and phone. */
internal class PlayerPopupMenu(private val activity: MainActivity, val anchor: View) {
    private val checks = mutableListOf<Pair<TextView, () -> Boolean>>()
    private val refreshExtras = mutableListOf<() -> Unit>()
    private var surface: ScrollView? = null
    private val box = activity.column().apply {
        setBackgroundResource(R.drawable.dialog_surface)
        setPadding(activity.dp(6), activity.dp(6), activity.dp(6), activity.dp(6))
        minimumWidth = activity.dp(200)
    }

    /** Extra content at the top (e.g. the CC live preview). */
    fun addView(view: View, params: LinearLayout.LayoutParams) {
        box.addView(view, params)
    }

    /** One option row: label on the left, cyan checkmark on the
     * right while [checked] holds. Tap applies [onTap] live, then
     * refreshes every checkmark; the popup stays open. */
    fun row(text: String, checked: () -> Boolean, onTap: () -> Unit) {
        val check = activity.label("✓", 18, cyan).apply {
            visibility = if (checked()) View.VISIBLE else View.GONE
        }
        checks += check to checked
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
            setOnFocusChangeListener { _, hasFocus ->
                animateFocusScale(this, hasFocus)
                background = if (hasFocus) GradientDrawable().apply {
                    setColor(0x2affffff.toInt())
                    cornerRadius = activity.dp(componentRadiusDp).toFloat()
                } else null
            }
            addView(activity.label(text, 15, Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
            addView(check, LinearLayout.LayoutParams(-2, -2))
            setOnClickListener { onTap(); refresh() }
        }
        box.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /** A value row: label on the left, current [value] on the right
     * (e.g. "Size: Medium"). Tap runs [onTap] — usually cycling the
     * value — and refreshes; the popup stays open. */
    fun valueRow(label: String, value: () -> String, onTap: () -> Unit) {
        lateinit var valueView: TextView
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
            setOnFocusChangeListener { _, hasFocus ->
                animateFocusScale(this, hasFocus)
                background = if (hasFocus) GradientDrawable().apply {
                    setColor(0x2affffff.toInt())
                    cornerRadius = activity.dp(componentRadiusDp).toFloat()
                } else null
            }
            addView(activity.label(label, 15, Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
            valueView = activity.label(value(), 15, muted2)
            addView(valueView, LinearLayout.LayoutParams(-2, -2))
            setOnClickListener { onTap(); refresh() }
        }
        refreshExtras += { valueView.text = value() }
        box.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /** Extra refresh work a menu needs (e.g. the CC preview restyle). */
    var onRefresh: (() -> Unit)? = null

    /** Re-evaluates every checkmark and value text (and [onRefresh]). */
    fun refresh() {
        for ((view, isChecked) in checks) {
            view.visibility = if (isChecked()) View.VISIBLE else View.GONE
        }
        for (extra in refreshExtras) extra()
        onRefresh?.invoke()
    }

    fun dismiss(restoreFocus: Boolean = true) {
        if (activity.playerMenu !== this) return
        activity.playerMenu = null
        surface?.let { (it.parent as? ViewGroup)?.removeView(it) }
        surface = null
        if (restoreFocus && activity.isTv && anchor.isShown) anchor.requestFocus()
        activity.scheduleHideControls()
    }

    fun handleKey(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) dismiss()
            return true
        }
        val focused = activity.currentFocus
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val rows = (0 until box.childCount).map(box::getChildAt).filter { it.isFocusable }
                val index = rows.indexOf(focused)
                val next = if (index < 0) rows.firstOrNull() else rows.getOrNull(index +
                    if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                (next ?: anchor).requestFocus()
            }
            return true
        }
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (surface?.hasFocus() == true) { anchor.requestFocus(); return true }
            if (event.action == KeyEvent.ACTION_DOWN) dismiss()
        }
        return false
    }

    fun containsTouch(event: android.view.MotionEvent): Boolean {
        val rect = android.graphics.Rect()
        return listOfNotNull(surface, anchor).any {
            it.getGlobalVisibleRect(rect) && rect.contains(event.rawX.toInt(), event.rawY.toInt())
        }
    }

    fun show() {
        activity.playerMenu?.let { old ->
            old.dismiss()
            if (old.anchor === anchor) return
        }
        refresh()
        val host = activity.findViewById<FrameLayout>(android.R.id.content)
        val gap = activity.dp(6)
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val width = box.measuredWidth.coerceAtMost((host.width - gap * 2).coerceAtLeast(1))
        val origin = IntArray(2)
        val loc = IntArray(2)
        host.getLocationOnScreen(origin)
        anchor.getLocationOnScreen(loc)
        val above = (loc[1] - origin[1] - gap).coerceAtLeast(1)
        val height = box.measuredHeight.coerceAtMost(above)
        val scroll = ScrollView(activity).apply {
            isFocusable = false
            elevation = activity.dp(12).toFloat()
            addView(box)
        }
        host.addView(scroll, FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = (loc[0] - origin[0] + (anchor.width - width) / 2).coerceIn(0, (host.width - width).coerceAtLeast(0))
            topMargin = above - height
        })
        surface = scroll
        activity.playerMenu = this
        activity.mainHandler.removeCallbacks(activity.hideControlsRunnable)
        if (activity.isTv) anchor.requestFocus()
    }
}

/** CC menu (player CC button): a small popup above the chip — live
 * preview, English/Off, size (tap cycles Chhota → Medium → Bara)
 * and background toggle, all applied live while the popup stays
 * open (Back closes it). */
internal fun MainActivity.showSubtitlePopup(anchor: View) {
    val popup = PlayerPopupMenu(this, anchor)
    if (playingMittiEpisode != null) {
        popup.row("English subtitles", { subtitlesEnabled }) {
            subtitlesEnabled = true
            setMittiCaptionState(true)
            updateCCButton()
            popup.refresh()
        }
        popup.row("Off", { !subtitlesEnabled }) {
            subtitlesEnabled = false
            setMittiCaptionState(false)
            updateCCButton()
            popup.refresh()
        }
        popup.show()
        return
    }
    lateinit var preview: TextView
    popup.onRefresh = {
        preview.textSize = subtitleSizeSp
        preview.background = if (subtitleBackground) GradientDrawable().apply {
            setColor(0x99000000.toInt())
            cornerRadius = dp(componentRadiusDp).toFloat()
        } else null
    }
    // Live preview of the subtitle style (the demo's line).
    preview = label("English subtitle preview", 16, Color.WHITE).apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }
    popup.addView(preview, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    popup.valueRow("Captions", {
        if (hasMovieCaptions() && subtitlesEnabled) "English ✓" else if (hasMovieCaptions()) "English" else captionStatus
    }) {
        if (hasMovieCaptions() && !subtitlesEnabled) toggleSubtitles()
        else if (!hasMovieCaptions() && captionStatus == "Retry") loadMovieCaption()
    }
    popup.row("Off", { !subtitlesEnabled }) {
        if (subtitlesEnabled) toggleSubtitles()
    }
    popup.valueRow("Size", {
        subtitleSizeOptions.firstOrNull { it.first == subtitleSizeSp }?.second ?: "Medium"
    }) {
        val current = subtitleSizeOptions.indexOfFirst { it.first == subtitleSizeSp }.coerceAtLeast(0)
        val (size, _) = subtitleSizeOptions[(current + 1) % subtitleSizeOptions.size]
        subtitleSizeSp = size
        playerController?.setSubtitleSize(size)
    }
    popup.row("Black background", { subtitleBackground }) {
        subtitleBackground = !subtitleBackground
        playerController?.applySubtitleBackground(subtitleBackground)
    }
    popup.show()
}


/** Play the previous/next episode from the player (Prev/Next buttons).
 * Resolves the episode in the background on demand (no prefetch). */
internal fun MainActivity.playAdjacentEpisode(delta: Int) {
    if (playingMittiEpisode != null) {
        val target = mittiDeBawayStore.episode(playingEpisodeEpisode + delta)
        if (target == null) {
            toast(if (delta > 0) "Latest episode chal raha hai." else "Pehla episode hai.")
            return
        }
        val (savedPosition, savedDuration) = mittiDeBawayStore.position(target.number)
        playMittiEpisode(target, savedPosition.takeIf { savedDuration > 0 } ?: 0L)
        return
    }
    val movie = playingMovie ?: return
    val season = playingEpisodeSeason
    val episode = playingEpisodeEpisode
    if (season <= 0 || episode <= 0) return
    val target = adjacentEpisode(playingSeriesSeasons, season, episode, delta)
        ?: if (delta < 0 && episode > 1 && playingSeriesSeasons.none { it.number == season }) {
            SeriesEpisode(season, MovieBox.EpisodeRef(episode - 1))
        } else null
    if (target == null) {
        toast(if (delta > 0) "Aakhri episode hai." else "Pehla episode hai.")
        return
    }
    toast("Episode load ho raha hai…")
    imports.execute {
        try {
            val details = currentMovieDetails?.takeIf { it.movie.subjectId == movie.subjectId }
                ?: movieBox.details(movie.subjectId)
            val streams = movieBox.episodeStreams(details, target.season, target.episode.number)
            runOnUiThread {
                if (isDestroyed || playingMovie !== movie ||
                    playingEpisodeSeason != season || playingEpisodeEpisode != episode
                ) return@runOnUiThread
                if (streams.isEmpty()) {
                    toast("Episode nahi mila.")
                    return@runOnUiThread
                }
                val player = playerController
                if (delta > 0 && player != null && player.duration() > 0 &&
                    player.duration() - player.position() in 0..20_000L
                ) {
                    movieStore.markEpisodeWatched(movie.subjectId, season, episode)
                }
                playAdjacentStreams(movie, target.season, target.episode.number, streams)
            }
        } catch (_: IOException) {
            runOnUiThread { toast("Episode load nahi ho saka.") }
        }
    }
}


private fun MainActivity.playAdjacentStreams(
    movie: MovieBox.Movie,
    season: Int,
    target: Int,
    streams: List<MovieBox.MovieStream>,
) {
    if (streams.isEmpty()) return
    currentMovieStreams = streams
    val stream = streams.firstOrNull { it.resolution == selectedQuality } ?: streams.first()
    selectedSeason = season
    selectedEpisode = target
    selectedQuality = stream.resolution
    // Next/Prev episode: its own caption (the details here are the
    // same title's, when available).
    currentSubtitle = subtitleForStream(
        stream,
        currentMovieDetails?.takeIf { it.movie.subjectId == movie.subjectId },
    )
    playMovieStream(
        movie, stream.url, stream.headers, 0L,
        episodeSeason = season, episodeNumber = target, dubs = playingDubs,
    )
    applyControlVisibility()
}


internal fun MainActivity.setMovieMeta(movie: MovieBox.Movie, season: Int = 0, episode: Int = 0) {
    val label = if (movie.isSeries && season > 0 && episode > 0) " S$season E$episode" else ""
    metaName.text = movie.title + label
    metaCategory.text = if (movie.isSeries) "Series" else "Movie"
    metaCategory.visibility = View.VISIBLE
    metaLiveBadge.visibility = View.GONE
}


internal fun MainActivity.restoreMoviePlayback(saved: Bundle?) {
    if (saved == null) return
    val url = saved.getString(STATE_MOVIE_URL) ?: return
    val title = saved.getString(STATE_MOVIE_TITLE).orEmpty()
    val position = saved.getLong(STATE_MOVIE_POS, 0L)
    if (url.startsWith("yt-mitti:")) {
        val episode = mittiDeBawayStore.episode(saved.getInt("movie_episode", 0)) ?: return
        openMovies()
        selectMoviesTab(MoviesTab.SHOWS)
        playMittiEpisode(episode, position)
        return
    }
    val headers = saved.getStringArrayList(STATE_MOVIE_HEADERS).orEmpty()
        .mapNotNull { raw ->
            val parts = raw.split("\u0001")
            if (parts.size == 2) parts[0] to parts[1] else null
        }.toMap()
    selectedQuality = saved.getInt("movie_quality", 0)
    resumeSavedPlayback(
        MovieBox.Movie(
            subjectId = saved.getString("movie_subject_id").orEmpty(),
            title = title,
            isSeries = saved.getBoolean("movie_is_series", false),
        ),
        url, headers, position,
        episodeSeason = saved.getInt("movie_season", 0),
        episodeNumber = saved.getInt("movie_episode", 0),
    )
}


internal fun MainActivity.updateMovieTimes(position: Long, duration: Long) {
    seekLabel.text = if (selected != null && isTv) {
        val behind = (duration - position).coerceAtLeast(0L)
        if (behind < 1_000L) "LIVE" else "−${formatTime(behind)}"
    } else {
        "${formatTime(position.coerceAtLeast(0L))} / ${formatTime(duration.coerceAtLeast(0L))}"
    }
}

/** Demo UI (v2.0.11): title for the top player bar — "The Body •
 * S1:E1" for a series episode, the plain title for a movie. */
internal fun MainActivity.topBarTitle(): String {
    val movie = playingMovie ?: return ""
    // The playing title can be blank on resume paths (a stored
    // Continue Watching entry without a title); fall back to the
    // title the details screen loaded, so the bar never shows a
    // lonely back arrow with no title.
    val title = movie.title.ifBlank { currentPlayTitle }
        .ifBlank { currentMovieDetails?.movie?.title.orEmpty() }
    return if (playingEpisodeSeason > 0 && playingEpisodeEpisode > 0 && title.isNotBlank()) {
        "$title • S${playingEpisodeSeason}:E${playingEpisodeEpisode}"
    } else {
        title
    }
}

/** Demo UI: does the playing series episode have a next one? The
 * count must be known — after a Continue Watching resume the
 * seasons are not loaded yet, and then Up Next stays hidden, just
 * like the Prev/Next buttons. */
internal data class SeriesEpisode(val season: Int, val episode: MovieBox.EpisodeRef)

internal fun adjacentEpisode(
    seasons: List<MovieBox.Season>,
    season: Int,
    episode: Int,
    direction: Int,
): SeriesEpisode? {
    if (season <= 0 || episode <= 0 || direction == 0) return null
    val current = seasons.firstOrNull { it.number == season } ?: return null
    if (direction > 0) {
        current.episodes.filter { it.number > episode }.minByOrNull { it.number }
            ?.let { return SeriesEpisode(season, it) }
        val next = seasons.filter { it.number > season && it.episodes.isNotEmpty() }.minByOrNull { it.number }
            ?: return null
        return SeriesEpisode(next.number, next.episodes.minBy { it.number })
    }
    current.episodes.filter { it.number < episode }.maxByOrNull { it.number }
        ?.let { return SeriesEpisode(season, it) }
    val previous = seasons.filter { it.number < season && it.episodes.isNotEmpty() }.maxByOrNull { it.number }
        ?: return null
    return SeriesEpisode(previous.number, previous.episodes.maxBy { it.number })
}

internal fun MainActivity.nextMovieEpisode(): SeriesEpisode? =
    if (playingMittiEpisode != null && mittiDeBawayStore.episode(playingEpisodeEpisode + 1) != null)
        SeriesEpisode(1, MovieBox.EpisodeRef(playingEpisodeEpisode + 1))
    else adjacentEpisode(playingSeriesSeasons, playingEpisodeSeason, playingEpisodeEpisode, 1)

private fun MainActivity.upNextKey() =
    "${playingMovie?.subjectId}:${playingEpisodeSeason}:${playingEpisodeEpisode}"

/** The Up Next trigger, called from the 500ms seek ticker: in the
 * last 20s of a series episode the card appears with a 10s
 * auto-play countdown. Seeking away from the end hides it again. */
internal fun MainActivity.checkUpNext(position: Long, duration: Long) {
    val remaining = duration - position
    if (remaining > 25_000) {
        hideUpNextCard()
        return
    }
    if (remaining <= 0 || remaining > 20_000) return
    if (upNextShownFor == upNextKey()) return
    val next = nextMovieEpisode() ?: return
    showUpNextCard(next)
}

internal fun MainActivity.showUpNextCard(next: SeriesEpisode) {
    val movie = playingMovie ?: return
    val title = next.episode.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
    upNextTitle.text = "Up Next: S${next.season} E${next.episode.number}$title"
    upNextCountdownValue = 10
    upNextCountdown.text = "Auto-plays in 10s"
    upNextShownFor = upNextKey()
    LogoLoader.load(this, movie.posterUrl, upNextThumb, maxDimension = 192)
    upNextCard.visibility = View.VISIBLE
    applyControlVisibility()
    mainHandler.removeCallbacks(upNextTickRunnable)
    mainHandler.postDelayed(upNextTickRunnable, 1000)
}

internal fun MainActivity.hideUpNextCard() {
    mainHandler.removeCallbacks(upNextTickRunnable)
    upNextShownFor = null
    upNextCard.visibility = View.GONE
}

internal fun MainActivity.resumeSavedPlayback(
    movie: MovieBox.Movie, url: String, headers: Map<String, String>, position: Long,
    episodeSeason: Int, episodeNumber: Int,
) {
    if (movie.subjectId == MittiDeBawayStore.SUBJECT_ID) {
        val episode = mittiDeBawayStore.episode(episodeNumber) ?: return
        playMittiEpisode(episode, position)
        return
    }
    if (url.startsWith("file:") || movie.subjectId.isBlank()) {
        // A local file has no alternate qualities — drop any stale
        // stream list so the quality switcher cannot offer another
        // title's streams for this playback.
        currentMovieStreams = emptyList()
        playMovieStream(movie, url, headers, position, episodeSeason, episodeNumber)
        return
    }
    status.text = "Playback link refresh ho raha hai…"
    resumeMovie(MovieStore.ContinueEntry(movie.subjectId, movie.title, movie.posterUrl,
        position, 0L, selectedQuality, System.currentTimeMillis(), episodeSeason, episodeNumber,
        movie.isSeries), fullScreen)
}
