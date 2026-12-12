package com.sadique.iptv

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import kotlin.math.max

internal const val POSTER_WIDTH_DP = 88
internal const val POSTER_HEIGHT_DP = 93
internal const val POSTER_PADDING_DP = 3
internal const val POSTER_GAP_DP = 7

/** Divide the visible width into compact columns. Rounding goes to individual cells,
 * so the last cell ends exactly at the edge, including on non-integer TV densities. */
private class PosterColumns(val width: Int, minWidth: Int, val gap: Int, fixedCount: Int? = null) {
    val count = fixedCount ?: ((width + gap) / (minWidth + gap)).coerceAtLeast(1)
    fun start(column: Int) = (width + gap) * column / count
    fun size(column: Int) = start(column + 1) - start(column) - gap
}

private fun MainActivity.posterColumns(width: Int) =
    PosterColumns(width, if (!isTv && !isLandscape) (width - dp(POSTER_GAP_DP)) / 2
        else dp(POSTER_WIDTH_DP + POSTER_PADDING_DP * 2), dp(POSTER_GAP_DP), if (isTv) 6 else null)

internal fun MainActivity.posterScroller(row: LinearLayout, resume: Boolean = false): HorizontalScrollView {
    val scroller = object : HorizontalScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = MeasureSpec.getSize(widthMeasureSpec)
            val columns = if (resume && isTv) PosterColumns(available, 1, dp(12), 2) else posterColumns(available)
            for (i in 0 until row.childCount) {
                val view = row.getChildAt(i)
                val params = view.layoutParams as LinearLayout.LayoutParams
                val width = columns.size(i % columns.count)
                val gap = if (i == row.childCount - 1) 0 else columns.gap
                if (params.width != width || params.marginEnd != gap) {
                    params.width = width
                    params.marginEnd = gap
                    view.layoutParams = params
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    movieScroller(scroller)
    scroller.isHorizontalScrollBarEnabled = false
    scroller.overScrollMode = View.OVER_SCROLL_NEVER
    scroller.addView(row)
    return scroller
}

/** Wrap the same cards used by the home rails. Keep their IDs and focus when the pane resizes. */
internal class MoviePosterGrid(private val activity: MainActivity, private val above: View) : ViewGroup(activity) {
    private val gap = activity.dp(POSTER_GAP_DP)
    private var columns = 0
    private var geometry = activity.posterColumns(0)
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
        geometry = activity.posterColumns(width)
        cellHeight = 0
        for (i in 0 until childCount) {
            val card = getChildAt(i)
            val cellWidth = geometry.size(i % geometry.count)
            card.measure(MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            cellHeight = max(cellHeight, card.measuredHeight)
        }
        if (columns != geometry.count) {
            columns = geometry.count
            if (activity.isTv) linkMovieBands((0 until childCount).map(::getChildAt).chunked(columns), above)
        }
        val rows = (childCount + columns - 1) / columns
        setMeasuredDimension(width, resolveSize(rows * cellHeight + max(0, rows - 1) * gap, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val card = getChildAt(i)
            val x = geometry.start(i % columns)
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
