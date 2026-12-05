package com.horus.audiocompanion.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.audio.MusicTrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalAudioTrack(
    val id: Long,
    val uriString: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mimeType: String,
    val folderName: String,
) {
    fun toMusicTrackItem(): MusicTrackItem = MusicTrackItem(
        uriString = uriString,
        title = title,
        artist = if (album.isNotBlank() && album != "Unknown Album") "$artist • $album" else artist,
        durationMs = durationMs,
    )
}

object LocalAudioLibraryFilter {
    fun filterTracks(tracks: List<LocalAudioTrack>, query: String): List<LocalAudioTrack> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return tracks
        return tracks.filter { t ->
            t.title.lowercase().contains(trimmed) ||
                t.artist.lowercase().contains(trimmed) ||
                t.album.lowercase().contains(trimmed) ||
                t.folderName.lowercase().contains(trimmed)
        }
    }

    fun requiredAudioPermission(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
}

class LocalAudioLibraryRepository(private val context: Context) {
    fun hasReadAudioPermission(): Boolean {
        val perm = LocalAudioLibraryFilter.requiredAudioPermission()
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun scanDeviceLibrary(): List<LocalAudioTrack> = withContext(Dispatchers.IO) {
        if (!hasReadAudioPermission()) return@withContext emptyList()

        val tracks = mutableListOf<LocalAudioTrack>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.MIME_TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        runCatching {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    -1
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val dur = cursor.getLong(durCol).coerceAtLeast(0L)
                    if (dur == 0L) continue
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown Track"
                    val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Unknown Artist"
                    val album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown Album"
                    val mime = cursor.getString(mimeCol) ?: "audio/*"
                    val relPath = if (relCol >= 0) (cursor.getString(relCol) ?: "Music/") else "Music/"
                    val folder = relPath.trimEnd('/').substringAfterLast('/', "Music")
                    val contentUri = ContentUris.withAppendedId(collection, id)
                    tracks.add(
                        LocalAudioTrack(
                            id = id,
                            uriString = contentUri.toString(),
                            title = title,
                            artist = artist,
                            album = album,
                            durationMs = dur,
                            mimeType = mime,
                            folderName = folder,
                        ),
                    )
                }
            }
        }
        tracks
    }
}
