package com.sadique.iptv

import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors

/** Shared colors for the indigo surface, selection and keyboard / D-pad focus. */
internal val bg0 = 0xff090d1c.toInt()
internal val bg1 = 0xff101227.toInt()
internal val bg2 = 0xff24203e.toInt()
internal val glass = 0xff15162d.toInt()
internal val glassHi = 0xff23213e.toInt()
internal val glassStroke = 0xff34324e.toInt()
internal val strokeHi = 0xff676286.toInt()
internal val textColor = 0xfff5f4ff.toInt()
internal val muted = 0xffb7b6cf.toInt()
internal val muted2 = 0xffc6c5da.toInt()
internal val cyan = 0xff2de4ea.toInt()
internal val teal = 0xff196273.toInt()
internal val blue = 0xff62c9fa.toInt()
internal val magenta = 0xffc9a9ff.toInt()
internal val purple = 0xff9470ed.toInt()
internal val liveRed = 0xffbb324a.toInt()
internal val overlayDark = 0xdf0d1025.toInt()
internal val accent = cyan
internal const val componentRadiusDp = 10
internal const val playerButtonRadiusDp = 10

internal fun formatTime(valueMs: Long): String {
    val totalSeconds = valueMs / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}


internal fun formatDuration(seconds: Long): String {
    val minutes = seconds / 60
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}


internal fun formatSize(bytes: Long): String {
    return when {
        bytes >= 1024 * 1024 * 1024 ->
            String.format(Locale.US, "%.1f GB", bytes / 1024.0 / 1024.0 / 1024.0)
        bytes >= 1024 * 1024 ->
            String.format(Locale.US, "%.0f MB", bytes / 1024.0 / 1024.0)
        bytes > 0 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> ""
    }
}


internal fun Context.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()


internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }


/** Glass side panel (v2.0.38): a rounded glass container with
 * internal padding, so its items sit inset from the panel edge
 * like the approved mockups — nothing touches the edge, nothing
 * looks cut off. Used by the Movies sidebar and the Live TV
 * categories pane. */
internal fun Context.glassPanel(paddingDp: Int = 12) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = glassShape()
    setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
}


internal fun Context.brightGlassShape(radiusDp: Int = componentRadiusDp) =
    GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(bg1, 0xff201b40.toInt(), 0xff392466.toInt())).apply {
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), glassStroke)
    }

internal fun Context.brightGlassPanel(paddingDp: Int = 12) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = brightGlassShape()
    setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
}


internal fun Context.label(value: String, size: Int, color: Int) = TextView(this).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(color)
    setPadding(0, dp(4), 0, dp(4))
}

/** Centers the label within the whole control while leaving room for its icon. */
internal fun TextView.centerControlText() {
    gravity = Gravity.CENTER
    includeFontPadding = false
    val icons = compoundDrawablesRelative
    val startWidth = icons[0]?.bounds?.width()?.plus(compoundDrawablePadding) ?: 0
    val endWidth = icons[2]?.bounds?.width()?.plus(compoundDrawablePadding) ?: 0
    setPaddingRelative(
        paddingStart + (endWidth - startWidth).coerceAtLeast(0),
        paddingTop,
        paddingEnd + (startWidth - endWidth).coerceAtLeast(0),
        paddingBottom,
    )
}

internal fun EditText.styleSearchField() {
    setHintTextColor(muted2)
    setTextColor(textColor)
    val side = context.dp(12)
    val vertical = context.dp(8)
    setPaddingRelative(side, vertical, side, vertical)
    setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
    compoundDrawablePadding = vertical
    compoundDrawableTintList = ColorStateList.valueOf(muted)
    background = context.glassStateList(componentRadiusDp)
    centerControlText()
}


// iconRes: optional vector icon (R.drawable.ic_*) shown beside the
// label as a compound drawable — start by default, end when iconEnd
// is true (e.g. the "See All ›" chevron). 0 means text only.
internal fun Context.button(
    value: String,
    iconRes: Int = 0,
    iconEnd: Boolean = false,
    action: () -> Unit,
) = Button(this).apply {
    text = value
    isAllCaps = false
    setTextColor(textColor)
    textSize = if (isTvDevice()) 15f else 14f
    minimumWidth = 0
    // 48dp touch target on phones/tablets; generous on TV too.
    minimumHeight = dp(if (isTvDevice()) 46 else 48)
    val sidePadding = dp(if (isTvDevice()) 14 else 10)
    setPadding(sidePadding, dp(8), sidePadding, dp(8))
    if (iconRes != 0) {
        if (iconEnd) setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, iconRes, 0)
        else setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        compoundDrawablePadding = dp(8)
        compoundDrawableTintList = ColorStateList.valueOf(textColor)
    }
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused),
            glassShape(componentRadiusDp, cyan, if (isTvDevice()) 3 else 2))
        // Pressed state: without it taps on a phone gave no feedback.
        addState(intArrayOf(android.R.attr.state_pressed), shape(glassHi, cyan, componentRadiusDp))
        addState(intArrayOf(), glassShape(componentRadiusDp))
    }
    centerControlText()
    setOnClickListener { action() }
}


/** Wide pill TopBar action button (TV, v2.0.37): vector icon + a
 * visible text title, glass pill with a cyan ring on D-pad focus.
 * Replaces the round icon-only buttons — the big search pill is
 * gone, so the titles fit up here now. */
internal fun Context.topPillButton(iconRes: Int, title: String, action: () -> Unit) =
    Button(this).apply {
        text = title
        isAllCaps = false
        setTextColor(textColor)
        textSize = 15f
        minimumWidth = 0
        minimumHeight = dp(48)
        setPadding(dp(18), dp(8), dp(18), dp(8))
        setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        compoundDrawablePadding = dp(8)
        compoundDrawableTintList = ColorStateList.valueOf(textColor)
        background = glassStateList(componentRadiusDp)
        centerControlText()
        setOnClickListener { action() }
    }


/** Rounded-rectangle filter chip (v2.0.38, mockup boxes) with a
 * visible selected state (bright cyan→blue gradient). */
internal fun Context.chip(value: String, iconRes: Int = 0, action: () -> Unit) = Button(this).apply {
    text = value
    isAllCaps = false
    setTextColor(muted)
    textSize = if (isTvDevice()) 15f else 14f
    minimumWidth = 0
    minimumHeight = dp(if (isTvDevice()) 52 else 48)
    setPadding(dp(16), dp(12), dp(16), dp(12))
    if (iconRes != 0) {
        setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        compoundDrawablePadding = dp(8)
        compoundDrawableTintList = ColorStateList.valueOf(muted)
    }
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), glassShape(componentRadiusDp, cyan, 2))
        addState(intArrayOf(android.R.attr.state_selected), gradientPill(componentRadiusDp))
        addState(intArrayOf(android.R.attr.state_pressed), shape(glassHi, cyan, componentRadiusDp))
        addState(intArrayOf(), glassShape(componentRadiusDp))
    }
    setOnFocusChangeListener { _, hasFocus ->
        refreshFilterText(this)
        animateFocusScale(this, hasFocus)
    }
    centerControlText()
    setOnClickListener { action() }
}


/** Compact number button for the episode grid (v2.0.4): same glass /
 * selected styling as chip(), but small — just the episode number
 * ("1", "2", ...) instead of a full-width "Episode 1" box. */
internal fun Context.episodeNumberButton(value: String, action: () -> Unit) = Button(this).apply {
    text = value
    isAllCaps = false
    setTextColor(muted)
    textSize = if (isTvDevice()) 16f else 15f
    setTypeface(null, Typeface.BOLD)
    minimumWidth = dp(if (isTvDevice()) 64 else 56)
    minimumHeight = dp(if (isTvDevice()) 48 else 44)
    setPadding(dp(10), dp(8), dp(10), dp(8))
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), glassShape(componentRadiusDp, cyan, 2))
        addState(intArrayOf(android.R.attr.state_selected), gradientPill(componentRadiusDp))
        addState(intArrayOf(android.R.attr.state_pressed), shape(glassHi, cyan, componentRadiusDp))
        addState(intArrayOf(), glassShape(componentRadiusDp))
    }
    setOnFocusChangeListener { _, hasFocus ->
        refreshFilterText(this)
        animateFocusScale(this, hasFocus)
    }
    centerControlText()
    setOnClickListener { action() }
}


/** White text on the active (gradient) or focused filter, muted otherwise.
 * A chip with a vector icon keeps the icon the same color as the text;
 * harmless on buttons without a compound drawable. */
/** Chip / nav-item text color, matching the background the state
 * list actually shows (v2.0.28): the selected state is the BRIGHT
 * cyan→blue gradient, so selected text must be DARK to read — white
 * on bright cyan washed out (the quality chip in the TV photo was
 * unreadable). Focused wins over selected in the state list (dark
 * glass + cyan ring), so focused text stays white. */
internal fun refreshFilterText(view: Button) {
    val color = when {
        view.isFocused -> Color.WHITE
        view.isSelected -> Color.BLACK
        else -> muted
    }
    view.setTextColor(color)
    view.compoundDrawableTintList = ColorStateList.valueOf(color)
}


/** Subtle lift on focus (TV remote + keyboard): the focused item scales
 * up slightly, so it visibly rises above its neighbours. */
internal fun animateFocusScale(view: View, focused: Boolean) {
    val scale = if (focused) 1.03f else 1f
    view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
}


/** Round seek thumb: a plain solid white dot, like the demo (the old
 * red ring read as a donut at small sizes). 12dp — the 20dp dot read
 * as a big white ball next to the demo's small dot. The thumb is
 * only visual; the whole seek bar is the touch target. */
internal fun Context.seekThumb() = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(cyan)
    setSize(dp(12), dp(12))
}


/** Channel-card background: glass at rest, the bright cyan→blue
 * gradient while this row is playing (v2.0.38, mockup). */
internal fun Context.rowBackground(playing: Boolean) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), glassShape(componentRadiusDp, cyan, 2))
    addState(intArrayOf(android.R.attr.state_pressed), shape(glassHi, cyan))
    addState(intArrayOf(), if (playing) shape(0xff19213b.toInt(), cyan) else glassShape())
}


internal fun Context.shape(color: Int, stroke: Int, radiusDp: Int = componentRadiusDp, strokeDp: Int = 2) =
    GradientDrawable().apply {
        setColor(color)
        setStroke(dp(strokeDp), stroke)
        cornerRadius = dp(radiusDp).toFloat()
    }


private var cachedIsTv: Boolean? = null

/** TV (Leanback) detection: UI mode first, hardware features as fallback.
 * Cached — a device never changes from TV to phone at runtime. */
internal fun Context.isTvDevice(): Boolean {
    cachedIsTv?.let { return it }
    val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    val modeType = uiModeManager?.currentModeType
        ?: (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK)
    val result = modeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        // Some boxes report a generic UI mode: Leanback without a
        // touchscreen is a TV for layout purposes.
        (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
            !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN))
    cachedIsTv = result
    return result
}


internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()


internal fun Context.glassShape(radiusDp: Int = componentRadiusDp, strokeColor: Int = glassStroke, strokeDp: Int = 1) =
    shape(glass, strokeColor, radiusDp, strokeDp)

internal fun Context.demoBackground() = GradientDrawable(
    GradientDrawable.Orientation.BL_TR, intArrayOf(bg0, bg1, 0xff322153.toInt()),
)

/** Bright cyan → blue horizontal gradient (v2.0.38 — the mockup's
 * bright selected item, not the old dark teal). Active nav item /
 * chip / primary button. */
internal fun Context.gradientPill(radiusDp: Int = componentRadiusDp) =
    GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(cyan, blue),
    ).apply {
        cornerRadius = dp(radiusDp).toFloat()
    }


/** Glass background with a cyan focus ring (search pill). */
internal fun Context.glassStateList(radiusDp: Int) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), glassShape(radiusDp, cyan, 2))
    addState(intArrayOf(android.R.attr.state_pressed), glassShape(radiusDp, strokeHi, 1))
    addState(intArrayOf(), glassShape(radiusDp))
}


/** TV category item: glass box at rest (v2.0.38, mockup — every
 * item is a visible box, not transparent), bright gradient when
 * selected (active filter), cyan ring when D-pad focused. */
internal fun Context.navItemBackground(radiusDp: Int = componentRadiusDp) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), glassShape(radiusDp, cyan, 2))
    addState(intArrayOf(android.R.attr.state_selected), gradientPill(radiusDp))
    addState(intArrayOf(android.R.attr.state_pressed), glassShape(radiusDp, strokeHi, 1))
    addState(intArrayOf(), glassShape(radiusDp))
}


internal fun Context.navItem(labelText: String, iconRes: Int = 0, action: () -> Unit) = Button(this).apply {
    text = labelText
    isAllCaps = false
    setTextColor(muted)
    textSize = 16f
    minimumWidth = 0
    minimumHeight = dp(if (isTvDevice()) 52 else 48)
    setPadding(dp(16), dp(12), dp(16), dp(12))
    if (iconRes != 0) {
        setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        compoundDrawablePadding = dp(8)
        // Tinted to the rest color; refreshFilterText re-tints it white
        // on focus/selection, like the chip icons.
        compoundDrawableTintList = ColorStateList.valueOf(muted)
    }
    background = navItemBackground()
    centerControlText()
    setOnFocusChangeListener { _, hasFocus ->
        refreshFilterText(this)
        animateFocusScale(this, hasFocus)
    }
    setOnClickListener { action() }
}

/** The back, seek and header icon buttons show a cyan ring on focus. */
internal fun Context.overlayButtonBackground(radiusDp: Int = componentRadiusDp) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), shape(0xcc000000.toInt(), cyan, radiusDp, 2))
    addState(intArrayOf(android.R.attr.state_pressed), shape(0x99000000.toInt(), cyan, radiusDp, 1))
    addState(intArrayOf(), shape(Color.TRANSPARENT, Color.TRANSPARENT, radiusDp, 0))
}

internal fun Context.rowChipBackground() = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), shape(glassHi, cyan))
    addState(intArrayOf(android.R.attr.state_pressed), shape(glassHi, cyan, strokeDp = 1))
    addState(intArrayOf(android.R.attr.state_selected), shape(teal, teal, strokeDp = 0))
    addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
}

internal fun Context.playerDisc(fill: Int, stroke: Int, width: Int) = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(fill)
    setStroke(dp(width), stroke)
}

internal fun Context.playPauseButtonBackground() = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), playerDisc(Color.WHITE, cyan, 2))
    addState(intArrayOf(android.R.attr.state_pressed), playerDisc(Color.WHITE, cyan, 1))
    addState(intArrayOf(), playerDisc(Color.WHITE, Color.TRANSPARENT, 0))
}


internal fun Context.overlayButton(iconRes: Int, action: () -> Unit) = ImageButton(this).apply {
    setImageResource(iconRes)
    scaleType = ImageView.ScaleType.FIT_CENTER
    imageTintList = ColorStateList.valueOf(Color.WHITE)
    minimumWidth = 0
    minimumHeight = 0
    setPadding(dp(10), dp(10), dp(10), dp(10))
    background = overlayButtonBackground()
    setOnClickListener { action() }
}


internal fun Context.overlayParams() = LinearLayout.LayoutParams(
    // Demo match (v2.0.16, sized for a 1920x1080 TV at xhdpi): the
    // demo's disc is ~79px across, i.e. 40dp — the old 44dp disc
    // read bigger than the demo's next to its slimmer chips.
    dp(40), dp(40),
).apply {
    marginStart = dp(2)
    marginEnd = dp(2)
}


/** Red LIVE badge (Qwen). Every channel here is live, so the badge shows
 * on every card, on the meta chip and in the info bar. */
internal fun Context.liveBadge() = TextView(this).apply {
    text = "LIVE"
    textSize = 12f
    letterSpacing = 0.08f
    setTypeface(null, Typeface.BOLD)
    setTextColor(Color.WHITE)
    gravity = Gravity.CENTER
    setPadding(dp(11), dp(4), dp(11), dp(4))
    background = shape(liveRed, liveRed, strokeDp = 0)
}
