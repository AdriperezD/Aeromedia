package app.radiotube

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.Random

@RunWith(RobolectricTestRunner::class)
class ShuffleTest {
    private lateinit var exo: ExoPlayer
    private lateinit var player: ShufflingPlayer

    private val items = MutableList(12) { MediaItem.Builder().setMediaId("t$it").setUri("https://example.invalid/$it").build() }

    @Before
    fun setUp() {
        exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).setLooper(Looper.getMainLooper()).build()
        player = ShufflingPlayer(exo, Random(42))
    }

    @After
    fun tearDown() = exo.release()

    /** The order the player would actually play, following "next" from the current track until it runs out. */
    private fun playedOrder(p: Player = player): List<Int> {
        shadowOf(Looper.getMainLooper()).idle()
        val tl = p.currentTimeline
        val out = mutableListOf(p.currentMediaItemIndex)
        var i = p.currentMediaItemIndex
        while (true) {
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
            if (i == C.INDEX_UNSET) return out
            out += i
        }
    }

    @Test
    fun orderFromStartsWithFirstAndIsAPermutation() {
        val random = Random(1)
        for (count in 1..20) for (first in 0 until count) {
            val order = ShufflingPlayer.orderFrom(first, count, random)
            assertEquals(first, order[0])
            assertEquals((0 until count).toSet(), order.toSet())
        }
    }

    @Test
    fun orderFromIsUniformOverTheRest() {
        // 4 tracks starting at 0: the remaining 3 have 6 possible orders, each should come up about 1/6 of the time.
        val random = Random(7)
        val counts = HashMap<List<Int>, Int>()
        val n = 60_000
        repeat(n) { counts.merge(ShufflingPlayer.orderFrom(0, 4, random).toList(), 1, Int::plus) }
        assertEquals(6, counts.size)
        for ((order, c) in counts) assertTrue("$order came up $c times", c in 9_400..10_600)
    }

    @Test
    fun plainExoPlayerRepeatsTheSameOrder() {
        // The behaviour being fixed: toggling shuffle on a plain ExoPlayer replays the same sequence.
        exo.setMediaItems(items, 0, 0)
        exo.shuffleModeEnabled = true
        val first = playedOrder(exo)
        exo.shuffleModeEnabled = false
        exo.shuffleModeEnabled = true
        assertEquals(first, playedOrder(exo))
    }

    @Test
    fun switchingShuffleOnDrawsANewOrderFromTheCurrentTrack() {
        player.setMediaItems(items, 5, 0)
        val seen = HashSet<List<Int>>()
        repeat(10) {
            player.shuffleModeEnabled = false
            player.shuffleModeEnabled = true
            val order = playedOrder()
            assertEquals(5, order[0])
            assertEquals("every track plays once", items.indices.toSet(), order.toSet())
            assertEquals(items.size, order.size)
            seen += order
        }
        assertEquals("10 toggles, 10 different orders", 10, seen.size)
    }

    @Test
    fun loadingTheSameListAgainDrawsANewOrderFromTheTappedTrack() {
        player.shuffleModeEnabled = true
        player.setMediaItems(items, 3, 0)
        val a = playedOrder()
        player.setMediaItems(items, 8, 0)
        val b = playedOrder()
        assertEquals(3, a[0])
        assertEquals(8, b[0])
        assertEquals(items.size, a.size)
        assertEquals(items.size, b.size)
        assertNotEquals(a.drop(1).filter { it != 8 }, b.drop(1).filter { it != 3 })
    }

    @Test
    fun nextFollowsTheNewOrder() {
        player.shuffleModeEnabled = true
        player.setMediaItems(items, 2, 0)
        val expected = playedOrder()
        val actual = mutableListOf(player.currentMediaItemIndex)
        while (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            actual += player.currentMediaItemIndex
        }
        assertEquals(expected, actual)
    }

    @Test
    fun tracksAddedLaterStillJoinTheOrder() {
        player.shuffleModeEnabled = true
        player.setMediaItems(items.subList(0, 6).toMutableList(), 0, 0)
        exo.addMediaItems(items.subList(6, 12))
        val order = playedOrder()
        assertEquals(0, order[0])
        assertEquals(items.indices.toSet(), order.toSet())
    }

    @Test
    fun emptyQueueIsHarmless() {
        player.shuffleModeEnabled = true
        player.setMediaItems(mutableListOf(), 0, 0)
        assertEquals(0, player.mediaItemCount)
    }
}
