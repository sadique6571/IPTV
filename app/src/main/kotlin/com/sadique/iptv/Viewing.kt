package com.sadique.iptv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.speech.RecognizerIntent
import android.view.View
import android.widget.TextClock
import java.util.concurrent.Executors

private val Context.options get() = getSharedPreferences("viewing", Context.MODE_PRIVATE)
internal val Context.dataSaver get() = options.getBoolean("saver", true)
internal val Context.leanMemory get() = options.getBoolean("lean", isTvDevice())
private val colors = listOf(Color.WHITE, Color.YELLOW, Color.CYAN)
private val fonts = listOf(Typeface.DEFAULT, Typeface.DEFAULT_BOLD, Typeface.SERIF)
internal fun Context.captionColor() = colors[options.getInt("color", 0)]
internal fun Context.captionFont() = fonts[options.getInt("font", 0)]

internal fun Context.preferredStream(streams: List<MovieBox.MovieStream>, preferred: Int): MovieBox.MovieStream? {
    if (dataSaver) {
        val known = streams.filter { it.resolution > 0 }
        return known.filter { it.resolution <= 720 }.maxByOrNull { it.resolution }
            ?: known.minByOrNull { it.resolution } ?: streams.firstOrNull()
    }
    return streams.firstOrNull { it.resolution == preferred } ?: streams.firstOrNull()
}

internal class Viewing(private val host: MainActivity) {
    private val prefs = host.options
    private val workers = Executors.newFixedThreadPool(2)
    private val previews = SeekPreviews(host)
    private var reversed = false
    var usingBackup = false
    val showUsage get() = prefs.getBoolean("usage", true)

    fun clock() = TextClock(host).apply {
        format12Hour = "h:mm a"
        format24Hour = "HH:mm"
        textSize = 15f
        setTextColor(Color.WHITE)
        setPadding(host.dp(8), 0, host.dp(8), 0)
    }

    fun settings() {
        val labels = arrayOf("Voice search", "Data Saver · 720p", "Network usage", "Low RAM mode",
            "Check channel links")
        val checked = booleanArrayOf(false, host.dataSaver, showUsage, host.leanMemory, false)
        AlertDialog.Builder(host).setTitle("Viewing settings")
            .setMultiChoiceItems(labels, checked) { dialog, which, enabled ->
                when (which) {
                    1 -> {
                        prefs.edit().putBoolean("saver", enabled).apply()
                        host.toast("Applies from the next playback")
                    }
                    2 -> {
                        prefs.edit().putBoolean("usage", enabled).apply()
                        host.networkLabel.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
                    }
                    3 -> {
                        prefs.edit().putBoolean("lean", enabled).apply()
                        host.toast("Reopen the app for all memory changes")
                    }
                    else -> {
                        dialog.dismiss()
                        when (which) {
                            0 -> voice()
                            4 -> checkChannels(host.verifiedChannels, true)
                        }
                    }
                }
            }.setPositiveButton("Done", null).show()
    }

    private fun voice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, if (host.moviesOpen) "Movie or series" else "Channel")
        runCatching { host.startActivityForResult(intent, 721) }.onFailure { host.toast("Voice search unavailable") }
    }

    fun result(code: Int, status: Int, data: Intent?): Boolean {
        if (code != 721) return false
        if (status != Activity.RESULT_OK) return true
        val phrase = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return true
        if (host.moviesOpen) {
            host.movieSearchInput.setText(phrase)
            host.searchMovies()
        } else {
            host.query = phrase
            host.populate()
        }
        return true
    }

    fun captionOptions(popup: PlayerPopupMenu) {
        fun choice(key: String, label: String, values: List<String>) {
            popup.valueRow(label, { values[prefs.getInt(key, 0)] }) {
                prefs.edit().putInt(key, (prefs.getInt(key, 0) + 1) % values.size).apply()
                host.playerController?.applySubtitleStyle()
                popup.refresh()
            }
        }
        choice("color", "Colour", listOf("White", "Yellow", "Cyan"))
        choice("font", "Font", listOf("Regular", "Bold", "Serif"))
        choice("delay", "Caption delay", listOf("Off", "0.25s", "0.5s", "0.75s", "1s", "1.25s", "1.5s", "1.75s", "2s"))
    }

    fun source(channel: Channel): Channel {
        val key = "alternate:" + channel.name
        reversed = channel.tamashaSlug.isNotBlank() && channel.fallbackUrl.isNotBlank() &&
            System.currentTimeMillis() - prefs.getLong(key, 0) in 0L..21600000L
        if (!reversed) return channel
        return channel.copy(url = channel.fallbackUrl, fallbackUrl = channel.url,
            tamashaPrimary = !channel.tamashaPrimary)
    }

    fun remember(channel: Channel) {
        if (channel.fallbackUrl.isBlank() || channel.tamashaSlug.isBlank()) return
        val key = "alternate:" + channel.name
        if (reversed != usingBackup) prefs.edit().putLong(key, System.currentTimeMillis()).apply()
        else prefs.edit().remove(key).apply()
    }

    private var checking = false
    fun checkChannels(channels: List<Channel>, manual: Boolean = false) {
        if (checking || channels.isEmpty()) return
        if (!manual && (host.dataSaver || System.currentTimeMillis() - prefs.getLong("checked", 0) < 86400000L)) return
        checking = true
        if (manual) host.toast("Checking channel playlists…")
        workers.execute {
            val failed = mutableListOf<String>()
            var count = 0
            for (channel in channels) {
                if (Thread.currentThread().isInterrupted) return@execute
                if (channel.web || channel.tamashaPrimary || !channel.url.contains(".m3u8", true)) continue
                count++
                val valid = runCatching {
                    val connection = java.net.URL(channel.url).openConnection() as java.net.HttpURLConnection
                    try {
                        connection.connectTimeout = 3500
                        connection.readTimeout = 3500
                        connection.inputStream.use { String(it.readBytesLimited(), Charsets.UTF_8).contains("#EXTM3U") }
                    } finally { connection.disconnect() }
                }.getOrDefault(false)
                if (!valid) failed.add(channel.name)
            }
            prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
            host.runOnUiThread {
                checking = false
                if (manual && !host.isDestroyed && !host.isFinishing) AlertDialog.Builder(host)
                    .setTitle("Playlists checked · $count")
                    .setMessage(if (failed.isEmpty()) "All checked playlists responded" else "Could not verify\n" + failed.joinToString("\n"))
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun java.io.InputStream.readBytesLimited(): ByteArray {
        val buffer = ByteArray(256)
        var offset = 0
        while (offset < buffer.size) {
            val size = read(buffer, offset, buffer.size - offset)
            if (size <= 0) break
            offset += size
            if (offset >= 12) break
        }
        return buffer.copyOf(offset)
    }

    fun preview(time: Long) = previews.show(time)
    fun close() {
        workers.shutdownNow()
        previews.close()
    }
}

internal val Context.captionDelay get() = options.getInt("delay", 0) * 250L
