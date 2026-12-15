package com.horus.audiocompanion.bluetooth

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

enum class PersistedImageLoadState {
    PERSISTENT_LOCAL,
    BUNDLED_FALLBACK,
    NETWORK_SKIPPED_MOBILE_DATA,
    HASH_MISMATCH_REJECTED,
    DOWNLOAD_FAILED,
}

data class PersistedSlotResult(
    val slot: EarbudsImageSlot,
    val file: File?,
    val loadState: PersistedImageLoadState,
    val sha256: String? = null,
    val license: String? = null,
    val sourcePage: String? = null,
    val provenance: String? = null,
)

data class WikimediaImageMatch(
    val imageUrl: String,
    val title: String,
    val license: String,
    val sourcePage: String,
)

object WikimediaCommonsSearcher {
    fun buildSearchApiUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrsearch=$encoded&gsrlimit=3&prop=imageinfo&iiprop=url|mime|extmetadata&iiurlwidth=512&format=json"
    }

    fun parseWikimediaResponse(json: String): WikimediaImageMatch? {
        return runCatching {
            val root = HorusMiniJson.parse(json) as? Map<*, *> ?: return null
            val query = root["query"] as? Map<*, *> ?: return null
            val pages = query["pages"] as? Map<*, *> ?: return null
            for (pageAny in pages.values) {
                val page = pageAny as? Map<*, *> ?: continue
                val title = page["title"]?.toString().orEmpty()
                val infoArr = page["imageinfo"] as? List<*> ?: continue
                val info = infoArr.firstOrNull() as? Map<*, *> ?: continue
                val url = info["thumburl"]?.toString()?.ifBlank { null }
                    ?: info["url"]?.toString()?.ifBlank { null }
                    ?: continue
                if (!url.startsWith("https://", ignoreCase = true)) continue
                val lowerUrl = url.lowercase()
                if (lowerUrl.endsWith(".svg") || lowerUrl.endsWith(".pdf")) continue
                val extMeta = info["extmetadata"] as? Map<*, *>
                val licenseObj = extMeta?.get("LicenseShortName") as? Map<*, *>
                val license = licenseObj?.get("value")?.toString()?.ifBlank { "Wikimedia Commons" }
                    ?: "Wikimedia Commons"
                val descUrl = info["descriptionurl"]?.toString()?.ifBlank { "https://commons.wikimedia.org" }
                    ?: "https://commons.wikimedia.org"
                return WikimediaImageMatch(
                    imageUrl = url,
                    title = title,
                    license = license,
                    sourcePage = descUrl,
                )
            }
            null
        }.getOrNull()
    }

    suspend fun searchHeadsetPhoto(
        query: String,
        fetcher: EarbudsImageHttpFetcher = HttpUrlConnectionImageFetcher(),
    ): WikimediaImageMatch? {
        if (query.isBlank()) return null
        val apiUrl = buildSearchApiUrl(query)
        val res = fetcher.fetchBytes(apiUrl, maxBytes = 512 * 1024)
        val raw = res.getOrNull()?.toString(Charsets.UTF_8) ?: return null
        return parseWikimediaResponse(raw)
    }
}

interface EarbudsImageHttpFetcher {
    suspend fun fetchBytes(url: String, maxBytes: Int): Result<ByteArray>
}

class HttpUrlConnectionImageFetcher : EarbudsImageHttpFetcher {
    override suspend fun fetchBytes(url: String, maxBytes: Int): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("https://", ignoreCase = true) && HorusIptvParser.isSafeStreamUrl(url)) {
                "Unsafe or non-HTTPS URL"
            }
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "HorusAudioSuite/10.1.0")
            }
            try {
                val code = conn.responseCode
                require(code == HttpURLConnection.HTTP_OK) { "HTTP $code" }
                val contentLen = conn.contentLengthLong
                require(contentLen <= maxBytes) { "Content-Length exceeds limit ($maxBytes bytes)" }
                val raw = conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        require(total <= maxBytes) { "Stream exceeded max size ($maxBytes bytes)" }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
                require(raw.isNotEmpty()) { "Empty image payload" }
                raw
            } finally {
                conn.disconnect()
            }
        }
    }
}

/**
 * WP5.3 Persistent 4-view Earbud Image Repository:
 * - Persists verified WebP images under `filesDir/earbuds/<model_id>/{full,left,right,case}.webp`
 * - Enforces SHA-256 verification and size cap before committing to disk
 * - Wi-Fi only by default (`allowMobileData = false`)
 * - Retries with exponential backoff, handles partial slot failures, and invalidates stale hashes
 */
class EarbudsImageRepository(
    private val filesDir: File,
    private val fetcher: EarbudsImageHttpFetcher = HttpUrlConnectionImageFetcher(),
    private val isWifiConnected: () -> Boolean = { true },
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    companion object {
        const val OWNER_ARTWORK_CATALOG_URL = "https://raw.githubusercontent.com/abbasahmedpower/horus-earbuds-artwork/main/catalog.json"
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024 // 2 MiB
        private const val MAX_ATTEMPTS = 3
        private const val INITIAL_BACKOFF_MS = 250L

        fun sanitizeModelId(modelId: String): String =
            modelId.trim().replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifEmpty { "unknown_model" }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun fromContext(context: Context): EarbudsImageRepository {
            return EarbudsImageRepository(
                filesDir = context.filesDir,
                fetcher = HttpUrlConnectionImageFetcher(),
                isWifiConnected = { isDeviceOnWifi(context) },
            )
        }

        private fun isDeviceOnWifi(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
    }

    fun slotFile(modelId: String, slot: EarbudsImageSlot): File {
        val dir = File(File(filesDir, "earbuds"), sanitizeModelId(modelId))
        return File(dir, "${slot.fileStem}.webp")
    }

    fun metadataFile(modelId: String, slot: EarbudsImageSlot): File {
        val dir = File(File(filesDir, "earbuds"), sanitizeModelId(modelId))
        return File(dir, "${slot.fileStem}.meta.json")
    }

    fun readPersistedIfValid(modelId: String, slot: EarbudsImageSlot, expectedSpec: EarbudsImageAssetSpec?): File? {
        val target = slotFile(modelId, slot)
        val metaFile = metadataFile(modelId, slot)
        if (!target.exists() || target.length() !in 1L..MAX_IMAGE_BYTES.toLong()) return null
        if (expectedSpec == null) return null

        val meta = runCatching { HorusMiniJson.parse(metaFile.readText()) as? Map<*, *> }.getOrNull()
        val storedSha = meta?.get("sha256")?.toString()?.lowercase()
        val expectedSha = expectedSpec.sha256.lowercase()
        if (storedSha != expectedSha) {
            target.delete()
            metaFile.delete()
            return null
        }

        val actualSha = runCatching { sha256Hex(target.readBytes()) }.getOrNull()
        if (actualSha != expectedSha) {
            target.delete()
            metaFile.delete()
            return null
        }
        return target
    }

    fun findAnyLocalPhoto(modelId: String, slot: EarbudsImageSlot): PersistedSlotResult? {
        val target = slotFile(modelId, slot)
        val metaFile = metadataFile(modelId, slot)
        if (!target.exists() || target.length() !in 1L..MAX_IMAGE_BYTES.toLong()) return null
        val meta = runCatching {
            if (metaFile.exists()) HorusMiniJson.parse(metaFile.readText()) as? Map<*, *> else null
        }.getOrNull()
        return PersistedSlotResult(
            slot = slot,
            file = target,
            loadState = PersistedImageLoadState.PERSISTENT_LOCAL,
            sha256 = meta?.get("sha256")?.toString(),
            license = meta?.get("license")?.toString(),
            sourcePage = meta?.get("source_page")?.toString(),
            provenance = meta?.get("provenance")?.toString() ?: "user",
        )
    }

    fun saveCustomOrFetchedPhoto(
        modelId: String,
        slot: EarbudsImageSlot,
        bytes: ByteArray,
        sourceUrl: String,
        license: String,
        sourcePage: String,
        provenance: String = "user",
    ): PersistedSlotResult? {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
        val actualSha = sha256Hex(bytes)
        val target = slotFile(modelId, slot)
        val metaFile = metadataFile(modelId, slot)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${slot.fileStem}.tmp")
        tmp.writeBytes(bytes)
        if (target.exists()) target.delete()
        tmp.renameTo(target)
        val metaJson = """{"sha256":"$actualSha","url":"${escapeJson(sourceUrl)}","license":"${escapeJson(license)}","source_page":"${escapeJson(sourcePage)}","provenance":"${escapeJson(provenance)}","fetched_date":"local"}"""
        metaFile.writeText(metaJson, Charsets.UTF_8)
        return PersistedSlotResult(
            slot = slot,
            file = target,
            loadState = PersistedImageLoadState.PERSISTENT_LOCAL,
            sha256 = actualSha,
            license = license,
            sourcePage = sourcePage,
            provenance = provenance,
        )
    }

    /**
     * Layer 1 optional owner artwork catalog fetch (`official` / `ai_rendered` provenance).
     */
    suspend fun fetchOwnerArtworkCatalogForModel(
        modelId: String,
        allowMobileData: Boolean = false,
    ): Int {
        if (!allowMobileData && !isWifiConnected()) return 0
        val raw = fetcher.fetchBytes(OWNER_ARTWORK_CATALOG_URL, 512 * 1024).getOrNull()?.toString(Charsets.UTF_8) ?: return 0
        val root = runCatching { HorusMiniJson.parse(raw) as? Map<*, *> }.getOrNull() ?: return 0
        val entry = root[modelId] as? Map<*, *> ?: return 0
        val provenance = entry["provenance"]?.toString()?.takeIf { it == "official" || it == "ai_rendered" } ?: "official"
        var saved = 0
        for (slot in EarbudsImageSlot.entries) {
            val url = entry[slot.fileStem]?.toString()?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: continue
            val bytes = fetcher.fetchBytes(url, MAX_IMAGE_BYTES).getOrNull() ?: continue
            if (saveCustomOrFetchedPhoto(modelId, slot, bytes, url, "HORUS Owner Repo", OWNER_ARTWORK_CATALOG_URL, provenance) != null) {
                saved++
            }
        }
        return saved
    }

    suspend fun autoFetchWikimediaPhoto(
        modelId: String,
        searchQuery: String,
        allowMobileData: Boolean = true,
    ): PersistedSlotResult? {
        if (!allowMobileData && !isWifiConnected()) return null
        val match = WikimediaCommonsSearcher.searchHeadsetPhoto(searchQuery, fetcher) ?: return null
        val bytes = fetcher.fetchBytes(match.imageUrl, MAX_IMAGE_BYTES).getOrNull() ?: return null
        return saveCustomOrFetchedPhoto(
            modelId = modelId,
            slot = EarbudsImageSlot.FULL,
            bytes = bytes,
            sourceUrl = match.imageUrl,
            license = match.license,
            sourcePage = match.sourcePage,
            provenance = "official",
        )
    }

    suspend fun resolveAllSlots(
        modelId: String,
        images: EarbudsFourViewImages,
        allowMobileData: Boolean = false,
    ): Map<EarbudsImageSlot, PersistedSlotResult> {
        val out = LinkedHashMap<EarbudsImageSlot, PersistedSlotResult>()
        for (slot in EarbudsImageSlot.entries) {
            val spec = images.specFor(slot)
            out[slot] = if (spec != null) {
                resolveSlot(modelId, slot, spec, allowMobileData)
            } else {
                findAnyLocalPhoto(modelId, slot)
                    ?: PersistedSlotResult(slot = slot, file = null, loadState = PersistedImageLoadState.BUNDLED_FALLBACK)
            }
        }
        return out
    }

    suspend fun resolveSlot(
        modelId: String,
        slot: EarbudsImageSlot,
        spec: EarbudsImageAssetSpec?,
        allowMobileData: Boolean = false,
    ): PersistedSlotResult {
        if (spec == null) {
            return PersistedSlotResult(slot = slot, file = null, loadState = PersistedImageLoadState.BUNDLED_FALLBACK)
        }

        // Cache hit (hash-verified on disk, no hotlink-on-every-open)
        val cached = readPersistedIfValid(modelId, slot, spec)
        if (cached != null) {
            return PersistedSlotResult(
                slot = slot,
                file = cached,
                loadState = PersistedImageLoadState.PERSISTENT_LOCAL,
                sha256 = spec.sha256.lowercase(),
                license = spec.license,
                sourcePage = spec.sourcePage,
            )
        }

        if (!allowMobileData && !isWifiConnected()) {
            return PersistedSlotResult(
                slot = slot,
                file = null,
                loadState = PersistedImageLoadState.NETWORK_SKIPPED_MOBILE_DATA,
            )
        }

        var backoffMs = INITIAL_BACKOFF_MS
        var lastErrorWasHashMismatch = false
        for (attempt in 1..MAX_ATTEMPTS) {
            val fetched = fetcher.fetchBytes(spec.url, MAX_IMAGE_BYTES)
            if (fetched.isSuccess) {
                val bytes = fetched.getOrThrow()
                val actualSha = sha256Hex(bytes)
                if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                    lastErrorWasHashMismatch = true
                    break // Never retry a deterministic SHA-256 mismatch
                }
                val target = slotFile(modelId, slot)
                val metaFile = metadataFile(modelId, slot)
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, "${slot.fileStem}.tmp")
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                tmp.renameTo(target)
                val metaJson = """{"sha256":"$actualSha","url":"${escapeJson(spec.url)}","license":"${escapeJson(spec.license)}","source_page":"${escapeJson(spec.sourcePage)}","fetched_date":"${escapeJson(spec.fetchedDate)}"}"""
                metaFile.writeText(metaJson, Charsets.UTF_8)
                return PersistedSlotResult(
                    slot = slot,
                    file = target,
                    loadState = PersistedImageLoadState.PERSISTENT_LOCAL,
                    sha256 = actualSha,
                    license = spec.license,
                    sourcePage = spec.sourcePage,
                )
            }
            if (attempt < MAX_ATTEMPTS) {
                delayFn(backoffMs)
                backoffMs *= 2
            }
        }

        return PersistedSlotResult(
            slot = slot,
            file = null,
            loadState = if (lastErrorWasHashMismatch) {
                PersistedImageLoadState.HASH_MISMATCH_REJECTED
            } else {
                PersistedImageLoadState.DOWNLOAD_FAILED
            },
        )
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
}
