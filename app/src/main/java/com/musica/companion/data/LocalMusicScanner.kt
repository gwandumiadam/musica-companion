package com.musica.companion.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore

/** Reads the device's indexed audio files through MediaStore (no playback, no copying). */
object LocalMusicScanner {

    private val audioExtensions = setOf(
        "mp3", "flac", "m4a", "mp4", "aac", "ogg", "opus", "wav", "wma", "aiff", "aif", "alac",
    )
    private val nonMusicDirs = setOf("ringtones", "notifications", "alarms", "podcasts")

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
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_PODCAST,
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
            val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val musicCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
            val ringtoneCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
            val alarmCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
            val notificationCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)
            val podcastCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)

            fun flag(col: Int) = if (col >= 0) cursor.getInt(col) != 0 else false

            while (cursor.moveToNext()) {
                // Skip non-music classifications instead of relying on file extension / length alone.
                if (flag(ringtoneCol) || flag(alarmCol) || flag(notificationCol) || flag(podcastCol)) continue

                val isMusicFlag = flag(musicCol)
                val duration = if (durationCol >= 0) cursor.getLong(durationCol) else 0L
                val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                val path = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else ""
                val extSource = if (displayName.contains('.')) displayName else path
                val ext = extSource.substringAfterLast('.', "").lowercase()

                val audioLike = ext in audioExtensions || mime.startsWith("audio/")
                if (!audioLike) continue
                if (!isMusicFlag && duration in 1 until 60_000L) continue // untagged short clips

                val lowerPath = path.lowercase().replace('\\', '/')
                if (nonMusicDirs.any { "/$it/" in lowerPath }) continue

                val id = if (idCol >= 0) cursor.getLong(idCol) else 0L
                val tagTitle = if (titleCol >= 0) cursor.getString(titleCol).orEmpty() else ""
                val tagArtist = if (artistCol >= 0) cursor.getString(artistCol).orEmpty() else ""
                val tagAlbum = if (albumCol >= 0) cursor.getString(albumCol).orEmpty() else ""

                // Prefer DISPLAY_NAME for filename fallback; DATA can be blank under scoped storage.
                val fallback = displayName.ifBlank { path.substringAfterLast('/') }
                    .substringBeforeLast('.').replace('_', ' ').trim()
                if (fallback.isBlank() && tagTitle.isBlank()) continue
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
                        id = id,
                        path = path.ifBlank {
                            if (id > 0L) ContentUris.withAppendedId(
                                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                id,
                            ).toString() else displayName
                        },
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
