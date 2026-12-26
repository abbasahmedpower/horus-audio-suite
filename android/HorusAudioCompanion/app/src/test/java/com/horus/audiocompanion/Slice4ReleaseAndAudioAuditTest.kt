package com.horus.audiocompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Slice 4 Regression & Release-Hardening Audit:
 * - HORUS-AUD-001: Verifies single-owner BroadcastReceiver registration for
 *   ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION (HorusPlaybackService only; HorusSessionBrain no-op).
 * - HORUS-REL-001: Verifies targeted R8 -keep rules for ONNX Runtime and LiteRT JNI classes.
 * - QuickBoost scope copy: Verifies volume_boost_scope_tag matches 0..+30 dB digital gain in EN/AR.
 */
class Slice4ReleaseAndAudioAuditTest {

    private fun appDir(): File {
        val candidates = listOf(File("."), File("app"))
        return candidates.first { File(it, "src/main/AndroidManifest.xml").exists() }
    }

    @Test
    fun horusAud001_audioEffectSessionReceiverHasSingleOwnerAndPolicyIntact() {
        val javaRoot = File(appDir(), "src/main/java")
        val registeringFiles = javaRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText(Charsets.UTF_8)
                text.contains("addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)") ||
                    text.contains("IntentFilter(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)")
            }
            .map { it.name }
            .toList()

        assertEquals(
            "Exactly one production component must register ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION",
            listOf("HorusPlaybackService.kt"),
            registeringFiles,
        )

        val sessionBrainSrc = File(javaRoot, "com/horus/audiocompanion/audio/HorusSessionBrain.kt").readText(Charsets.UTF_8)
        assertTrue(
            "HorusSessionBrain must delegate external AudioEffect BroadcastReceiver ownership (no-op lambda)",
            sessionBrainSrc.contains("registerEffectReceiver = {}"),
        )

        val serviceSrc = File(javaRoot, "com/horus/audiocompanion/service/HorusPlaybackService.kt").readText(Charsets.UTF_8)
        assertTrue(
            "HorusPlaybackService must preserve HorusMediaSessionAccessPolicy",
            serviceSrc.contains("HorusMediaSessionAccessPolicy"),
        )
    }

    @Test
    fun horusRel001_proguardRulesKeepOnnxRuntimeAndLiteRtJniContracts() {
        val proguard = File(appDir(), "proguard-rules.pro").readText(Charsets.UTF_8)
        assertTrue("Missing ONNX Runtime OrtEnvironment keep rule", proguard.contains("-keep class ai.onnxruntime.OrtEnvironment"))
        assertTrue("Missing ONNX Runtime OrtSession keep rule", proguard.contains("-keep class ai.onnxruntime.OrtSession"))
        assertTrue("Missing ONNX Runtime ValueInfo JNI keep rule", proguard.contains("-keep class ai.onnxruntime.ValueInfo"))
        assertTrue("Missing ONNX Runtime OnnxTensor keep rule", proguard.contains("-keep class ai.onnxruntime.OnnxTensor"))
        assertTrue("Missing LiteRT TensorFlowLite JNI keep rule", proguard.contains("-keep class org.tensorflow.lite.TensorFlowLite"))
        assertTrue("Missing LiteRT NativeInterpreterWrapper JNI keep rule", proguard.contains("-keep class org.tensorflow.lite.NativeInterpreterWrapper"))
        assertTrue("Missing LiteRT Interpreter keep rule", proguard.contains("-keep class org.tensorflow.lite.Interpreter"))
        assertFalse("Must not use blanket app-wide package keep", proguard.contains("-keep class com.horus.audiocompanion.** { *; }"))
    }

    @Test
    fun quickBoostScopeTag_matches0To30DbDigitalGainInEnAndArWithoutSplClaims() {
        val enLine = File(appDir(), "src/main/res/values/strings.xml")
            .readLines(Charsets.UTF_8)
            .first { it.contains("name=\"volume_boost_scope_tag\"") }
        val arLine = File(appDir(), "src/main/res/values-ar/strings.xml")
            .readLines(Charsets.UTF_8)
            .first { it.contains("name=\"volume_boost_scope_tag\"") }

        assertTrue("EN scope tag must reflect 0..+30 dB", enLine.contains("0..+30 dB"))
        assertTrue("AR scope tag must reflect 0..+30 dB", arLine.contains("0..+30 dB"))
        assertFalse("EN scope tag must not contain stale +64 dB", enLine.contains("+64 dB"))
        assertFalse("AR scope tag must not contain stale +64 dB", arLine.contains("+64 dB"))
        assertFalse("EN scope tag must not imply acoustic SPL", enLine.contains("SPL", ignoreCase = true))
        assertFalse("AR scope tag must not imply acoustic SPL", arLine.contains("SPL", ignoreCase = true))
    }
}
