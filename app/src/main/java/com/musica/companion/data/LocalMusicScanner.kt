package com.musica.companion.data

import android.content.Context
import android.provider.MediaStore

/** Reads the device's indexed audio files through MediaStore (no playback, no copying). */
object LocalMusicScanner {

    private val audioExtensions = setOf(
        "mp3", "flac", "m4a", "mp4", "aac", "ogg", "opus", "wav", "wma", "aiff", "alac",
    )

    fun hasPermission(context: Context): Boolean {
        val permission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun scan(context: Context): List<LocalAudio> {
        if (!hasPermission(context)) return emptyList()

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )
        val result = ArrayList<LocalAudio>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
            val durationCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val path = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else ""
                val ext = path.substringAfterLast('.', "").lowercase()
                if (ext !in audioExtensions) continue
                val duration = if (durationCol >= 0) cursor.getLong(durationCol) else 0L
                if (duration in 1..30_000) continue // skip ringtones / short clips

                val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                val tagTitle = if (titleCol >= 0) cursor.getString(titleCol).orEmpty() else ""
                val tagArtist = if (artistCol >= 0) cursor.getString(artistCol).orEmpty() else ""
                val tagAlbum = if (albumCol >= 0) cursor.getString(albumCol).orEmpty() else ""

                val fallback = displayName.substringBeforeLast('.').replace('_', ' ').trim()
                val dash = Regex("""\s+[-–—]\s+""").find(fallback)
                val derivedArtist = if (tagArtist.isBlank() || tagArtist == MediaStore.UNKNOWN_STRING) {
                    if (dash != null) fallback.substring(0, dash.range.first).trim() else "Unknown artist"
                } else tagArtist
                val derivedTitle = if (tagTitle.isBlank() || tagTitle == MediaStore.UNKNOWN_STRING) {
                    if (dash != null) fallback.substring(dash.range.last + 1).trim() else fallback
                } else tagTitle
                if (derivedTitle.isBlank()) continue

                result.add(
                    LocalAudio(
                        id = if (idCol >= 0) cursor.getLong(idCol) else 0L,
                        path = path,
                        title = derivedTitle,
                        artist = derivedArtist,
                        album = if (tagAlbum == MediaStore.UNKNOWN_STRING) "" else tagAlbum,
                        durationMs = duration,
                    ),
                )
            }
        }
        return result
    }
}
