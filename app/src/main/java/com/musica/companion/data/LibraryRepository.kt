package com.musica.companion.data

import android.content.Context
import com.musica.companion.domain.Matcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Keeps the imported Spotify metadata snapshot and last local scan on device. */
class LibraryRepository(private val context: Context) {

    private val snapshotFile get() = File(context.filesDir, "spotify_snapshot.json")
    private val localFile get() = File(context.filesDir, "local_scan.json")

    fun loadSnapshot(): LibrarySnapshot? {
        if (!snapshotFile.exists()) return null
        return try {
            val root = JSONObject(snapshotFile.readText())
            val arr = root.optJSONArray("tracks") ?: return null
            val tracks = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                TrackRef(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    source = ImportSource.valueOf(
                        o.optString("source").takeIf { it in ImportSource.entries.map { s -> s.name } }
                            ?: ImportSource.MANUAL.name,
                    ),
                )
            }
            LibrarySnapshot(
                spotifyTracks = tracks,
                importedAt = root.optLong("importedAt"),
                sourceLabel = root.optString("sourceLabel"),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveSnapshot(snapshot: LibrarySnapshot) {
        val arr = JSONArray()
        snapshot.spotifyTracks.forEach { t ->
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("album", t.album)
                    put("source", t.source.name)
                },
            )
        }
        val root = JSONObject().apply {
            put("importedAt", snapshot.importedAt)
            put("sourceLabel", snapshot.sourceLabel)
            put("tracks", arr)
        }
        writeAtomic(snapshotFile, root.toString(2))
    }

    fun clearSnapshot() {
        snapshotFile.delete()
    }

    fun loadLocalCache(): List<LocalAudio> {
        if (!localFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(localFile.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                LocalAudio(
                    id = o.optLong("id"),
                    path = o.optString("path"),
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    durationMs = o.optLong("durationMs"),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveLocalCache(files: List<LocalAudio>) {
        val arr = JSONArray()
        files.forEach { f ->
            arr.put(
                JSONObject().apply {
                    put("id", f.id)
                    put("path", f.path)
                    put("title", f.title)
                    put("artist", f.artist)
                    put("album", f.album)
                    put("durationMs", f.durationMs)
                },
            )
        }
        writeAtomic(localFile, arr.toString())
    }

    /** Write to a sibling temp file then rename, so a killed process never truncates the cache. */
    private fun writeAtomic(file: File, content: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(content)
            if (!tmp.renameTo(file)) {
                // Some filesystems require removing the target before renaming over it.
                if (file.exists() && !file.delete()) {
                    throw IllegalStateException("Could not replace ${file.name}")
                }
                if (!tmp.renameTo(file)) {
                    throw IllegalStateException("Could not save ${file.name}")
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun audit(snapshot: LibrarySnapshot, local: List<LocalAudio>): AuditReport {
        val results = Matcher.match(snapshot.spotifyTracks, local)
        return AuditReport(
            results = results,
            albums = Matcher.albumSummaries(results),
            localCount = local.size,
            importedAt = snapshot.importedAt,
            sourceLabel = snapshot.sourceLabel,
        )
    }

    fun exportChecklist(results: List<MatchResult>): String = buildString {
        appendLine("# Musica Companion - missing tracks (Artist - Title)")
        appendLine("# Buy DRM-free copies on Bandcamp, Amazon MP3, Qobuz or iTunes Store")
        appendLine()
        results.filter { it.status != MatchStatus.OWNED }
            .sortedWith(compareBy({ it.track.artist }, { it.track.title }))
            .forEach { appendLine("${it.track.artist} - ${it.track.title}") }
    }
}

data class AuditReport(
    val results: List<MatchResult>,
    val albums: List<AlbumSummary>,
    val localCount: Int,
    val importedAt: Long,
    val sourceLabel: String,
) {
    val owned: Int get() = results.count { it.status == MatchStatus.OWNED }
    val maybe: Int get() = results.count { it.status == MatchStatus.MAYBE }
    val missing: Int get() = results.count { it.status == MatchStatus.MISSING }
    val coverage: Float get() = if (results.isEmpty()) 0f else owned.toFloat() / results.size
}
