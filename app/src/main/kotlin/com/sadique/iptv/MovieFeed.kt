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
            if (runCatching { dramaCatalog.refresh(movieBox) }.getOrDefault(false)) runOnUiThread {
                if (!isDestroyed && moviesOpen && moviesTab == MoviesTab.SHOWS && moviesSeeAll == null &&
                    !movieResultsAreSearch && moviesListPane.isShown) renderCurrentMoviesTab()
            }
        } finally {
            runOnUiThread { if (request == movieFeedRequest) movieFeedLoading = false }
        }
    }
}
