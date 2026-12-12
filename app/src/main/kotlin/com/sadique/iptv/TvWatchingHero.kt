package com.sadique.iptv

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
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
    val hero = FrameLayout(this).apply {
        background = shape(navy, navy, 12, 0)
        clipToOutline = true
    }
    val art = ImageView(this).apply {
        scaleType = ImageView.ScaleType.MATRIX
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    // Bias portrait crops towards faces, above the lettering on most covers.
    fun fitArt() {
        val image = art.drawable ?: return
        val w = image.intrinsicWidth
        val h = image.intrinsicHeight
        if (w <= 0 || h <= 0 || art.width == 0 || art.height == 0) return
        val scale = maxOf(art.width.toFloat() / w, art.height.toFloat() / h)
        art.imageMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((art.width - w * scale) / 2f, (art.height - h * scale) * .23f)
        }
    }
    art.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitArt() }
    // The text sets the height. A loaded portrait must never expand the scroll area.
    val backdrop = object : LinearLayout(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
                setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 0)
            } else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    backdrop.addView(View(this), LinearLayout.LayoutParams(0, -1, .44f))
    backdrop.addView(art, LinearLayout.LayoutParams(0, -1, .56f))
    hero.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
    fun fade(direction: GradientDrawable.Orientation, vararg stops: Int) {
        hero.addView(View(this).apply { background = GradientDrawable(direction, stops) },
            FrameLayout.LayoutParams(-1, -1))
    }
    fade(GradientDrawable.Orientation.LEFT_RIGHT, navy, navy, navy, 0x69090f20, 0x00090f20, 0x00090f20)
    fade(GradientDrawable.Orientation.BOTTOM_TOP, navy, 0x20090f20, 0x00090f20, 0x00090f20)
    val info = column().apply { setPadding(dp(17), dp(9), dp(14), dp(10)) }
    fun line(size: Int, tint: Int) = label("", size, tint).apply {
        setPadding(0, 0, 0, 0)
        includeFontPadding = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        info.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
    }
    line(14, cyan).apply {
        text = "Continue Watching"
        setTypeface(null, Typeface.BOLD)
    }
    val title = line(25, Color.WHITE).apply { setTypeface(null, Typeface.BOLD) }
    val meta = line(14, Color.WHITE)
    val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(cyan)
        progressBackgroundTintList = ColorStateList.valueOf(0xff48546a.toInt())
    }
    info.addView(progress, LinearLayout.LayoutParams(dp(235), dp(7)).apply { bottomMargin = dp(6) })
    val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    info.addView(actions)
    val foreground = LinearLayout(this)
    foreground.addView(info, LinearLayout.LayoutParams(0, -2, .58f))
    foreground.addView(View(this), LinearLayout.LayoutParams(0, 1, .42f))
    hero.addView(foreground, FrameLayout.LayoutParams(-1, -2))
    fun action(name: String, icon: Int = 0, run: () -> Unit) = button(name, icon, action = run).apply {
        compactMovieButton(this)
        setTextColor(Color.WHITE)
        onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) movieResultsScroll.scrollTo(0, 0)
        }
        actions.addView(this, LinearLayout.LayoutParams(-2, dp(36)).apply { marginEnd = dp(8) })
    }
    val play = action("Resume", R.drawable.ic_play) {
        rememberMovieBrowsePosition(actions.getChildAt(0))
        resumeMovie(history[index])
    }.apply {
        setTextColor(Color.BLACK)
        compoundDrawableTintList = ColorStateList.valueOf(Color.BLACK)
        setTypeface(null, Typeface.BOLD)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(cyan, Color.WHITE, 9, 3))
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
        title.text = entry.title
        val percent = (entry.progress * 100).roundToInt()
        progress.progress = percent
        progress.visibility = if (entry.durationMs > 0) View.VISIBLE else View.INVISIBLE
        val time = when {
            entry.durationMs > 0 -> "$percent%    ·    ${formatTime(entry.remainingMs)} left"
            entry.positionMs > 0 -> formatTime(entry.positionMs)
            else -> ""
        }
        meta.text = listOf(entry.episodeLabel, time).filter { it.isNotEmpty() }.joinToString("    ·    ")
        play.text = if (entry.positionMs > 0) "Resume" else "Play"
        play.tag = "continue:${entry.subjectId}"
        play.contentDescription = "${entry.actionLabel}, ${entry.title}, $time"
        details.text = if (entry.isSeries) "Episodes" else "Details"
        details.tag = "episodes:${entry.subjectId}"
        art.setImageDrawable(null)
        LogoLoader.load(this, entry.posterUrl, art, if (leanMemory) 800 else 1024,
            onLoaded = { fitArt() }, onMissing = {
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                recoverPoster(art, entry.posterUrl, entry.subjectId, entry.title, entry.isSeries, "")
            })
    }
    val buttons = mutableListOf<View>(play, details)
    if (history.size > 1) {
        fun pager(delta: Int, glyph: String, description: String) = action(glyph) {
            index = (index + delta + history.size) % history.size
            art.scaleType = ImageView.ScaleType.MATRIX
            bind()
        }.apply {
            contentDescription = description
            tag = "history:$delta"
            textSize = 21f
        }
        buttons += pager(-1, "‹", "Previous title")
        buttons += pager(1, "›", "Next title")
    }
    bind()
    movieResults.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
    return buttons
}
