package com.sadique.iptv

import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * Movies tabs (v2.0.35): the Netflix-style navigation — Home /
 * Movies / TV Shows / Genres / My List (+ Downloads on mobile only).
 * Mobile shows them as a top chip row, TV as the sidebar column
 * (v2.0.37, MoviesSidebar.kt) — both are the same moviesTabRow, built
 * once in buildMoviesView; selectMoviesTab switches the content,
 * renderCurrentMoviesTab re-renders whatever is showing (used after
 * feed arrival, favorite toggles and Back from details, without
 * changing the tab).
 */
internal enum class MoviesTab(val label: String) {
    HOME("Home"),
    MOVIES("Movies"),
    SHOWS("TV Shows"),
    GENRES("Genres"),
    MY_LIST("My List"),
    DOWNLOADS("Downloads"),
}

private val catalogGenres = linkedMapOf(
    "Action" to "act", "Animation" to "ani", "Comedy" to "cmy", "Crime" to "crm",
    "Documentary" to "doc", "Drama" to "drm", "Family" to "fml", "Fantasy" to "fnt",
    "History" to "hst", "Horror" to "hrr", "Music" to "msc", "Reality" to "rly",
    "Romance" to "rma", "Sci-Fi" to "scf", "Sports" to "spt", "Thriller" to "trl", "War" to "war",
)

/** Builds the tab chip row (mobile only, once, in buildMoviesView).
 * TV uses the sidebar column instead (MoviesSidebar.kt) — both are
 * the same moviesTabRow, so tab switching works identically. */
internal fun MainActivity.buildMoviesTabsRow(): LinearLayout {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for (tab in MoviesTab.values()) {
        val chipView = chip(tab.label) { selectMoviesTab(tab) }
        compactMovieButton(chipView)
        chipView.tag = tab
        chipView.id = View.generateViewId()
        chipView.isSelected = tab == moviesTab
        refreshFilterText(chipView)
        chipView.nextFocusUpId = if (isTv) moviesHeaderButton.id else movieSearchInput.id
        row.addView(chipView, LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = dp(8)
        })
    }
    return row
}

/** Points a first content view back at the navigation: UP to the
 * tabs on mobile (tabs sit above the content), LEFT to the sidebar
 * on TV (the sidebar sits left of the content). */
internal fun MainActivity.setFirstContentBackLink(view: View?) {
    if (view == null) return
    val target = firstMoviesTabChipId()
    view.nextFocusUpId = target
}

/** Switches the Movies tab and renders its content. Clears any search
 * or See All list — a tab is a fresh start. */
internal fun MainActivity.selectMoviesTab(tab: MoviesTab) {
    moviesTab = tab
    movieResultsAreSearch = false
    if (isTv) movieResultsScroll.scrollTo(0, 0)
    movieSearchRequest++
    movieSearchTask?.cancel(true)
    movieSearchFilters.visibility = View.GONE
    moviesReturnPosition = null
    moviesSeeAll = null
    markChipByTag(moviesTabRow, tab)
    renderCurrentMoviesTab()
}

/** Re-renders whatever the Movies section is currently showing (the
 * current tab, or the See All list on top of it). Never changes the
 * tab — that is selectMoviesTab's job. */
internal fun MainActivity.renderCurrentMoviesTab() {
    val previous = if (isTv) movieResults.findFocus()?.let { movieBrowsePosition(it) } else null
    movieStatus.visibility = View.VISIBLE
    movieProgress.visibility = View.GONE
    val seeAll = moviesSeeAll
    if (seeAll != null) {
        renderMoviesSeeAll(seeAll)
    } else when (moviesTab) {
        MoviesTab.HOME -> renderMoviesHome()
        MoviesTab.MOVIES -> renderCatalogGrid("Movies", movieCatalog.filterNot { it.isSeries })
        MoviesTab.SHOWS -> renderCatalogGrid("TV Shows", movieCatalog.filter { it.isSeries })
        MoviesTab.GENRES -> renderMoviesGenres()
        MoviesTab.MY_LIST -> renderMyList()
        MoviesTab.DOWNLOADS -> renderDownloads()
    }
    // v2.0.25: the mini player goes wide on an empty Home and
    // restores 55/45 when content opens — re-check the split after
    // every content render.
    updateMiniPlayerLayout()
    if (previous != null && moviesListPane.isShown) restoreMovieBrowseFocus(previous)
}

private fun MainActivity.renderCatalogGrid(title: String, movies: List<MovieBox.Movie>) {
    movieResults.removeAllViews()
    if (!movieFeedLoaded) loadMovieFeed()
    movieStatus.text = if (movieFeedLoaded) "$title · ${movies.size}" else "Loading $title…"
    if (movies.isNotEmpty()) addMovieGrid(movies.latestFirst(), moviesTabRow.findViewWithTag(moviesTab))
    linkMoviesTabFocus()
}

private fun MainActivity.renderMyList() {
    movieResults.removeAllViews()
    val movies = movieStore.favoritesList()
    movieStatus.text = if (movies.isEmpty()) "Abhi koi Fav Movie nahi hai — movie khol kar ♥ dabayein." else "My List · ${movies.size}"
    if (movies.isEmpty()) {
        linkMoviesTabFocus()
        return
    }
    val rows = mutableListOf<View>()
    for ((index, movie) in movies.withIndex()) {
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

private fun MainActivity.renderMoviesGenres() {
    movieResults.removeAllViews()
    if (!movieFeedLoaded) loadMovieFeed()
    val available = catalogGenres.filterValues { code -> movieCatalog.any { code in it.genres } }
    if (available.isEmpty()) {
        movieStatus.text = if (movieFeedLoaded) "No genres available." else "Loading genres…"
        linkMoviesTabFocus()
        return
    }
    if (moviesGenre !in available) moviesGenre = available.keys.first()
    val tabs = moviesTabRow.findViewWithTag<View>(MoviesTab.GENRES)
    val genreRow = LinearLayout(this)
    val chips = available.keys.map { genre ->
        chip(genre) {
            if (moviesGenre != genre) {
                moviesGenre = genre
                renderCurrentMoviesTab()
            }
        }.apply {
            compactMovieButton(this)
            tag = genre
            id = View.generateViewId()
            isSelected = genre == moviesGenre
            refreshFilterText(this)
            nextFocusUpId = tabs.id
            genreRow.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
    }
    linkMovieStrip(chips)
    movieResults.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        movieScroller(this)
        addView(genreRow)
    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    val selected = chips.first { it.isSelected }
    val movies = movieCatalog.filter { available.getValue(moviesGenre) in it.genres }.latestFirst()
    movieStatus.text = "$moviesGenre · ${movies.size}"
    val grid = addMovieGrid(movies, selected)
    for (chip in chips) chip.nextFocusDownId = grid.getChildAt(0).id
    linkMoviesTabFocus()
    tabs.nextFocusDownId = selected.id
}

/** Id of the first tab button (Home) — the back-link target of the
 * first content view (UP on mobile, LEFT on TV) and the DOWN target
 * of the search field. */
internal fun MainActivity.firstMoviesTabChipId(): Int =
    moviesTabRow.getChildAt(0)?.id ?: View.NO_ID

/** Links the tab buttons to the first focusable content view and
 * that view back to the first tab button, so D-pad navigation never
 * gets stuck between the navigation and the content. Re-run on every
 * render, since the first content view changes. TV: the sidebar sits
 * LEFT of the content, so the link is RIGHT/LEFT; mobile: the tabs
 * sit ABOVE the content, so it is DOWN/UP. */
internal fun MainActivity.linkMoviesTabFocus() {
    val first = firstFocusableDeep(movieResults)
    if (first != null && first.id == View.NO_ID) first.id = View.generateViewId()
    val firstId = first?.id ?: View.NO_ID
    if (isTv) movieSearchInput.nextFocusDownId = if (movieSearchFilters.isShown) {
        movieSearchFilters.getChildAt(0).id
    } else firstId
    for (i in 0 until moviesTabRow.childCount) {
        val child = moviesTabRow.getChildAt(i) ?: continue
        child.nextFocusDownId = if (isTv && movieSearchFilters.isShown) movieSearchFilters.getChildAt(0).id else firstId
    }
    if (first != null) {
        first.nextFocusUpId = moviesTabRow.findViewWithTag<View>(moviesTab)?.id ?: firstMoviesTabChipId()
    }
}

/** Depth-first search for the first focusable view inside a group
 * (hero buttons and rail cards are nested, not direct children). */
internal fun MainActivity.firstFocusableDeep(group: ViewGroup): View? {
    for (i in 0 until group.childCount) {
        val child = group.getChildAt(i) ?: continue
        if (child.visibility != View.VISIBLE) continue
        if (child.isFocusable && child !is HorizontalScrollView) return child
        if (child is ViewGroup) {
            firstFocusableDeep(child)?.let { return it }
        }
    }
    return null
}
