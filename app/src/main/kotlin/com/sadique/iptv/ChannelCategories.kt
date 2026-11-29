package com.sadique.iptv

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/** The TV filter menu occupies the width of the search row and leaves the video visible. */
internal fun MainActivity.showChannelCategories(anchor: View, filters: List<String>) {
    val panel = column().apply {
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = shape(0xff16283e.toInt(), 0xff405775.toInt(), 8, 1)
    }
    val width = anchor.width.takeIf { it > 0 } ?: dp(250)
    val popup = PopupWindow(panel, width, -2, true).apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        isOutsideTouchable = true
        elevation = dp(6).toFloat()
    }
    val opener = categoryButton ?: return
    val previous = opener.background
    var applied = false
    val bands = filters.chunked(2).map { names ->
        val row = LinearLayout(this)
        panel.addView(row)
        names.map { key ->
            val name = if (key == "Favs") "Favorites" else key
            val active = key == filter
            val item = TextView(this).apply {
                id = View.generateViewId()
                tag = key
                text = if (active) "✓  $name" else name
                contentDescription = if (active) "$name, selected" else name
                gravity = Gravity.CENTER_VERTICAL
                typeface = Typeface.DEFAULT_BOLD
                textSize = 14f
                isSingleLine = true
                setTextColor(if (active) cyan else Color.WHITE)
                isFocusable = true
                isFocusableInTouchMode = true
                setPadding(dp(8), 0, dp(4), 0)
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), shape(0xff263d56.toInt(), cyan, 5, 2))
                    addState(intArrayOf(), shape(if (active) 0xff233a50.toInt() else Color.TRANSPARENT, Color.TRANSPARENT, 5, 0))
                }
                setOnClickListener {
                    applied = true
                    popup.dismiss()
                    filter = key
                    query = ""
                    populate()
                    setBrowseLevel(BrowseLevel.CHANNELS)
                }
            }
            row.addView(item, LinearLayout.LayoutParams(width / 2 - dp(10), dp(36)).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
            item
        }
    }
    linkMovieBands(bands, bands.first().first())
    for (item in bands.first()) item.nextFocusUpId = item.id
    popup.setOnDismissListener {
        opener.background = previous
        if (!applied && opener.isShown) opener.requestFocus()
    }
    opener.background = glassShape()
    popup.showAsDropDown(anchor, 0, dp(3))
    val selected = panel.findViewWithTag<View>(filter) ?: bands.first().first()
    selected.requestFocus()
    selected.post { if (popup.isShowing && !panel.hasFocus()) selected.requestFocus() }
}
