package tv.plexflix.app.player

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.util.Log
import androidx.media3.common.Player

/**
 * Lets "Alexa, pause", Google Assistant and the TV's own remote control playback, through
 * Android's media session. Android's own session class rather than Media3's: on Android 9
 * (and Fire OS 7, built on it) Media3's crashed the app when the system passed on a media
 * button without naming who sent it.
 *
 * Follows whichever player is current ([player]); the activity sets it as players come and go.
 */
class VoiceControls(context: Context) {

    private val session = MediaSession(context, "SamFlix")

    // Only what the system shows or acts on: playing or not, buffering, and jumps in position.
    // Each update is a call into Android's system process, so not for every player event.
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                )
            ) update()
        }
    }
    private var lastState = -1
    private var lastPosition = -1L

    var player: Player? = null
        set(value) {
            if (field === value) return
            field?.removeListener(listener)
            field = value
            value?.addListener(listener)
            update()
        }

    init {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { player?.play() }
            override fun onPause() { player?.pause() }
            // "Stop" from a voice assistant pauses; leaving the player is the remote's job.
            override fun onStop() { player?.pause() }
            override fun onSeekTo(pos: Long) { player?.seekTo(pos) }
            override fun onFastForward() { player?.seekForward() }
            override fun onRewind() { player?.seekBack() }
        })
        @Suppress("DEPRECATION") // still needed before Android 8
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        try {
            session.isActive = true
        } catch (e: Exception) {
            Log.w("SamFlix", "Media session not available: $e")
        }
    }

    /** What's playing, for the system's "now playing" and voice answers. */
    fun describe(title: String, subtitle: String, durationMs: Long) {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.coerceAtLeast(0))
                .build()
        )
    }

    private fun update() {
        val p = player
        val state = when {
            p == null -> PlaybackState.STATE_NONE
            p.playbackState == Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            p.playbackState == Player.STATE_ENDED -> PlaybackState.STATE_STOPPED
            p.playWhenReady -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        val position = p?.currentPosition ?: 0L
        // Nothing the system would show differently: skip the call.
        if (state == lastState && kotlin.math.abs(position - lastPosition) < 1500) return
        lastState = state
        lastPosition = position
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_STOP
                )
                .setState(state, position, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
                .build()
        )
    }

    fun release() {
        player = null
        runCatching { session.isActive = false }
        session.release()
    }
}
