package com.sadique.iptv

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Home poster rails and their See All grid.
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
    if (isTv) seeAll.minimumHeight = dp(27)
    header.addView(seeAll, LinearLayout.LayoutParams(-2, if (isTv) dp(28) else -2))
    rail.addView(header)
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    // Only the cards visible at first load eagerly — the rest of the
    // rail loads on the prefetch pool, so the visible posters never
    // queue behind off-screen ones.
    val eagerCount = if (isTv) 6 else 4
    for ((index, movie) in movies.withIndex()) {
        row.addView(posterCard(movie, backgroundLoad = index >= eagerCount).apply {
            tag = "poster:$title:${movie.subjectId}"
        })
    }
    if (isTv) {
        bands += listOf(seeAll)
        bands += (0 until row.childCount).map(row::getChildAt)
    }
    rail.addView(posterScroller(row))
    return rail
}

/** Shared discovery card. OK opens details and a long press toggles the favorite. */
internal fun MainActivity.posterCard(movie: MovieBox.Movie, backgroundLoad: Boolean = false,
    deferPoster: ((() -> Unit) -> Unit)? = null): View {
    val posterHeight = dp(POSTER_HEIGHT_DP)
    val card = column().apply {
        contentDescription = listOf(movie.title, movie.year).filter { it.isNotBlank() }.joinToString(", ")
        id = View.generateViewId()
        isFocusable = true
        isClickable = true
        tag = "poster:${movie.subjectId}"
        val inset = dp(POSTER_PADDING_DP)
        setPadding(inset, inset, inset, inset)
        background = rowBackground(false)
        if (!isTv) setOnFocusChangeListener { _, hasFocus -> animateFocusScale(this, hasFocus) }
        setOnClickListener {
            rememberMovieBrowsePosition(this)
            openMovieDetails(movie)
        }
        setOnLongClickListener {
            val added = movieStore.toggleFavorite(movie)
            toast(if (added) "Fav Movies mein add ho gayi." else "Fav Movies se nikal di.")
            renderCurrentMoviesTab()
            true
        }
    }
    card.addView(
        posterTile(movie.posterUrl, movie.title, backgroundLoad, movie.subjectId, movie.isSeries, movie.year,
            imageSize = if (isTv) resources.displayMetrics.widthPixels / 2 else dp(240), deferLoad = deferPoster, portraitCard = true),
        LinearLayout.LayoutParams(-1, posterHeight),
    )
    val titleLabel = TextView(this).apply {
        text = movie.title
        includeFontPadding = false
        textSize = if (isTv) 14f else 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(textColor)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    card.addView(titleLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
    if (isTv) revealFocusedTitle(card, titleLabel)
    val yearText = listOf(movie.channelName, movie.year, "Hindi".takeIf { movie.isHindi }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
    if (yearText.isNotEmpty()) {
        card.addView(TextView(this).apply {
            text = yearText
            includeFontPadding = false
            textSize = 11f
            setTextColor(muted2)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2))
    }
    return card
}

/** A TV viewer can read the full name while staying on a compact card. */
internal fun revealFocusedTitle(card: View, title: TextView) {
    title.isSingleLine = true
    title.marqueeRepeatLimit = -1
    card.setOnFocusChangeListener { _, focused ->
        title.ellipsize = if (focused) TextUtils.TruncateAt.MARQUEE else TextUtils.TruncateAt.END
        title.isSelected = focused
        val art = (card as? android.view.ViewGroup)?.getChildAt(0)
        if (art != null && card.tag?.toString()?.startsWith("poster:") == true) {
            val scale = if (focused) 1.05f else 1f
            art.animate().scaleX(scale).scaleY(scale).setDuration(130).start()
        }
    }
}

/** Open the full rail as a grid. Back restores focus to its See All button. */
internal fun MainActivity.showMoviesSeeAll(title: String, movies: List<MovieBox.Movie>) {
    moviesSeeAll = MoviesSeeAll(title, movies)
    renderCurrentMoviesTab()
    if (isTv) restoreMovieBrowseFocus(null)
}

internal fun MainActivity.renderMoviesSeeAll(seeAll: MoviesSeeAll) {
    movieResults.removeAllViews()
    movieStatus.text = "${seeAll.title} — ${seeAll.movies.size}"
    addMovieGrid(seeAll.movies, moviesTabRow.findViewWithTag(moviesTab))
    linkMoviesTabFocus()
    if (!isTv) movieResultsScroll.post { movieResultsScroll.scrollTo(0, 0) }
}
