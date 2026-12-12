package com.sadique.iptv

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.concurrent.Executors

internal class SeekPreviews(private val host: MainActivity) {
    private val worker = Executors.newSingleThreadExecutor()
    private val image by lazy {
        ImageView(host).apply {
            host.screen.addView(this, FrameLayout.LayoutParams(host.dp(160), host.dp(90),
                Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = host.dp(100) })
        }
    }
    private var request = 0
    private var pending: Runnable? = null
    private val hide = Runnable { image.visibility = View.GONE }

    fun show(ms: Long) {
        val url = host.playingMovieUrl ?: return
        if (android.os.Build.VERSION.SDK_INT < 27 || !url.startsWith("file:")) return
        val id = ++request
        pending?.let { host.mainHandler.removeCallbacks(it) }
        val task = Runnable {
            worker.execute {
                val bitmap = runCatching {
                    val reader = MediaMetadataRetriever()
                    try {
                        reader.setDataSource(host, Uri.parse(url))
                        reader.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                    } finally { reader.release() }
                }.getOrNull() ?: return@execute
                host.runOnUiThread {
                    if (host.isDestroyed || id != request || host.playingMovieUrl != url) return@runOnUiThread
                    image.setImageBitmap(bitmap)
                    image.visibility = View.VISIBLE
                    image.bringToFront()
                    host.mainHandler.removeCallbacks(hide)
                    host.mainHandler.postDelayed(hide, 1200)
                }
            }
        }
        pending = task
        host.mainHandler.postDelayed(task, 140)
    }

    fun close() {
        request++
        pending?.let { host.mainHandler.removeCallbacks(it) }
        host.mainHandler.removeCallbacks(hide)
        worker.shutdownNow()
    }
}
