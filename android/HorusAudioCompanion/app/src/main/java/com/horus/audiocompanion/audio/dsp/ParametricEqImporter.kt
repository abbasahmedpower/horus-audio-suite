package com.horus.audiocompanion.audio.dsp

import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

sealed class ParametricImportResult {
    data class Success(val profile: AutoEqDeviceProfile, val ignoredOffFilters: Int) : ParametricImportResult()
    data class Failure(val reason: String) : ParametricImportResult()
}

/**
 * Parses a standard AutoEQ `ParametricEQ.txt` (`Preamp: -6.2 dB` / `Filter 1: ON PK Fc 31 Hz Gain 2.5 dB Q 1.41`)
 * into an `origin = "user"` profile. The 10-band graphic curve is an APPROXIMATION computed by summing the
 * RBJ biquad magnitude responses at the HORUS band centres (48 kHz), clamped to the DSP's +/-12 dB range.
 */
object ParametricEqImporter {
    private val BANDS_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    private const val SAMPLE_RATE = 48_000.0
    private val PREAMP_RE = Regex("""^\s*Preamp\s*:\s*(-?\d+(?:\.\d+)?)\s*dB\s*$""", RegexOption.IGNORE_CASE)
    private val FILTER_RE = Regex(
        """^\s*Filter\s*\d*\s*:\s*(ON|OFF)\s+([A-Za-z]+)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz(?:\s+Gain\s+(-?\d+(?:\.\d+)?)\s*dB)?(?:\s+Q\s+(\d+(?:\.\d+)?))?\s*$""",
        RegexOption.IGNORE_CASE,
    )

    private fun canonicalType(raw: String): String? = when (raw.uppercase(Locale.ROOT)) {
        "PK", "PEQ" -> "PK"
        "LS", "LSC" -> "LS"
        "HS", "HSC" -> "HS"
        else -> null
    }

    fun parse(text: String, deviceName: String, sourceLabel: String): ParametricImportResult {
        val name = deviceName.trim()
        if (name.isEmpty()) return ParametricImportResult.Failure("Device name is required to match the profile")
        if (text.length > 64 * 1024) return ParametricImportResult.Failure("File too large")

        var preamp: Float? = null
        val filters = ArrayList<ParametricBand>()
        var off = 0
        for ((idx, line) in text.lineSequence().withIndex()) {
            if (line.isBlank()) continue
            val pm = PREAMP_RE.matchEntire(line)
            if (pm != null) {
                preamp = pm.groupValues[1].toFloat()
                continue
            }
            val m = FILTER_RE.matchEntire(line)
                ?: return ParametricImportResult.Failure("Unrecognized line ${idx + 1}")
            if (m.groupValues[1].equals("OFF", ignoreCase = true)) { off++; continue }
            val type = canonicalType(m.groupValues[2])
                ?: return ParametricImportResult.Failure("Unsupported filter type '${m.groupValues[2]}' on line ${idx + 1}")
            val fc = m.groupValues[3].toFloat()
            val gain = m.groupValues[4].ifEmpty { "0" }.toFloat()
            val q = m.groupValues[5].ifEmpty { "0.707" }.toFloat()
            if (fc !in 20f..24000f) return ParametricImportResult.Failure("Frequency out of range on line ${idx + 1}")
            if (gain !in -24f..12f) return ParametricImportResult.Failure("Gain out of range on line ${idx + 1}")
            if (q !in 0.1f..10f) return ParametricImportResult.Failure("Q out of range on line ${idx + 1}")
            filters += ParametricBand(type, fc, gain, q)
        }
        if (filters.isEmpty()) return ParametricImportResult.Failure("No enabled filters found")
        if (filters.size > 32) return ParametricImportResult.Failure("Too many filters (max 32)")

        val bands = BANDS_HZ.map { f -> approximateResponseDb(filters, f).coerceIn(-12f, 12f) }
        val peak = max(0f, bands.maxOrNull() ?: 0f)
        val resolvedPreamp = (preamp ?: -peak).coerceIn(-30f, 12f)
        val id = "user:" + name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_')
        val profile = AutoEqDeviceProfile(
            modelId = id,
            brand = "User",
            displayName = name,
            formFactor = "unknown",
            profileOrigin = "user",
            source = "user-import:" + sourceLabel.trim().ifEmpty { "ParametricEQ.txt" },
            sourceLicense = "user-provided",
            matchPatterns = listOf(name),
            fastPairModelIds = emptyList(),
            preampDb = resolvedPreamp,
            eq10BandDb = bands,
            parametricFilters = filters,
        )
        return ParametricImportResult.Success(profile, off)
    }

    internal fun approximateResponseDb(filters: List<ParametricBand>, freqHz: Float): Float {
        var total = 0.0
        for (f in filters) total += biquadMagnitudeDb(f, freqHz.toDouble())
        return total.toFloat()
    }

    private fun biquadMagnitudeDb(f: ParametricBand, freq: Double): Double {
        val a = Math.pow(10.0, f.gainDb / 40.0)
        val w0 = 2.0 * PI * f.freqHz / SAMPLE_RATE
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * f.q)
        val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
        when (f.type) {
            "LS" -> {
                val s = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1) - (a - 1) * cosW + s); b1 = 2 * a * ((a - 1) - (a + 1) * cosW)
                b2 = a * ((a + 1) - (a - 1) * cosW - s)
                a0 = (a + 1) + (a - 1) * cosW + s; a1 = -2 * ((a - 1) + (a + 1) * cosW); a2 = (a + 1) + (a - 1) * cosW - s
            }
            "HS" -> {
                val s = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1) + (a - 1) * cosW + s); b1 = -2 * a * ((a - 1) + (a + 1) * cosW)
                b2 = a * ((a + 1) + (a - 1) * cosW - s)
                a0 = (a + 1) - (a - 1) * cosW + s; a1 = 2 * ((a - 1) - (a + 1) * cosW); a2 = (a + 1) - (a - 1) * cosW - s
            }
            else -> {
                b0 = 1 + alpha * a; b1 = -2 * cosW; b2 = 1 - alpha * a
                a0 = 1 + alpha / a; a1 = -2 * cosW; a2 = 1 - alpha / a
            }
        }
        val w = 2.0 * PI * freq / SAMPLE_RATE
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val nr = b0 + b1 * c1 + b2 * c2; val ni = -(b1 * s1 + b2 * s2)
        val dr = a0 + a1 * c1 + a2 * c2; val di = -(a1 * s1 + a2 * s2)
        return 10.0 * log10((nr * nr + ni * ni) / (dr * dr + di * di))
    }
}

/** Persists user-imported profiles to `filesDir/autoeq_user_profiles.json` (same schema as the bundled catalog). */
class AutoEqUserProfileStore(private val file: File) {
    fun load(): List<AutoEqDeviceProfile> {
        if (!file.exists()) return emptyList()
        return (AutoEqCatalogParser.parse(file.readText(Charsets.UTF_8)) as? CatalogResult.Loaded)?.profiles.orEmpty()
    }

    fun upsert(profile: AutoEqDeviceProfile) {
        val next = load().filterNot { it.modelId == profile.modelId } + profile
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encode(next), Charsets.UTF_8)
        if (file.exists()) file.delete()
        check(tmp.renameTo(file)) { "Could not persist user AutoEQ profile" }
    }

    companion object {
        private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
        private fun f(v: Float) = String.format(Locale.US, "%.3f", v)

        fun encode(profiles: List<AutoEqDeviceProfile>): String {
            val items = profiles.joinToString(",") { p ->
                val filters = p.parametricFilters.joinToString(",") {
                    """{"type":"${it.type}","freq_hz":${f(it.freqHz)},"gain_db":${f(it.gainDb)},"q":${f(it.q)}}"""
                }
                """{"model_id":"${esc(p.modelId)}","brand":"${esc(p.brand)}","display_name":"${esc(p.displayName)}",""" +
                    """"form_factor":"${p.formFactor}","profile_origin":"${p.profileOrigin}",""" +
                    """"source":"${esc(p.source.orEmpty())}","source_license":"${esc(p.sourceLicense.orEmpty())}",""" +
                    """"match_patterns":[${p.matchPatterns.joinToString(",") { "\"${esc(it)}\"" }}],"fast_pair_model_ids":[],""" +
                    """"preamp_db":${f(p.preampDb)},"eq_10_band_db":[${p.eq10BandDb.joinToString(",") { f(it) }}],""" +
                    """"parametric_filters":[$filters]}"""
            }
            return """{"schema_version":"1.0.0","profiles":[$items]}"""
        }
    }
}
