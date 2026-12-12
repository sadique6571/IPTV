package com.sadique.iptv

internal fun List<MovieBox.Movie>.latestFirst() = sortedByDescending {
    it.releaseDate.ifBlank { it.year }
}

internal fun MainActivity.loadMovieFeed() {
    if (movieFeedLoaded || movieFeedLoading) return
    movieFeedLoading = true
    val request = ++movieFeedRequest
    fun publish(feed: ProviderCatalog.Feed) = runOnUiThread {
        if (isDestroyed || request != movieFeedRequest) return@runOnUiThread
        movieFeedLoaded = true
        movieFeedRecommended = feed.picks
        movieFeedNew = feed.releases
        movieCatalog = feed.all
        if (moviesOpen && !movieResultsAreSearch && moviesListPane.isShown) renderCurrentMoviesTab()
    }
    catalogWorker.execute {
        try {
            publish(providerCatalog.saved())
            runCatching { providerCatalog.refresh() }.getOrNull()?.let(::publish)
            val trending = runCatching { movieBox.trending() }.getOrDefault(emptyList())
            if (trending.isNotEmpty()) runOnUiThread {
                if (!isDestroyed && request == movieFeedRequest) {
                    trendingTitles = trending.distinctBy { it.subjectId }.take(16)
                    if (moviesOpen && moviesTab == MoviesTab.HOME && moviesSeeAll == null &&
                        !movieResultsAreSearch && moviesListPane.isShown) renderCurrentMoviesTab()
                }
            }
            if (runCatching { dramaCatalog.refresh(movieBox) }.getOrDefault(false)) runOnUiThread {
                if (!isDestroyed && moviesOpen && moviesTab == MoviesTab.SHOWS && moviesSeeAll == null &&
                    !movieResultsAreSearch && moviesListPane.isShown) renderCurrentMoviesTab()
            }
        } finally {
            runOnUiThread { if (request == movieFeedRequest) movieFeedLoading = false }
        }
    }
}
