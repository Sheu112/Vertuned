package app.vitune.android.service

import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.vitune.android.preferences.PlayerPreferences
import kotlin.math.sin

/**
 * Crossfade (Settings → Player → Crossfade).
 *
 * Shortly before a song ends, a second, silent player gets ready at the point where the fade should
 * begin. When the main player reaches that point, the second player takes over the end of the song
 * and fades it out, while the main player moves on to the next song and fades it in. Everything
 * else (queue, notification, history, Discord) only ever sees the main player.
 *
 * Only automatic song changes crossfade; pressing next/previous or seeking stays instant.
 * Everything here runs on the main thread.
 */
@OptIn(UnstableApi::class)
class Crossfader(
    private val player: ExoPlayer,
    private val handler: Handler,
    private val createPlayer: (item: MediaItem, positionMs: Long) -> ExoPlayer
) : Player.Listener {
    /** Ready to take over the end of [preparedMediaId] at [preparedAtMs]. */
    private var prepared: ExoPlayer? = null
    private var preparedMediaId: String? = null
    private var preparedAtMs = 0L

    /** Told to play; the main player moves on only once this is really playing. */
    private var starting: ExoPlayer? = null
    private var startingSince = 0L
    private var startingFadeMs = 0L
    private var startingEndMs = 0L

    /** Playing the end of the previous song while it fades out. */
    private var outgoing: ExoPlayer? = null
    private var outgoingFadeMs = 0L
    private var outgoingEndMs = 0L

    /** The song that is fading in on the main player. */
    private var fadeInMediaId: String? = null
    private var fadeInMs = 0L

    /** True while the crossfade itself moves the main player on, so that isn't seen as a skip. */
    private var switching = false
    private var released = false

    /** While true, nothing else should set the main player's volume. */
    val isFadingIn get() = fadeInMediaId != null

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            update()
            handler.postDelayed(this, if (isBusy()) FAST_TICK_MS else IDLE_TICK_MS)
        }
    }

    init {
        player.addListener(this)
        handler.post(tick)
    }

    fun release() {
        released = true
        handler.removeCallbacks(tick)
        player.removeListener(this)
        dropPrepared()
        dropStarting()
        stopOutgoing()
        fadeInMediaId = null
    }

    private fun isBusy() = prepared != null || starting != null || outgoing != null || fadeInMediaId != null

    private fun update() {
        if (!PlayerPreferences.crossfadeEnabled) {
            cancelAll()
            return
        }
        updateFades()
        maybeStart()
    }

    private fun fadeMs() = PlayerPreferences.crossfadeSeconds.coerceIn(MIN_SECONDS, MAX_SECONDS) * 1000L

    @Suppress("ReturnCount")
    private fun maybeStart() {
        if (outgoing != null) return // one crossfade at a time
        if (starting != null) {
            maybeSwitch()
            return
        }

        val item = player.currentMediaItem ?: run {
            dropPrepared()
            return
        }
        val duration = player.duration
        val speed = player.playbackParameters.speed.coerceAtLeast(0.01f)
        val fadeMedia = (fadeMs() * speed).toLong()

        val canFade = player.isPlaying &&
            player.repeatMode != Player.REPEAT_MODE_ONE &&
            player.hasNextMediaItem() &&
            duration != C.TIME_UNSET &&
            duration > fadeMedia * 2 + MIN_SONG_EXTRA_MS
        if (!canFade) {
            if (!player.isPlaying && player.playWhenReady) return // just buffering: keep what's ready
            dropPrepared()
            return
        }

        val startAt = duration - fadeMedia
        val position = player.currentPosition

        if (prepared != null && preparedMediaId != item.mediaId) dropPrepared()

        val ready = prepared
        if (ready == null) {
            val leadMedia = (PREPARE_LEAD_MS * speed).toLong()
            if (position in (startAt - leadMedia) until (startAt - MIN_LEAD_MS)) {
                prepared = runCatching { createPlayer(item, startAt) }.getOrNull()?.also {
                    it.addListener(object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            Log.w(TAG, "Second player failed", error)
                            if (prepared === it) dropPrepared()
                            if (starting === it) dropStarting()
                            if (outgoing === it) stopOutgoing()
                        }
                    })
                }
                preparedMediaId = item.mediaId
                preparedAtMs = startAt
                Log.i(TAG, "Getting ready to fade out ${item.mediaId} at $startAt ms of $duration ms")
            }
            return
        }

        if (position < preparedAtMs) return
        // Too late to line up (it wasn't ready in time, or the song was seeked past the fade):
        // let the song change normally.
        if (ready.playbackState != Player.STATE_READY || position > preparedAtMs + MAX_LATE_MS) {
            Log.i(TAG, "Not crossfading: second player state ${ready.playbackState}, ${position - preparedAtMs} ms late")
            dropPrepared()
            return
        }

        prepared = null
        preparedMediaId = null
        ready.volume = player.volume
        ready.play()
        starting = ready
        startingSince = System.currentTimeMillis()
        startingFadeMs = fadeMedia
        startingEndMs = duration
        maybeSwitch()
    }

    /**
     * Moves the main player on to the next song once the second player is really playing the end
     * of this one. If it doesn't start in time, the song just plays to the end as usual, so a
     * failed crossfade never cuts anything off.
     */
    private fun maybeSwitch() {
        val out = starting ?: return
        val started = out.isPlaying && out.currentPosition > preparedAtMs
        if (!started) {
            if (System.currentTimeMillis() - startingSince > START_TIMEOUT_MS || !player.isPlaying) {
                Log.i(TAG, "Not crossfading: the second player didn't start playing")
                dropStarting()
            }
            return
        }

        Log.i(TAG, "Crossfading over $startingFadeMs ms (second player at ${out.currentPosition} ms)")
        starting = null
        outgoing = out
        outgoingFadeMs = startingFadeMs
        outgoingEndMs = startingEndMs
        val fadeMedia = startingFadeMs

        switching = true
        try {
            player.volume = 0f
            fadeInMediaId = "" // marks the fade as running before the song changes
            fadeInMs = fadeMedia
            player.seekToNextMediaItem()
            fadeInMediaId = player.currentMediaItem?.mediaId
        } finally {
            switching = false
        }
        if (fadeInMediaId == null) endFadeIn()
    }

    private fun updateFades() {
        outgoing?.let { out ->
            val end = out.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: outgoingEndMs
            val remaining = end - out.currentPosition
            if (out.playbackState == Player.STATE_ENDED || remaining <= 0) {
                Log.i(TAG, "Fade-out finished")
                stopOutgoing()
            } else {
                out.volume = curve(remaining.toFloat() / outgoingFadeMs)
            }
        }

        fadeInMediaId?.let { id ->
            if (player.currentMediaItem?.mediaId != id) {
                endFadeIn()
                return@let
            }
            val progress = player.currentPosition.toFloat() / fadeInMs
            if (progress >= 1f) endFadeIn() else player.volume = curve(progress)
        }
    }

    /** Equal-power curve: both songs together stay about as loud as one. */
    private fun curve(t: Float) = sin(t.coerceIn(0f, 1f) * Math.PI.toFloat() / 2f)

    private fun endFadeIn() {
        if (fadeInMediaId == null) return
        fadeInMediaId = null
        player.volume = 1f
    }

    private fun dropPrepared() {
        prepared?.let { runCatching { it.release() } }
        prepared = null
        preparedMediaId = null
    }

    private fun dropStarting() {
        starting?.let { runCatching { it.release() } }
        starting = null
    }

    private fun stopOutgoing() {
        outgoing?.let { runCatching { it.release() } }
        outgoing = null
    }

    private fun cancelAll() {
        dropPrepared()
        dropStarting()
        stopOutgoing()
        endFadeIn()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        // Pausing in the middle of a crossfade ends it, so nothing keeps playing in the background.
        if (!playWhenReady) {
            if (outgoing != null) Log.i(TAG, "Fade stopped: paused")
            cancelAll()
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (switching) return
        // A seek by the person ends the fade. (Seek adjustments made by the player itself after
        // the crossfade moved on are not a reason to stop it.)
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            if (outgoing != null) Log.i(TAG, "Fade stopped: seek")
            cancelAll()
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (!switching) {
            dropPrepared()
            dropStarting()
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
        // The fade point depends on the speed.
        dropPrepared()
        outgoing?.playbackParameters = playbackParameters
    }

    private companion object {
        const val TAG = "Crossfade"
        const val MIN_SECONDS = 1
        const val MAX_SECONDS = 12
        const val IDLE_TICK_MS = 250L
        const val FAST_TICK_MS = 20L
        const val PREPARE_LEAD_MS = 6_000L
        const val MIN_LEAD_MS = 300L
        const val MAX_LATE_MS = 400L
        const val MIN_SONG_EXTRA_MS = 5_000L
        const val START_TIMEOUT_MS = 1_500L
    }
}
