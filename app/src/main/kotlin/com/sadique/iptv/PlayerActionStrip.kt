package com.sadique.iptv

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Space

/** Settings hug the left edge, playback stays centered, and fullscreen hugs the right.
 * Measure visible controls before choosing the layout so track changes and rotation fit. */
internal class PlayerActionStrip(context: Context) : ViewGroup(context) {
    private val start = LinearLayout(context)
    private val transport = LinearLayout(context)
    private val end = LinearLayout(context)
    private val groups = listOf(start, transport, end)
    private val preferredWidths = mutableMapOf<View, Int>()
    private val isTv = context.isTvDevice()
    private var compact = false
    private var rows = 1
    private var rowHeight = 0
    var expanded = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    init {
        for (group in groups) {
            group.gravity = Gravity.CENTER_VERTICAL
            addView(group, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
    }

    fun addActions(settings: List<View>, playback: List<View>, other: List<View>, labeled: Set<View>) {
        val target = context.dp(if (isTv) 44 else 48)
        for ((group, actions) in listOf(start to settings, transport to playback, end to other)) {
            actions.forEachIndexed { index, action ->
                if (group === transport && index > 0) {
                    group.addView(Space(context), LinearLayout.LayoutParams(0, 1, 1f))
                }
                val width = if (action in labeled) LayoutParams.WRAP_CONTENT else target
                preferredWidths[action] = width
                group.addView(action, LinearLayout.LayoutParams(width, target))
            }
        }
    }

    fun visibleActions(): List<View> = preferredWidths.keys.filter { it.visibility == View.VISIBLE && it.isEnabled }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        preferredWidths.forEach { (action, size) -> action.layoutParams.width = size }
        groups.forEach { it.measure(free, free) }
        val minTransport = transport.measuredWidth
        val centerRoom = width - 2 * maxOf(start.measuredWidth, end.measuredWidth)
        compact = !isTv && !expanded && centerRoom < minTransport
        if (compact) {
            measureCompact(width, free, heightMeasureSpec)
            return
        }
        rows = when {
            centerRoom >= minTransport -> 1
            start.measuredWidth + end.measuredWidth <= width -> 2
            else -> 3
        }
        val room = if (rows == 1) centerRoom else width
        val spread = if (expanded) (width * 0.30f).toInt() else minTransport
        transport.measure(MeasureSpec.makeMeasureSpec(spread.coerceIn(minTransport, maxOf(room, minTransport)), MeasureSpec.EXACTLY), free)
        rowHeight = maxOf(start.measuredHeight, transport.measuredHeight, end.measuredHeight)
        setMeasuredDimension(width, resolveSize(rowHeight * rows, heightMeasureSpec))
    }

    private fun measureCompact(width: Int, free: Int, heightSpec: Int) {
        val actions = preferredWidths.keys.filter { it.visibility != GONE }
        val count = actions.size.coerceAtLeast(1)
        var index = 0
        for (group in groups) {
            val left = width * index / count
            for (childIndex in 0 until group.childCount) {
                val action = group.getChildAt(childIndex)
                if (action !in actions) continue
                action.layoutParams.width = width * (index + 1) / count - width * index / count
                index++
            }
            val groupWidth = width * index / count - left
            group.measure(MeasureSpec.makeMeasureSpec(groupWidth, MeasureSpec.EXACTLY), free)
        }
        rows = 1
        rowHeight = groups.maxOf { it.measuredHeight }
        setMeasuredDimension(width, resolveSize(rowHeight, heightSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(view: View, x: Int, row: Int) {
            val y = row * rowHeight + (rowHeight - view.measuredHeight) / 2
            view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        }
        if (compact) {
            var left = 0
            for (group in groups) {
                place(group, left, 0)
                left += group.measuredWidth
            }
            return
        }
        place(transport, (width - transport.measuredWidth) / 2, 0)
        place(start, 0, if (rows > 1) 1 else 0)
        place(end, width - end.measuredWidth, rows - 1)
    }
}
