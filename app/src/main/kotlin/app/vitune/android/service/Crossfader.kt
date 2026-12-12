package app.vitune.android.service

import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import app.vitune.android.preferences.PlayerPreferences
import kotlin.math.abs
import kotlin.math.sin

/**
 * Crossfade (Settings → Player → Crossfade).
 *
 * A few seconds before the fade point (song length minus the crossfade length) a second player is
 * made, paused at that point of the current song. At the fade point it starts, muted. Only once
 * its sound is really coming out (and it is in step with the main player) does the main player
 * jump to the next song and fade it in, while the second player plays the old song's last
 * seconds and fades them out. Then the second player is thrown away.
 *
 * If anything goes wrong on the way, the second player is thrown away and the song just plays to
 * its end as normal: a failed crossfade never cuts or repeats anything.
 *
 * Only automatic song changes crossfade; pressing next/previous or seeking stays instant.
 * Outside the few seconds around a song change this only looks at the clock once a second, and
 * there is no second player.
 *
 * Everything here runs on the main thread. The queue, notification, history and Discord only ever
 * see the main player.
 */
@OptIn(UnstableApi::class)
class Crossfader(
    private val player: ExoPlayer,
    private val handler: Handler,
    private val createPlayer: (item: MediaItem, positionMs: Long) -> ExoPlayer
) : Player.Listener {
    private enum class Stage { Idle, Preparing, Starting, Fading }

    private var stage = Stage.Idle

    /** The second player, which plays the end of [mediaId] from [fadeAtMs]. */
    private var second: ExoPlayer? = null
    private var mediaId: String? = null
    private var fadeAtMs = 0L
    private var endMs = 0L
    private var fadeMediaMs = 0L

    private var startingSince = 0L
    private var soundStarted = false

    // Lining the second player up with the main one (see [starting]).
    private var skipLoggedFor: String? = null
    private var syncAttempts = 0
    private var syncLeadMs = 0L
    private var lastSecondPos = -1L
    private var advancingTicks = 0
    private var fadingSince = 0L

    /** The song fading in on the main player. */
    private var fadeInMediaId: String? = null

    /** True while the crossfade itself moves the main player on, so that isn't seen as a skip. */
    private var switching = false
    private var released = false

    /** While true, nothing else should set the main player's volume. */
    val isFadingIn get() = fadeInMediaId != null

    private val tick = Runnable { onTick() }

    init {
        player.addListener(this)
        schedule(0)
    }

    fun release() {
        released = true
        handler.removeCallbacks(tick)
        player.removeListener(this)
        cancel(null)
    }

    private fun schedule(delayMs: Long) {
        if (released) return
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, delayMs.coerceIn(MIN_TICK_MS, IDLE_TICK_MS))
    }

    private fun onTick() {
        if (released) return
        if (!PlayerPreferences.crossfadeEnabled) {
            cancel(null)
            schedule(IDLE_TICK_MS)
            return
        }
        val next = when (stage) {
            Stage.Idle -> idle()
            Stage.Preparing -> preparing()
            Stage.Starting -> starting()
            Stage.Fading -> fading()
        }
        schedule(next)
    }

    private fun fadeMs() = PlayerPreferences.crossfadeSeconds.coerceIn(MIN_SECONDS, MAX_SECONDS) * 1000L
    private fun speed() = player.playbackParameters.speed.coerceAtLeast(0.01f)

    /** Real time until the main player reaches song position [targetMs]. */
    private fun realMsUntil(targetMs: Long) = ((targetMs - player.currentPosition) / speed()).toLong()

    // ---- Stages (each returns how long to wait before looking again)

    @Suppress("ReturnCount")
    private fun idle(): Long {
        val item = player.currentMediaItem ?: return IDLE_TICK_MS
        val duration = player.duration
        val fadeMedia = (fadeMs() * speed()).toLong()
        val canFade = player.isPlaying &&
            player.repeatMode != Player.REPEAT_MODE_ONE &&
            player.hasNextMediaItem() &&
            duration != C.TIME_UNSET &&
            duration > fadeMedia * 2 + MIN_SONG_EXTRA_MS
        if (!canFade) {
            // Say once per song, near its end, why it won't crossfade.
            if (player.isPlaying && duration != C.TIME_UNSET && duration - player.currentPosition < PREPARE_LEAD_MS &&
                skipLoggedFor != item.mediaId
            ) {
                skipLoggedFor = item.mediaId
                val why = when {
                    player.repeatMode == Player.REPEAT_MODE_ONE -> "repeat one is on"
                    !player.hasNextMediaItem() -> "no next song in the queue"
                    else -> "song too short ($duration ms)"
                }
                Log.i(TAG, "Not crossfading ${item.mediaId}: $why")
            }
            return IDLE_TICK_MS
        }

        val fadeAt = duration - fadeMedia
        val untilFade = realMsUntil(fadeAt)
        if (untilFade > PREPARE_LEAD_MS) return untilFade - PREPARE_LEAD_MS
        if (untilFade < MIN_LEAD_MS) return IDLE_TICK_MS // too late for this song (e.g. seeked into the end)

        val created = runCatching { createPlayer(item, fadeAt) }
            .onFailure { Log.w(TAG, "Couldn't make the second player", it) }
            .getOrNull() ?: return IDLE_TICK_MS
        listenTo(created)
        second = created
        mediaId = item.mediaId
        fadeAtMs = fadeAt
        endMs = duration
        fadeMediaMs = fadeMedia
        soundStarted = false
        syncAttempts = 0
        syncLeadMs = 0L
        lastSecondPos = -1L
        advancingTicks = 0
        stage = Stage.Preparing
        Log.i(TAG, "Getting ready to fade out ${item.mediaId} at $fadeAt ms of $duration ms")
        return untilFade
    }

    private fun preparing(): Long {
        val s = second ?: return cancel("second player gone")
        if (player.currentMediaItem?.mediaId != mediaId) return cancel("song changed")
        if (!player.isPlaying) return cancel("not playing")

        val untilFade = realMsUntil(fadeAtMs)
        if (untilFade > 0) return untilFade
        if (s.playbackState != Player.STATE_READY) return cancel("second player not ready in time (state ${s.playbackState})")
        if (untilFade < -MAX_LATE_MS) return cancel("${-untilFade} ms late")

        // Start it muted; the main player keeps playing (and is heard) until the second player's
        // sound is really coming out. Its position is checked against the main player then.
        s.volume = 0f
        s.play()
        startingSince = SystemClock.elapsedRealtime()
        stage = Stage.Starting
        return MIN_TICK_MS
    }

    private fun starting(): Long {
        val s = second ?: return cancel("second player gone")
        if (player.currentMediaItem?.mediaId != mediaId) return cancel("song changed")
        if (!player.isPlaying) return cancel("not playing")
        if (realMsUntil(endMs) < MIN_FADE_LEFT_MS) return cancel("ran out of time lining up")
        if (SystemClock.elapsedRealtime() - startingSince > START_TIMEOUT_MS) {
            return cancel("second player's sound didn't start")
        }
        // Wait until the second player's position is really moving (its sound is coming out).
        val pos = s.currentPosition
        advancingTicks = if (s.isPlaying && lastSecondPos >= 0 && pos > lastSecondPos) advancingTicks + 1 else 0
        lastSecondPos = pos
        // (Some phones never report "audio started", so the moving position is what counts.)
        if (advancingTicks < ADVANCING_TICKS_NEEDED) return MIN_TICK_MS

        // Starting a player takes a moment, and the main player keeps going meanwhile, so the
        // second one usually ends up a little behind. Jump it ahead by what it lost (learned from
        // each try) instead of giving up, so switching neither repeats nor skips anything.
        val drift = player.currentPosition - pos
        if (abs(drift) > SYNC_TOLERANCE_MS) {
            if (syncAttempts >= MAX_SYNC_ATTEMPTS) {
                if (abs(drift) > MAX_DRIFT_MS) return cancel("second player $drift ms out of step")
            } else {
                syncAttempts++
                syncLeadMs = (syncLeadMs + drift).coerceIn(0L, MAX_SYNC_LEAD_MS)
                Log.i(TAG, "Lining up: second player $drift ms behind, jumping ahead (try $syncAttempts)")
                s.seekTo(player.currentPosition + syncLeadMs)
                lastSecondPos = -1L
                advancingTicks = 0
                return MIN_TICK_MS
            }
        }

        // Lining up may have used a little of the fade, so fade over what's actually left.
        fadeMediaMs = (endMs - pos).coerceAtLeast(MIN_FADE_LEFT_MS)
        Log.i(TAG, "Crossfading over $fadeMediaMs ms (drift $drift ms)")
        s.volume = player.volume
        stage = Stage.Fading
        fadingSince = SystemClock.elapsedRealtime()

        switching = true
        try {
            player.volume = 0f
            fadeInMediaId = "" // marks the fade as running before the song changes
            player.seekToNextMediaItem()
            fadeInMediaId = player.currentMediaItem?.mediaId
        } finally {
            switching = false
        }
        if (fadeInMediaId == null) endFadeIn()
        return FADE_TICK_MS
    }

    private fun fading(): Long {
        val s = second
        if (s != null) {
            val remaining = endMs - s.currentPosition
            val overdue = SystemClock.elapsedRealtime() - fadingSince > fadeMs() + FADE_GRACE_MS
            if (s.playbackState == Player.STATE_ENDED || remaining <= 0 || overdue) {
                Log.i(TAG, "Fade-out finished")
                dropSecond()
            } else {
                s.volume = curve(remaining.toFloat() / fadeMediaMs)
            }
        }

        fadeInMediaId?.let { id ->
            if (player.currentMediaItem?.mediaId != id) {
                endFadeIn()
                return@let
            }
            val progress = player.currentPosition.toFloat() / fadeMediaMs
            if (progress >= 1f) endFadeIn() else player.volume = curve(progress)
        }

        if (second == null && fadeInMediaId == null) {
            stage = Stage.Idle
            return IDLE_TICK_MS
        }
        return FADE_TICK_MS
    }

    // ---- Helpers

    private fun listenTo(s: ExoPlayer) {
        s.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "Second player failed", error)
                if (second === s) handler.post { if (second === s) cancel("second player failed") }
            }
        })
        s.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioPositionAdvancing(
                eventTime: AnalyticsListener.EventTime,
                playoutStartSystemTimeMs: Long
            ) {
                if (second === s) soundStarted = true
            }
        })
    }

    /** Equal-power curve: both songs together stay about as loud as one. */
    private fun curve(t: Float) = sin(t.coerceIn(0f, 1f) * Math.PI.toFloat() / 2f)

    private fun endFadeIn() {
        if (fadeInMediaId == null) return
        fadeInMediaId = null
        player.volume = 1f
    }

    private fun dropSecond() {
        second?.let { runCatching { it.release() } }
        second = null
        mediaId = null
    }

    /** Stops everything; the main player carries on at full volume. */
    private fun cancel(reason: String?): Long {
        if (reason != null && stage != Stage.Idle) Log.i(TAG, "Not crossfading: $reason")
        dropSecond()
        endFadeIn()
        stage = Stage.Idle
        return IDLE_TICK_MS
    }

    // ---- Main player events

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        // Look again soon after playback starts, so a short song isn't missed.
        if (isPlaying && stage == Stage.Idle) schedule(MIN_TICK_MS)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        // Pausing in the middle of a crossfade ends it, so nothing keeps playing in the background.
        if (!playWhenReady && stage != Stage.Idle) cancel("paused")
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (switching) return
        val ownSwitch = stage == Stage.Fading &&
            SystemClock.elapsedRealtime() - fadingSince < LATE_EVENT_MS &&
            newPosition.mediaItem?.mediaId == fadeInMediaId
        if (reason == Player.DISCONTINUITY_REASON_SEEK && stage != Stage.Idle && !ownSwitch) {
            cancel("seek")
            schedule(MIN_TICK_MS)
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (switching) return
        // The crossfade's own move to the next song, in case it arrives a moment late.
        if (stage == Stage.Fading && mediaItem?.mediaId == fadeInMediaId &&
            SystemClock.elapsedRealtime() - fadingSince < LATE_EVENT_MS
        ) return
        // The song changed some other way (it ended, or a skip): drop anything left over, so the
        // old song's end can never play over the new one.
        if (stage != Stage.Idle) cancel("song changed")
        schedule(MIN_TICK_MS)
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        // The fade point depends on the speed.
        if (stage == Stage.Preparing || stage == Stage.Starting) cancel("speed changed")
        second?.playbackParameters = playbackParameters
    }

    private companion object {
        const val TAG = "Crossfade"
        const val MIN_SECONDS = 1
        const val MAX_SECONDS = 12
        const val IDLE_TICK_MS = 1_000L
        const val MIN_TICK_MS = 15L
        const val FADE_TICK_MS = 50L
        const val PREPARE_LEAD_MS = 15_000L
        const val MIN_LEAD_MS = 1_000L
        const val START_TIMEOUT_MS = 3_000L
        const val ADVANCING_TICKS_NEEDED = 3
        const val SYNC_TOLERANCE_MS = 60L
        const val MAX_SYNC_ATTEMPTS = 3
        const val MAX_SYNC_LEAD_MS = 1_000L
        const val MIN_FADE_LEFT_MS = 700L
        const val LATE_EVENT_MS = 1_000L
        const val MAX_LATE_MS = 200L
        const val MAX_DRIFT_MS = 250L
        const val FADE_GRACE_MS = 2_000L
        const val MIN_SONG_EXTRA_MS = 5_000L
    }
}
