package com.horus.audiocompanion

import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import com.horus.audiocompanion.audio.boost.HorusBoostPolicy
import com.horus.audiocompanion.audio.boost.RequestedBoostIntensity
import com.horus.audiocompanion.bluetooth.FastPairDecoder
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * Task 2 Cross-Language Parity Test:
 * Runs the EXACT same canonical vectors (`tests/fixtures/core_parity_vectors.json`)
 * executed by Rust (`horus-dsp`) and Python (`test_cross_language_parity.py`) on Kotlin.
 */
class CrossLanguageParityTest {

    private fun repoRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(cwd, cwd.parentFile, cwd.parentFile?.parentFile, cwd.parentFile?.parentFile?.parentFile)
        return candidates.firstOrNull { it != null && File(it, "tests/fixtures/core_parity_vectors.json").exists() }
            ?: error("Could not locate repo root from ${cwd.absolutePath}")
    }

    @Test
    fun canonicalCoreParityVectors_matchKotlinImplementationsExactly() {
        val file = File(repoRoot(), "tests/fixtures/core_parity_vectors.json")
        assertTrue(file.exists())
        val root = HorusMiniJson.parse(file.readText(Charsets.UTF_8)) as Map<*, *>

        // 1) Gain policy vectors
        val gainVectors = root["gain_policy_vectors"] as List<*>
        for (item in gainVectors) {
            val v = item as Map<*, *>
            val tier = BoostPolicyTier.valueOf(v["tier"].toString())
            val backend = AudioEffectBackend.valueOf(v["backend"].toString())
            val reqDb = (v["requested_db"] as Number).toFloat()
            val expDb = (v["expected_clamped_db"] as Number).toFloat()
            val expMb = (v["expected_millibels"] as Number).toInt()
            val expWarn = (v["expected_warning_tier_db"] as? Number)?.toInt()

            assertEquals(expDb, HorusBoostPolicy.clampGainDbFor(reqDb, tier, backend).db, 0.001f)
            assertEquals(expMb, HorusBoostPolicy.dbToMillibelsFor(reqDb, tier, backend).millibels)
            assertEquals(expWarn, HorusBoostPolicy.requiredWarningTier(reqDb))
        }

        // 2) Intensity mapping vectors
        val intensityVectors = root["intensity_mapping_vectors"] as List<*>
        for (item in intensityVectors) {
            val v = item as Map<*, *>
            val pct = (v["percent"] as Number).toInt()
            val tier = BoostPolicyTier.valueOf(v["tier"].toString())
            val expDb = (v["expected_db"] as Number).toFloat()
            assertEquals(expDb, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(pct), tier).db, 0.001f)
        }

        // 3) Limiter math vectors
        val limiterVectors = root["limiter_math_vectors"] as List<*>
        for (item in limiterVectors) {
            val v = item as Map<*, *>
            val ceilingDb = (v["ceiling_dbtp"] as Number).toDouble().coerceAtMost(HorusBoostPolicy.LIMITER_CEILING_DBTP.toDouble())
            val input = (v["input_linear"] as Number).toDouble()
            val expCeiling = (v["expected_ceiling_linear"] as Number).toDouble()
            val expOut = (v["expected_output_linear"] as Number).toDouble()
            val actualCeiling = 10.0.pow(ceilingDb / 20.0)
            assertEquals(expCeiling, actualCeiling, 1e-5)
            assertEquals(expOut, input.coerceIn(-actualCeiling, actualCeiling), 1e-5)
        }

        // 4) Fast Pair decoding vectors
        val fpVectors = root["fast_pair_vectors"] as List<*>
        for (item in fpVectors) {
            val v = item as Map<*, *>
            val bytes = v["raw_hex"].toString().trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
            val decoded = FastPairDecoder.decode(bytes)
            assertEquals(v["expected_status"].toString(), decoded.status.name)
            assertEquals((v["expected_left"] as? Number)?.toInt(), decoded.left?.levelPercent)
            assertEquals((v["expected_right"] as? Number)?.toInt(), decoded.right?.levelPercent)
            assertEquals((v["expected_case"] as? Number)?.toInt(), decoded.caseSlot?.levelPercent)
            assertEquals(v["expected_lid_event"].toString(), decoded.lidEvent.name)
            assertEquals(v["expected_model_id"]?.toString(), decoded.modelIdHex)
        }
    }
}
