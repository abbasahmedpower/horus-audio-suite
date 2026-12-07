package com.horus.audiocompanion.data

import com.horus.audiocompanion.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class SemVer(val major: Int, val minor: Int, val patch: Int) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    companion object {
        fun parse(raw: String): SemVer? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
            val parts = cleaned.split(".")
            if (parts.size < 2) return null
            val maj = parts[0].toIntOrNull() ?: return null
            val min = parts[1].toIntOrNull() ?: return null
            val pat = parts.getOrNull(2)?.toIntOrNull() ?: 0
            return SemVer(maj, min, pat)
        }
    }
}

data class HorusUpdateResult(
    val updateAvailable: Boolean,
    val latestTag: String?,
    val releaseNotes: String?,
    val htmlUrl: String?,
    val statusMessage: String,
)

/**
 * Checks GitHub Releases (timeout 10s, max once per 24h automatically or on manual click).
 * Never auto-downloads or auto-installs APKs.
 */
object HorusUpdateChecker {
    const val RELEASES_API_URL = "https://api.github.com/repos/abbasahmedpower/horus-audio-suite/releases/latest"
    const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun isNewerVersion(currentVersion: String, candidateTag: String): Boolean {
        val cur = SemVer.parse(currentVersion) ?: return false
        val cand = SemVer.parse(candidateTag) ?: return false
        return cand > cur
    }

    fun parseResponse(
        httpCode: Int,
        body: String?,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): HorusUpdateResult {
        if (httpCode == 404) {
            return HorusUpdateResult(
                updateAvailable = false,
                latestTag = null,
                releaseNotes = null,
                htmlUrl = "https://github.com/abbasahmedpower/horus-audio-suite/releases",
                statusMessage = "لا يوجد إصدار على GitHub بعد (الإصدار الحالي $currentVersion)",
            )
        }
        if (httpCode !in 200..299 || body.isNullOrBlank()) {
            return HorusUpdateResult(false, null, null, null, "تعذر الفحص (HTTP $httpCode)")
        }
        return runCatching {
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").takeIf { it.isNotBlank() }
            val notes = json.optString("body", "").takeIf { it.isNotBlank() }
            val url = json.optString("html_url", "").takeIf { it.isNotBlank() }
            val newer = tag != null && isNewerVersion(currentVersion, tag)
            HorusUpdateResult(
                updateAvailable = newer,
                latestTag = tag,
                releaseNotes = notes,
                htmlUrl = url,
                statusMessage = if (newer) "تحديث متاح: $tag" else "أنت على أحدث إصدار ($currentVersion)",
            )
        }.getOrElse {
            HorusUpdateResult(false, null, null, null, "تعذر الفحص — تحقق من الاتصال")
        }
    }

    suspend fun checkLatestRelease(currentVersion: String = BuildConfig.VERSION_NAME): HorusUpdateResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                val code = conn.responseCode
                val body = if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
                parseResponse(code, body, currentVersion)
            }.getOrElse {
                HorusUpdateResult(false, null, null, null, "تعذر الفحص — تحقق من الاتصال")
            }
        }
}
