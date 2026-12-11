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
)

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

    suspend fun resolveAllSlots(
        modelId: String,
        images: EarbudsFourViewImages,
        allowMobileData: Boolean = false,
    ): Map<EarbudsImageSlot, PersistedSlotResult> {
        val out = LinkedHashMap<EarbudsImageSlot, PersistedSlotResult>()
        for (slot in EarbudsImageSlot.entries) {
            out[slot] = resolveSlot(modelId, slot, images.specFor(slot), allowMobileData)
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
