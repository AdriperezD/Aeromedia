package app.radiotube

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player

/**
 * Pauses when headphones go away, so the music does not jump to the loudspeaker, but not when they were only
 * there for a moment.
 *
 * Wireless earbuds in their case or in a pocket often connect for two or three seconds and drop again. While
 * playing on the loudspeaker, that blip sends the sound to the earbuds and back, and Android then announces
 * that the audio is "becoming noisy". ExoPlayer pauses on that; here it is ignored unless the headphones that
 * left had been connected for at least [SETTLED_MS], that is, unless someone was really listening on them.
 */
class NoisyGuard(private val context: Context, private val player: Player) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** When each headphone output appeared (0 = it was already there when the service started). */
    private val connectedAt = HashMap<Int, Long>()
    /** The last headphones to leave: how long they had stayed, and when they left (in case they are gone already). */
    private var lastStay = Long.MAX_VALUE
    private var lastLeft = 0L

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            val now = SystemClock.elapsedRealtime()
            for (d in added) if (isHeadphones(d)) connectedAt.putIfAbsent(d.id, now)
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            val now = SystemClock.elapsedRealtime()
            for (d in removed) {
                if (!isHeadphones(d)) continue
                val since = connectedAt.remove(d.id) ?: 0L
                lastStay = if (since == 0L) Long.MAX_VALUE else now - since
                lastLeft = now
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY || !player.playWhenReady) return
            // Android announces this before it reports the headphones gone, so they may still be on the list.
            val now = SystemClock.elapsedRealtime()
            val stays = connectedAt.values.map { if (it == 0L) Long.MAX_VALUE else now - it } +
                if (now - lastLeft < RECENT_MS) listOf(lastStay) else emptyList()
            if (stays.isNotEmpty() && stays.all { it < SETTLED_MS }) {
                Log.i(TAG, "headphones left after ${stays.max()} ms; not pausing")
                return
            }
            Log.i(TAG, "headphones disconnected; pausing")
            player.pause()
        }
    }

    init {
        for (d in audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) if (isHeadphones(d)) connectedAt[d.id] = 0L
        audio.registerAudioDeviceCallback(devices, main)
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    fun release() {
        audio.unregisterAudioDeviceCallback(devices)
        context.unregisterReceiver(receiver)
    }

    private fun isHeadphones(d: AudioDeviceInfo) = d.isSink && d.type in HEADPHONES

    private companion object {
        const val TAG = "RadioTube"
        const val SETTLED_MS = 10_000L
        const val RECENT_MS = 5_000L
        val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}
