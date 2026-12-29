package com.musica.companion

import com.musica.companion.data.LibraryImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test
    fun semicolonsInsideDashTitleAreNotSplitAsCsv() {
        val tracks = LibraryImporter.importFromText("Sigur Rós - Hoppípolla; live arrangement")
        assertEquals(1, tracks.size)
        assertEquals("Sigur Rós", tracks[0].artist)
        assertEquals("Hoppípolla; live arrangement", tracks[0].title)
    }

    @Test
    fun quotedCsvWithCommasAndEscapedQuotesParses() {
        val text = """
            Artist,Title,Album
            "Last, First","Say ""Hi"", Now","Greatest Hits, Vol. 2"
        """.trimIndent()
        val tracks = LibraryImporter.importFromText(text)
        assertEquals(1, tracks.size)
        assertEquals("Last, First", tracks[0].artist)
        assertEquals("Say \"Hi\", Now", tracks[0].title)
        assertEquals("Greatest Hits, Vol. 2", tracks[0].album)
    }

    @Test
    fun jsonImportHandlesApiArraysAndPlainObjects() {
        val json = """
            {
              "items": [
                {"track": {"id": "abc", "name": "Nightcall", "artists": [{"name": "Kavinsky"}], "album": {"name": "OutRun"}}},
                {"artist": "M83", "title": "Midnight City", "album": "Hurry Up, We're Dreaming"}
              ]
            }
        """.trimIndent()
        val tracks = LibraryImporter.importFromJson(json)
        assertEquals(2, tracks.size)
        assertEquals("spotify:abc", tracks[0].id)
        assertEquals("Kavinsky", tracks[0].artist)
        assertEquals("OutRun", tracks[0].album)
        assertEquals("M83", tracks[1].artist)
    }

    @Test
    fun jsonImportReturnsEmptyOnMalformedInput() {
        assertTrue(LibraryImporter.importFromJson("{not valid json").isEmpty())
    }

    @Test
    fun zipImportReadsHistoryAndSkipsZeroPlayEntries() {
        val history = """
            [
              {"ts": "2024-01-01T10:00:00Z", "ms_played": 210000, "master_metadata_track_name": "Midnight City", "master_metadata_album_artist_name": "M83", "master_metadata_album_album_name": "Hurry Up", "spotify_track_uri": "spotify:track:m83id"},
              {"ts": "2024-01-02T10:00:00Z", "ms_played": 0, "master_metadata_track_name": "Never Played Song", "master_metadata_album_artist_name": "Someone", "master_metadata_album_album_name": "Nothing", "spotify_track_uri": "spotify:track:skipme"}
            ]
        """.trimIndent()
        val playlistJson = """{"name":"Mix","tracks":{"items":[{"track":{"id":"pl1","name":"Teardrop","artists":[{"name":"Massive Attack"}],"album":{"name":"Mezzanine"}}}]}}"""
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("Spotify Account Data/Streaming_History_Audio_0.json"))
            zip.write(history.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Spotify Account Data/Playlist1.json"))
            zip.write(playlistJson.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Spotify Account Data/Payments.json"))
            zip.write("""{"amount": 9.99}""".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val tracks = LibraryImporter.importFromZip(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals(2, tracks.size)
        assertTrue(tracks.any { it.title == "Midnight City" && it.artist == "M83" })
        assertTrue(tracks.any { it.title == "Teardrop" && it.artist == "Massive Attack" })
        assertTrue(tracks.none { it.title == "Never Played Song" })
    }
}
