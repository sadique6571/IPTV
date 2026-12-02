package com.sadique.iptv

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup
import kotlin.math.max

internal const val POSTER_WIDTH_DP = 88
internal const val POSTER_HEIGHT_DP = 93
internal const val POSTER_PADDING_DP = 3
internal const val POSTER_GAP_DP = 7

/** Wrap the same cards used by the home rails. Keep their IDs and focus when the pane resizes. */
internal class MoviePosterGrid(private val activity: MainActivity, private val above: View) : ViewGroup(activity) {
    private val gap = activity.dp(POSTER_GAP_DP)
    private var columns = 0
    private var cellWidth = 0
    private var cellHeight = 0

    private val pending = mutableMapOf<Int, () -> Unit>()
    private val visible = Rect()
    private val loadVisible = ViewTreeObserver.OnPreDrawListener {
        if (pending.isNotEmpty() && cellHeight > 0 && getLocalVisibleRect(visible)) {
            val first = ((visible.top / (cellHeight + gap) - 1) * columns).coerceAtLeast(0)
            val end = ((visible.bottom / (cellHeight + gap) + 2) * columns).coerceAtMost(childCount)
            for (index in first until end) pending.remove(index)?.invoke()
        }
        true
    }

    fun addPoster(movie: MovieBox.Movie) {
        val index = childCount
        val card = activity.posterCard(movie, deferPoster = { load -> pending[index] = load })
        addView(card, LayoutParams(-2, -2))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(loadVisible)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(loadVisible)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        cellWidth = 0
        cellHeight = 0
        for (i in 0 until childCount) {
            val card = getChildAt(i)
            measureChild(card, widthMeasureSpec, heightMeasureSpec)
            cellWidth = max(cellWidth, card.measuredWidth)
            cellHeight = max(cellHeight, card.measuredHeight)
        }
        val count = ((width + gap) / (cellWidth + gap)).coerceAtLeast(1)
        if (columns != count) {
            columns = count
            if (activity.isTv) linkMovieBands((0 until childCount).map(::getChildAt).chunked(columns), above)
        }
        val rows = (childCount + columns - 1) / columns
        setMeasuredDimension(width, resolveSize(rows * cellHeight + max(0, rows - 1) * gap, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val card = getChildAt(i)
            val x = (i % columns) * (cellWidth + gap)
            val y = (i / columns) * (cellHeight + gap)
            val start = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - card.measuredWidth else x
            card.layout(start, y, start + card.measuredWidth, y + card.measuredHeight)
        }
    }
}

internal fun MainActivity.addMovieGrid(movies: List<MovieBox.Movie>, above: View): MoviePosterGrid {
    val grid = MoviePosterGrid(this, above)
    for (movie in movies) grid.addPoster(movie)
    movieResults.addView(grid, android.widget.LinearLayout.LayoutParams(-1, -2))
    return grid
}
