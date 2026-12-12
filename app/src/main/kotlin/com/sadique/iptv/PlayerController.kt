package com.sadique.iptv

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

/**
 * AndroidX Media3 (ExoPlayer) wrapper. Owns one PlayerView inside [screen] and
 * one ExoPlayer instance, reused across channel switches. Handles adaptive
 * HLS/DASH playback, quality (track) selection, speed, volume, seek, and
 * error reporting with automatic retries.
 *
 * YouTube/Dailymotion web links are NOT played here — MainActivity keeps its
 * WebView fallback for those.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlayerController(
    private val context: Context,
    private val screen: FrameLayout,
    private val initialVolume: Float,
    private val events: Listener,
) {
    interface Listener {
        fun onBuffering(buffering: Boolean)
        fun onError(message: String)
        fun onEnded()
        fun onPlayingChanged(isPlaying: Boolean)
        fun onLiveHeightChanged(height: Int)
        fun onTracksChanged(options: List<VideoOption>, selectedIndex: Int)
        fun onSeekableChanged(seekable: Boolean, durationMs: Long)
        fun onMovieBackupSwitch(stream: MovieBox.MovieStream)
        fun onLiveBackupSwitch()
        fun onLiveBackupFailed()
        fun onLiveBufferChanged(message: String)
    }

    data class VideoOption(
        val label: String, val groupIndex: Int, val trackIndex: Int, val height: Int, val bitrate: Int,
    ) {
        val qualityKey get() = "$height:$bitrate"
    }

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var currentTracks: Tracks? = null
    private var currentUrl: String? = null
    // Request headers for the current stream (MovieBox files need a
    // User-Agent, DASH manifests also Referer + Cookie). They live on the
    // player's HTTP data source factory, so a header change rebuilds the
    // player; plain channel switches (no headers) reuse the same player.
    private var currentHeaders: Map<String, String> = emptyMap()
    private var liveChannel = false
    private var timeShift: LiveTimeShift? = null
    private var bufferUri: Uri? = null
    private var bufferPositionMs = 0L
    private var bufferSwapped = false
    private var wantsBufferedPlayback = false
    private var timeShiftGeneration = 0
    private var nativeLiveError = false
    private var wantedLiveQuality: String? = null
    private var currentVideoHeight = 0
        set(value) {
            field = value
            events.onLiveHeightChanged(if (liveChannel) value else 0)
        }
    private var liveCaptionsEnabled = false
    internal val isTimeShifting get() = timeShift != null
    internal val liveQualityKey get() = wantedLiveQuality
    internal var bufferedQualityLabel: String? = null
        private set
    private var backupUrl: String? = null
    private var movieBackups: List<MovieBox.MovieStream> = emptyList()
    private var pendingMovieSeekMs: Long? = null
    private var backupMessage: String? = null
    private var failAfterBackupFailure = false
    private var backupAttempted = false
    private var backupFailed = false
    private var backupGeneration = 0
    private var pendingCaption: MediaItem.SubtitleConfiguration? = null
    private var firstFrameStartedAt: Long? = null
    private var videoPreparedAt = 0L
    private var startupDeadline: Long? = null
    private val bufferTimeout = Runnable {
        if (!isTimeShifting && player?.playbackState == Player.STATE_BUFFERING &&
            player?.playWhenReady == true
        ) {
            if (!useBackup() && liveChannel && backupAttempted && failAfterBackupFailure) failLiveBackup()
        }
    }
    private var bufferEvents = 0
    private val stablePlayback = Runnable {
        retryCount = 0
        bufferEvents = 0
    }
    private var retryCount = 0
    private var rateLimitRetries = 0
    private var triedHlsFallback = false
    private val retryHandler = Handler(Looper.getMainLooper())

    private val captionHandler = Handler(Looper.getMainLooper())
    private var delayedCaptions: androidx.media3.ui.SubtitleView? = null

    private fun clearCaptionQueue() {
        captionHandler.removeCallbacksAndMessages(null)
        delayedCaptions?.setCues(emptyList())
    }

    private val playerListener = object : Player.Listener {
        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            if (context.captionDelay == 0L) return
            captionHandler.postDelayed({ delayedCaptions?.setCues(cueGroup.cues) }, context.captionDelay)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo, reason: Int) {
            clearCaptionQueue()
        }

        override fun onRenderedFirstFrame() {
            firstFrameStartedAt?.let { start ->
                val now = android.os.SystemClock.elapsedRealtime()
                android.util.Log.i("IPTVPlayback", "Movie first frame: resolve=${videoPreparedAt - start}ms player=${now - videoPreparedAt}ms total=${now - start}ms")
                firstFrameStartedAt = null
                val caption = pendingCaption
                pendingCaption = null
                if (caption != null && englishCaptionOverride() == null) attachMovieCaption(caption)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            currentVideoHeight = videoSize.height
            if (liveChannel && wantedLiveQuality == null && !isTimeShifting) {
                reportTracks(player?.currentTracks ?: Tracks.EMPTY)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            retryHandler.removeCallbacks(bufferTimeout)
            when (state) {
                Player.STATE_BUFFERING -> {
                    events.onBuffering(true)
                    if (!liveChannel) {
                        armMovieBufferTimeout()
                        return
                    }
                    val monitoringBackup = backupAttempted && failAfterBackupFailure
                    if ((backupUrl != null || monitoringBackup) && !isTimeShifting && player?.playWhenReady == true) {
                        bufferEvents++
                        // Fail over after 15s of buffering (was 20s).
                        // 10s would race the v34 10s buffer-for-playback
                        // and switch healthy slow-starting channels to
                        // backup; 15s is safely past a healthy start.
                        // Immediate after 4 buffer events, as before.
                        val wait = startupDeadline?.let { (it - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L) }
                            ?: BUFFER_FAILOVER_MS
                        retryHandler.postDelayed(bufferTimeout, if (!monitoringBackup && bufferEvents >= 4) 0L else wait)
                    }
                }
                Player.STATE_READY -> {
                    if (player?.playbackState == Player.STATE_READY) pendingMovieSeekMs = null
                    startupDeadline = null
                    events.onBuffering(false)
                    reportSeekable()
                }
                Player.STATE_ENDED -> {
                    events.onBuffering(false)
                    if (isTimeShifting) {
                        events.onLiveBufferChanged("Saved video ended. Select Go Live to reconnect.")
                    } else if (liveChannel) {
                        if (player?.playWhenReady == true) {
                            if (!useBackup()) {
                                if (failAfterBackupFailure && backupAttempted) {
                                    failLiveBackup()
                                } else reconnectLive()
                            }
                        } else {
                            nativeLiveError = true
                        }
                    } else events.onEnded()
                }
                Player.STATE_IDLE -> events.onBuffering(false)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!liveChannel) armMovieBufferTimeout()
        }

        override fun onPlayerError(error: PlaybackException) {
            handleError(error)
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (!liveChannel) applyMovieCaptionSelection(tracks)
            reportTracks(tracks)
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (liveChannel) reportSeekable()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            retryHandler.removeCallbacks(stablePlayback)
            if (isPlaying) retryHandler.postDelayed(stablePlayback, 30_000L)
            events.onPlayingChanged(isPlaying)
        }
    }

    /** Subtitle (CC) for the current movie/episode, if any — kept across
     * retries so a retry does not drop the captions. */
    private var currentSubtitleConfig: MediaItem.SubtitleConfiguration? = null

    /** CC on/off (player CC button). Applied whenever a new player is
     * created, so a quality switch does not turn captions back on. */
    var subtitlesEnabled = true

    /** Enables or disables the text (subtitle) track. Named apply-*
     * because the var above already owns the setSubtitlesEnabled
     * setter name on the JVM. */
    fun applySubtitlesEnabled(enabled: Boolean) {
        subtitlesEnabled = enabled
        applyMovieCaptionSelection(player?.currentTracks ?: Tracks.EMPTY)
    }

    fun englishCaptionOverride(tracks: Tracks = player?.currentTracks ?: Tracks.EMPTY): TrackSelectionOverride? {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (index in 0 until group.length) {
                val format = group.getTrackFormat(index)
                if (group.isTrackSupported(index) && (isEnglishCaption(format.language) ||
                        (format.language.isNullOrBlank() || format.language == "und") && isEnglishCaption(format.label))) {
                    return TrackSelectionOverride(group.mediaTrackGroup, index)
                }
            }
        }
        return null
    }

    private fun applyMovieCaptionSelection(tracks: Tracks) {
        val selector = trackSelector ?: return
        val english = englishCaptionOverride(tracks)
        val builder = selector.buildUponParameters().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled || english == null)
        if (english != null && subtitlesEnabled) builder.setOverrideForType(english)
        val parameters = builder.build()
        if (selector.parameters != parameters) selector.setParameters(parameters)
    }

    /** Subtitle (CC) size in sp, set from MainActivity (the persisted
     * choice from the CC menu). Default 20sp — the previous ExoPlayer
     * default scaled with the view height and was far too big on TV. */
    var subtitleSizeSp: Float = 20f

    /** Subtitle (CC) background: the black box behind the text, like
     * the demo mockup (default on). Off restores the PR #13 text-only
     * look (transparent background + drop shadow). */
    var subtitleBackground: Boolean = true

    /** Subtitle lift while the controls show (v2.0.25): the fraction
     * of the PlayerView height the subtitle's bottom edge sits above
     * the bottom. 20% clears the fullscreen bar; the mini player is
     * shorter with a two-row bar, so MainActivity computes it from
     * the real bar height over the real (16:9) screen height — a
     * fixed % floated the text mid-video when the screen was tall
     * and letterboxed. Set from updateMiniPlayerLayout, before
     * applySubtitleStyle. */
    var subtitleLiftFraction = 0.20f

    /** Whether the player controls are currently visible. While they
     * are, the bottom bar covers the lower part of the picture, so
     * subtitles lift above it (like Netflix); when the controls hide,
     * they drop back to 3% from the bottom edge. */
    private var subtitleControlsVisible = false

    fun setSubtitleControlsVisible(visible: Boolean) {
        if (subtitleControlsVisible == visible) return
        subtitleControlsVisible = visible
        applySubtitleStyle()
    }

    /** Subtitles like the demo mockup: white text on a
     * semi-transparent black box, close to the bottom of the picture.
     * With the box off, the old text-only look (transparent
     * background + drop shadow) keeps the text readable. Applied
     * whenever a new PlayerView is created, and whenever the size or
     * background changes. */
    fun applySubtitleStyle() {
        val original = playerView?.subtitleView ?: return
        val delayed = context.captionDelay > 0
        original.visibility = if (delayed) android.view.View.GONE else android.view.View.VISIBLE
        delayedCaptions?.visibility = if (delayed) android.view.View.VISIBLE else android.view.View.GONE
        val view = if (delayed) delayedCaptions ?: return else original
        val backgroundOn = subtitleBackground
        view.setStyle(
            CaptionStyleCompat(
                context.captionColor(),
                if (backgroundOn) 0x99000000.toInt() else Color.TRANSPARENT,
                Color.TRANSPARENT,
                if (backgroundOn) CaptionStyleCompat.EDGE_TYPE_NONE
                else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                Color.BLACK, context.captionFont(),
            ),
        )
        view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleSizeSp)
        // subtitleLiftFraction clears the bottom bar (20% fullscreen,
        // computed for the mini player); 3% is the resting position
        // with controls hidden.
        view.setBottomPaddingFraction(
            if (subtitleControlsVisible) subtitleLiftFraction else 0.03f,
        )
    }

    /** Change the subtitle size live (from the CC menu) and re-apply
     * the style — the playing subtitles resize at once. */
    fun setSubtitleSize(sizeSp: Float) {
        subtitleSizeSp = sizeSp
        applySubtitleStyle()
    }

    /** Change the subtitle background live (from the CC menu) and
     * re-apply the style — the black box appears/disappears at once.
     * Named apply* because a fun setSubtitleBackground would clash
     * with the var's generated setter (same JVM signature) — the
     * same reason setSubtitlesEnabled became applySubtitlesEnabled. */
    fun applySubtitleBackground(enabled: Boolean) {
        subtitleBackground = enabled
        applySubtitleStyle()
    }

    fun hasPlayer(): Boolean = player != null

    fun isPlaying(): Boolean = player?.isPlaying == true
    fun canKeepCurrentStream(): Boolean = isTimeShifting || player?.let {
        it.playerError == null && it.playbackState != Player.STATE_IDLE
    } == true

    fun play(
        url: String, headers: Map<String, String> = emptyMap(), live: Boolean = false,
        backup: String? = null, subtitle: MediaItem.SubtitleConfiguration? = null,
        liveQuality: String? = null, backupMessage: String? = null,
        failAfterBackupFailure: Boolean = false, fallbackAlready: Boolean = false,
        primaryDeadline: Long? = null, movieStartedAt: Long? = null,
        movieBackup: MovieBox.MovieStream? = null, startPositionMs: Long = 0L, autoplay: Boolean = true,
        movieAlternates: List<MovieBox.MovieStream> = emptyList(),
    ) {
        retryHandler.removeCallbacksAndMessages(null)
        stopTimeShift()
        if (headers != currentHeaders) {
            currentHeaders = headers
            stop()
        }
        startupDeadline = primaryDeadline
        pendingCaption = null
        firstFrameStartedAt = movieStartedAt
        videoPreparedAt = android.os.SystemClock.elapsedRealtime()
        bufferEvents = 0
        liveChannel = live
        wantedLiveQuality = liveQuality
        currentVideoHeight = 0
        movieBackups = (listOfNotNull(movieBackup) + movieAlternates).filter { it.url != url }.distinctBy { it.url }
        backupUrl = backup
        this.backupMessage = backupMessage
        this.failAfterBackupFailure = failAfterBackupFailure
        backupAttempted = fallbackAlready
        backupFailed = false
        backupGeneration++
        currentUrl = url
        retryCount = 0
        triedHlsFallback = false
        clearCaptionQueue()
        currentSubtitleConfig = subtitle
        rateLimitRetries = 0
        ensurePlayer(live)
        val active = player ?: return
        selectTrack(null)
        if (live) setLiveCaptions(liveCaptionsEnabled) else applySubtitlesEnabled(subtitlesEnabled)
        setPlaybackItem(active, mediaItemFor(url), startPositionMs)
        active.playWhenReady = autoplay
        active.prepare()
    }

    private fun setPlaybackItem(active: ExoPlayer, item: MediaItem, startMs: Long = position()) {
        if (liveChannel) {
            pendingMovieSeekMs = null
            active.setMediaItem(item)
        } else {
            val target = startMs.coerceAtLeast(0L)
            pendingMovieSeekMs = target
            active.setMediaItem(item, target)
        }
    }

    private fun armMovieBufferTimeout() {
        retryHandler.removeCallbacks(bufferTimeout)
        val active = player ?: return
        if (movieBackups.isNotEmpty() && active.playWhenReady && active.playbackState == Player.STATE_BUFFERING) {
            retryHandler.postDelayed(bufferTimeout, BUFFER_FAILOVER_MS)
        }
    }

    fun attachMovieCaption(config: MediaItem.SubtitleConfiguration): Boolean {
        val active = player ?: return false
        val item = active.currentMediaItem ?: return false
        if (liveChannel || active.playerError != null || active.playbackState == Player.STATE_ENDED) return false
        if (firstFrameStartedAt != null) {
            pendingCaption = config
            return true
        }
        currentSubtitleConfig = config
        setPlaybackItem(active, item.buildUpon().setSubtitleConfigurations(listOf(config)).build())
        active.prepare()
        return true
    }

    /** Manual retry: resets the retry counter and replays the current stream. */
    fun retry() {
        val url = currentUrl ?: return
        retryHandler.removeCallbacksAndMessages(null)
        retryCount = 0
        triedHlsFallback = false
        val active = player ?: return
        if (isTimeShifting) {
            if (bufferUri != null) {
                active.prepare()
                active.play()
            }
            return
        }
        val restartAt = if (active.playbackState == Player.STATE_ENDED) 0L else position()
        setPlaybackItem(active, mediaItemFor(url), restartAt)
        active.prepare()
        if (liveChannel) active.playWhenReady = true
    }

    /** Returns true when playback is set to play after the toggle
     * (playWhenReady — immediate, unlike isPlaying, which lags on
     * resume until the first frame renders). */
    fun togglePlayPause(): Boolean {
        val active = player ?: return false
        if (!liveChannel) {
            if (active.playWhenReady) active.pause() else active.play()
            return active.playWhenReady
        }
        if (timeShift != null && bufferUri == null) {
            wantsBufferedPlayback = !wantsBufferedPlayback
            return wantsBufferedPlayback
        }
        if (active.playWhenReady) {
            active.pause()
            retryHandler.removeCallbacks(bufferTimeout)
            if (timeShift == null) beginTimeShift(active)
        } else {
            if (timeShift != null && bufferUri != null && !bufferSwapped) swapToBuffer(active)
            active.play()
            if (nativeLiveError) {
                nativeLiveError = false
                reconnectLive()
            }
        }
        return active.playWhenReady
    }

    /** Swaps the player onto the saved live-TV buffer at the given
     * position (the pause point by default). Called when the user
     * resumes or seeks — NOT when the buffer becomes ready — so
     * pausing itself never reloads the video (the "jhatka" on pause).
     * The buffer keeps recording in the background until then. */
    private fun swapToBuffer(active: ExoPlayer, positionMs: Long = bufferPositionMs) {
        val uri = bufferUri ?: return
        selectTrack(null)
        val item = MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_M3U8)
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder()
                .setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
            .build()
        active.setMediaItem(item, positionMs)
        active.prepare()
        bufferSwapped = true
        retryCount = 0
    }

    private fun beginTimeShift(active: ExoPlayer) {
        val generation = ++timeShiftGeneration
        val manifest = active.currentManifest as? HlsManifest
        val url = currentUrl ?: return
        val session = if (manifest != null) LiveTimeShift.begin(
            context, url, manifest, active.currentPosition, currentHeaders, active.audioFormat?.language,
            onReady = { uri, position ->
                retryHandler.post {
                    if (player !== active || timeShift == null || bufferUri != null ||
                        generation != timeShiftGeneration
                    ) return@post
                    bufferUri = uri
                    bufferPositionMs = position
                    // Do NOT swap while the user is still paused: the
                    // swap re-prepares the player and the video jumps.
                    // The buffer keeps recording; the swap happens when
                    // the user resumes or seeks (swapToBuffer).
                    if (wantsBufferedPlayback) {
                        swapToBuffer(active)
                        active.playWhenReady = true
                    }
                    events.onLiveBufferChanged(if (wantsBufferedPlayback) "Playing saved live TV" else "Paused · saving live TV")
                }
            },
            onStatus = { message ->
                retryHandler.post {
                    if (player === active && timeShift != null && generation == timeShiftGeneration) {
                        events.onLiveBufferChanged(message)
                    }
                }
            },
        ) else null
        timeShift = session
        if (session != null) bufferedQualityLabel = active.videoFormat?.let(::videoQualityLabel)
        if (session == null) events.onLiveBufferChanged("This channel supports only its live window.")
    }

    fun goLive() {
        val active = player ?: return
        val url = currentUrl ?: return
        if (!liveChannel) return
        retryHandler.removeCallbacksAndMessages(null)
        val wasBuffered = isTimeShifting
        stopTimeShift()
        retryCount = 0
        if (wasBuffered || active.playerError != null || !active.isCurrentMediaItemLive) {
            active.setMediaItem(mediaItemFor(url, triedHlsFallback))
        } else {
            active.seekToDefaultPosition()
        }
        active.prepare()
        active.play()
        events.onLiveBufferChanged("")
    }

    private fun stopTimeShift() {
        timeShiftGeneration++
        timeShift?.close()
        timeShift = null
        bufferUri = null
        bufferPositionMs = 0L
        bufferSwapped = false
        wantsBufferedPlayback = false
        nativeLiveError = false
        bufferedQualityLabel = null
    }

    fun setVolume(volume: Float) {
        player?.volume = volume.coerceIn(0f, 1f)
    }


    fun seekTo(positionMs: Long) {
        val active = player ?: return
        // Seeking live TV needs the saved buffer — swap onto it first
        // (at the seek target) instead of seeking the live stream,
        // which cannot go back.
        if (timeShift != null && bufferUri != null && !bufferSwapped) {
            swapToBuffer(active, positionMs)
            return
        }
        if (liveChannel) {
            active.seekTo(positionMs)
            return
        }
        // Keep the latest user intent until the new position is ready, even if a source fails mid-seek.
        val target = positionMs.coerceAtLeast(0L)
        pendingMovieSeekMs = target
        active.seekTo(target)
        if (active.playbackState == Player.STATE_READY) pendingMovieSeekMs = null
        armMovieBufferTimeout()
    }

    val wantsPlayback get() = if (timeShift != null && bufferUri == null) wantsBufferedPlayback
        else player?.playWhenReady == true

    data class AudioChoice(val label: String, val selected: Boolean, val override: TrackSelectionOverride)

    fun audioTracks(): List<AudioChoice> = buildList {
        for (group in player?.currentTracks?.groups.orEmpty()) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (index in 0 until group.length) {
                if (!group.isTrackSupported(index)) continue
                val format = group.getTrackFormat(index)
                val language = format.language?.takeUnless { it == "und" }
                    ?.let { java.util.Locale.forLanguageTag(it).displayLanguage }
                val label = format.label ?: language ?: "Audio ${size + 1}"
                add(AudioChoice(label, group.isTrackSelected(index), TrackSelectionOverride(group.mediaTrackGroup, index)))
            }
        }
    }

    fun selectAudio(choice: AudioChoice) {
        val selector = trackSelector ?: return
        if (audioTracks().none { it.override == choice.override }) return
        selector.setParameters(selector.buildUponParameters().setOverrideForType(choice.override))
    }

    fun position(): Long = pendingMovieSeekMs ?: player?.currentPosition?.coerceAtLeast(0L) ?: 0L

    fun duration(): Long {
        val value = player?.duration ?: C.TIME_UNSET
        return if (value == C.TIME_UNSET) 0L else value
    }

    /** Null option means automatic (adaptive) quality. */
    fun selectTrack(option: VideoOption?) {
        val selector = trackSelector ?: return
        val params = selector.buildUponParameters()
            .setMaxVideoSize(Int.MAX_VALUE, if (option == null && context.dataSaver) 720 else Int.MAX_VALUE)
            .setMaxVideoBitrate(if (option == null) MAX_VIDEO_BITRATE else Int.MAX_VALUE)
        if (option == null) {
            params.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            val tracks = currentTracks ?: return
            val group = tracks.groups.getOrNull(option.groupIndex) ?: return
            params.setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, listOf(option.trackIndex)),
            )
        }
        selector.setParameters(params.build())
    }

    fun setLiveQuality(option: VideoOption?) {
        if (isTimeShifting) return
        wantedLiveQuality = option?.qualityKey
        selectTrack(option)
    }

    fun setLiveCaptions(enabled: Boolean) {
        liveCaptionsEnabled = enabled
        val selector = trackSelector ?: return
        selector.setParameters(selector.buildUponParameters().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
            .setSelectUndeterminedTextLanguage(enabled))
    }

    fun hasCaptionTracks(): Boolean = player?.currentTracks?.groups.orEmpty().any {
        it.type == C.TRACK_TYPE_TEXT && it.isSupported
    }

    /** Releases the player and removes its view. Safe to call repeatedly. */
    fun stop() {
        retryHandler.removeCallbacksAndMessages(null)
        stopTimeShift()
        pendingCaption = null
        firstFrameStartedAt = null
        liveChannel = false
        currentVideoHeight = 0
        pendingMovieSeekMs = null
        movieBackups = emptyList()
        backupUrl = null
        player?.removeListener(playerListener)
        player?.release()
        player = null
        trackSelector = null
        currentTracks = null
        playerView?.let { view ->
            view.player = null
            screen.removeView(view)
        }
        clearCaptionQueue()
        delayedCaptions = null
        playerView = null
        currentUrl = null
        currentSubtitleConfig = null
        rateLimitRetries = 0
    }

    private fun ensurePlayer(live: Boolean = false) {
        if (player != null) return
        val selector = DefaultTrackSelector(context)
        trackSelector = selector
        // The user has a steady 4 Mbps connection: never let adaptive
        // selection pick a rendition above it (a 1080p track stalls
        // instead of playing), and start the bandwidth estimate at
        // 4 Mbps so the first track choice is right instead of ramping
        // up from the 1 Mbps default. A manual quality pick (track
        // override) still wins over this cap.
        selector.setParameters(
            selector.buildUponParameters().setMaxVideoBitrate(MAX_VIDEO_BITRATE).build(),
        )
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(INITIAL_BITRATE_ESTIMATE).build()
        // Buffering (v2.0.34): the player used to start after ~2.5s of
        // buffer, so a slow free server stalled it at once. Now it
        // waits for 5s before starting (and 5s after a stall before
        // resuming) and keeps a 30-60s cushion while playing — short
        // network hiccups play through the buffer instead of freezing.
        // Cost: a channel takes ~5s to start, and live runs ~5s
        // behind real time (live data only arrives in real time).
        // Movies start faster than live channels (v2.0.4): a file plays
        // from a fast server, so 3s of buffer is enough to start, while
        // live keeps the 5s cushion from v2.0.34 (a slow free server
        // stalled at once with a shorter start buffer).
        val bufferForPlaybackMs =
            if (live) BUFFER_FOR_PLAYBACK_MS else MOVIE_BUFFER_FOR_PLAYBACK_MS
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (context.leanMemory) 15000 else MIN_BUFFER_MS, if (context.leanMemory) 30000 else MAX_BUFFER_MS,
                bufferForPlaybackMs, if (context.dataSaver) 6500 else BUFFER_AFTER_REBUFFER_MS,
            )
            .build()
        // Timeouts (v2.0.36): ExoPlayer's defaults are 8s/8s — a dead
        // server held the player for 8s before anything failed. A 5s
        // connect timeout fails fast on a dead host; the 8s read
        // timeout is kept explicit (a slow free server may legitimately
        // pause between chunk reads). Cross-protocol redirects are
        // allowed: many free IPTV links redirect http -> https (or
        // across hosts), and ExoPlayer refuses those by default.
        val httpFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(true)
            .apply {
                if (currentHeaders.isNotEmpty()) setDefaultRequestProperties(currentHeaders)
            }
        // DefaultDataSource routes http(s) through the header-carrying
        // HTTP factory and file:// through a FileDataSource, so
        // downloaded movies (MoviesDownloads.kt) play in this same
        // player — a bare HttpDataSource cannot open local files.
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(DefaultDataSource.Factory(context, httpFactory))
        val active = ExoPlayer.Builder(context).setTrackSelector(selector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(loadControl).build()
        player = active
        active.volume = initialVolume.coerceIn(0f, 1f)
        active.addListener(playerListener)
        playerView = PlayerView(context).apply {
            player = active
            useController = false
            // FIT keeps the channel's own aspect ratio: 16:9 channels fill
            // a 16:9 TV screen edge to edge; 4:3 SD channels get black bars
            // on the sides — that is the channel's own picture shape, and
            // filling the screen would mean stretching or cropping it.
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            // Never focusable: this is a pure video surface, and a
            // focusable full-screen surface swallows D-pad focus on TV
            // (nothing inside it is reachable) — the on-video overlay
            // controls are the navigation path, not the surface.
            isFocusable = false
        }
        delayedCaptions = androidx.media3.ui.SubtitleView(context).also {
            playerView?.addView(it, FrameLayout.LayoutParams(-1, -1))
        }
        screen.addView(playerView, 0, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        // Netflix-style subtitles (no black box, smaller text, close to
        // the bottom) — applied at every player creation, so a player
        // rebuild after stop() does not lose the style.
        applySubtitleStyle()
    }

    private fun mediaItemFor(url: String, forceHls: Boolean = false): MediaItem {
        val builder = MediaItem.Builder().setUri(url)
        val lower = url.lowercase()
        when {
            forceHls || ".m3u8" in lower -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            ".mpd" in lower -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        currentSubtitleConfig?.let { builder.setSubtitleConfigurations(listOf(it)) }
        return builder.build()
    }

    private fun videoQualityLabel(format: androidx.media3.common.Format): String {
        val resolution = if (format.height > 0) "${format.height}p" else null
        val rate = format.averageBitrate.takeIf { it > 0 } ?: format.bitrate
        val bitrate = if (rate > 0) String.format(java.util.Locale.US, "%.1f Mbps", rate / 1_000_000.0) else null
        return listOfNotNull(resolution, bitrate).joinToString(" · ")
    }

    private fun reportTracks(tracks: Tracks) {
        currentTracks = tracks
        val options = mutableListOf<VideoOption>()
        var selected = -1
        for (groupIndex in tracks.groups.indices) {
            val group = tracks.groups[groupIndex]
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                val format = group.getTrackFormat(trackIndex)
                val label = videoQualityLabel(format).ifBlank { "Video ${options.size + 1}" }
                if (group.isTrackSelected(trackIndex)) selected = options.size
                options += VideoOption(label, groupIndex, trackIndex, format.height, format.bitrate)
            }
        }
        if (liveChannel && !isTimeShifting) {
            val preferred = wantedLiveQuality
            if (preferred != null) {
                val height = preferred.substringBefore(':').toIntOrNull() ?: 0
                val bitrate = preferred.substringAfter(':').toIntOrNull() ?: 0
                val chosen = options.firstOrNull { it.qualityKey == preferred }
                    ?: options.filter { it.height in 1..height && it.bitrate in 1..bitrate }.maxByOrNull { it.bitrate }
                    ?: options.minByOrNull { it.bitrate.takeIf { rate -> rate > 0 } ?: Int.MAX_VALUE }
                if (chosen != null) selectTrack(chosen)
                selected = chosen?.let(options::indexOf) ?: -1
            } else if (currentVideoHeight > 0) {
                // In Auto mode, show the rendition currently decoded by
                // the player; adaptive tracks may expose several selected
                // representations in the same group.
                val actual = options.indexOfLast { it.height == currentVideoHeight }
                if (actual >= 0) selected = actual
            }
        }
        events.onTracksChanged(options, selected)
    }

    private fun reportSeekable() {
        val active = player ?: return
        val duration = active.duration
        val seekable = active.isCurrentMediaItemSeekable && duration != C.TIME_UNSET
        events.onSeekableChanged(seekable, if (duration == C.TIME_UNSET) 0L else duration)
    }

    private fun failLiveBackup() {
        if (backupFailed) return
        backupFailed = true
        backupGeneration++
        retryHandler.removeCallbacksAndMessages(null)
        player?.stop()
        events.onBuffering(false)
        events.onLiveBackupFailed()
    }

    internal fun useBackup(): Boolean {
        if (isTimeShifting) return false
        if (!liveChannel) {
            val stream = movieBackups.firstOrNull() ?: return false
            val active = player ?: return false
            val positionMs = position()
            val autoplay = active.playWhenReady
            // Consume an alternate once and preserve the remaining files for this title.
            play(stream.url, stream.headers, subtitle = currentSubtitleConfig ?: pendingCaption,
                movieStartedAt = firstFrameStartedAt, startPositionMs = positionMs, autoplay = autoplay,
                movieAlternates = movieBackups.drop(1))
            events.onMovieBackupSwitch(stream)
            return true
        }
        val url = backupUrl ?: return false
        val active = player ?: return false
        retryHandler.removeCallbacksAndMessages(null)
        backupUrl = null
        backupAttempted = true
        currentUrl = url
        triedHlsFallback = false
        // The fallback file gets its own full retry budget.
        retryCount = 0
        rateLimitRetries = 0
        startupDeadline = null
        bufferEvents = 0
        if (liveChannel && failAfterBackupFailure) events.onLiveBackupSwitch()
        else events.onError(backupMessage ?: "Switching to backup feed…")
        if (url.startsWith("tamasha://")) {
            val generation = ++backupGeneration
            val timeout = Runnable {
                if (generation == backupGeneration && player === active) failLiveBackup()
            }
            retryHandler.postDelayed(timeout, BUFFER_FAILOVER_MS)
            Thread {
                val stream = runCatching { Tamasha.resolve(url.removePrefix("tamasha://")) }
                retryHandler.post {
                    retryHandler.removeCallbacks(timeout)
                    if (player !== active || generation != backupGeneration) return@post
                    stream.onSuccess { resolved ->
                        currentUrl = resolved
                        retryCount = 0
                        rateLimitRetries = 0
                        selectTrack(null)
                        active.setMediaItem(mediaItemFor(resolved))
                        active.prepare()
                        active.playWhenReady = true
                    }.onFailure {
                        failLiveBackup()
                    }
                }
            }.start()
            return true
        }
        selectTrack(null)
        active.setMediaItem(mediaItemFor(url))
        active.prepare()
        return true
    }

    private fun reconnectLive() {
        val active = player ?: return
        if (retryCount >= MAX_RETRIES) {
            events.onError("Live feed interrupted. Select the channel to reconnect.")
            return
        }
        val delay = minOf(RETRY_BASE_MS shl retryCount, 16_000L)
        retryCount++
        events.onError("Reconnecting to live TV…")
        retryHandler.postDelayed({
            if (player !== active || !active.playWhenReady || isTimeShifting) return@postDelayed
            if (active.isCurrentMediaItemLive && active.playbackState != Player.STATE_ENDED) active.seekToDefaultPosition()
            else currentUrl?.let { active.setMediaItem(mediaItemFor(it, triedHlsFallback)) }
            active.prepare()
        }, delay)
    }

    private fun handleError(error: PlaybackException) {
        events.onBuffering(false)
        val active = player
        val url = currentUrl
        if (active == null || url == null) {
            events.onError(friendlyMessage(error))
            return
        }
        if (liveChannel && isTimeShifting) {
            if (bufferUri == null) return
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && retryCount < MAX_RETRIES) {
                retryCount++
                active.seekTo(0)
                active.prepare()
                events.onLiveBufferChanged("Pause point expired. Using earliest saved video.")
            } else if (retryCount < MAX_RETRIES && active.playWhenReady) {
                val generation = timeShiftGeneration
                val delay = minOf(RETRY_BASE_MS shl retryCount++, 16_000L)
                events.onLiveBufferChanged("Buffer interrupted. Retrying from your saved position…")
                retryHandler.postDelayed({
                    if (player === active && generation == timeShiftGeneration && active.playWhenReady) active.prepare()
                }, delay)
            } else {
                events.onLiveBufferChanged("Saved video could not play. Retry or select Go Live.")
            }
            return
        }
        if (liveChannel && !active.playWhenReady) {
            nativeLiveError = true
            return
        }
        // Many IPTV feeds are HLS playlists served from extensionless URLs, which
        // ExoPlayer first reads as progressive streams. On a parse failure, retry
        // once with an explicit HLS type before giving up.
        val parseFailure = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
        val decoderFailure = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
        if (!liveChannel && decoderFailure && useBackup()) return
        if (parseFailure && !triedHlsFallback && ".m3u8" !in url.lowercase()) {
            triedHlsFallback = true
            events.onError("Trying another stream format…")
            setPlaybackItem(active, mediaItemFor(url, forceHls = true))
            active.prepare()
            return
        }
        if (liveChannel && backupFailed) return
        if (liveChannel && backupAttempted && failAfterBackupFailure) {
            failLiveBackup()
            return
        }
        // A missing file or rejected byte range may still work on the alternate.
        if (isPermanentHttpError(error)) {
            if (useBackup()) return
            events.onError(friendlyMessage(error) + " Select the stream again to reconnect.")
            return
        }
        if (liveChannel) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && retryCount == 0) {
                reconnectLive()
            } else if (!useBackup()) {
                reconnectLive()
            }
            return
        }
        // Rate-limited by the file server (HTTP 429 — the H5 CDN
        // throttles hard, and the app's own quick retries only extend
        // the ban): wait it out (60s, then 2 min) and then try the
        // other quality's file before giving up.
        if (isRateLimited(error)) {
            if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                rateLimitRetries++
                val delay = if (rateLimitRetries == 1) RATE_LIMIT_RETRY_1_MS else RATE_LIMIT_RETRY_2_MS
                events.onError("Server busy — retrying in ${delay / 1000}s…")
                retryHandler.postDelayed({
                    if (player === active && currentUrl == url) {
                        active.prepare()
                    }
                }, delay)
                return
            }
            if (useBackup()) return
            events.onError(friendlyMessage(error) + " Select the stream again to reconnect.")
            return
        }
        if (retryCount < MAX_RETRIES) {
            retryCount++
            // Backoff 2s → 4s → 8s → 16s → 16s (capped): the user never has
            // to press Retry for a hiccup, but the app does not hammer a
            // dead server with ever-growing waits either.
            val delay = minOf(RETRY_BASE_MS shl (retryCount - 1), 16_000L)
            events.onError("Connection lost. Retrying in ${delay / 1000}s… " +
                "(attempt $retryCount of $MAX_RETRIES)")
            retryHandler.postDelayed({
                if (player === active && currentUrl == url) {
                    active.prepare()
                }
            }, delay)
            return
        }
        // Last resort for a dead first file: the other quality's URL.
        if (useBackup()) return
        events.onError(friendlyMessage(error) + " Select the stream again to reconnect.")
    }

    /** True for HTTP 4xx responses (except 408/429) — the stream is
     * permanently gone from this server, so retrying is pointless.
     * Walks the cause chain: ExoPlayer wraps the data-source error.
     * 5xx stays retryable (a server hiccup can heal), 408/429 are
     * transient by definition. */
    /** HTTP 429 (rate limit) anywhere in the error's cause chain. */
    private fun isRateLimited(error: PlaybackException): Boolean {
        var cause: Throwable? = error.cause
        while (cause != null) {
            val httpError = cause as? HttpDataSource.InvalidResponseCodeException
            if (httpError != null) return httpError.responseCode == 429
            cause = cause.cause
        }
        return false
    }

    private fun isPermanentHttpError(error: PlaybackException): Boolean {
        var cause: Throwable? = error.cause
        while (cause != null) {
            val httpError = cause as? HttpDataSource.InvalidResponseCodeException
            if (httpError != null) {
                val code = httpError.responseCode
                return code in 400..499 && code != 408 && code != 429
            }
            cause = cause.cause
        }
        return false
    }

    private fun friendlyMessage(error: PlaybackException): String {
        // The file server's rate limit (HTTP 429): the file itself is
        // fine — the server is refusing this network for now.
        if (isRateLimited(error)) return "Server busy (too many requests) — try again in a few minutes."
        return when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "No network connection to the stream."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "Stream server refused the request."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "Stream not found on the server."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "Stream format is not supported."
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ->
            "This device cannot decode the stream."
        PlaybackException.ERROR_CODE_TIMEOUT -> "Stream timed out."
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> "Live stream moved on."
        else -> "Stream unavailable (${error.errorCodeName})."
        }
    }

    companion object {
        // Auto-retry: 5 attempts (was 3) — a flaky mobile connection gets
        // more chances before the user ever sees the manual Retry button.
        private const val MAX_RETRIES = 5
        // Rate-limit retries (HTTP 429): the file server throttles hard,
        // so wait it out instead of hammering — 60s, then 2 min.
        private const val MAX_RATE_LIMIT_RETRIES = 2
        private const val RATE_LIMIT_RETRY_1_MS = 60_000L
        private const val RATE_LIMIT_RETRY_2_MS = 120_000L
        private const val RETRY_BASE_MS = 2000L
        // Streaming tuning for a steady 4 Mbps connection (v2.0.34).
        private const val MAX_VIDEO_BITRATE = 3_500_000
        private const val INITIAL_BITRATE_ESTIMATE = 4_000_000L
        private const val MIN_BUFFER_MS = 30_000
        private const val MAX_BUFFER_MS = 60_000
        private const val BUFFER_FOR_PLAYBACK_MS = 5_000
        private const val MOVIE_BUFFER_FOR_PLAYBACK_MS = 3_000
        private const val BUFFER_AFTER_REBUFFER_MS = 5_000
        // Fail-fast (v2.0.36): HTTP timeouts + backup failover delay.
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 8000
        private const val BUFFER_FAILOVER_MS = 15_000L
    }
}

/** Subtitle configuration for one English subtitle (CC): the MIME type
 * comes from the file extension, so an unknown format returns null
 * instead of a track ExoPlayer cannot render. */
internal fun subtitleConfigFor(subtitle: MovieBox.Subtitle): MediaItem.SubtitleConfiguration? {
    val lower = Uri.parse(subtitle.url).path.orEmpty().lowercase()
    val mime = when {
        lower.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
        lower.endsWith(".vtt") -> MimeTypes.TEXT_VTT
        lower.endsWith(".ass") || lower.endsWith(".ssa") -> MimeTypes.TEXT_SSA
        lower.endsWith(".ttml") -> MimeTypes.APPLICATION_TTML
        subtitle.subRipFallback -> MimeTypes.APPLICATION_SUBRIP
        else -> return null
    }
    return MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
        .setMimeType(mime)
        .setLanguage("en")
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
}
