package com.sadique.iptv

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock

internal class Equalizer(private val host: MainActivity) : Drawable(), Runnable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val playing = host.playerController?.isPlaying() == true
        paint.color = if (host.liveRowHeight > 0) Color.BLACK else cyan
        val phase = SystemClock.uptimeMillis() / 110
        val unit = bounds.width() / 8f
        for (index in 0..2) {
            val height = if (playing) 2 + ((phase * (index + 1) + index) % 5).toInt() else 2
            val x = bounds.left + 2 * index * unit
            canvas.drawRect(x, bounds.bottom - height * unit, x + 1.5f * unit, bounds.bottom.toFloat(), paint)
        }
        if (isVisible) scheduleSelf(this, SystemClock.uptimeMillis() + if (playing) 125 else 800)
    }
    override fun run() = invalidateSelf()
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Legacy Android API")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
