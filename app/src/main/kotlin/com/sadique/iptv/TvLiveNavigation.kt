package com.sadique.iptv

import android.view.KeyEvent
import android.view.View
import android.widget.ScrollView

/** Navigation between the header, sidebar and the visible playback controls in windowed Live TV. */
internal fun MainActivity.moveLiveFocus(event: KeyEvent): Boolean {
    if (!isTv || moviesOpen || fullScreen || !isChannelSearchInputReady() ||
        event.action != KeyEvent.ACTION_DOWN) return false
    val key = event.keyCode
    if (key !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) return false
    val focus = currentFocus
    if (focus == null || !focus.isShown || focus is ScrollView) {
        if (browseHidden) backToTvButton.requestFocus() else focusPlayingRowOrFirst()
        return true
    }
    val headers = listOf(backToTvButton, moviesHeaderButton, headerMore, headerClose)
    val controls = listOf(moviePrevButton, seekBackButton, playPauseButton, seekForwardButton, movieNextButton, movieCCButton, movieQualityButton, goLiveButton, fullscreenButton)
        .filter { it.isShown && it.isEnabled }
    val recovery = liveRecoveryActions?.getChildAt(0)
    fun move(view: View?) = view?.takeIf { it.isShown && it.isEnabled }?.requestFocus() == true
    fun adjacent(items: List<View>, index: Int, step: Int) = move(items[(index + step).coerceIn(items.indices)])
    val header = headers.indexOf(focus)
    if (header >= 0) return when (key) {
        KeyEvent.KEYCODE_DPAD_LEFT -> adjacent(headers, header, -1)
        KeyEvent.KEYCODE_DPAD_RIGHT -> adjacent(headers, header, 1)
        KeyEvent.KEYCODE_DPAD_DOWN -> if (browseHidden) move(controls.firstOrNull()) else
            move(if (header == 0) channelSearchInput else categoryButton)
        else -> true
    }
    val clear = searchClearRow.getChildAt(1)
    if (focus === channelSearchInput || focus === categoryButton || focus === clear) {
        when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> return move(if (focus === clear) channelSearchInput else backToTvButton)
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (focus !== clear && clear.isShown) return move(clear)
                if (query.isEmpty() && selected != null && focusChannel(selected!!, center = true)) return true
                for (index in 0 until list.childCount) {
                    if (move(list.getChildAt(index))) return true
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (focus === channelSearchInput && channelSearchInput.selectionEnd >= channelSearchInput.length()) return move(categoryButton)
                if (focus === categoryButton) return move(recovery) || move(favButton) || move(controls.firstOrNull())
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (focus === categoryButton) return move(channelSearchInput)
                if (focus === channelSearchInput && channelSearchInput.selectionStart == 0) return move(recovery) || move(playPauseButton)
            }
        }
        return false
    }
    val heart = focus.tag == "favorite"
    val row = if (heart) focus.parent as? View else focus
    val index = list.indexOfChild(row)
    if (index in currentMatches.indices) {
        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> return if (heart) move(row) else
                move(recovery) || move(playPauseButton) || move(controls.lastOrNull()) || move(favButton)
            KeyEvent.KEYCODE_DPAD_RIGHT -> return if (heart) true else move(row?.findViewWithTag<View>("favorite"))
            else -> {
                val next = index + if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                if (next < 0) return move(if (clear.isShown) clear else channelSearchInput)
                if (next >= currentMatches.size) return true
                appendChannelRows(next + 1)
                val nextRow = list.getChildAt(next)
                return move(if (heart) nextRow.findViewWithTag<View>("favorite") else nextRow)
            }
        }
    }
    if (focus === seekBar) return when (key) {
        KeyEvent.KEYCODE_DPAD_UP -> move(favButton) || move(headerMore)
        KeyEvent.KEYCODE_DPAD_DOWN -> move(playPauseButton)
        else -> false
    }
    val button = controls.indexOf(focus)
    if (button < 0 && focus !== favButton) return false
    when (key) {
        KeyEvent.KEYCODE_DPAD_LEFT -> return if (button > 0) adjacent(controls, button, -1) else true
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            if (button >= 0 && button < controls.lastIndex) return adjacent(controls, button, 1)
            if (browseHidden) return move(backToTvButton)
            returnToChannelList()
            return true
        }
        KeyEvent.KEYCODE_DPAD_UP -> return if (focus === favButton) move(headerMore)
            else move(seekBar) || move(favButton) || move(headerMore)
        KeyEvent.KEYCODE_DPAD_DOWN -> return if (focus === favButton) move(controls.firstOrNull()) else true
    }
    return false
}
