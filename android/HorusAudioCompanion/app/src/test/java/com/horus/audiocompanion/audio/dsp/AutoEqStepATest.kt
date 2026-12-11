package com.horus.audiocompanion.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AutoEqStepATest {
    private val sample = """
        Preamp: -6.2 dB
        Filter 1: ON LSC Fc 105 Hz Gain 3.0 dB Q 0.70
        Filter 2: ON PK Fc 1000 Hz Gain 6.0 dB Q 1.00
        Filter 3: OFF PK Fc 3000 Hz Gain 2.0 dB Q 2.00
        Filter 4: ON HSC Fc 10000 Hz Gain -2.0 dB Q 0.70
    """.trimIndent()

    private fun ok(r: ParametricImportResult) = r as ParametricImportResult.Success

    @Test
    fun importer_parsesStandardAutoEqTextAsUserOrigin() {
        val res = ok(ParametricEqImporter.parse(sample, "My Test Headphones", "ParametricEQ.txt"))
        val p = res.profile
        assertEquals("user", p.profileOrigin)
        assertEquals(-6.2f, p.preampDb, 1e-3f)
        assertEquals(3, p.parametricFilters.size)
        assertEquals(1, res.ignoredOffFilters)
        assertEquals(10, p.eq10BandDb.size)
        assertEquals(6.0f, p.eq10BandDb[5], 0.3f)          // 1 kHz peaking band
        assertTrue(p.eq10BandDb[0] > 2.0f)                  // low shelf reaches 31 Hz
        assertTrue(p.eq10BandDb[9] < -1.0f)                 // high shelf cut at 16 kHz
        assertTrue(p.isApplicableByPolicy)
    }

    @Test
    fun importer_rejectsMalformedUnsupportedAndOutOfRange() {
        fun bad(t: String) = ParametricEqImporter.parse(t, "X Device", "f") is ParametricImportResult.Failure
        assertTrue(bad("garbage line"))
        assertTrue(bad("Filter 1: ON LP Fc 1000 Hz Q 0.7"))
        assertTrue(bad("Filter 1: ON PK Fc 1000 Hz Gain 40 dB Q 1"))
        assertTrue(bad("Filter 1: ON PK Fc 5 Hz Gain 1 dB Q 1"))
        assertTrue(bad("Preamp: -3 dB"))
        assertTrue(ParametricEqImporter.parse(sample, "  ", "f") is ParametricImportResult.Failure)
    }

    @Test
    fun missingPreamp_derivesNegativeHeadroomFromPositivePeak() {
        val p = ok(ParametricEqImporter.parse("Filter 1: ON PK Fc 1000 Hz Gain 5 dB Q 1", "Head Phone Z", "f")).profile
        assertTrue(p.preampDb < -3.0f)
    }

    @Test
    fun userStore_roundTripsThroughValidatingParser() {
        val dir = Files.createTempDirectory("horus_autoeq").toFile()
        try {
            val store = AutoEqUserProfileStore(java.io.File(dir, "autoeq_user_profiles.json"))
            val p = ok(ParametricEqImporter.parse(sample, "My Test Headphones", "ParametricEQ.txt")).profile
            store.upsert(p)
            store.upsert(p) // idempotent upsert
            val loaded = store.load()
            assertEquals(1, loaded.size)
            assertEquals("user", loaded.single().profileOrigin)
            assertEquals(p.modelId, loaded.single().modelId)
            assertEquals(p.eq10BandDb[5], loaded.single().eq10BandDb[5], 0.01f)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun controllerWith(vararg profiles: AutoEqDeviceProfile) =
        AutoEqConnectionController { AutoEqMatcher(profiles.toList()) }

    private fun userProfile(name: String) =
        ok(ParametricEqImporter.parse(sample, name, "ParametricEQ.txt")).profile

    @Test
    fun connectApplies_idempotent_disconnectResetsToFlat() {
        val c = controllerWith(userProfile("My Test Headphones"))
        val a = c.onConnectionChanged(true, "My Test Headphones", null)
        assertTrue(a is AutoEqDecision.Apply)
        assertEquals(0.0f, (a as AutoEqDecision.Apply).digitalGainDb, 0f)
        assertEquals(AutoEqDecision.NoChange, c.onConnectionChanged(true, "My Test Headphones", null))
        val r = c.onConnectionChanged(false, "My Test Headphones", null)
        assertTrue(r is AutoEqDecision.Reset)
        assertEquals(AutoEqDecision.NoChange, c.onConnectionChanged(false, null, null)) // nothing to reset twice
        assertNull(c.activeModelId)
    }

    @Test
    fun unknownDevice_orExperimentalProfile_isNeverApplied() {
        val exp = userProfile("Exp Headphones").copy(profileOrigin = "experimental")
        val c = controllerWith(exp)
        assertTrue(c.onConnectionChanged(true, "Exp Headphones", null) is AutoEqDecision.Rejected)
        assertTrue(c.onConnectionChanged(true, "Totally Other Buds", null) is AutoEqDecision.Rejected)
    }

    @Test
    fun deviceSwitchToUnmatched_resetsPreviouslyAppliedProfile() {
        val c = controllerWith(userProfile("My Test Headphones"))
        c.onConnectionChanged(true, "My Test Headphones", null)
        assertTrue(c.onConnectionChanged(true, "Some Other Speaker", null) is AutoEqDecision.Reset)
    }

    @Test
    fun nameContainsMatch_belowConfidenceThreshold_isRejected() {
        val c = controllerWith(userProfile("My Test Headphones"))
        // Substring-only match yields confidence 70 (< 90) so it must not auto-apply.
        assertTrue(c.onConnectionChanged(true, "My Test Headphones Case Left", null) is AutoEqDecision.Rejected)
    }
}
