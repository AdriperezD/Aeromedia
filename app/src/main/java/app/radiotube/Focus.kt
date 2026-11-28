package app.radiotube

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player

/**
 * Audio focus, handled by hand so that notifications never stop the music.
 *
 * ExoPlayer's own handling pauses whenever another app asks for focus, and stays paused for good if that app
 * asks for it permanently, which some apps do just to play a notification sound. Here instead:
 * - A temporary request (notifications, the assistant, a voice message) only lowers the volume until it ends.
 * - A call pauses, and the music comes back when the call is over.
 * - A permanent request (another music or video app, as a rule) pauses. If within [WATCH_MS] nothing else is
 *   playing music any more, the request was only a short sound and the music comes back by itself.
 */
class FocusKeeper(context: Context, private val player: Player) : Player.Listener {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        )
        // We lower the volume ourselves, so the system must not do it (nor pause us) on our behalf.
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::onFocusChange, main)
        .build()

    private var held = false
    /** The music was paused by a call or another app, not by the user, and should come back afterwards. */
    private var resumeLater = false
    private var watchUntil = 0L
    /** Set while this class itself plays or pauses, so that it is not taken for the user doing it. */
    private var changing = false

    init {
        player.addListener(this)
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        player.removeListener(this)
        abandon()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (changing) return
        // The user (or the headphones, or a disconnection) decided: forget any pending comeback.
        resumeLater = false
        main.removeCallbacks(watch)
        update()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (!resumeLater) update()
    }

    /** Focus is held only while there is something to play: not for a play pressed on an empty or finished queue. */
    private fun update() {
        val state = player.playbackState
        if (player.playWhenReady && (state == Player.STATE_BUFFERING || state == Player.STATE_READY)) acquire() else abandon()
    }

    private fun onFocusChange(change: Int) {
        Log.i(TAG, "audio focus change $change")
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                held = true
                main.removeCallbacks(checkCall)
                player.volume = 1f
                if (resumeLater) {
                    resumeLater = false
                    setPlaying(true)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                player.volume = DUCKED
                // A ringing phone asks for temporary focus too; the call mode can be set a moment later.
                checkCall.run()
                main.postDelayed(checkCall, 500)
                main.postDelayed(checkCall, 1500)
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                held = false
                player.volume = 1f
                if (player.playWhenReady) {
                    setPlaying(false)
                    resumeLater = true
                    watchUntil = SystemClock.elapsedRealtime() + WATCH_MS
                    main.removeCallbacks(watch)
                    main.postDelayed(watch, 1000)
                }
            }
        }
    }

    private val checkCall = Runnable {
        if (inCall() && player.playWhenReady) {
            Log.i(TAG, "paused for a call")
            setPlaying(false)
            resumeLater = true
        }
    }

    /** After a permanent loss: comes back as soon as no other app is playing music, for a while. */
    private val watch = object : Runnable {
        override fun run() {
            if (!resumeLater) return
            if (!audio.isMusicActive && !inCall()) {
                acquire()
                if (held) {
                    Log.i(TAG, "focus taken by a short sound; resuming")
                    resumeLater = false
                    player.volume = 1f
                    setPlaying(true)
                    return
                }
            }
            if (SystemClock.elapsedRealtime() < watchUntil) main.postDelayed(this, 500) else resumeLater = false
        }
    }

    private fun acquire() {
        if (held) return
        val result = audio.requestAudioFocus(request)
        held = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!held && player.playWhenReady) {
            // Refused while a call is on: wait for it to end.
            setPlaying(false)
            resumeLater = true
        }
    }

    private fun abandon() {
        if (!held) return
        audio.abandonAudioFocusRequest(request)
        held = false
        player.volume = 1f
    }

    private fun setPlaying(play: Boolean) {
        changing = true
        try {
            player.playWhenReady = play
        } finally {
            changing = false
        }
    }

    private fun inCall() = audio.mode != AudioManager.MODE_NORMAL

    private companion object {
        const val TAG = "RadioTube"
        const val DUCKED = 0.3f
        const val WATCH_MS = 15_000L
    }
}
