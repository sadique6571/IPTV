package com.sadique.iptv

import android.view.View
import android.widget.LinearLayout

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
    if (continuing.isNotEmpty()) bands += addWatchingHero(continuing)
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
    }
    linkMoviesTabFocus()
    if (!isTv) movieResultsScroll.post { movieResultsScroll.scrollTo(0, 0) }
}
