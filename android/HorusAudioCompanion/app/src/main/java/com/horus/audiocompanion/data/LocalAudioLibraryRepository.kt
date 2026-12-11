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
    TRACKS("Songs"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    FOLDERS("Folders"),
    RECENTLY_ADDED("Recent"),
    PLAYLISTS("Playlists"),
}

enum class VideoLibraryTab(val label: String) {
    VIDEOS("Videos"),
    FOLDERS("Folders"),
}

enum class LibrarySortOrder {
    TITLE_ASC,
    TITLE_DESC,
    RECENTLY_ADDED,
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

/**
 * Local audio track with ONCE-computed cached normalized search fields so filtering 10k+
 * tracks performs zero per-keystroke Unicode NFD allocations.
 */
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
    val dateAddedSec: Long = 0L,
    val normalizedTitle: String = HorusTextNormalizer.normalize(title),
    val normalizedFolder: String = HorusTextNormalizer.normalize(folderName),
    val cachedSearchableText: String = buildSearchableText(title, artist, album, folderName),
) {
    fun toMusicTrackItem(): MusicTrackItem = MusicTrackItem(
        uriString = uriString,
        title = title,
        artist = if (album.isNotBlank() && album != "Unknown Album") "$artist • $album" else artist,
        durationMs = durationMs,
    )

    companion object {
        fun buildSearchableText(
            title: String,
            artist: String,
            album: String,
            folderName: String,
        ): String = buildString(title.length + artist.length + album.length + folderName.length + 4) {
            append(HorusTextNormalizer.normalize(title))
            append(' ')
            append(HorusTextNormalizer.normalize(artist))
            append(' ')
            append(HorusTextNormalizer.normalize(album))
            append(' ')
            append(HorusTextNormalizer.normalize(folderName))
        }
    }
}

data class LocalVideoItem(
    val id: Long,
    val uriString: String,
    val title: String,
    val durationMs: Long,
    val mimeType: String,
    val folderName: String,
    val sizeBytes: Long,
    val dateAddedSec: Long = 0L,
    val normalizedTitle: String = HorusTextNormalizer.normalize(title),
    val normalizedFolder: String = HorusTextNormalizer.normalize(folderName),
    val cachedSearchableText: String = buildSearchableText(title, folderName, mimeType),
) {
    companion object {
        fun buildSearchableText(
            title: String,
            folderName: String,
            mimeType: String,
        ): String = buildString(title.length + folderName.length + mimeType.length + 3) {
            append(HorusTextNormalizer.normalize(title))
            append(' ')
            append(HorusTextNormalizer.normalize(folderName))
            append(' ')
            append(HorusTextNormalizer.normalize(mimeType))
        }
    }
}

object LocalAudioLibraryFilter {
    private val arabicAwareComparator = Comparator<String> { a, b ->
        HorusTextNormalizer.compareNormalizedKeys(
            HorusTextNormalizer.normalize(a),
            HorusTextNormalizer.normalize(b),
        )
    }

    fun normalizeSearchText(input: String): String = HorusTextNormalizer.normalize(input)

    /**
     * Multi-token search using pre-normalized `cachedSearchableText` (ZERO NFD normalization
     * per track at filter time).
     */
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
        val tokens = HorusTextNormalizer.tokenize(query)
        val matched = if (tokens.isEmpty()) {
            byCat
        } else if (tokens.size == 1) {
            val single = tokens[0]
            byCat.filter { it.cachedSearchableText.contains(single) }
        } else {
            byCat.filter { track ->
                val hay = track.cachedSearchableText
                tokens.all { tok -> hay.contains(tok) }
            }
        }
        return sortTracks(matched, sortOrder)
    }

    fun filterVideos(
        videos: List<LocalVideoItem>,
        query: String,
        sortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    ): List<LocalVideoItem> {
        val tokens = HorusTextNormalizer.tokenize(query)
        val matched = if (tokens.isEmpty()) {
            videos
        } else if (tokens.size == 1) {
            val single = tokens[0]
            videos.filter { it.cachedSearchableText.contains(single) }
        } else {
            videos.filter { video ->
                val hay = video.cachedSearchableText
                tokens.all { tok -> hay.contains(tok) }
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
        LibrarySortOrder.TITLE_ASC -> tracks.sortedWith { a, b ->
            HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle)
        }
        LibrarySortOrder.TITLE_DESC -> tracks.sortedWith { a, b ->
            HorusTextNormalizer.compareNormalizedKeys(b.normalizedTitle, a.normalizedTitle)
        }
        LibrarySortOrder.RECENTLY_ADDED -> tracks.sortedWith(
            compareByDescending<LocalAudioTrack> { it.dateAddedSec }
                .thenComparator { a, b -> HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle) },
        )
        LibrarySortOrder.DURATION_DESC -> tracks.sortedWith(
            compareByDescending<LocalAudioTrack> { it.durationMs }
                .thenComparator { a, b -> HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle) },
        )
        LibrarySortOrder.DURATION_ASC -> tracks.sortedWith(
            compareBy<LocalAudioTrack> { it.durationMs }
                .thenComparator { a, b -> HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle) },
        )
        LibrarySortOrder.FOLDER_ASC -> tracks.sortedWith { a, b ->
            val cmpFolder = HorusTextNormalizer.compareNormalizedKeys(a.normalizedFolder, b.normalizedFolder)
            if (cmpFolder != 0) cmpFolder else HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle)
        }
    }

    fun sortVideos(videos: List<LocalVideoItem>, sortOrder: LibrarySortOrder): List<LocalVideoItem> = when (sortOrder) {
        LibrarySortOrder.TITLE_ASC -> videos.sortedWith { a, b ->
            HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle)
        }
        LibrarySortOrder.TITLE_DESC -> videos.sortedWith { a, b ->
            HorusTextNormalizer.compareNormalizedKeys(b.normalizedTitle, a.normalizedTitle)
        }
        LibrarySortOrder.RECENTLY_ADDED -> videos.sortedWith(
            compareByDescending<LocalVideoItem> { it.dateAddedSec }
                .thenComparator { a, b -> HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle) },
        )
        LibrarySortOrder.DURATION_DESC -> videos.sortedWith(
            compareByDescending<LocalVideoItem> { it.durationMs }
                .thenComparator { a, b -> HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle) },
        )
        LibrarySortOrder.DURATION_ASC -> videos.sortedWith(
            compareBy<LocalVideoItem> { it.durationMs }
                .thenComparator { a, b -> HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle) },
        )
        LibrarySortOrder.FOLDER_ASC -> videos.sortedWith { a, b ->
            val cmpFolder = HorusTextNormalizer.compareNormalizedKeys(a.normalizedFolder, b.normalizedFolder)
            if (cmpFolder != 0) cmpFolder else HorusTextNormalizer.compareNormalizedKeys(a.normalizedTitle, b.normalizedTitle)
        }
    }

    fun groupByAlbum(tracks: List<LocalAudioTrack>): Map<String, List<LocalAudioTrack>> =
        tracks.groupBy { it.album.ifBlank { "Unknown Album" } }.toSortedMap(arabicAwareComparator)

    fun groupByArtist(tracks: List<LocalAudioTrack>): Map<String, List<LocalAudioTrack>> =
        tracks.groupBy { it.artist.ifBlank { "Unknown Artist" } }.toSortedMap(arabicAwareComparator)

    fun groupByFolder(tracks: List<LocalAudioTrack>): Map<String, List<LocalAudioTrack>> =
        tracks.groupBy { it.folderName.ifBlank { "Root" } }.toSortedMap(arabicAwareComparator)

    fun groupVideosByFolder(videos: List<LocalVideoItem>): Map<String, List<LocalVideoItem>> =
        videos.groupBy { it.folderName.ifBlank { "Root" } }.toSortedMap(arabicAwareComparator)

    /**
     * Builds fast-scroll section index (`bucket -> first index in list`) for smooth alphabetical jump.
     */
    fun buildFastScrollIndex(tracks: List<LocalAudioTrack>): List<Pair<String, Int>> {
        val seen = linkedMapOf<String, Int>()
        tracks.forEachIndexed { idx, track ->
            val bucket = HorusTextNormalizer.indexBucket(track.normalizedTitle)
            if (!seen.containsKey(bucket)) {
                seen[bucket] = idx
            }
        }
        return seen.entries.map { it.key to it.value }
    }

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

    fun evaluateVideoPermissionState(
        sdkInt: Int,
        readMediaVideoGranted: Boolean,
        visualUserSelectedGranted: Boolean,
        legacyReadStorageGranted: Boolean,
    ): VideoPermissionState = when {
        sdkInt >= Build.VERSION_CODES.TIRAMISU -> when {
            readMediaVideoGranted -> VideoPermissionState.FULL_ACCESS
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && visualUserSelectedGranted -> VideoPermissionState.PARTIAL_ACCESS
            else -> VideoPermissionState.DENIED
        }
        legacyReadStorageGranted -> VideoPermissionState.FULL_ACCESS
        else -> VideoPermissionState.DENIED
    }
}

class LocalAudioLibraryRepository(private val context: Context) : MediaLibraryDataSource {
    override fun hasReadAudioPermission(): Boolean {
        val perm = LocalAudioLibraryFilter.requiredAudioPermission()
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    override fun getVideoPermissionState(): VideoPermissionState {
        val readVideo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
        val visualPartial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
        val legacy = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        return LocalAudioLibraryFilter.evaluateVideoPermissionState(
            sdkInt = Build.VERSION.SDK_INT,
            readMediaVideoGranted = readVideo,
            visualUserSelectedGranted = visualPartial,
            legacyReadStorageGranted = legacy,
        )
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
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.IS_MUSIC)
            add(MediaStore.Audio.Media.IS_PODCAST)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
                add(MediaStore.Audio.Media.IS_AUDIOBOOK)
            }
        }.toTypedArray()

        // Use SIZE > 0 instead of DURATION > 0 so real MP3/Opus files with NULL duration in MediaStore
        // (verified 506 real MP3 rows on Redmi Note 13 Pro) are not silently dropped.
        val selection = "${MediaStore.Audio.Media.SIZE} > 0"
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val dateCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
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
                val dur = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                if (size <= 0L && dur <= 0L) continue
                val dateAdded = if (dateCol >= 0 && !cursor.isNull(dateCol)) cursor.getLong(dateCol).coerceAtLeast(0L) else 0L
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
                // Normalize searchable text ONCE here on Dispatchers.IO during scan
                val normTitle = HorusTextNormalizer.normalize(title)
                val normFolder = HorusTextNormalizer.normalize(folder)
                val searchable = LocalAudioTrack.buildSearchableText(title, artist, album, folder)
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
                        dateAddedSec = dateAdded,
                        normalizedTitle = normTitle,
                        normalizedFolder = normFolder,
                        cachedSearchableText = searchable,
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
            add(MediaStore.Video.Media.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        context.contentResolver.query(
            collection,
            projection,
            "${MediaStore.Video.Media.SIZE} > 0",
            null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
            val dateCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_ADDED)
            val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                -1
            }
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val dur = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L
                if (size <= 0L && dur <= 0L) continue
                val dateAdded = if (dateCol >= 0 && !cursor.isNull(dateCol)) cursor.getLong(dateCol).coerceAtLeast(0L) else 0L
                val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Video #$id"
                val mime = cursor.getString(mimeCol) ?: "video/*"
                val relPath = if (relCol >= 0) (cursor.getString(relCol) ?: "Movies/") else "Movies/"
                val folder = relPath.trimEnd('/').substringAfterLast('/', "Movies")
                val uri = ContentUris.withAppendedId(collection, id)
                val normTitle = HorusTextNormalizer.normalize(title)
                val normFolder = HorusTextNormalizer.normalize(folder)
                val searchable = LocalVideoItem.buildSearchableText(title, folder, mime)
                videos.add(
                    LocalVideoItem(
                        id = id,
                        uriString = uri.toString(),
                        title = title,
                        durationMs = dur,
                        mimeType = mime,
                        folderName = folder,
                        sizeBytes = size,
                        dateAddedSec = dateAdded,
                        normalizedTitle = normTitle,
                        normalizedFolder = normFolder,
                        cachedSearchableText = searchable,
                    ),
                )
            }
        }
        videos
    }
}
