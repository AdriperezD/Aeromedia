package app.radiotube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicFolderTest {
    private fun name(title: String, artist: String = "") = MusicFolder.fileName(Track("dQw4w9WgXcQ", title, artist))

    @Test
    fun putsTheArtistFirstUnlessTheTitleNamesIt() {
        assertEquals("Queen - Innuendo", name("Innuendo", "Queen"))
        assertEquals("QUEEN - Innuendo", name("QUEEN - Innuendo", "Queen"))
        assertEquals("Innuendo", name("Innuendo"))
    }

    @Test
    fun replacesWhatAFileNameCannotHold() {
        assertEquals("AC_DC - ¿Qué_ _en vivo_", name("¿Qué? \"en vivo\"", "AC/DC"))
        assertEquals("a_b", name("a\nb"))
    }

    @Test
    fun isNeverHiddenNorEmpty() {
        assertEquals("hidden", name("...hidden"))
        assertEquals("dQw4w9WgXcQ", name(" .. "))
    }

    @Test
    fun cutsLongNamesBetweenWholeCharacters() {
        val long = name("🎵".repeat(80), "x")
        assertTrue(long.toByteArray().size <= 200)
        assertFalse(long.last().isHighSurrogate())
        assertTrue(long.endsWith("🎵"))
    }
}
