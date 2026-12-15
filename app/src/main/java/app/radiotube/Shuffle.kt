package app.radiotube

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import java.util.Random

/**
 * The player the media session drives. ExoPlayer draws one shuffle order when a queue is loaded and then keeps it
 * for as long as the service lives, so switching shuffle off and on replays the same sequence. Here a new order is
 * drawn every time shuffle is switched on and every time a queue is loaded, always starting from the current track
 * so that every other track follows it before the order runs out.
 */
@OptIn(UnstableApi::class)
class ShufflingPlayer(private val exo: ExoPlayer, private val random: Random = Random()) : ForwardingPlayer(exo) {

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        super.setShuffleModeEnabled(shuffleModeEnabled)
        if (shuffleModeEnabled) reshuffle()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        super.setMediaItems(mediaItems)
        reshuffle()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        super.setMediaItems(mediaItems, resetPosition)
        reshuffle()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
        reshuffle()
    }

    /** Draws a new order that starts at the current track. */
    fun reshuffle() {
        val count = exo.mediaItemCount
        if (count == 0) return
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(orderFrom(exo.currentMediaItemIndex, count, random), random.nextLong()))
    }

    companion object {
        /** A random order of the indices 0 until [count] that starts with [first]. */
        fun orderFrom(first: Int, count: Int, random: Random): IntArray {
            val order = IntArray(count) { it }
            if (first in 0 until count) {
                order[first] = 0
                order[0] = first
            }
            // Fisher–Yates over everything after the first slot.
            for (i in count - 1 downTo 2) {
                val j = 1 + random.nextInt(i)
                val t = order[i]; order[i] = order[j]; order[j] = t
            }
            return order
        }
    }
}
