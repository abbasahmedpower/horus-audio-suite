package com.horus.audiocompanion.media.iptv

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal data class LocalIptvImportSummary(
    val importedProfiles: Int,
    val totalChannels: Int,
    val warningNote: String?,
)

internal object IptvLocalImportHelper {
    val supportedExtensions = setOf(
        "m3u", "m3u8", "m3u_plus", "txt", "tv", "bouquet", "sh", "cfg", "list",
    )

    fun readBoundedBytes(contentResolver: ContentResolver, uri: Uri): ByteArray {
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open selected document")
        return input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                total += read
                if (total > HorusIptvParser.MAX_PLAYLIST_BYTES) {
                    throw IllegalArgumentException(
                        "Playlist exceeds ${HorusIptvParser.MAX_PLAYLIST_BYTES / (1024 * 1024)} MB limit",
                    )
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)?.trim()
                            if (!name.isNullOrEmpty()) return name
                        }
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Local IPTV"
    }

    suspend fun importLocalDocuments(
        context: Context,
        uris: List<Uri>,
        profileStore: IptvProfileStore,
        onProgress: (Int) -> Unit = {},
    ): LocalIptvImportSummary = withContext(Dispatchers.IO) {
        var importedCount = 0
        var lastChannels: List<HorusIptvChannel> = emptyList()
        var lastProfileId: String? = null
        var lastEpgUrls: List<String> = emptyList()
        var nonPersistentCount = 0

        for (uri in uris) {
            val persisted = try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                true
            } catch (_: SecurityException) {
                nonPersistentCount++
                false
            }
            if (!persisted) {
                HorusLog.log("IptvLocalImport", "Persistable read grant unavailable for URI; source may need reselection later")
            }

            val bytes = readBoundedBytes(context.contentResolver, uri)
            val text = HorusIptvParser.decodePlaylistBytes(bytes)
            val parsed = withContext(Dispatchers.Default) {
                HorusIptvParser.parseUniversalCancellable(text, onProgress)
            }
            val displayName = resolveDisplayName(context, uri)
            val uriStr = uri.toString()
            val profileId = "local_${uriStr.hashCode().toUInt().toString(16)}"
            IptvNetworkHelper.persistProfileAndChannels(
                profileStore = profileStore,
                id = profileId,
                displayName = displayName,
                sourceType = IptvProfileSourceType.M3U_LOCAL,
                sourceUriOrUrl = uriStr,
                credentialRef = null,
                channels = parsed.channels,
                categoryCount = parsed.channels.map { it.groupTitle }.distinct().size,
            )
            importedCount++
            lastChannels = parsed.channels
            lastProfileId = profileId
            lastEpgUrls = parsed.epgUrls
        }

        if (lastProfileId != null) {
            val allProfiles = profileStore.getAllProfiles()
            HorusIptvRepository.setProfiles(allProfiles, lastProfileId)
            HorusIptvRepository.setChannels(lastChannels)
            if (lastEpgUrls.isNotEmpty()) {
                HorusLog.log("IptvLocalImport", "Parsed ${lastEpgUrls.size} EPG URL(s) from local playlist")
            }
        }

        val warning = if (nonPersistentCount > 0) {
            "Temporary read grant on $nonPersistentCount file(s); reselect after reboot if needed."
        } else {
            null
        }
        LocalIptvImportSummary(
            importedProfiles = importedCount,
            totalChannels = lastChannels.size,
            warningNote = warning,
        )
    }

    fun launchImport(
        scope: CoroutineScope,
        context: Context,
        uris: List<Uri>,
        profileStore: IptvProfileStore,
        uiStore: IptvUiStateStore,
        onJobCreated: (Job) -> Unit,
    ) {
        if (uris.isEmpty()) return
        val gen = uiStore.beginM3uLoad()
        val job = scope.launch {
            runCatching {
                importLocalDocuments(context, uris, profileStore) { cnt -> uiStore.reportParsedCount(gen, cnt) }
            }.onSuccess { summary ->
                if (uiStore.completeM3uLoad(gen, summary.totalChannels)) {
                    summary.warningNote?.let { note -> uiStore.update { it.copy(statusDetail = note) } }
                }
            }.onFailure { err ->
                uiStore.failLoad(gen, HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName))
            }
        }
        onJobCreated(job)
    }
}
