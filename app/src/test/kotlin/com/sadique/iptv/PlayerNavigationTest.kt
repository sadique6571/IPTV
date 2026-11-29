package com.sadique.iptv

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
        assertFocused(movieResults.findViewWithTag("continue:film"))
        arrow(KeyEvent.KEYCODE_DPAD_LEFT)
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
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
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        assertFocused(movieResults.findViewWithTag("episodes:show"))
        currentFocus!!.performClick()
        layout()
        assertFalse(movieSearchInput.isShown)
        assertTrue(moviesDetailsPane.hasFocus())
        currentSeriesSeasons = listOf(MovieBox.Season(1, episodes = (1..20).map { MovieBox.EpisodeRef(it) }))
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
            val background = control.background
            val shape = if (background is InsetDrawable) background.drawable!!.current else background.current
            assertEquals(control.contentDescription.toString(), dp(4).toFloat(),
                (shape as GradientDrawable).cornerRadius, 0f)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi-finger")
    fun phonePlayerUsesSmallCornersAcrossFullscreenRotation() = with(activity) {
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

    @Test fun providerRailsCarryBothTypesAndNoDuplicateReleases() = with(activity) {
        val feed = providerCatalog.saved()
        for (rail in listOf(feed.picks, feed.releases)) {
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
        applyFullScreen(false)
        layout()
        val row = list.findViewWithTag<View>(channel.key)
        assertFocused(row)
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(row.findViewWithTag("favorite"))
        arrow(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFocused(playPauseButton)
        arrow(KeyEvent.KEYCODE_DPAD_LEFT)
        assertFocused(row)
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
