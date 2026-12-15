package com.horus.audiocompanion.audio.dsp

import android.content.Context
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import kotlin.math.abs

data class AutoEqProfile(
    val id: String,
    val displayName: String,
    val matchNames: List<String>,
    val preampDb: Float,
    val bands10Db: FloatArray,
    val sourceLabel: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AutoEqProfile) return false
        return id == other.id &&
            displayName == other.displayName &&
            matchNames == other.matchNames &&
            preampDb == other.preampDb &&
            bands10Db.contentEquals(other.bands10Db) &&
            sourceLabel == other.sourceLabel
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + matchNames.hashCode()
        result = 31 * result + preampDb.hashCode()
        result = 31 * result + bands10Db.contentHashCode()
        result = 31 * result + sourceLabel.hashCode()
        return result
    }
}

object AutoEqCatalogResolver {
    fun parseCatalogJson(json: String): List<AutoEqProfile> {
        val root = runCatching { HorusMiniJson.parse(json) as? Map<*, *> }.getOrNull() ?: return emptyList()
        val arr = root["profiles"] as? List<*> ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val id = obj["id"]?.toString()?.ifBlank { null } ?: return@mapNotNull null
            val name = obj["display_name"]?.toString()?.ifBlank { null } ?: id
            val names = (obj["match_names"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?: listOf(name)
            val preamp = ((obj["preamp_db"] as? Number)?.toFloat() ?: 0.0f).coerceIn(-12.0f, 0.0f)
            val rawBands = (obj["bands_10_db"] as? List<*>) ?: return@mapNotNull null
            if (rawBands.size < 10) return@mapNotNull null
            val bands = FloatArray(10) { idx ->
                ((rawBands[idx] as? Number)?.toFloat() ?: 0.0f).coerceIn(-12.0f, 12.0f)
            }
            val source = obj["source"]?.toString()?.ifBlank { "AutoEQ Catalog" } ?: "AutoEQ Catalog"
            AutoEqProfile(
                id = id,
                displayName = name,
                matchNames = names,
                preampDb = preamp,
                bands10Db = bands,
                sourceLabel = source,
            )
        }
    }

    fun loadFromAssets(context: Context): List<AutoEqProfile> {
        val raw = runCatching {
            context.assets.open("autoeq_profiles.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()
        return parseCatalogJson(raw)
    }

    fun findMatch(
        deviceName: String?,
        profiles: List<AutoEqProfile>,
    ): AutoEqProfile? {
        val clean = deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return profiles.firstOrNull { profile ->
            profile.matchNames.any { candidate ->
                candidate.equals(clean, ignoreCase = true) ||
                    clean.contains(candidate, ignoreCase = true)
            }
        }
    }

    /**
     * Maps arbitrary parametric EQ filters (freqHz, gainDb) into HORUS's 10-band ISO graphic EQ
     * (31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz) with safe negative headroom preamp.
     */
    fun mapFiltersTo10Band(
        filters: List<Pair<Float, Float>>,
        explicitPreampDb: Float? = null,
    ): Pair<Float, FloatArray> {
        val centers = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
        val bands = FloatArray(10)
        for ((freq, gain) in filters) {
            if (!freq.isFinite() || !gain.isFinite() || freq <= 0f) continue
            var bestIdx = 0
            var bestDist = Float.MAX_VALUE
            for (i in centers.indices) {
                val dist = abs(kotlin.math.ln(freq / centers[i]))
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = i
                }
            }
            bands[bestIdx] = (bands[bestIdx] + gain).coerceIn(-12.0f, 12.0f)
        }
        val maxPos = bands.maxOrNull()?.coerceAtLeast(0.0f) ?: 0.0f
        val safePreamp = (explicitPreampDb ?: -maxPos).coerceIn(-12.0f, 0.0f)
        return safePreamp to bands
    }
}
