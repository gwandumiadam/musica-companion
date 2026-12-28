package com.musica.companion.data

/** A track from the user's Spotify library (metadata only, never audio). */
data class TrackRef(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val source: ImportSource = ImportSource.SPOTIFY_API,
)

enum class ImportSource { SPOTIFY_API, DATA_EXPORT, MANUAL }

/** An audio file found on the device's local storage via MediaStore. */
data class LocalAudio(
    val id: Long = 0L,
    val path: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
)

enum class MatchStatus { OWNED, MAYBE, MISSING }

data class MatchResult(
    val track: TrackRef,
    val status: MatchStatus,
    val confidence: Double,
    val matchedLocal: LocalAudio? = null,
)

data class AlbumSummary(
    val artist: String,
    val album: String,
    val totalTracks: Int,
    val ownedTracks: Int,
    val status: MatchStatus,
) {
    val coverage: Float get() = if (totalTracks == 0) 0f else ownedTracks.toFloat() / totalTracks
}

data class LibrarySnapshot(
    val spotifyTracks: List<TrackRef> = emptyList(),
    val importedAt: Long = 0L,
    val sourceLabel: String = "",
)
