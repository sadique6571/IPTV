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

/**
 * Shared UI builders, the Qwen HarmonyOS palette, drawables and formatting helpers.
 * Split out of MainActivity (v2.0.27) — bodies unchanged,
 * extension functions on MainActivity where the code touches activity state.
 */

/** Qwen HarmonyOS palette (moved from MainActivity). */
internal val bg0 = 0xff091120.toInt()
internal val bg1 = 0xff101e32.toInt()
internal val bg2 = 0xff202947.toInt()
internal val glass = 0xed172539.toInt()
internal val glassHi = 0xf122354e.toInt()
internal val glassStroke = 0x2496acff.toInt()
internal val strokeHi = 0x4d96acff.toInt()
internal val textColor = 0xfff2f6ff.toInt()
internal val muted = 0xff9aa7d6.toInt()
internal val muted2 = 0xffa6b6ce.toInt()
internal val cyan = 0xff22d9ee.toInt()
/** Muted teal for the CC chip while subtitles are on (demo UI):
 * the demo's CC chip is deep teal (31,143,142) with white text,
 * not bright cyan with dark text. */
internal val teal = 0xff1f8f8e.toInt()
internal val netflixRed = 0xffe50914.toInt()
internal val blue = 0xff3d7bff.toInt()
internal val magenta = 0xffe45cff.toInt()
internal val purple = 0xff8b5cff.toInt()
internal val liveRed = 0xffbc334b.toInt()
internal val overlayDark = 0x99060a1e.toInt() // Qwen meta chip / overlay pill
internal val accent = cyan // focus strokes, status text, list counts
internal const val componentRadiusDp = 10
internal const val playerButtonRadiusDp = 4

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


/** Bright glass fill (v2.0.39; made truly glassy v2.0.41): the
 * big panels (sidebars, top bar) need to READ as panels against
 * the dark background — v2.0.38's glassShape fill is nearly the
 * same darkness as the backdrop and its 1dp stroke is only ~14%
 * alpha, so the panels blended in and the user saw no change at
 * all. v39 fixed the visibility but its ~95% opaque fill read as
 * a flat dark card — no glassy feel. v41 drops the fill to
 * 60-70% alpha so the glowing background shows THROUGH the panel
 * (real frosted glass, like the mockups), with a lighter top
 * sheen and a 2dp cyan stroke at ~55% alpha. Small controls keep
 * the subtler glassShape — only the big panels use this. */
internal fun Context.brightGlassShape(radiusDp: Int = componentRadiusDp) =
    GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xb3547faa.toInt(), 0x993a5a80.toInt(), 0x992c4a6e.toInt()),
    ).apply {
        setStroke(dp(2), 0x8c22d9ee.toInt())
        cornerRadius = dp(radiusDp).toFloat()
    }


/** Bright glass side panel (v2.0.39): same shape as glassPanel —
 * rounded container with internal padding — but with the bright
 * fill + strong cyan stroke, so the panel stands out from the
 * background instead of melting into it. */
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
    setColor(Color.WHITE)
    setSize(dp(12), dp(12))
}


/** Channel-card background: glass at rest, the bright cyan→blue
 * gradient while this row is playing (v2.0.38, mockup). */
internal fun Context.rowBackground(playing: Boolean) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), glassShape(componentRadiusDp, cyan, 2))
    addState(intArrayOf(android.R.attr.state_pressed), shape(glassHi, cyan))
    addState(intArrayOf(), if (playing) gradientPill() else glassShape())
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


/** Glass fill: 3-stop vertical gradient (light top edge → GlassHi →
 * Glass) + 1dp stroke. The light top edge is what makes the glass
 * read as a raised panel instead of a flat fill. v2.0.41: fills at
 * 80% alpha (same hues, inlined so the palette vals stay untouched)
 * so the glowing background shows through the rows/chips/search
 * fields too — frosted glass instead of flat cards. v2.0.43: the
 * boxes (rows, buttons, chips, cards) still read as flat — 80% was
 * too opaque and the 14% default stroke invisible — so the fill
 * drops to ~60% with a lighter top sheen and every box gets a
 * visible ~25% light edge, like the mockups' glass boxes. One
 * function feeds every box (rowBackground, button, chip,
 * glassStateList, navItemBackground), so all of them turn glassy
 * together. */
internal fun Context.glassShape(radiusDp: Int = componentRadiusDp, strokeColor: Int = 0x4096acff.toInt(), strokeDp: Int = 1) =
    GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xa63a5a80.toInt(), 0x9922354e.toInt(), 0x99172539.toInt()),
    ).apply {
        setStroke(dp(strokeDp), strokeColor)
        cornerRadius = dp(radiusDp).toFloat()
    }


/** Demo-matching app background (v2.0.38; glows strengthened
 * v2.0.41, made bright orbs v2.0.42): the navy diagonal gradient
 * plus soft radial glows — cyan top-right, blue bottom-left,
 * purple mid-left, indigo bottom-right — like the mockup's bokeh
 * backdrop. The v38/v39 glows were invisible on his phone (20-30%
 * alpha, hiding behind ~95% opaque panels, only showing in thin
 * gaps), so v41 raised the alphas to 30-50% and spread four glows
 * across the screen. But v41's wide radii spread the light into a
 * faint blue wash — no distinct orb. v42 raises the alphas to
 * 45-70% and tightens the radii, so each glow reads as a bright
 * orb with a soft edge, like the mockups. v42 also adds the
 * mockups' scattered bokeh dots — 12 small bright circles (same
 * radial helper, tiny radii, high alpha) peeking between the
 * panels. The translucent panels let the glow show through. Pure
 * background, no layout change. */
internal fun Context.demoBackground(): LayerDrawable {
    val base = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(bg0, bg1, bg2),
    )
    val w = resources.displayMetrics.widthPixels.toFloat()
    val h = resources.displayMetrics.heightPixels.toFloat()
    fun glow(cx: Float, cy: Float, color: Int, radiusFrac: Float) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            gradientType = GradientDrawable.RADIAL_GRADIENT
            setGradientCenter(cx, cy)
            gradientRadius = minOf(w, h) * radiusFrac
            colors = intArrayOf(color, Color.TRANSPARENT)
        }
    return LayerDrawable(arrayOf(
        base,
        glow(0.88f, 0.15f, 0xb322d9ee.toInt(), 0.55f),
        glow(0.05f, 0.88f, 0x993d7bff.toInt(), 0.55f),
        glow(0.05f, 0.38f, 0x808b5cff.toInt(), 0.45f),
        glow(0.92f, 0.75f, 0x735c6cff.toInt(), 0.5f),
        // Bokeh dots (v2.0.42): small bright circles scattered
        // across the background, like the mockups.
        glow(0.06f, 0.30f, 0xb322d9ee.toInt(), 0.02f),
        glow(0.18f, 0.08f, 0xcc7fb8ff.toInt(), 0.015f),
        glow(0.32f, 0.55f, 0x9922d9ee.toInt(), 0.03f),
        glow(0.45f, 0.12f, 0x803d7bff.toInt(), 0.02f),
        glow(0.58f, 0.42f, 0x998b5cff.toInt(), 0.025f),
        glow(0.70f, 0.06f, 0xb322d9ee.toInt(), 0.012f),
        glow(0.78f, 0.62f, 0xe6ffffff.toInt(), 0.015f),
        glow(0.90f, 0.35f, 0x993d7bff.toInt(), 0.02f),
        glow(0.12f, 0.72f, 0x808b5cff.toInt(), 0.03f),
        glow(0.28f, 0.92f, 0x9922d9ee.toInt(), 0.02f),
        glow(0.55f, 0.85f, 0xb33d7bff.toInt(), 0.015f),
        glow(0.85f, 0.95f, 0x8022d9ee.toInt(), 0.025f),
    ))
}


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

/** Small frosted-grey glass chip for the on-video row buttons
 * (demo UI): the demo's chips are grey pills — lighter than the
 * dark bar, so they read as grey in any scene — with soft
 * corners, not near-pill round. Cyan ring on D-pad focus. */
internal fun Context.rowChipBackground() = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_selected), shape(teal, cyan, playerButtonRadiusDp, 2))
    addState(intArrayOf(android.R.attr.state_focused), shape(0xff37373c.toInt(), cyan, playerButtonRadiusDp, 2))
    addState(intArrayOf(android.R.attr.state_pressed), shape(0xff45454a.toInt(), cyan, playerButtonRadiusDp, 1))
    addState(intArrayOf(android.R.attr.state_selected), shape(teal, teal, playerButtonRadiusDp, 0))
    addState(intArrayOf(), shape(0xd9343439.toInt(), 0x12ffffff, playerButtonRadiusDp, 1))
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
