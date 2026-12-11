package com.horus.audiocompanion.bluetooth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import com.horus.audiocompanion.R
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class EarbudsImageSource {
    BUNDLED_VECTOR,
    LICENSED_ONLINE_CACHED,
    OFFLINE_FALLBACK,
}

data class ResolvedEarbudsImage(
    @DrawableRes val bundledDrawableRes: Int,
    val cachedFilePath: String? = null,
    val source: EarbudsImageSource,
    val license: String,
    val attribution: String,
)

/**
 * Task 3 Earbud Image Resolver:
 * 1) Bundled icon set per model FIRST (instant, zero network, zero license risk).
 * 2) Optional online image ONLY from a licensed/permitted HTTPS URL with local disk cache & attribution.
 * 3) Guaranteed offline fallback drawable (`ic_earbuds_generic`).
 */
object EarbudsImageResolver {
    private const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
    private const val PERSISTENT_SUBDIR = "earbuds"

    @DrawableRes
    fun bundledDrawableFor(kind: EarbudsArtworkKind): Int = when (kind) {
        EarbudsArtworkKind.REDMI_BUDS_4_LITE -> R.drawable.ic_earbuds_redmi_4_lite
        EarbudsArtworkKind.OVER_EAR_HEADPHONES -> R.drawable.ic_earbuds_over_ear
        EarbudsArtworkKind.GENERIC_FALLBACK -> R.drawable.ic_earbuds_generic
    }

    fun resolveOffline(identity: ResolvedEarbudsIdentity): ResolvedEarbudsImage {
        val bundled = bundledDrawableFor(identity.artworkKind)
        val isSpecific = identity.artworkKind != EarbudsArtworkKind.GENERIC_FALLBACK
        return ResolvedEarbudsImage(
            bundledDrawableRes = bundled,
            cachedFilePath = null,
            source = if (isSpecific) EarbudsImageSource.BUNDLED_VECTOR else EarbudsImageSource.OFFLINE_FALLBACK,
            license = identity.imageLicense ?: "Bundled HORUS Original Vector (Apache-2.0)",
            attribution = identity.imageAttribution ?: "HORUS Audio Suite offline vector fallback",
        )
    }

    fun isPermittedOnlineImage(url: String?, license: String?): Boolean {
        if (url.isNullOrBlank() || license.isNullOrBlank()) return false
        if (!url.startsWith("https://", ignoreCase = true)) return false
        return HorusIptvParser.isSafeStreamUrl(url)
    }

    fun cacheFileForUrl(cacheRoot: File, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return File(File(cacheRoot, PERSISTENT_SUBDIR), "$hex.webp")
    }

    /**
     * Persists a user-selected local image into `filesDir/earbuds/<model_id>/{full,left,right,case}.webp`
     * alongside its SHA-256 metadata JSON for offline persistence.
     */
    fun persistUserProvidedImage(
        filesDir: File,
        modelId: String,
        slot: EarbudsImageSlot,
        rawBytes: ByteArray,
    ): PersistedSlotResult {
        if (rawBytes.isEmpty() || rawBytes.size > MAX_IMAGE_BYTES) {
            return PersistedSlotResult(slot = slot, file = null, loadState = PersistedImageLoadState.DOWNLOAD_FAILED)
        }
        val repo = EarbudsImageRepository(filesDir = filesDir)
        val target = repo.slotFile(modelId, slot)
        val metaFile = repo.metadataFile(modelId, slot)
        val sha = EarbudsImageRepository.sha256Hex(rawBytes)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${slot.fileStem}.tmp")
        tmp.writeBytes(rawBytes)
        if (target.exists()) target.delete()
        tmp.renameTo(target)
        metaFile.writeText(
            """{"sha256":"$sha","url":"local://user-provided","license":"User-Provided","source_page":"local://gallery","fetched_date":"user"}""",
            Charsets.UTF_8,
        )
        return PersistedSlotResult(
            slot = slot,
            file = target,
            loadState = PersistedImageLoadState.PERSISTENT_LOCAL,
            sha256 = sha,
            license = "User-Provided",
            sourcePage = "local://gallery",
        )
    }

    suspend fun resolveWithOptionalLicensedCache(
        context: Context,
        identity: ResolvedEarbudsIdentity,
        allowOnlineImages: Boolean = false,
    ): ResolvedEarbudsImage {
        val offline = resolveOffline(identity)
        // Priority 1: Always prefer a specific bundled model icon when available
        if (offline.source == EarbudsImageSource.BUNDLED_VECTOR) return offline

        val url = identity.imageUrl
        val license = identity.imageLicense
        if (!allowOnlineImages || !isPermittedOnlineImage(url, license)) {
            return offline
        }

        val target = cacheFileForUrl(context.filesDir, url!!)
        if (target.exists() && target.length() in 1..MAX_IMAGE_BYTES) {
            return ResolvedEarbudsImage(
                bundledDrawableRes = offline.bundledDrawableRes,
                cachedFilePath = target.absolutePath,
                source = EarbudsImageSource.LICENSED_ONLINE_CACHED,
                license = license!!,
                attribution = identity.imageAttribution ?: url,
            )
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4_000
                    readTimeout = 4_000
                    instanceFollowRedirects = false
                }
                try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) return@runCatching offline
                    val bytes = conn.inputStream.use { it.readBytes() }
                    if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return@runCatching offline
                    val decoded: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching offline
                    decoded.recycle()
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                    ResolvedEarbudsImage(
                        bundledDrawableRes = offline.bundledDrawableRes,
                        cachedFilePath = target.absolutePath,
                        source = EarbudsImageSource.LICENSED_ONLINE_CACHED,
                        license = license!!,
                        attribution = identity.imageAttribution ?: url,
                    )
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(offline)
        }
    }
}
