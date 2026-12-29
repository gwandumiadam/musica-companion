package com.musica.companion.data

import com.musica.companion.domain.Matcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Parses Spotify data exports, JSON track lists, CSV and plain text checklists. */
object LibraryImporter {

    private const val MAX_ZIP_ENTRY_BYTES = 64L * 1024 * 1024

    /** `Artist - Title`, `Artist,Title,Album`, CSV with a header, or one title per line. */
    fun importFromText(text: String): List<TrackRef> {
        val tracks = LinkedHashMap<String, TrackRef>()
        val dash = Regex("""\s+[-–—]\s+""")
        text.lineSequence()
            .map { it.trim().trim('\uFEFF') }
            .filter { it.isNotBlank() && !it.startsWith('#') }
            .forEachIndexed { index, line ->
                val hasDash = dash.containsMatchIn(line)
                val sep: Char? = when {
                    line.contains('\t') -> '\t'
                    hasDash -> null // semicolons/commas inside "Artist - Title" belong to the title
                    line.contains(',') -> ','
                    line.contains(';') -> ';'
                    else -> null
                }
                val fields = if (sep != null) parseDelimited(line, sep) else listOf(line)
                if (index == 0 && fields.size >= 2 && fields.take(3).any {
                        it.equals("artist", true) || it.equals("title", true) || it.equals("track", true)
                    }
                ) {
                    return@forEachIndexed
                }

                val artist: String
                val title: String
                val album: String
                val dashMatch = if (hasDash) dash.find(line) else null
                when {
                    dashMatch != null -> {
                        artist = unquote(line.substring(0, dashMatch.range.first))
                        title = unquote(line.substring(dashMatch.range.last + 1))
                        album = ""
                    }
                    fields.size >= 2 -> {
                        artist = fields[0]
                        title = fields[1]
                        album = fields.getOrNull(2).orEmpty()
                    }
                    else -> {
                        artist = "Unknown artist"
                        title = unquote(line)
                        album = ""
                    }
                }
                if (title.isBlank()) return@forEachIndexed
                val ref = TrackRef(
                    id = "import:${key(artist, title)}",
                    title = title,
                    artist = artist.ifBlank { "Unknown artist" },
                    album = album,
                    source = ImportSource.MANUAL,
                )
                tracks.putIfAbsent(ref.id, ref)
            }
        return tracks.values.toList()
    }

    /** Parses a JSON array of tracks, a Spotify API paging object, or a saved-album/playlist object. */
    fun importFromJson(jsonText: String): List<TrackRef> {
        val found = LinkedHashMap<String, TrackRef>()
        val value = try {
            org.json.JSONTokener(jsonText).nextValue()
        } catch (_: Exception) {
            return emptyList()
        }
        walk(value, found)
        return found.values.toList()
    }

    /** Reads Spotify's "Download your data" ZIP and extracts every recognizable track reference. */
    fun importFromZip(input: InputStream): List<TrackRef> {
        val found = LinkedHashMap<String, TrackRef>()
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".json", ignoreCase = true) &&
                    (entry.size <= 0 || entry.size <= MAX_ZIP_ENTRY_BYTES)
                ) {
                    val buffer = ByteArray(8192)
                    val bytes = ByteArrayOutputStream()
                    var total = 0L
                    var read = zip.read(buffer)
                    while (read != -1 && total <= MAX_ZIP_ENTRY_BYTES) {
                        bytes.write(buffer, 0, read)
                        total += read
                        read = zip.read(buffer)
                    }
                    if (total <= MAX_ZIP_ENTRY_BYTES) {
                        val text = bytes.toString("UTF-8")
                        if (text.isNotBlank()) {
                            try {
                                walk(org.json.JSONTokener(text).nextValue(), found)
                            } catch (_: Exception) {
                                // Ignore unrelated JSON files in the export (payments, account info, …).
                            }
                        }
                    }
                }
                entry = zip.nextEntry
            }
        }
        return found.values.toList()
    }

    private fun walk(value: Any?, out: MutableMap<String, TrackRef>) {
        when (value) {
            is JSONArray -> {
                for (i in 0 until value.length()) walk(value.opt(i), out)
            }
            is JSONObject -> {
                // Spotify Streaming_History_Audio_*.json (skip rows with zero playback time).
                val unplayed = value.has("ms_played") && value.optLong("ms_played", 0L) <= 0L
                val histTitle = value.optString("master_metadata_track_name")
                    .takeIf { it.isNotBlank() && !unplayed }
                if (histTitle != null) {
                    val histArtist = value.optString("master_metadata_album_artist_name").ifBlank { "Unknown artist" }
                    val histAlbum = value.optString("master_metadata_album_album_name")
                    val uri = value.optString("spotify_track_uri")
                    val id = if (uri.startsWith("spotify:track:")) "spotify:${uri.removePrefix("spotify:track:")}"
                    else "import:${key(histArtist, histTitle)}"
                    out.putIfAbsent(id, TrackRef(id, histTitle, histArtist, histAlbum, ImportSource.DATA_EXPORT))
                }

                // Spotify Web API track object (name + artists)
                val apiTitle = value.optString("name").takeIf { it.isNotBlank() }
                val apiArtists = value.optJSONArray("artists")
                if (apiTitle != null && apiArtists != null) {
                    val artist = (0 until apiArtists.length())
                        .mapNotNull { apiArtists.optJSONObject(it)?.optString("name") }
                        .filter { it.isNotBlank() }.joinToString(", ")
                    val album = value.optJSONObject("album")?.optString("name").orEmpty()
                    val id = value.optString("id").takeIf { it.isNotBlank() }
                        ?.let { "spotify:$it" } ?: "import:${key(artist, apiTitle)}"
                    out.putIfAbsent(id, TrackRef(id, apiTitle, artist.ifBlank { "Unknown artist" }, album))
                }

                // Plain {artist, title, album} objects
                val plainTitle = value.optString("title").takeIf { it.isNotBlank() }
                    ?: value.optString("trackName").takeIf { it.isNotBlank() }
                if (plainTitle != null && !out.containsKey("import:${key(value.optString("artist"), plainTitle)}")) {
                    val artist = value.optString("artist").ifBlank { "Unknown artist" }
                    val album = value.optString("album")
                    val id = "import:${key(artist, plainTitle)}"
                    out.putIfAbsent(id, TrackRef(id, plainTitle, artist, album, ImportSource.DATA_EXPORT))
                }

                // Recurse into nested objects/arrays (paging objects, playlist items, …)
                value.keys().forEach { child -> walk(value.opt(child), out) }
            }
        }
    }

    private fun key(artist: String, title: String): String =
        "${Matcher.normalize(artist)}::${Matcher.normalize(title)}"

    private fun unquote(s: String): String = s.trim().removeSurrounding("\"").trim()

    /** Splits one delimited record respecting RFC 4180 double quotes and `""` escapes. */
    private fun parseDelimited(line: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == sep && !inQuotes -> {
                    out.add(sb.toString().trim())
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString().trim())
        return out
    }
}
