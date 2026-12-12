package com.sadique.iptv

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import kotlin.math.roundToInt

/** A single static image for the selected title, even with a long viewing history. */
internal fun MainActivity.addWatchingHero(history: List<MovieStore.ContinueEntry>): List<View> {
    if (watchingHeroLatest != history.first().updatedAt) {
        watchingHeroId = null
        watchingHeroLatest = history.first().updatedAt
    }
    var index = history.indexOfFirst { it.subjectId == watchingHeroId }.coerceAtLeast(0)
    val navy = 0xff090f20.toInt()
    val phone = !isTv
    val hero = object : FrameLayout(this) {
        var page: ((Int) -> Unit)? = null
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var dragging = false
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (page == null) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(event.x - startX)
                    if (dx > slop && dx > abs(event.y - startY) * 1.5f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }
            return false
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (page == null) return super.onTouchEvent(event)
            // Empty artwork also receives swipes when no child took the down event.
            if (event.actionMasked == MotionEvent.ACTION_MOVE && !dragging) onInterceptTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val dx = event.x - startX
                if (dragging && event.actionMasked == MotionEvent.ACTION_UP && abs(dx) >= dp(36))
                    page?.invoke(if (dx < 0) 1 else -1)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
    }.apply {
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xff172844.toInt(), navy, 0xff17172c.toInt())).apply {
            cornerRadius = dp(12).toFloat()
        }
        clipToOutline = true
    }
    val art = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setPadding(dp(8), dp(6), 0, dp(6))
    }
    val info = column().apply {
        setPadding(dp(12), dp(9), dp(6), dp(9))
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(if (phone) 154 else 144)
    }
    fun line(size: Int, tint: Int) = label("", size, tint).apply {
        setPadding(0, 0, 0, 0)
        if (phone) setShadowLayer(5f, 0f, 1f, Color.BLACK)
        includeFontPadding = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        info.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
    }
    val heading = line(if (phone) 12 else 14, cyan).apply {
        if (phone) { isSingleLine = false; maxLines = 2 }
        text = "Continue Watching"
        setTypeface(null, Typeface.BOLD)
    }
    val title = line(if (phone) 20 else 24, Color.WHITE).apply {
        tag = "historyTitle"
        isSingleLine = false
        maxLines = 2
        setTypeface(null, Typeface.BOLD)
    }
    val meta = line(if (phone) 13 else 14, Color.WHITE).apply {
        if (phone) { isSingleLine = false; maxLines = 2 }
    }
    val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(cyan)
        progressBackgroundTintList = ColorStateList.valueOf(0xff48546a.toInt())
    }
    info.addView(progress, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(4) })
    val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    val foreground = LinearLayout(this).apply {
        isBaselineAligned = false
        gravity = Gravity.CENTER_VERTICAL
    }
    // Keep the artwork next to the title even on a very wide TV.
    foreground.addView(art, LinearLayout.LayoutParams(dp(if (phone) 102 else 96), dp(if (phone) 153 else 144)))
    foreground.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
    if (phone || resources.configuration.screenWidthDp < 740) {
        val panel = column()
        panel.addView(foreground, LinearLayout.LayoutParams(-1, -2))
        actions.setPadding(dp(8), dp(2), dp(8), dp(8))
        panel.addView(actions, LinearLayout.LayoutParams(-1, -2))
        hero.addView(panel, FrameLayout.LayoutParams(-1, -2))
    } else {
        foreground.addView(actions, LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(14)
            marginEnd = dp(4)
        })
        hero.addView(foreground, FrameLayout.LayoutParams(-1, -2))
    }
    fun action(name: String, icon: Int = 0, run: () -> Unit) = button(name, icon, action = run).apply {
        compactMovieButton(this)
        setTextColor(Color.WHITE)
        onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) movieResultsScroll.scrollTo(0, 0)
        }
        if (phone) {
            id = View.generateViewId()
            setPadding(dp(4), 0, dp(4), 0)
            isSingleLine = true
            actions.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                if (actions.childCount > 0) marginStart = dp(8)
            })
        } else {
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            actions.addView(this, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(8) })
        }
    }
    val play = action("Resume", R.drawable.ic_play) {
        rememberMovieBrowsePosition(actions.getChildAt(0))
        resumeMovie(history[index])
    }.apply {
        setTextColor(Color.BLACK)
        compoundDrawableTintList = ColorStateList.valueOf(Color.BLACK)
        setTypeface(null, Typeface.BOLD)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Color.WHITE, cyan, 9, 3))
            addState(intArrayOf(), shape(cyan, cyan, 9, 0))
        }
        setOnLongClickListener {
            val entry = history[index]
            AlertDialog.Builder(this@addWatchingHero).setMessage("Remove from Continue Watching?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ ->
                    movieStore.removeContinue(entry.subjectId)
                    watchingHeroId = null
                    renderCurrentMoviesTab()
                }.show()
            true
        }
    }
    val details = action("Episodes") {
        val entry = history[index]
        rememberMovieBrowsePosition(actions.getChildAt(1))
        openMovieDetails(MovieBox.Movie(subjectId = entry.subjectId, title = entry.title,
            posterUrl = entry.posterUrl, isSeries = entry.isSeries), enterEpisodes = entry.isSeries)
    }
    fun bind() {
        val entry = history[index]
        watchingHeroId = entry.subjectId
        if (history.size > 1) heading.text = "Continue Watching    ·    ${index + 1} / ${history.size}"
        title.text = entry.title
        val percent = (entry.progress * 100).roundToInt()
        progress.progress = percent
        progress.visibility = if (entry.durationMs > 0) View.VISIBLE else View.GONE
        val time = when {
            entry.durationMs > 0 -> "$percent%    ·    ${formatTime(entry.remainingMs)} left"
            entry.positionMs > 0 -> formatTime(entry.positionMs)
            else -> ""
        }
        meta.text = listOf(entry.episodeLabel, time).filter { it.isNotEmpty() }.joinToString(if (phone) "\n" else "    ·    ")
        play.text = if (entry.positionMs > 0) "Resume" else "Play"
        play.tag = "continue:${entry.subjectId}"
        play.contentDescription = "${entry.actionLabel}, ${entry.title}, $time"
        details.text = if (entry.isSeries) "Episodes" else "Details"
        details.contentDescription = "${details.text} · ${entry.title}"
        details.tag = "episodes:${entry.subjectId}"
        art.setImageDrawable(null)
        LogoLoader.load(this, entry.posterUrl, art, if (leanMemory) 800 else 1024,
            onMissing = {
                recoverPoster(art, entry.posterUrl, entry.subjectId, entry.title, entry.isSeries, "")
            })
    }
    val buttons = mutableListOf<View>(play, details)
    if (history.size > 1) {
        fun move(delta: Int) {
            index = (index + delta + history.size) % history.size
            bind()
        }
        if (phone) {
            hero.page = ::move
            val next = button("›") { move(1) }.apply {
                contentDescription = "Next title"
                textSize = 24f
                setPadding(0, 0, 0, 0)
                background = shape(0xbb090f20.toInt(), Color.TRANSPARENT, 24, 0)
            }
            actions.addView(next, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
        } else {
            fun pager(delta: Int, glyph: String, description: String) = action(glyph) { move(delta) }.apply {
                contentDescription = description
                tag = "history:$delta"
                textSize = 21f
            }
            buttons += pager(-1, "‹", "Previous title")
            buttons += pager(1, "›", "Next title")
        }
    }
    bind()
    movieResults.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    return buttons
}
