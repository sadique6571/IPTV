package com.sadique.iptv

import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView

/** Keep the focus stroke inside the measured bounds, including at the ends of a rail. */
internal fun MainActivity.compactMovieButton(button: Button) {
    if (!isTv) return
    button.apply {
        id = if (id == View.NO_ID) View.generateViewId() else id
        textSize = 14f
        isSingleLine = true
        minWidth = 0
        minHeight = 0
        minimumHeight = dp(34)
        minimumWidth = dp(48)
        setPaddingRelative(dp(10), dp(3), dp(10), dp(3))
        onFocusChangeListener = View.OnFocusChangeListener { _, _ -> refreshFilterText(this) }
    }
}

internal fun MainActivity.movieScroller(view: ViewGroup) {
    if (!isTv) return
    view.isFocusable = false
    view.isFocusableInTouchMode = false
    view.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
}

internal fun linkMovieStrip(items: List<View>) {
    for (item in items) {
        if (item.id == View.NO_ID) item.id = View.generateViewId()
    }
    for ((i, item) in items.withIndex()) {
        item.nextFocusLeftId = items.getOrElse(i - 1) { item }.id
        item.nextFocusRightId = items.getOrElse(i + 1) { item }.id
    }
}

/** Wire actual rows, including short final rows and sections with a single action. */
internal fun linkMovieBands(rows: List<List<View>>, above: View) {
    val bands = rows.filter { it.isNotEmpty() }
    bands.forEach(::linkMovieStrip)
    bands.forEachIndexed { r, row ->
        row.forEachIndexed { c, item ->
            val previous = bands.getOrNull(r - 1)
            val next = bands.getOrNull(r + 1)
            item.nextFocusUpId = previous?.get(c.coerceAtMost(previous.lastIndex))?.id ?: above.id
            item.nextFocusDownId = next?.get(c.coerceAtMost(next.lastIndex))?.id ?: item.id
        }
    }
}

/** ScrollViews can consume an arrow before focus reaches an off-screen child. */
internal fun MainActivity.moveTvMovieFocus(event: KeyEvent): Boolean {
    if (!isTv || !moviesOpen || fullScreen || event.action != KeyEvent.ACTION_DOWN) return false
    val focused = currentFocus
    val key = event.keyCode
    if (key !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) return false
    if (focused == null || focused is ScrollView || focused is HorizontalScrollView) {
        focusMoviePanel()
        return true
    }
    if (!moviesView.hasFocus() && focused !== moviesHeaderButton) return false
    if (focused is EditText && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
        val cursor = focused.selectionStart
        val canMoveCursor = if (key == KeyEvent.KEYCODE_DPAD_LEFT) cursor > 0 else cursor < focused.length()
        if (cursor != focused.selectionEnd || (cursor >= 0 && canMoveCursor)) return false
    }
    val id = when (key) {
        KeyEvent.KEYCODE_DPAD_UP -> focused.nextFocusUpId
        KeyEvent.KEYCODE_DPAD_DOWN -> focused.nextFocusDownId
        KeyEvent.KEYCODE_DPAD_LEFT -> focused.nextFocusLeftId
        else -> focused.nextFocusRightId
    }
    if (id == View.NO_ID) return false
    val target = rootView.findViewById<View>(id) ?: return false
    if (!target.isShown || !target.isEnabled || !target.requestFocus()) return false
    target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
    return true
}

/** Details actions, optional synopsis button and seasons are stacked in this order. */
internal fun MainActivity.linkMovieDetailsActions() {
    if (!isTv) return
    val bar = moviePlayButton.parent as? ViewGroup ?: return
    val actions = (0 until bar.childCount).map(bar::getChildAt).filter { it.isEnabled && it.visibility == View.VISIBLE }
    val seasons = (0 until movieSeasonRow.childCount).map(movieSeasonRow::getChildAt)
    val more = movieDetailsMoreButton.takeIf { it.visibility == View.VISIBLE }
    val season = movieSeasonRow.findViewWithTag<View>(selectedSeason) ?: seasons.firstOrNull()
    val episode = if (currentMovieDetails?.movie?.subjectId == MittiDeBawayStore.SUBJECT_ID)
        movieEpisodeColumn.findViewWithTag<View>("mitti-episode:$mittiFocusEpisode")
            ?: firstFocusableDeep(movieEpisodeColumn) else null
    linkMovieStrip(actions)
    actions.forEach { button ->
        button.nextFocusUpId = moviesHeaderButton.id
        button.nextFocusDownId = more?.id ?: season?.id ?: episode?.id ?: button.id
    }
    val primary = actions.firstOrNull() ?: movieFavButton
    for (button in seasons) button.nextFocusUpId = more?.id ?: primary.id
    if (more != null) {
        more.nextFocusUpId = primary.id
        more.nextFocusDownId = season?.id ?: episode?.id ?: more.id
    }
    if (moviesDetailsPane.isShown) moviesHeaderButton.nextFocusDownId = primary.id
}


/** Keep the focused row clear of both the padded viewport and the rounded edges. */
internal class TvDetailsScroll(private val host: MainActivity) : ScrollView(host) {
    private val bounds = Rect()
    private val gap = host.dp(10)

    init {
        isSmoothScrollingEnabled = false
        isVerticalFadingEdgeEnabled = false
    }

    override fun requestChildFocus(child: View, focused: View) {
        super.requestChildFocus(child, focused)
        revealEpisode(focused)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        findFocus()?.let { revealEpisode(it) }
    }

    private fun revealEpisode(item: View) {
        if (height == 0 || item.height == 0 || !host.movieEpisodeColumn.hasFocus()) return
        item.getDrawingRect(bounds)
        offsetDescendantRectToMyCoords(item, bounds)
        val top = scrollY + paddingTop + gap
        val bottom = scrollY + height - paddingBottom - gap
        when {
            bounds.bottom > bottom -> scrollBy(0, bounds.bottom - bottom)
            bounds.top < top -> scrollBy(0, bounds.top - top)
        }
    }
}
