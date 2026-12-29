package com.musica.companion

import com.musica.companion.data.ImportSource
import com.musica.companion.data.LocalAudio
import com.musica.companion.data.MatchResult
import com.musica.companion.data.MatchStatus
import com.musica.companion.data.TrackRef
import com.musica.companion.domain.Matcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatcherTest {

    private fun track(title: String, artist: String, album: String = "") = TrackRef(
        id = "t:${artist}:$title",
        title = title,
        artist = artist,
        album = album,
        source = ImportSource.SPOTIFY_API,
    )

    private fun local(title: String, artist: String, album: String = "") = LocalAudio(
        path = "/storage/emulated/0/Music/$artist - $title.mp3",
        title = title,
        artist = artist,
        album = album,
    )

    @Test
    fun normalizationStripsDiacriticsAndEditionNoise() {
        assertEquals("bjes of the beaten path", Matcher.normalize("Bjés of the Beaten Path (Remastered 2021) [Explicit]"))
        assertEquals("sigur ros hoppipolla", Matcher.normalize("Sigur Rós - Hoppípolla"))
    }

    @Test
    fun exactAndRemasteredScoresArePerfect() {
        val a = track("Midnight City", "M83", "Hurry Up, We're Dreaming")
        val b = local("Midnight City", "M83", "Hurry Up, We're Dreaming")
        assertEquals(1.0, Matcher.score(a, b), 0.001)

        val remaster = local("Midnight City (Remastered)", "M83", "Hurry Up, We're Dreaming (Deluxe)")
        assertTrue(Matcher.score(a, remaster) > 0.95)
    }

    @Test
    fun sameTitleDifferentArtistIsNotOwned() {
        val a = track("Hallelujah", "Leonard Cohen")
        val b = local("Hallelujah", "Jeff Buckley")
        assertTrue("score was ${Matcher.score(a, b)}", Matcher.score(a, b) <= 0.58)
    }

    @Test
    fun fullMatchClassifiesOwnedAndMissing() {
        val spotify = listOf(
            track("Nightcall", "Kavinsky", "OutRun"),
            track("A Real Hero", "College & Electric Youth", "A Real Hero"),
            track("Tick Tock", "Some Other Band", "Unknown Album"),
        )
        val files = listOf(
            local("Nightcall", "Kavinsky", "OutRun"),
            local("A Real Hero", "Electric Youth & College", ""),
            local("Tick Tock", "Unrelated Artist", ""),
        )
        val results = Matcher.match(spotify, files)
        assertEquals(MatchStatus.OWNED, results[0].status)
        assertEquals(MatchStatus.OWNED, results[1].status)
        assertEquals(MatchStatus.MISSING, results[2].status)
        assertEquals("/storage/emulated/0/Music/Kavinsky - Nightcall.mp3", results[0].matchedLocal?.path)
    }

    @Test
    fun titleOnlyImportStillMatchesLocalFile() {
        val imported = track("Midnight City", "Unknown artist")
        val file = local("Midnight City", "M83", "Hurry Up, We're Dreaming")
        val results = Matcher.match(listOf(imported), listOf(file))
        assertEquals(MatchStatus.OWNED, results[0].status)
        assertEquals(file.path, results[0].matchedLocal?.path)
    }

    @Test
    fun albumSummariesAggregateCoverage() {
        val spotify = listOf(
            track("Track 1", "Artist A", "Album X"),
            track("Track 2", "Artist A", "Album X"),
            track("Track 3", "Artist A", "Album X"),
            track("Track 1", "Artist B", "Album Y"),
            track("Track 9", "Artist C", "Album Z"),
        )
        val files = listOf(
            local("Track 1", "Artist A", "Album X"),
            local("Track 2", "Artist A", "Album X"),
            local("Track 1", "Artist B", "Album Y"),
        )
        val albums = Matcher.albumSummaries(Matcher.match(spotify, files))
        assertEquals(3, albums.size)
        assertEquals(MatchStatus.OWNED, albums[0].status)
        assertEquals(2, albums[0].ownedTracks)
        assertEquals(3, albums[0].totalTracks)
        assertEquals(MatchStatus.OWNED, albums[1].status)
        assertEquals(MatchStatus.MISSING, albums[2].status)
    }

    @Test
    fun editVersionIsNotTreatedAsIdenticalRecording() {
        val a = track("Song", "Artist")
        val edit = local("Song (Edit)", "Artist")
        assertTrue("edit score ${Matcher.score(a, edit)}", Matcher.score(a, edit) < Matcher.OWNED_THRESHOLD)
        assertEquals("mix edit version single album", Matcher.tokens("mix edit version single album").joinToString(" "))
    }

    @Test
    fun checklistIncludesOnlyMissingTracksAndAlbumNames() {
        val results = listOf(
            MatchResult(track("Nightcall", "Kavinsky", "OutRun"), MatchStatus.OWNED, 1.0),
            MatchResult(track("Hallelujah", "Leonard Cohen", "Various Positions"), MatchStatus.MAYBE, 0.58),
            MatchResult(track("Tick Tock", "Some Other Band", "Unknown Album"), MatchStatus.MISSING, 0.0),
        )
        val text = Matcher.checklistText(results)
        assertTrue("unexpected checklist:\n$text", text.contains("Some Other Band - Tick Tock"))
        assertTrue("owned track leaked into checklist", !text.contains("Nightcall"))
        assertTrue("unsure track leaked into checklist", !text.contains("Hallelujah"))
        assertTrue("Unknown Album should be omitted", !text.contains("Unknown Album"))
    }
}
