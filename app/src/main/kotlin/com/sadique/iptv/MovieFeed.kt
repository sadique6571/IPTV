package com.sadique.iptv

internal fun MainActivity.loadMovieFeed() {
    if (movieFeedLoaded || movieFeedLoading) return
    movieFeedLoading = true
    val request = ++movieFeedRequest
    fun publish(feed: ProviderCatalog.Feed) = runOnUiThread {
        if (isDestroyed || request != movieFeedRequest) return@runOnUiThread
        movieFeedLoaded = true
        movieFeedRecommended = feed.picks
        movieFeedNew = feed.releases
        if (moviesOpen && !movieResultsAreSearch && moviesListPane.isShown) renderCurrentMoviesTab()
    }
    catalogWorker.execute {
        try {
            publish(providerCatalog.saved())
            runCatching { providerCatalog.refresh() }.getOrNull()?.let(::publish)
        } finally {
            runOnUiThread { if (request == movieFeedRequest) movieFeedLoading = false }
        }
    }
}

internal fun MainActivity.loadBrowseFeed(tab: MoviesTab) {
    if (!browseFeedRequests.add(tab)) return
    imports.execute {
        val titles = if (tab == MoviesTab.SHOWS) movieBox.seriesFeed() else movieBox.newMovies()
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            browseFeeds[tab] = titles
            if (moviesOpen && moviesTab == tab && !movieResultsAreSearch && moviesListPane.isShown) renderCurrentMoviesTab()
        }
    }
}
