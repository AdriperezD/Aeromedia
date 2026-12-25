package app.radiotube

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class LocalMusicTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun song(n: Int) = Track("local:$n", "Song $n", local = "content://media/external/audio/media/$n")

    @Before
    fun setUp() {
        Library.init(context)
        Library.tracks.value.forEach { Library.remove(it.id) }
    }

    @Test
    fun offersOnlySongsNotImportedNorCopiedOutByAeromedia() {
        val copied = Track("dQw4w9WgXcQ", "Copied", music = "content://media/external_primary/audio/media/2")
        val offered = LocalMusic.importable(listOf(song(1), song(2), song(3)), listOf(song(1), copied), setOf("local:1"))
        assertEquals(listOf(song(3)), offered)
    }

    @Test
    fun aSongAlreadyInTheLibraryCanStillJoinAnotherList() {
        assertEquals(listOf(song(1)), LocalMusic.importable(listOf(song(1)), listOf(song(1)), emptySet()))
    }

    @Test
    fun importedSongsMixWithYouTubeTracksInOrderAndWithoutRepeats() {
        Library.add("dQw4w9WgXcQ", "From YouTube")
        val list = Library.createPlaylist("Mix")!!
        Library.setMember(list, "dQw4w9WgXcQ", true)
        Library.addAll(listOf(song(1)))
        Library.addAll(listOf(song(1), song(2)), list)
        val expected = listOf("dQw4w9WgXcQ", "local:1", "local:2")
        assertEquals(expected, Library.queue(null)!!.map { it.id })
        assertEquals(expected, Library.queue(list)!!.map { it.id })
    }

    @Test
    fun anImportedSongUsesItsOwnCoverAndIsNeverDownloaded() {
        assertEquals("content://media/external/audio/media/1/albumart", song(1).thumb)
        assertTrue(Track("dQw4w9WgXcQ", "x").thumb.startsWith("https://i.ytimg.com/"))
        Library.addAll(listOf(song(1)))
        Downloads.start(listOf("local:1"))
        assertTrue(Downloads.progress.value.isEmpty())
        assertNull(Library.get("local:1")!!.file)
    }
}
