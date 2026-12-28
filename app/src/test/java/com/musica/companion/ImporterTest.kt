package com.musica.companion

import com.musica.companion.data.LibraryImporter
import org.junit.Assert.assertEquals
import org.junit.Test

class ImporterTest {

    @Test
    fun parsesArtistDashTitleAndCsv() {
        val text = """
            # comment
            Artist,Title,Album
            Daft Punk - One More Time
            Sigur Rós, Hoppípolla, Ágætis byrjun
            Kavinsky - Nightcall, OutRun
        """.trimIndent()
        val tracks = LibraryImporter.importFromText(text)
        assertEquals(3, tracks.size)
        assertEquals("Daft Punk", tracks[0].artist)
        assertEquals("One More Time", tracks[0].title)
        assertEquals("Sigur Rós", tracks[1].artist)
        assertEquals("Hoppípolla", tracks[1].title)
        assertEquals("Ágætis byrjun", tracks[1].album)
        // Comma inside a "Artist - Title" line must stay part of the title.
        assertEquals("Nightcall, OutRun", tracks[2].title)
    }

    @Test
    fun deduplicatesRepeatedTracks() {
        val text = "M83 - Midnight City\nM83 - Midnight City (Remastered)\nM83 - Midnight City"
        // Edition suffixes are normalized away, so remasters collapse into one entry.
        assertEquals(1, LibraryImporter.importFromText(text).size)
    }
}
