package com.horus.audiocompanion.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AutoEqCatalogResolverTest {
    private fun profileJson(
        id: String,
        origin: String = "measured",
        fp: String = "[]",
        patterns: String = "[\"acme studio one\"]",
        source: String = "\"https://example.org/m\"",
        eq: String = "[0,0,0,0,0,0,0,0,0,0]",
        preamp: String = "-3.0",
    ) = """{"model_id":"$id","brand":"Acme","display_name":"Acme $id","form_factor":"in_ear","profile_origin":"$origin",
        "source":$source,"source_license":"CC-BY-4.0","match_patterns":$patterns,"fast_pair_model_ids":$fp,
        "preamp_db":$preamp,"eq_10_band_db":$eq,"parametric_filters":[{"type":"PK","freq_hz":1000,"gain_db":1.0,"q":1.0}]}"""

    private fun catalog(vararg profiles: String) =
        """{"schema_version":"1.0.0","profiles":[${profiles.joinToString(",")}]}"""

    private fun loaded(raw: String) = AutoEqCatalogParser.parse(raw) as CatalogResult.Loaded

    @Test
    fun bundledAsset_isValidAndNeverShipsUnverifiedCurves() {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "app/src/main/assets/autoeq_profiles.json").exists() &&
            !File(dir, "src/main/assets/autoeq_profiles.json").exists()) dir = dir.parentFile
        val f = File(dir, "app/src/main/assets/autoeq_profiles.json").takeIf { it.exists() }
            ?: File(dir, "src/main/assets/autoeq_profiles.json")
        val res = loaded(f.readText())
        res.profiles.forEach { assertTrue("${it.modelId} lacks provenance", it.isApplicableByPolicy || it.profileOrigin == "experimental") }
        assertEquals(64, res.sha256.length)
    }

    @Test
    fun rejectsDuplicatesBadBandCountAndNonFinite() {
        assertTrue(AutoEqCatalogParser.parse(catalog(profileJson("A"), profileJson("A"))) is CatalogResult.Invalid)
        assertTrue(AutoEqCatalogParser.parse(catalog(profileJson("A", eq = "[0,0,0]"))) is CatalogResult.Invalid)
        assertTrue(AutoEqCatalogParser.parse(catalog(profileJson("A", preamp = "-99"))) is CatalogResult.Invalid)
        assertTrue(AutoEqCatalogParser.parse(catalog(profileJson("A", origin = "magic"))) is CatalogResult.Invalid)
        assertTrue(AutoEqCatalogParser.parse("""{"schema_version":"9"}""") is CatalogResult.Invalid)
        assertTrue(AutoEqCatalogParser.parse("not json") is CatalogResult.Invalid)
    }

    @Test
    fun fastPairMatchBeatsNameAndAmbiguityIsRejected() {
        val a = profileJson("A", fp = "[\"0x08C750\"]", patterns = "[\"acme alpha buds\"]")
        val b = profileJson("B", patterns = "[\"acme alpha buds pro\"]")
        val m = AutoEqMatcher(loaded(catalog(a, b)).profiles)
        assertEquals(MatchEvidence.FAST_PAIR_ID, m.resolve("whatever", "08c750")!!.evidence)
        assertEquals(100, m.resolve(null, "0x08c750")!!.confidence)
        assertEquals(MatchEvidence.EXACT_ALIAS, m.resolve("Acme Alpha Buds Pro")!!.evidence)

        val c = profileJson("C", patterns = "[\"shared headphone x\"]")
        val d = profileJson("D", patterns = "[\"shared headphone x\"]")
        assertNull(AutoEqMatcher(loaded(catalog(c, d)).profiles).resolve("Shared Headphone X"))
    }

    @Test
    fun shortOrGenericNamesNeverMatchBySubstring() {
        val p = profileJson("A", patterns = "[\"buds\"]")
        val m = AutoEqMatcher(loaded(catalog(p)).profiles)
        assertNull(m.resolve("My buds case"))
        assertNotNull(m.resolve("Buds"))
        assertNull(m.resolve(""))
        assertNull(m.resolve(null))
    }

    @Test
    fun experimentalOrSourcelessProfilesAreNotAutoApplicable() {
        val exp = loaded(catalog(profileJson("E", origin = "experimental"))).profiles.single()
        assertFalse(exp.isApplicableByPolicy)
        val noSrc = loaded(catalog(profileJson("N", source = "null"))).profiles.single()
        assertFalse(noSrc.isApplicableByPolicy)
        assertTrue(loaded(catalog(profileJson("M"))).profiles.single().isApplicableByPolicy)
    }
}
