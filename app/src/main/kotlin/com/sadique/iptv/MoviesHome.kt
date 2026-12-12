package com.sadique.iptv

import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.content.res.ColorStateList

/** Personal viewing history followed by the provider catalog and saved favorites. */
internal fun MainActivity.renderMoviesHome() {
    movieResults.removeAllViews()
    val continuing = movieStore.continueWatching()
    val favorites = movieStore.favoritesList()
    movieStatus.text = if (continuing.isEmpty() && favorites.isEmpty() && !movieFeedLoaded) {
        "Search movies & series or browse the catalogue."
    } else ""
    movieStatus.visibility = if (movieStatus.text.isNotEmpty()) View.VISIBLE else View.GONE
    val bands = mutableListOf<List<View>>()
    val episodeActions = mutableListOf<Pair<View, View>>()
    if (continuing.isNotEmpty()) {
        movieResults.addView(sectionLabel("Continue Watching"))
        val cards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val posters = mutableListOf<View>()
        for (entry in continuing) {
            val card = column().apply {
                id = View.generateViewId()
                tag = "continue:${entry.subjectId}"
                isFocusable = true
                val inset = dp(POSTER_PADDING_DP)
                setPadding(inset, inset, inset, inset)
                background = rowBackground(false)
                if (!isTv) setOnFocusChangeListener { _, focused -> animateFocusScale(this, focused) }
                setOnClickListener {
                    rememberMovieBrowsePosition(this)
                    resumeMovie(entry)
                }
                setOnLongClickListener {
                    android.app.AlertDialog.Builder(this@renderMoviesHome)
                        .setMessage("Remove from Continue Watching?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ ->
                            movieStore.removeContinue(entry.subjectId)
                            renderCurrentMoviesTab()
                        }.show()
                    true
                }
                val info = if (isTv) column().apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(10), 0, dp(8), 0)
                } else this
                if (isTv) orientation = LinearLayout.HORIZONTAL
                addView(posterTile(entry.posterUrl, entry.title, subjectId = entry.subjectId, isSeries = entry.isSeries,
                    imageSize = dp(240), portraitCard = !isTv, fitEntirePoster = isTv),
                    LinearLayout.LayoutParams(if (isTv) dp(POSTER_HEIGHT_DP * 2 / 3) else -1, dp(POSTER_HEIGHT_DP)))
                if (isTv) addView(info, LinearLayout.LayoutParams(0, dp(POSTER_HEIGHT_DP), 1f))
                val titleLabel = label(entry.title, if (isTv) 16 else 12, textColor).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                info.addView(titleLabel, LinearLayout.LayoutParams(-1, -2))
                if (isTv) revealFocusedTitle(this, titleLabel)
                info.addView(ProgressBar(this@renderMoviesHome, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = (entry.progress * 100).toInt()
                    progressTintList = ColorStateList.valueOf(cyan)
                }, LinearLayout.LayoutParams(-1, dp(5)))
                val actionLabel = entry.actionLabel
                info.addView(label(actionLabel, 12, textColor), LinearLayout.LayoutParams(-1, -2))
                val remaining = when {
                    entry.durationMs > 0 -> "${formatTime(entry.remainingMs)} left"
                    entry.positionMs > 0 -> formatTime(entry.positionMs)
                    else -> ""
                }
                if (remaining.isNotEmpty()) {
                    info.addView(label(remaining, 12, muted), LinearLayout.LayoutParams(-1, -2))
                }
                contentDescription = listOf(entry.title, actionLabel, remaining).filter { it.isNotEmpty() }.joinToString(", ")
            }
            posters += card
            val item = if (isTv && entry.isSeries) column().apply {
                addView(card)
                val episodes = button("Episodes") {
                    rememberMovieBrowsePosition(findViewWithTag<View>("episodes:${entry.subjectId}"))
                    openMovieDetails(MovieBox.Movie(subjectId = entry.subjectId, title = entry.title,
                        posterUrl = entry.posterUrl, isSeries = true), enterEpisodes = true)
                }.apply {
                    id = View.generateViewId()
                    tag = "episodes:${entry.subjectId}"
                    contentDescription = "Episodes of ${entry.title}"
                    nextFocusUpId = card.id
                }
                compactMovieButton(episodes)
                episodeActions += card to episodes
                addView(episodes, LinearLayout.LayoutParams(-1, dp(32)))
            } else card
            cards.addView(item)
        }
        bands += posters
        movieResults.addView(posterScroller(cards, resume = true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
    }
    val sections = buildList {
        add("Top Picks for You" to movieFeedRecommended)
        if (movieFeedLoaded) {
            add("Pakistani Dramas" to (listOf(mittiMovie()) + dramaCatalog.shows).distinctBy { titleKey(it.title) })
            add("Trending" to trendingTitles)
            add("Popular Movies" to movieFeedRecommended.filterNot { it.isSeries }.take(18))
        }
        add("New Releases" to movieFeedNew)
        add("Favorites" to favorites)
    }
    for ((title, titles) in sections) {
        if (titles.isNotEmpty()) {
            movieResults.addView(buildMoviesRail(title, titles, bands), LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(4)
            })
        }
    }
    if (!movieFeedLoaded) loadMovieFeed()
    if (isTv) {
        linkMovieBands(bands, moviesTabRow.getChildAt(0))
        for ((card, episodes) in episodeActions) {
            episodes.nextFocusDownId = if (card.nextFocusDownId == card.id) episodes.id else card.nextFocusDownId
            card.nextFocusDownId = episodes.id
            episodes.nextFocusUpId = card.id
            episodes.nextFocusLeftId = card.nextFocusLeftId
            episodes.nextFocusRightId = card.nextFocusRightId
        }
    }
    linkMoviesTabFocus()
    if (!isTv) movieResultsScroll.post { movieResultsScroll.scrollTo(0, 0) }
}
