package com.sadique.iptv

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Horizontal poster rails (v2.0.35) + the See All full-list screen.
 * D-pad LEFT/RIGHT moves between cards on TV (the scroller follows the
 * focused card); touch scrolls on phones. A See All list sits on top
 * of the current tab — Back returns to the tab (see onBackPressed).
 */

/** A See All list open over the current tab. */
internal data class MoviesSeeAll(val title: String, val movies: List<MovieBox.Movie>)

/** One rail: section header (title + See All) + a horizontal row of
 * poster cards. */
internal fun MainActivity.buildMoviesRail(title: String, movies: List<MovieBox.Movie>, bands: MutableList<List<View>>): View {
    val rail = column()
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    header.addView(sectionLabel(title), LinearLayout.LayoutParams(0, -2, 1f))
    val seeAll = button("See All", R.drawable.ic_chevron_right, iconEnd = true) { showMoviesSeeAll(title, movies) }
    compactMovieButton(seeAll)
    seeAll.tag = "seeAll:$title"
    header.addView(seeAll)
    rail.addView(header)
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    // Only the cards visible at first load eagerly — the rest of the
    // rail loads on the prefetch pool, so the visible posters never
    // queue behind off-screen ones.
    val eagerCount = if (isTv) 8 else 4
    for ((index, movie) in movies.withIndex()) {
        row.addView(posterCard(movie, backgroundLoad = index >= eagerCount).apply { tag = "poster:$title:${movie.subjectId}" }, LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = dp(12)
        })
    }
    if (isTv) {
        bands += listOf(seeAll)
        bands += (0 until row.childCount).map(row::getChildAt)
    }
    val scroller = HorizontalScrollView(this).apply {
        movieScroller(this)
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(row)
    }
    rail.addView(scroller)
    return rail
}

/** Poster card: 2:3 poster + title + year (and a HINDI note for
 * Hindi-dubbed titles). Tapping opens the details pane. */
internal fun MainActivity.posterCard(movie: MovieBox.Movie, backgroundLoad: Boolean = false): View {
    val cardWidth = dp(if (isTv) 122 else 128)
    val posterHeight = dp(if (isTv) 147 else 180)
    val card = column().apply {
        contentDescription = listOf(movie.title, movie.year).filter { it.isNotBlank() }.joinToString(", ")
        id = View.generateViewId()
        isFocusable = true
        isClickable = true
        tag = "poster:${movie.subjectId}"
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = rowBackground(false)
        if (!isTv) setOnFocusChangeListener { _, hasFocus -> animateFocusScale(this, hasFocus) }
        setOnClickListener {
            rememberMovieBrowsePosition(this)
            openMovieDetails(movie)
        }
    }
    card.addView(
        posterTile(movie.posterUrl, movie.title, backgroundLoad, movie.subjectId, movie.isSeries, movie.year),
        LinearLayout.LayoutParams(cardWidth, posterHeight),
    )
    card.addView(TextView(this).apply {
        text = movie.title
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(textColor)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }, LinearLayout.LayoutParams(cardWidth, -2).apply { topMargin = dp(6) })
    val yearText = movie.year + if (movie.isHindi) " · HINDI" else ""
    if (yearText.isNotEmpty()) {
        card.addView(TextView(this).apply {
            text = yearText
            textSize = 12f
            setTextColor(muted2)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(cardWidth, -2))
    }
    return card
}

/** Opens a rail's full list (vertical rows, like search results). */
internal fun MainActivity.showMoviesSeeAll(title: String, movies: List<MovieBox.Movie>) {
    moviesSeeAll = MoviesSeeAll(title, movies)
    renderCurrentMoviesTab()
    if (isTv) restoreMovieBrowseFocus(null)
}

internal fun MainActivity.renderMoviesSeeAll(seeAll: MoviesSeeAll) {
    movieResults.removeAllViews()
    movieStatus.text = "${seeAll.title} — ${seeAll.movies.size} movies"
    val rows = mutableListOf<View>()
    for ((index, movie) in seeAll.movies.withIndex()) {
        val row = movieRow(movie, backgroundLoad = index >= 6)
        rows += row
        movieResults.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        })
    }
    linkMovieRowActions(rows)
    setFirstContentBackLink(rows.firstOrNull())
    linkMoviesTabFocus()
    if (!isTv) movieResultsScroll.post { movieResultsScroll.scrollTo(0, 0) }
}
