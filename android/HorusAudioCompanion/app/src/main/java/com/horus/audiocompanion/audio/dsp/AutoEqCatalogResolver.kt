package com.horus.audiocompanion.audio.dsp

import android.content.Context
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import java.security.MessageDigest
import java.util.Locale

/**
 * Conservative AutoEQ catalog loader/resolver (pure-JVM parser + thin Android asset loader).
 *
 * Resolving a profile does NOT prove its curve is acoustically measured or suits the user's fit/seal.
 * Callers MUST check [AutoEqDeviceProfile.isApplicableByPolicy] and [AutoEqMatch.confidence] before applying.
 */
data class ParametricBand(val type: String, val freqHz: Float, val gainDb: Float, val q: Float)

data class AutoEqDeviceProfile(
    val modelId: String,
    val brand: String,
    val displayName: String,
    val formFactor: String,
    val profileOrigin: String,
    val source: String?,
    val sourceLicense: String?,
    val matchPatterns: List<String>,
    val fastPairModelIds: List<String>,
    val preampDb: Float,
    val eq10BandDb: List<Float>,
    val parametricFilters: List<ParametricBand>,
) {
    /** Only provenance-documented origins may be auto-applied; experimental/preset curves need explicit user opt-in. */
    val isApplicableByPolicy: Boolean
        get() = profileOrigin in AUTO_APPLY_ORIGINS && !source.isNullOrBlank() && !sourceLicense.isNullOrBlank()

    companion object {
        val AUTO_APPLY_ORIGINS = setOf("measured", "community", "manufacturer", "user")
    }
}

enum class MatchEvidence { FAST_PAIR_ID, EXACT_ALIAS, NAME_CONTAINS }

data class AutoEqMatch(
    val profile: AutoEqDeviceProfile,
    val evidence: MatchEvidence,
    /** Deterministic heuristic score, not a statistical probability. */
    val confidence: Int,
)

sealed class CatalogResult {
    data class Loaded(val profiles: List<AutoEqDeviceProfile>, val sha256: String) : CatalogResult()
    data class Invalid(val reason: String) : CatalogResult()
}

object AutoEqCatalogParser {
    private val ORIGINS = setOf(
        "measured", "community", "manufacturer", "user", "experimental",
        "acoustic_compensation_preset", "autoeq_target_compensation",
    )
    private val FORM_FACTORS = setOf("in_ear", "over_ear", "on_ear", "unknown")

    fun parse(raw: String): CatalogResult = try {
        val root = HorusMiniJson.parse(raw) as? Map<*, *> ?: error("Root must be an object")
        require(root["schema_version"]?.toString() == "1.0.0") { "Unsupported schema_version" }
        val array = root["profiles"] as? List<*> ?: error("profiles missing")
        val ids = HashSet<String>()
        val fpIds = HashSet<String>()
        val out = ArrayList<AutoEqDeviceProfile>(array.size)
        for (item in array) {
            val p = parseProfile(item as? Map<*, *> ?: error("profile must be an object"))
            require(ids.add(p.modelId)) { "Duplicate model_id: ${p.modelId}" }
            p.fastPairModelIds.forEach { id ->
                val n = normalizeFastPair(id) ?: error("Invalid Fast Pair ID in ${p.modelId}")
                require(fpIds.add(n)) { "Duplicate Fast Pair ID: $n" }
            }
            out += p
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        CatalogResult.Loaded(out.toList(), hash)
    } catch (e: Exception) {
        CatalogResult.Invalid(e.message ?: e.javaClass.simpleName)
    }

    private fun parseProfile(o: Map<*, *>): AutoEqDeviceProfile {
        fun str(k: String) = o[k]?.toString()?.trim().orEmpty()
        fun num(k: String) = (o[k] as? Number)?.toFloat() ?: error("Missing number $k")
        val modelId = str("model_id")
        require(modelId.isNotEmpty() && str("brand").isNotEmpty() && str("display_name").isNotEmpty())
        require(str("form_factor") in FORM_FACTORS) { "Bad form_factor for $modelId" }
        val origin = str("profile_origin")
        require(origin in ORIGINS) { "Unknown profile_origin '$origin' for $modelId" }

        val patterns = (o["match_patterns"] as? List<*>).orEmpty().map { it.toString().trim() }
            .filter { it.isNotEmpty() }.distinctBy(::normalizeName)
        require(patterns.isNotEmpty()) { "No match patterns for $modelId" }
        val fp = (o["fast_pair_model_ids"] as? List<*>).orEmpty().map { it.toString().trim() }.filter { it.isNotEmpty() }

        val preamp = num("preamp_db")
        require(preamp.isFinite() && preamp in -30f..12f) { "Invalid preamp for $modelId" }
        val eq = (o["eq_10_band_db"] as? List<*>).orEmpty().map { (it as? Number)?.toFloat() ?: Float.NaN }
        require(eq.size == 10) { "Expected 10 EQ bands for $modelId" }
        require(eq.all { it.isFinite() && it in -24f..12f }) { "EQ gain out of range for $modelId" }

        val filters = (o["parametric_filters"] as? List<*>).orEmpty().map { raw ->
            val f = raw as? Map<*, *> ?: error("filter must be an object")
            val type = f["type"]?.toString()?.uppercase(Locale.ROOT).orEmpty()
            val freq = (f["freq_hz"] as? Number)?.toFloat() ?: Float.NaN
            val gain = (f["gain_db"] as? Number)?.toFloat() ?: Float.NaN
            val q = (f["q"] as? Number)?.toFloat() ?: Float.NaN
            require(type in setOf("PK", "LS", "HS")) { "Unsupported filter type $type" }
            require(freq.isFinite() && freq in 20f..24000f) { "Invalid frequency for $modelId" }
            require(gain.isFinite() && gain in -24f..12f) { "Invalid filter gain for $modelId" }
            require(q.isFinite() && q in 0.1f..10f) { "Invalid Q for $modelId" }
            ParametricBand(type, freq, gain, q)
        }
        return AutoEqDeviceProfile(
            modelId, str("brand"), str("display_name"), str("form_factor"), origin,
            str("source").takeIf { it.isNotBlank() }, str("source_license").takeIf { it.isNotBlank() },
            patterns, fp, preamp, eq, filters,
        )
    }

    fun normalizeName(value: String?): String =
        value.orEmpty().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()

    fun normalizeFastPair(value: String?): String? {
        val cleaned = value.orEmpty().trim().lowercase(Locale.ROOT).removePrefix("0x").replace(Regex("[^0-9a-f]"), "")
        return cleaned.takeIf { it.length in 4..12 && it.length % 2 == 0 }
    }
}

class AutoEqMatcher(private val profiles: List<AutoEqDeviceProfile>) {
    fun resolve(bluetoothName: String?, fastPairModelId: String? = null): AutoEqMatch? {
        if (profiles.isEmpty()) return null
        val fp = AutoEqCatalogParser.normalizeFastPair(fastPairModelId)
        if (fp != null) {
            val m = profiles.filter { p -> p.fastPairModelIds.any { AutoEqCatalogParser.normalizeFastPair(it) == fp } }
            if (m.size == 1) return AutoEqMatch(m.single(), MatchEvidence.FAST_PAIR_ID, 100)
            if (m.size > 1) return null
        }
        val name = AutoEqCatalogParser.normalizeName(bluetoothName)
        if (name.isBlank()) return null
        val scored = profiles.flatMap { profile ->
            profile.matchPatterns.mapNotNull { raw ->
                val alias = AutoEqCatalogParser.normalizeName(raw)
                when {
                    alias.isBlank() -> null
                    name == alias -> Triple(profile, MatchEvidence.EXACT_ALIAS, 95)
                    alias.length >= 8 && name.contains(alias) -> Triple(profile, MatchEvidence.NAME_CONTAINS, 70)
                    else -> null
                }
            }
        }.sortedByDescending { it.third }
        if (scored.isEmpty()) return null
        val best = scored.first().third
        val top = scored.filter { it.third == best }.distinctBy { it.first.modelId }
        if (top.size != 1) return null // ambiguous identity
        return AutoEqMatch(top.single().first, top.single().second, best)
    }
}

class AutoEqCatalogResolver(private val context: Context) {
    @Volatile private var cache: CatalogResult? = null

    /** Call after importing a user profile so the next resolve sees it. */
    fun invalidate() { cache = null }

    private fun catalog(): CatalogResult = cache ?: synchronized(this) { cache ?: loadMerged().also { cache = it } }

    private fun loadMerged(): CatalogResult {
        val bundled = runCatching {
            context.assets.open("autoeq_profiles.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.map(AutoEqCatalogParser::parse).getOrElse { CatalogResult.Invalid(it.message ?: "asset unreadable") }
        if (bundled !is CatalogResult.Loaded) return bundled
        val user = runCatching {
            AutoEqUserProfileStore(java.io.File(context.filesDir, "autoeq_user_profiles.json")).load()
        }.getOrDefault(emptyList())
        val merged = bundled.profiles + user.filter { u -> bundled.profiles.none { it.modelId == u.modelId } }
        return bundled.copy(profiles = merged)
    }

    fun catalogStatus(): CatalogResult = catalog()
    fun allProfiles(): List<AutoEqDeviceProfile> = (catalog() as? CatalogResult.Loaded)?.profiles.orEmpty()
    fun matcher(): AutoEqMatcher = AutoEqMatcher(allProfiles())
    fun resolve(bluetoothName: String?, fastPairModelId: String? = null): AutoEqMatch? =
        matcher().resolve(bluetoothName, fastPairModelId)
}
