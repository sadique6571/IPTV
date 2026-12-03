package com.sadique.iptv

import android.view.View
import android.widget.HorizontalScrollView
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
            val cardWidth = dp(POSTER_WIDTH_DP)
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
                addView(posterTile(entry.posterUrl, entry.title, subjectId = entry.subjectId, isSeries = entry.isSeries,
                    fitPoster = true), LinearLayout.LayoutParams(cardWidth, dp(POSTER_HEIGHT_DP)))
                addView(label(entry.title, 12, textColor).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(cardWidth, -2))
                addView(ProgressBar(this@renderMoviesHome, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = (entry.progress * 100).toInt()
                    progressTintList = ColorStateList.valueOf(cyan)
                }, LinearLayout.LayoutParams(cardWidth, dp(5)))
                val actionLabel = entry.actionLabel
                addView(label(actionLabel, 12, textColor), LinearLayout.LayoutParams(cardWidth, -2))
                val remaining = when {
                    entry.durationMs > 0 -> "${formatTime(entry.remainingMs)} left"
                    entry.positionMs > 0 -> formatTime(entry.positionMs)
                    else -> ""
                }
                if (remaining.isNotEmpty()) {
                    addView(label(remaining, 12, muted), LinearLayout.LayoutParams(cardWidth, -2))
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
            cards.addView(item, LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = dp(POSTER_GAP_DP)
            })
        }
        bands += posters
        movieResults.addView(HorizontalScrollView(this).apply {
            movieScroller(this)
            isHorizontalScrollBarEnabled = false
            addView(cards)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
    }
    for ((title, titles) in listOf("Top Picks for You" to movieFeedRecommended, "New Releases" to movieFeedNew, "Favorites" to favorites)) {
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
