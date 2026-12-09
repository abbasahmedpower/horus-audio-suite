package com.horus.audiocompanion.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.audio.MusicTrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable

enum class VideoPermissionState {
    DENIED,
    PARTIAL_ACCESS,
    FULL_ACCESS,
}

/**
 * Repository contract separating Android MediaStore / permission checks from UseCase/ViewModel logic.
 */
interface MediaLibraryDataSource {
    fun hasReadAudioPermission(): Boolean
    fun getVideoPermissionState(): VideoPermissionState
    fun hasAnyVideoPermission(): Boolean = getVideoPermissionState() != VideoPermissionState.DENIED
    suspend fun scanDeviceLibrary(): List<LocalAudioTrack>
    suspend fun scanDeviceVideos(): List<LocalVideoItem>
    fun observeMediaChanges(onAudioChanged: () -> Unit, onVideoChanged: () -> Unit): Closeable
}

enum class AudioLibraryCategory {
    ALL_AUDIO,
    MUSIC,
    PODCASTS,
    AUDIOBOOKS,
    RECORDINGS,
}

enum class MusicLibraryTab(val label: String) {
    TRACKS("Tracks"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    FOLDERS("Folders"),
    PLAYLISTS("Playlists"),
}

enum class VideoLibraryTab(val label: String) {
    VIDEOS("Videos"),
    FOLDERS("Folders"),
}

enum class LibrarySortOrder {
    TITLE_ASC,
    TITLE_DESC,
    DURATION_DESC,
    DURATION_ASC,
    FOLDER_ASC,
}

data class UnifiedLibrarySearchResult(
    val tracks: List<LocalAudioTrack>,
    val videos: List<LocalVideoItem>,
) {
    val totalCount: Int get() = tracks.size + videos.size
}

data class LocalAudioTrack(
    val id: Long,
    val uriString: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mimeType: String,
    val folderName: String,
    val category: AudioLibraryCategory = AudioLibraryCategory.MUSIC,
) {
    fun toMusicTrackItem(): MusicTrackItem = MusicTrackItem(
        uriString = uriString,
        title = title,
        artist = if (album.isNotBlank() && album != "Unknown Album") "$artist • $album" else artist,
        durationMs = durationMs,
    )
}

data class LocalVideoItem(
    val id: Long,
    val uriString: String,
    val title: String,
    val durationMs: Long,
    val mimeType: String,
    val folderName: String,
    val sizeBytes: Long,
)

object LocalAudioLibraryFilter {
    fun normalizeSearchText(input: String): String = HorusTextNormalizer.normalize(input)

    fun filterTracks(
        tracks: List<LocalAudioTrack>,
        query: String,
        category: AudioLibraryCategory = AudioLibraryCategory.ALL_AUDIO,
        sortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    ): List<LocalAudioTrack> {
        val byCat = if (category == AudioLibraryCategory.ALL_AUDIO) {
            tracks
        } else {
            tracks.filter { it.category == category }
        }
        val trimmed = normalizeSearchText(query)
        val matched = if (trimmed.isEmpty()) {
            byCat
        } else {
            byCat.filter { t ->
                normalizeSearchText(t.title).contains(trimmed) ||
                    normalizeSearchText(t.artist).contains(trimmed) ||
                    normalizeSearchText(t.album).contains(trimmed) ||
                    normalizeSearchText(t.folderName).contains(trimmed)
            }
        }
        return sortTracks(matched, sortOrder)
    }

    fun filterVideos(
        videos: List<LocalVideoItem>,
        query: String,
        sortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    ): List<LocalVideoItem> {
        val trimmed = normalizeSearchText(query)
        val matched = if (trimmed.isEmpty()) {
            videos
        } else {
            videos.filter { v ->
                normalizeSearchText(v.title).contains(trimmed) ||
                    normalizeSearchText(v.folderName).contains(trimmed) ||
                    normalizeSearchText(v.mimeType).contains(trimmed)
            }
        }
        return sortVideos(matched, sortOrder)
    }

    fun searchUnified(
        tracks: List<LocalAudioTrack>,
        videos: List<LocalVideoItem>,
        query: String,
        category: AudioLibraryCategory = AudioLibraryCategory.ALL_AUDIO,
        audioSortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
        videoSortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    ): UnifiedLibrarySearchResult = UnifiedLibrarySearchResult(
        tracks = filterTracks(tracks, query, category, audioSortOrder),
        videos = filterVideos(videos, query, videoSortOrder),
    )

    fun sortTracks(tracks: List<LocalAudioTrack>, sortOrder: LibrarySortOrder): List<LocalAudioTrack> = when (sortOrder) {
        LibrarySortOrder.TITLE_ASC -> tracks.sortedBy { normalizeSearchText(it.title) }
        LibrarySortOrder.TITLE_DESC -> tracks.sortedByDescending { normalizeSearchText(it.title) }
        LibrarySortOrder.DURATION_DESC -> tracks.sortedWith(
            compareByDescending<LocalAudioTrack> { it.durationMs }.thenBy { normalizeSearchText(it.title) },
        )
        LibrarySortOrder.DURATION_ASC -> tracks.sortedWith(
            compareBy<LocalAudioTrack> { it.durationMs }.thenBy { normalizeSearchText(it.title) },
        )
        LibrarySortOrder.FOLDER_ASC -> tracks.sortedWith(
            compareBy<LocalAudioTrack> { normalizeSearchText(it.folderName) }.thenBy { normalizeSearchText(it.title) },
        )
    }

    fun sortVideos(videos: List<LocalVideoItem>, sortOrder: LibrarySortOrder): List<LocalVideoItem> = when (sortOrder) {
        LibrarySortOrder.TITLE_ASC -> videos.sortedBy { normalizeSearchText(it.title) }
        LibrarySortOrder.TITLE_DESC -> videos.sortedByDescending { normalizeSearchText(it.title) }
        LibrarySortOrder.DURATION_DESC -> videos.sortedWith(
            compareByDescending<LocalVideoItem> { it.durationMs }.thenBy { normalizeSearchText(it.title) },
        )
        LibrarySortOrder.DURATION_ASC -> videos.sortedWith(
            compareBy<LocalVideoItem> { it.durationMs }.thenBy { normalizeSearchText(it.title) },
        )
        LibrarySortOrder.FOLDER_ASC -> videos.sortedWith(
            compareBy<LocalVideoItem> { normalizeSearchText(it.folderName) }.thenBy { normalizeSearchText(it.title) },
        )
    }

    fun groupByAlbum(tracks: List<LocalAudioTrack>): Map<String, List<LocalAudioTrack>> =
        tracks.groupBy { it.album.ifBlank { "Unknown Album" } }.toSortedMap(String.CASE_INSENSITIVE_ORDER)

    fun groupByArtist(tracks: List<LocalAudioTrack>): Map<String, List<LocalAudioTrack>> =
        tracks.groupBy { it.artist.ifBlank { "Unknown Artist" } }.toSortedMap(String.CASE_INSENSITIVE_ORDER)

    fun groupByFolder(tracks: List<LocalAudioTrack>): Map<String, List<LocalAudioTrack>> =
        tracks.groupBy { it.folderName.ifBlank { "Root" } }.toSortedMap(String.CASE_INSENSITIVE_ORDER)

    fun groupVideosByFolder(videos: List<LocalVideoItem>): Map<String, List<LocalVideoItem>> =
        videos.groupBy { it.folderName.ifBlank { "Root" } }.toSortedMap(String.CASE_INSENSITIVE_ORDER)

    fun requiredAudioPermission(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    fun requiredVideoPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

class LocalAudioLibraryRepository(private val context: Context) : MediaLibraryDataSource {
    override fun hasReadAudioPermission(): Boolean {
        val perm = LocalAudioLibraryFilter.requiredAudioPermission()
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    override fun getVideoPermissionState(): VideoPermissionState {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val fullGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VIDEO,
            ) == PackageManager.PERMISSION_GRANTED
            if (fullGranted) return VideoPermissionState.FULL_ACCESS

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val partialGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                ) == PackageManager.PERMISSION_GRANTED
                if (partialGranted) return VideoPermissionState.PARTIAL_ACCESS
            }
            return VideoPermissionState.DENIED
        }

        val legacyGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        return if (legacyGranted) VideoPermissionState.FULL_ACCESS else VideoPermissionState.DENIED
    }

    override fun hasAnyVideoPermission(): Boolean =
        getVideoPermissionState() != VideoPermissionState.DENIED

    override fun observeMediaChanges(
        onAudioChanged: () -> Unit,
        onVideoChanged: () -> Unit,
    ): Closeable {
        val handler = Handler(Looper.getMainLooper())
        val audioObserver = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = onAudioChanged()
            override fun onChange(selfChange: Boolean, uri: Uri?) = onAudioChanged()
        }
        val videoObserver = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = onVideoChanged()
            override fun onChange(selfChange: Boolean, uri: Uri?) = onVideoChanged()
        }
        val resolver = context.contentResolver
        val audioUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val videoUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val registered = runCatching {
            resolver.registerContentObserver(audioUri, true, audioObserver)
            resolver.registerContentObserver(videoUri, true, videoObserver)
            true
        }.getOrDefault(false)

        return Closeable {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(audioObserver) }
                runCatching { resolver.unregisterContentObserver(videoObserver) }
            }
        }
    }

    override suspend fun scanDeviceLibrary(): List<LocalAudioTrack> = withContext(Dispatchers.IO) {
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
            add(MediaStore.Audio.Media.IS_MUSIC)
            add(MediaStore.Audio.Media.IS_PODCAST)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
                add(MediaStore.Audio.Media.IS_AUDIOBOOK)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.DURATION} > 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val musicCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
            val podcastCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)
            val bookCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Audio.Media.IS_AUDIOBOOK)
            } else {
                -1
            }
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
                val relPath = if (relCol >= 0) (cursor.getString(relCol) ?: "Audio/") else "Audio/"
                val folder = relPath.trimEnd('/').substringAfterLast('/', "Audio")
                val cat = when {
                    podcastCol >= 0 && cursor.getInt(podcastCol) != 0 -> AudioLibraryCategory.PODCASTS
                    bookCol >= 0 && cursor.getInt(bookCol) != 0 -> AudioLibraryCategory.AUDIOBOOKS
                    musicCol >= 0 && cursor.getInt(musicCol) != 0 -> AudioLibraryCategory.MUSIC
                    else -> AudioLibraryCategory.RECORDINGS
                }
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
                        category = cat,
                    ),
                )
            }
        }
        tracks
    }

    override suspend fun scanDeviceVideos(): List<LocalVideoItem> = withContext(Dispatchers.IO) {
        if (!hasAnyVideoPermission()) return@withContext emptyList()
        val videos = mutableListOf<LocalVideoItem>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val projection = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.TITLE)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.MIME_TYPE)
            add(MediaStore.Video.Media.SIZE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        context.contentResolver.query(
            collection,
            projection,
            "${MediaStore.Video.Media.DURATION} > 0",
            null,
            "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                -1
            }
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val dur = cursor.getLong(durCol).coerceAtLeast(0L)
                if (dur == 0L) continue
                val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Video #$id"
                val mime = cursor.getString(mimeCol) ?: "video/*"
                val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                val relPath = if (relCol >= 0) (cursor.getString(relCol) ?: "Movies/") else "Movies/"
                val folder = relPath.trimEnd('/').substringAfterLast('/', "Movies")
                val uri = ContentUris.withAppendedId(collection, id)
                videos.add(LocalVideoItem(id, uri.toString(), title, dur, mime, folder, size))
            }
        }
        videos
    }
}
