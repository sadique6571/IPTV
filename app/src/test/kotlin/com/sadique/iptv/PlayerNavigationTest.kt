package com.sadique.iptv

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.media3.ui.PlayerView
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-tvdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerNavigationTest {
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var activity: MainActivity

    @Test fun movieBoxCaptionSupportsSignedUrlsAndExplicitFormats() {
        val signed = MovieBox.Subtitle("English", "https://example.com/captions?id=42#caption", subRipFallback = true)
        assertEquals("application/x-subrip", subtitleConfigFor(signed)?.mimeType)
        val vtt = signed.copy(url = "https://example.com/caption.VTT?token=abc#caption")
        assertEquals("text/vtt", subtitleConfigFor(vtt)?.mimeType)
        assertNull(subtitleConfigFor(signed.copy(subRipFallback = false)))
    }

    @Before fun launch() {
        val app = RuntimeEnvironment.getApplication()
        val tv = (app.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        val pm = shadowOf(app.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, tv)
        pm.setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, !tv)
        controller = Robolectric.buildActivity(MainActivity::class.java)
        activity = controller.get()
        // Keep the catalog and episode resolver offline. Activity destruction stops this executor.
        activity.imports.execute {
            try { CountDownLatch(1).await() } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        controller.setup()
        // ShadowActivity stores currentFocus separately from the real view hierarchy.
        val window = activity.window.decorView
        shadowOf(activity).setCurrentFocus(window.findFocus())
        window.viewTreeObserver.addOnGlobalFocusChangeListener { _, focused ->
            shadowOf(activity).setCurrentFocus(focused)
        }
        assertEquals(tv, activity.isTv)
        activity.movieFeedLoaded = true
    }

    @After fun close() { controller.pause().stop().destroy() }

    private fun checkEmbedControls() = with(activity) {
        playingMovie = MovieBox.Movie("test-series", "Test series")
        playingMittiEpisode = MittiDeBawayStore.Episode(1, "sample")
        applyFullScreen(true)
        onMittiEmbedState(1)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(CONTROLS_HIDE_DELAY_MS + 1))
        assertEquals(View.GONE, overlayBar.visibility)
        onMittiEmbedState(2)
        assertEquals(View.VISIBLE, overlayBar.visibility)
        onMittiEmbedState(1)
        fullScreen = false
        showPlayerControls()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(CONTROLS_HIDE_DELAY_MS + 1))
        assertEquals(View.VISIBLE, overlayBar.visibility)
    }

    @Test fun fullscreenControlsMeetBothSidesAndBottomAt720p() = with(activity) {
        selected = Channel("Test", "General", "")
        applyFullScreen(true)
        showPlayerControls()
        layout()
        assertSame(screen, overlayBar.parent)
        assertEquals(0, overlayBar.left)
        assertEquals(screen.width, overlayBar.right)
        assertEquals(screen.height, overlayBar.bottom)
        assertEquals(0f, (overlayBar.background as GradientDrawable).cornerRadius, 0f)
        assertTrue(overlayBar.paddingBottom > 0)

        for (control in listOf(movieQualityButton, seekBackButton, seekForwardButton)) control.visibility = View.VISIBLE
        layout()
        fun midpoint(view: View): Float {
            val pos = IntArray(2)
            view.getLocationOnScreen(pos)
            return (pos[0] + view.width / 2f) / screen.width
        }
        assertEquals(0.5f, midpoint(playPauseButton), 0.01f)
        assertTrue(midpoint(movieQualityButton) < 0.25f)
        assertTrue(midpoint(seekBackButton) < 0.42f)
        assertTrue(midpoint(seekForwardButton) > 0.58f)
        assertTrue(midpoint(fullscreenButton) > 0.9f)
    }

    @Test fun tvEmbedControlsFollowPlayback() = checkEmbedControls()

    @Test
    @Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi-finger")
    fun phoneEmbedControlsFollowPlayback() = checkEmbedControls()

    @Test fun mittiPlayReturnsToEpisodeAndShowsSavedProgress() = with(activity) {
        mittiDeBawayStore.savePosition(2, 30000, 60000)
        openMovies()
        openMittiDeBawayDetails()
        layout()
        layout() // The grid fits its columns to the measured details pane.
        val tile = movieEpisodeColumn.findViewWithTag<View>("mitti-episode:2")
        assertEquals("Episode 2, 50 percent watched", tile.contentDescription)
        assertTrue(tile.requestFocus())
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        assertSame(moviePlayButton, currentFocus)
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertSame(tile, currentFocus)
    }

    @Test fun mittiSeekIgnoresOlderTimeReportsAndCanReturnToZero() = with(activity) {
        playingMittiEpisode = MittiDeBawayStore.Episode(1, "sample")
        ytSeekOnReadyMs = 25000
        seekMittiTo(0)
        assertEquals(0L, ytSeekOnReadyMs)
        mittiPlayerReady = true
        seekMittiTo(0)
        onMittiEmbedTime(25.0, 60.0, mittiSeekSequence - 1)
        assertEquals(0L, ytPositionMs)
        onMittiEmbedTime(0.5, 60.0, mittiSeekSequence)
        assertEquals(500L, ytPositionMs)
        assertEquals(60000L, ytDurationMs)
    }

    @Test fun moviesAndShowsUseCompactPostersInReleaseOrder() = with(activity) {
        val old = MovieBox.Movie("old", "Older title", releaseDate = "2024-10-01")
        val new = MovieBox.Movie("new", "Recent title", releaseDate = "2026-10-01")
        val show = MovieBox.Movie("series", "Series", isSeries = true, releaseDate = "2026-11-01")
        movieCatalog = listOf(old, show, new)
        openMovies()
        layout()
        selectMoviesTab(MoviesTab.MOVIES)
        layout()
        val first = firstFocusableDeep(movieResults)!!
        assertEquals("poster:new", first.tag)
        assertTrue(kotlin.math.abs(first.width - movieResults.findViewWithTag<View>("poster:old").width) <= 1)
        assertTrue(first.width > dp(110))
        assertNull(movieResults.findViewWithTag<View>("poster:series"))
        selectMoviesTab(MoviesTab.SHOWS)
        layout()
        assertNotNull(movieResults.findViewWithTag<View>("poster:green:mitti-de-baway"))
        assertNull(movieResults.findViewWithTag<View>("poster:pkd:dar-e-nijaat"))
        assertNotNull(movieResults.findViewWithTag<View>("poster:${PakistaniDramas.darENijaat.subjectId}"))
        assertTrue(dramaCatalog.shows.all { it.isSeries && it.subjectId.all(Char::isDigit) })
        assertEquals("poster:green:mitti-de-baway", firstFocusableDeep(movieResults)?.tag)
    }

    @Test fun allBuiltinChannelLogosDecodeAndSurviveExpiredRemoteIcons() = with(activity) {
        val channels = assets.open("verified-channels.m3u").use { Playlist.parse(Playlist.read(it)) }
        assertEquals(setOf("Geo News", "Express News", "92 News"), channels.filter { it.group == "News" }.map { it.name }.toSet())
        assertEquals(68, channels.size)
        for (channel in channels) {
            val remote = mapOf(channel.tamashaSlug to "https://example.invalid/expired")
            val logo = channel.copy(logo = "").logoCandidates(channels, remote).first()
            assertEquals(channel.name, channel.logo, logo)
            val id = resources.getIdentifier(logo.removePrefix("asset:"), "drawable", packageName)
            assertTrue(channel.name, id != 0)
            assertNotNull(channel.name, android.graphics.BitmapFactory.decodeResource(resources, id))
        }
    }

    // Read the replacement Media3 player's timeline as well as the controller's pending target.
    private fun currentVideoPlayer() = with(activity.screen) {
        (0 until childCount).map { getChildAt(it) }.filterIsInstance<PlayerView>().single().player!!
    }

    @Test fun movieBackupKeepsLatestSeekAndActiveSourceWhilePaused() = with(activity) {
        val primary = MovieBox.MovieStream("file:///primary.mp4", resolution = 720)
        val backup = MovieBox.MovieStream("file:///backup.mp4", resolution = 480,
            headers = mapOf("User-Agent" to "backup"))
        val movie = MovieBox.Movie("series", "Series", isSeries = true)
        currentMovieStreams = listOf(primary, backup)
        playMovieStream(movie, primary.url, primary.headers, 90_000L, 1, 26, autoplay = false)
        val playback = playerController!!
        playback.seekTo(140_000L)
        playback.seekTo(70_000L)
        assertTrue(playback.useBackup())
        assertEquals(70_000L, currentVideoPlayer().currentPosition)
        assertEquals(70_000L, playback.position())
        assertFalse(currentVideoPlayer().playWhenReady)
        assertEquals(backup.url, currentVideoPlayer().currentMediaItem!!.localConfiguration!!.uri.toString())
        assertTrue(screen.getChildAt(0) is PlayerView)
        assertEquals(backup.url, playingMovieUrl)
        assertEquals(backup.headers, playingMovieHeaders)
        assertEquals(backup.resolution, selectedQuality)
        assertEquals(26, playingEpisodeEpisode)
        assertFalse(playback.useBackup())
    }

    @Test fun movieBackupKeepsForwardSeekAndExplicitRewindToZero() {
        val playback = activity.playerController!!
        val backup = MovieBox.MovieStream("file:///backup.mp4")
        for (target in listOf(180_000L, 0L)) {
            playback.play("file:///movie.mp4", movieBackup = backup, startPositionMs = 65_000L)
            playback.seekTo(target)
            assertTrue(playback.useBackup())
            assertEquals(target, currentVideoPlayer().currentPosition)
            assertTrue(currentVideoPlayer().playWhenReady)
        }
        playback.play("file:///next-episode.mp4")
        assertEquals(0L, playback.position())
        assertFalse(playback.useBackup())
    }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1280, 720)
        root.viewTreeObserver.dispatchOnPreDraw()
    }

    private fun arrow(code: Int) {
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun assertFullPoster(hero: View) {
        fun findArt(view: View): android.widget.ImageView? {
            if (view is android.widget.ImageView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                findArt(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        val art = requireNotNull(findArt(hero))
        val title = requireNotNull(hero.findViewWithTag<View>("historyTitle"))
        val coverBounds = Rect()
        val titleBounds = Rect()
        assertTrue(art.getGlobalVisibleRect(coverBounds))
        assertTrue(title.getGlobalVisibleRect(titleBounds))
        assertTrue("poster must sit immediately left of the title",
            titleBounds.left - coverBounds.right in 0..activity.dp(18))
        assertTrue(titleBounds.centerY() in coverBounds.top..coverBounds.bottom)
        assertEquals(android.widget.ImageView.ScaleType.FIT_CENTER, art.scaleType)
        val w = art.width - art.paddingLeft - art.paddingRight
        val h = art.height - art.paddingTop - art.paddingBottom
        assertTrue(w > 0 && h > 0)
        for ((width, height) in listOf(600 to 900, 1280 to 720)) {
            art.setImageDrawable(GradientDrawable().apply { setSize(width, height) })
            val bounds = android.graphics.RectF(0f, 0f, width.toFloat(), height.toFloat())
            art.imageMatrix.mapRect(bounds)
            assertTrue(bounds.left >= -1 && bounds.top >= -1 && bounds.right <= w + 1 && bounds.bottom <= h + 1)
        }
    }

    private fun assertFocused(view: View) {
        assertSame(view, activity.currentFocus)
        val visible = Rect()
        assertTrue(view.getLocalVisibleRect(visible))
        // TV buttons scale up on focus. Include their enlarged bounds, allowing pixel rounding.
        assertTrue("focused width ${visible.width()} of ${view.width} × ${view.scaleX}",
            visible.width() + 1 >= view.width * view.scaleX)
        assertTrue("focused height ${visible.height()} of ${view.height} × ${view.scaleY}",
            visible.height() + 1 >= view.height * view.scaleY)
    }

    @Test fun catalogKeepsVisibleFocusAfterFeedRefreshAndBackFromEpisodes() = with(activity) {
        movieStore.saveProgress(MovieStore.ContinueEntry("show", "The Show", "", 10000, 60000,
            720, 1, 1, 4, true), false, emptyList())
        movieStore.saveProgress(MovieStore.ContinueEntry("film", "Film", "", 10000, 60000,
            720, 0), false, emptyList())
        movieFeedRecommended = (1..10).map { MovieBox.Movie("m$it", "Movie $it") }
        openMovies()
        layout()
        assertTrue(movieSearchInput.height <= dp(36))
        assertTrue(movieSearchInput.width < rootView.width / 3)
        assertTrue(movieSearchInput.requestFocus())
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(moviesTabRow.getChildAt(0))
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(movieResults.findViewWithTag("continue:show"))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(movieResults.findViewWithTag("episodes:show"))
        val hero = movieResults.getChildAt(0)
        assertFullPoster(hero)
        assertTrue(hero.height in dp(100)..dp(200))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(movieResults.findViewWithTag("history:-1"))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(movieResults.findViewWithTag("history:1"))
        currentFocus!!.performClick()
        layout()
        assertFocused(movieResults.findViewWithTag("history:1"))
        assertTrue(movieResults.findViewWithTag<View>("continue:film") != null)
        arrow(KeyEvent.KEYCODE_DPAD_LEFT)
        assertFocused(movieResults.findViewWithTag("history:-1"))
        currentFocus!!.performClick()
        layout()
        arrow(KeyEvent.KEYCODE_DPAD_LEFT)
        assertFocused(movieResults.findViewWithTag("episodes:show"))
        renderCurrentMoviesTab()
        layout()
        assertFocused(movieResults.findViewWithTag("episodes:show"))
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(movieResults.findViewWithTag("seeAll:Top Picks for You"))
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        repeat(9) { arrow(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertFocused(movieResults.findViewWithTag("poster:Top Picks for You:m10"))
        renderCurrentMoviesTab()
        layout()
        assertFocused(movieResults.findViewWithTag("poster:Top Picks for You:m10"))
        repeat(9) { arrow(KeyEvent.KEYCODE_DPAD_LEFT) }
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        assertFocused(movieResults.findViewWithTag("continue:show"))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(movieResults.findViewWithTag("episodes:show"))
        currentFocus!!.performClick()
        layout()
        assertFalse(movieSearchInput.isShown)
        assertTrue(moviesDetailsPane.hasFocus())
        currentSeriesSeasons = listOf(MovieBox.Season(1, episodes = (1..43).map { MovieBox.EpisodeRef(it) }))
        movieSeasonScroll.visibility = View.VISIBLE
        movieEpisodeColumn.visibility = View.VISIBLE
        rebuildSeasonChips()
        selectSeason(1)
        layout()
        val season = movieSeasonRow.getChildAt(0)
        movieFavButton.requestFocus()
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(season)
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(movieEpisodeColumn.findViewWithTag(1))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(movieEpisodeColumn.findViewWithTag(2))
        val firstRow = movieEpisodeColumn.getChildAt(0) as ViewGroup
        assertTrue(firstRow.childCount > 1)
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(movieEpisodeColumn.findViewWithTag(2 + firstRow.childCount))
        movieDetailsScroll.setPadding(dp(8), dp(8), dp(8), dp(8))
        movieDetailsDesc.text = "Series synopsis ".repeat(60)
        movieDetailsDesc.visibility = View.VISIBLE
        layout()
        val columns = firstRow.childCount
        val start = 1 + (34 % columns)
        movieEpisodeColumn.findViewWithTag<View>(start).requestFocus()
        for (number in start + columns..43 step columns) {
            arrow(KeyEvent.KEYCODE_DPAD_DOWN)
            val tile = movieEpisodeColumn.findViewWithTag<View>(number)
            assertFocused(tile)
            val rect = Rect()
            tile.getDrawingRect(rect)
            movieDetailsScroll.offsetDescendantRectToMyCoords(tile, rect)
            assertTrue("E$number must clear the lower edge", rect.bottom <=
                movieDetailsScroll.scrollY + movieDetailsScroll.height - movieDetailsScroll.paddingBottom - dp(8))
        }
        val lastRow = movieEpisodeColumn.getChildAt(movieEpisodeColumn.childCount - 1) as ViewGroup
        if (currentFocus?.parent !== lastRow) arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        repeat(lastRow.childCount - 1) { arrow(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertFocused(movieEpisodeColumn.findViewWithTag(43))
        onBackPressed()
        layout()
        assertFocused(movieResults.findViewWithTag("episodes:show"))
    }

    private fun MainActivity.assertPlayerCorners() {
        for (control in listOf(playPauseButton, centerPlayButton)) {
            assertEquals(GradientDrawable.OVAL, (control.background.current as GradientDrawable).shape)
        }
        val controls = listOf(fullscreenButton, movieQualityButton, seekBackButton)
        for (control in controls) {
            control.isPressed = false
            control.clearFocus()
            assertTrue(control.contentDescription.toString(), control.background.current is ColorDrawable)
            assertEquals(android.graphics.Color.TRANSPARENT, (control.background.current as ColorDrawable).color)
            val icon = when (control) {
                is android.widget.ImageButton -> control.drawable
                is android.widget.Button -> control.compoundDrawablesRelative[0]
                else -> error("Unexpected player control")
            }
            assertNotNull(icon)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi-finger")
    fun phoneHeroSwipesWithoutReplacingThePosterRail() = with(activity) {
        movieStore.saveProgress(MovieStore.ContinueEntry("show", "The Show", "", 10000, 60000,
            720, 2, 1, 4, true), false, emptyList())
        movieStore.saveProgress(MovieStore.ContinueEntry("film", "Film", "", 10000, 60000,
            720, 1), false, emptyList())
        movieFeedRecommended = (1..4).map { MovieBox.Movie("m$it", "Movie $it") }
        openMovies()
        val root = window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(dp(390), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(844), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, dp(390), dp(844))
        val hero = movieResults.getChildAt(0)
        assertFullPoster(hero)
        val resume = hero.findViewWithTag<View>("continue:show")
        val episodes = hero.findViewWithTag<View>("episodes:show")
        assertTrue(resume.height >= dp(48) && episodes.left >= resume.right)
        val rail = movieResults.getChildAt(1)
        fun swipe(start: Float, end: Float) {
            for ((step, action) in listOf(0, 2, 1).withIndex()) {
                val x = hero.width * (start + step * (end - start) / 2)
                val event = android.view.MotionEvent.obtain(0L, 30L * step, action, x, dp(65).toFloat(), 0)
                hero.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        swipe(.8f, .2f)
        assertEquals("continue:film", resume.tag)
        swipe(.2f, .8f)
        assertEquals("continue:show", resume.tag)
        assertSame(rail, movieResults.getChildAt(1))
    }

    @Test
    @Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi-finger")
    fun phonePlayerKeepsBorderlessIconsAcrossFullscreenRotation() = with(activity) {
        assertFalse(isTv)
        assertPlayerCorners()
        fullscreenButton.performClick()
        assertTrue(fullScreen)
        val landscape = Configuration(resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 844
            screenHeightDp = 390
        }
        controller.configurationChange(landscape)
        assertPlayerCorners()
        fullscreenButton.performClick()
        assertFalse(fullScreen)
        assertPlayerCorners()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-port-mdpi-finger")
    fun compactPhoneControlsFitInOneRow() = with(activity) {
        assertFalse(isTv)
        val strip = PlayerActionStrip(this)
        val actions = List(11) { android.widget.ImageButton(this) }
        strip.addActions(actions.take(3), actions.subList(3, 6), actions.drop(6), emptySet())
        strip.measure(View.MeasureSpec.makeMeasureSpec(304, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        strip.layout(0, 0, strip.measuredWidth, strip.measuredHeight)
        assertEquals(48, strip.height)
        var right = 0
        for (action in actions) {
            assertEquals(0, action.top + (action.parent as View).top)
            assertEquals(right, action.left + (action.parent as View).left)
            assertTrue(action.width > 0)
            right = action.right + (action.parent as View).left
        }
        assertEquals(strip.width, right)
    }

    @Test fun homeFitsTwoCompleteRailsAndTabsUseTheSameCardsWithVisibleFocus() = with(activity) {
        val rows = org.json.JSONArray()
        for (n in 1..24) rows.put(org.json.JSONObject().put("id", n.toString())
            .put("title", "Cached Urdu series $n").put("year", "2026"))
        getSharedPreferences("moviebox_pk_series_v1", 0).edit().putString("rows", rows.toString()).commit()
        val titles = (1..32).map {
            MovieBox.Movie("item$it", "Example title $it", "2026", isHindi = true,
                isSeries = it > 20, genres = setOf(if (it % 2 == 0) "crm" else "act"))
        }
        movieCatalog = titles
        movieFeedRecommended = titles.take(12)
        movieFeedNew = titles.drop(12)
        openMovies()
        layout()
        val home = movieResults.findViewWithTag<ViewGroup>("poster:Top Picks for You:item1")
        val second = movieResults.findViewWithTag<ViewGroup>("poster:New Releases:item13")
        assertEquals(home.width, second.width)
        val width = home.width
        val height = home.height
        fun grid() = (0 until movieResults.childCount).map(movieResults::getChildAt).filterIsInstance<MoviePosterGrid>().single()
        for (tab in listOf(MoviesTab.MOVIES, MoviesTab.SHOWS)) {
            selectMoviesTab(tab)
            layout()
            val expected = when (tab) {
                // Mitti De Baway is the first series poster, followed by
                // the remaining Pakistani drama poster cards.
                MoviesTab.SHOWS -> listOf(MovieBox.Movie(
                    subjectId = MittiDeBawayStore.SUBJECT_ID, title = "Mitti De Baway",
                    year = "2026", posterUrl = MittiDeBawayStore.POSTER,
                    isSeries = true, channelName = "Green TV",
                )) + dramaCatalog.shows.filterNot {
                    it.subjectId == "pkd:mitti-de-baway" || it.subjectId == MittiDeBawayStore.SUBJECT_ID
                }.latestFirst()
                else -> titles.filterNot { it.isSeries }
            }
            val grid = grid()
            val expectedTags = if (tab == MoviesTab.SHOWS) expected.map { "poster:${it.subjectId}" }
                else expected.latestFirst().map { "poster:${it.subjectId}" }
            assertEquals(expectedTags, (0 until grid.childCount).map { grid.getChildAt(it).tag })
            val first = grid.getChildAt(0)
            assertEquals(width, first.width)
            val firstBand = (0 until grid.childCount).map(grid::getChildAt).takeWhile { it.top == first.top }
            assertEquals(6, firstBand.size)
            assertEquals(0, firstBand.first().left)
            assertEquals(grid.width, firstBand.last().right)
            val card = first as ViewGroup
            assertEquals(first.width - first.paddingLeft - first.paddingRight, card.getChildAt(1).width)
            assertEquals(height, first.height)
            assertTrue(first.requestFocus())
            arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
            val adjacent = grid.getChildAt(1)
            assertFocused(adjacent)
            arrow(KeyEvent.KEYCODE_DPAD_DOWN)
            val lower = currentFocus!!
            assertTrue(lower.top > adjacent.top)
            assertEquals(adjacent.left, lower.left)
            assertFocused(lower)
            arrow(KeyEvent.KEYCODE_DPAD_UP)
            assertFocused(adjacent)
            renderCurrentMoviesTab()
            layout()
            assertFocused(movieResults.findViewWithTag(adjacent.tag))
        }
        assertFalse(MoviesTab.values().any { it.label == "Genres" })

        selectMoviesTab(MoviesTab.HOME)
        movieResults.findViewWithTag<View>("seeAll:New Releases").performClick()
        layout()
        assertEquals(movieFeedNew.size, grid().childCount)
        onBackPressed()
        layout()
        assertFocused(movieResults.findViewWithTag("seeAll:New Releases"))
    }

    @Test fun discoveryRequiresMatchingSubscriptionAndHindiEvidence() = with(activity) {
        fun edge(id: String, provider: String, offer: String, audio: String, date: String) = org.json.JSONObject("""
            {"node":{"objectType":"MOVIE","content":{"title":"Title $id","fullPath":"/pk/movie/$id",
            "originalReleaseDate":"$date","genres":[{"shortName":"drm"}]},
            "offers":[{"package":{"shortName":"$provider"},"monetizationType":"$offer","audioLanguages":["$audio"]}]}}
        """)
        val edges = org.json.JSONArray()
            .put(edge("older", "nfx", "FLATRATE", "hi", "2021-05-10"))
            .put(edge("unverified", "nfx", "FLATRATE", "fr", "2024-12-05"))
            .put(edge("different-provider", "prv", "FLATRATE", "hi", "2024-12-04"))
            .put(edge("rental", "nfx", "RENT", "hi", "2024-10-10"))
            .put(edge("future", "nfx", "FLATRATE", "hi", "2099-10-10"))
            .put(edge("newer", "nfx", "FLATRATE", "hi", "2024-01-03"))
        val data = org.json.JSONObject().put("netflixNewMovie", org.json.JSONObject().put("edges", edges))
        getSharedPreferences("provider_catalog_pk_hindi_v1", 0).edit().putString("feed", data.toString()).commit()
        assertEquals(listOf("Title newer", "Title older"), providerCatalog.saved().all.map { it.title })
    }

    @Test fun providerRailsCarryBothTypesAndNoDuplicateReleases() = with(activity) {
        val feed = providerCatalog.saved()
        assertTrue(feed.all.all { it.isHindi })
        assertTrue(feed.all.any { "drm" in it.genres })
        assertEquals(feed.all.distinctBy { it.subjectId }, feed.all)
        assertEquals(feed.all.take(feed.releases.size), feed.releases)
        for (rail in listOf(feed.picks, feed.releases, feed.all)) {
            assertEquals(rail.map { it.releaseDate }.sortedDescending(), rail.map { it.releaseDate })
            assertTrue(rail.any { it.isSeries })
            assertTrue(rail.any { !it.isSeries })
            assertTrue(rail.all { ProviderCatalog.watchPage(it.subjectId) != null })
            assertTrue(rail.any { it.posterUrl.startsWith("https://images.justwatch.com/poster/") })
        }
        assertTrue(feed.releases.none { movie -> feed.picks.any { it.subjectId == movie.subjectId } })
    }

    @Test fun liveFocusReturnsToPlayingRowAcrossFullscreenHeaderAndFavorites() = with(activity) {
        verifiedChannels = (1..40).map { Channel("Channel $it", if (it > 30) "Sports" else "General", "") }
        populate()
        val channel = verifiedChannels[34]
        play(channel)
        layout()
        applyFullScreen(true)
        browseHidden = true
        onBackPressed()
        layout()
        val row = list.findViewWithTag<View>(channel.key)
        assertFocused(row)
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(row.findViewWithTag("favorite"))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(playerActions.visibleActions().first())
        arrow(KeyEvent.KEYCODE_DPAD_LEFT)
        assertFocused(row)
        val pane = IntArray(2)
        val player = IntArray(2)
        libraryPane.getLocationOnScreen(pane)
        screen.getLocationOnScreen(player)
        assertTrue("Channel list should be left of the player", pane[0] + libraryPane.width <= player[0])
        val visible = Rect()
        for (action in listOf(playPauseButton, moviePrevButton, movieNextButton, goLiveButton, fullscreenButton)) {
            assertTrue(action.getLocalVisibleRect(visible))
            assertEquals(action.width, visible.width())
            assertEquals(action.height, visible.height())
        }
        backToTvButton.requestFocus()
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(channelSearchInput)
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(categoryButton!!)
        categoryButton!!.performClick()
        val popup = shadowOf(RuntimeEnvironment.getApplication()).latestPopupWindow
        layout()
        val sports = popup.contentView.findViewWithTag<View>("Sports")
        assertTrue(popup.width <= channelLibrary.width)
        assertSame("Active filter $filter", popup.contentView.findViewWithTag<View>(filter), popup.contentView.findFocus())
        sports.performClick()
        layout()
        assertEquals("Sports", filter)
        assertFocused(list.findViewWithTag(channel.key))
    }

    @Test fun backupErrorOffersChannelListAndRestoresTheSelectedRow() = with(activity) {
        val channel = Channel("Drama", "General", "")
        verifiedChannels = listOf(channel)
        populate()
        play(channel)
        applyFullScreen(true)
        showLiveRecovery()
        layout()
        val actions = requireNotNull(liveRecoveryActions)
        assertSame(actions.getChildAt(0), currentFocus)
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertSame(actions.getChildAt(1), currentFocus)
        currentFocus!!.performClick()
        layout()
        assertFalse(fullScreen)
        assertNull(liveRecoveryActions)
        assertFocused(list.findViewWithTag(channel.key))
    }

    @Test fun partialEpisodeMarkersSurviveStartingAnotherEpisode() = with(activity) {
        val first = MovieStore.ContinueEntry("show", "Show", "", 30_000L, 60_000L, 720, 1, 1, 1, true)
        movieStore.saveProgress(first, false, emptyList())
        movieStore.saveProgress(first.copy(episode = 2, positionMs = 15_000L), false, emptyList())
        val restored = MovieStore(this)
        assertEquals(0.5f, restored.episodeProgress("show", 1, 1), 0f)
        assertEquals(0.25f, restored.episodeProgress("show", 1, 2), 0f)
        restored.markEpisodeWatched("show", 1, 1)
        assertEquals(0f, restored.episodeProgress("show", 1, 1), 0f)
        assertTrue("1" in restored.watchedEpisodes("show", 1))
    }

    @Test fun optionButtonTogglesAndAllowsRemoteSelection() = with(activity) {
        val channel = Channel("First", "General", "")
        currentMatches = listOf(channel)
        play(channel)
        layout()
        // A real player publishes Quality when track metadata arrives.
        movieQualityButton.visibility = View.VISIBLE
        movieQualityButton.requestFocus()
        val menu = PlayerPopupMenu(this, movieQualityButton)
        var chosen = false
        menu.row("720p", { chosen }) { chosen = true }
        menu.show()
        layout()
        assertSame(menu, playerMenu)
        assertFocused(movieQualityButton)
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        currentFocus!!.performClick()
        assertTrue(chosen)
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(movieQualityButton)
        movieQualityButton.performClick()
        assertNull(playerMenu)
        movieQualityButton.performClick()
        assertNotNull(playerMenu)
        onBackPressed()
        assertNull(playerMenu)
        assertFocused(movieQualityButton)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi-finger")
    fun tappingEachPlayerOptionTwiceClosesItsMenu() = with(activity) {
        playingMovie = MovieBox.Movie("movie", "Movie")
        playingDubs = listOf(MovieBox.Dub("movie", "Hindi", "Hindi"))
        currentSubtitle = MovieBox.Subtitle("English", "caption.vtt")
        applyControlVisibility()
        applyFullScreen(true)
        movieQualityButton.visibility = View.VISIBLE
        layout()
        for (control in listOf(movieAudioButton, movieCCButton, movieQualityButton)) {
            assertTrue(control.isShown)
            fun tap() {
                val xy = IntArray(2)
                control.getLocationOnScreen(xy)
                val now = android.os.SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    val event = android.view.MotionEvent.obtain(now, now, action,
                        xy[0] + control.width / 2f, xy[1] + control.height / 2f, 0)
                    dispatchTouchEvent(event)
                    event.recycle()
                }
                layout()
            }
            tap()
            assertSame(control, playerMenu?.anchor)
            tap()
            assertNull(playerMenu)
        }
    }

    @Test fun channelKeysOnlySwitchInFullscreenWithEitherControlBarState() = with(activity) {
        val first = Channel("First", "General", "")
        val second = Channel("Second", "General", "")
        currentMatches = listOf(first, second)
        play(first)
        layout()
        assertPlayerCorners()
        assertTrue(playPauseButton.requestFocus())
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(first, selected)
        browseHidden = true
        updateMiniPlayerLayout()
        playPauseButton.requestFocus()
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(first, selected)
        applyFullScreen(true)
        assertPlayerCorners()
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(second, selected)
        controlsVisible = false
        applyControlVisibility()
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(first, selected)
    }
}
