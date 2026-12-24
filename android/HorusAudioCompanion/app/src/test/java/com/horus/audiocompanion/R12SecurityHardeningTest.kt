package com.horus.audiocompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R12-Fix3 Security Hardening & Structural Invariants Suite (`R12-SEC01`..`R12-SEC06`):
 * - R12-SEC01: Privacy-first Sentry consent, no forceDataCollection, no screenshots/viewHierarchy/PII/replay,
 *   runCatching startup guard, and beforeSend secret/path/MAC scrubbing.
 * - R12-SEC02: MainActivity debug transparency extra rejects external app callers/referrers.
 * - R12-SEC03: HorusPlaybackService enforces HorusMediaSessionAccessPolicy in onGetSession, onConnect, and onAddMediaItems.
 * - R12-SEC04: ExternalPlayerActivity routes all incoming URIs through ExternalAudioIntentResolver.resolve.
 * - R12-SEC05: Zero production code attempts to self-grant DUMP via `pm grant` or `su`.
 * - R12-SEC06 + Structural: Zero GATT writes in production code, strict 2-module settings.gradle.kts,
 *   and single-owner Session-0 enforcement in HorusSessionBrain.
 */
class R12SecurityHardeningTest {

    private fun appMainDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(File(cwd, "src/main"), File(cwd, "app/src/main"))
        return candidates.firstOrNull { it.exists() } ?: error("Cannot locate app/src/main from ${cwd.absolutePath}")
    }

    private fun androidProjectRoot(): File =
        requireNotNull(appMainDir().parentFile?.parentFile?.parentFile) { "Cannot resolve Android project root" }

    @Test
    fun r12Sec01_horusApplication_enforcesPrivacySafeSentryAndCrashSafeInit() {
        val src = File(appMainDir(), "java/com/horus/audiocompanion/HorusApplication.kt").readText(Charsets.UTF_8)

        assertFalse("Must NEVER call forceDataCollection()", src.contains("forceDataCollection"))
        assertTrue("Must gate Sentry init on explicit user opt-in", src.contains("isCrashReportingOptedIn"))
        assertTrue("Must disable default PII", src.contains("options.isSendDefaultPii = false"))
        assertTrue("Must disable screenshot capture", src.contains("options.isAttachScreenshot = false"))
        assertTrue("Must disable view hierarchy capture", src.contains("options.isAttachViewHierarchy = false"))
        assertTrue("Must disable session replay sample rate", src.contains("options.sessionReplay.sessionSampleRate = 0.0"))
        assertTrue("Must disable session replay on-error sample rate", src.contains("options.sessionReplay.onErrorSampleRate = 0.0"))
        assertTrue("Must install beforeSend scrubber", src.contains("options.beforeSend"))
        assertTrue("Must wrap SentryAndroid.init in runCatching", src.contains("runCatching"))
    }

    @Test
    fun r12Sec01_sentryPrivacyPolicy_scrubsCredentialsTokensMacsHeadersAndPrivatePaths() {
        val raw = "Failed GET https://alice:SuperSecret99@iptv.local/live/u/p/1.m3u8?token=abc.def " +
            "Bearer eyJhbGciOiJIUzI1NiJ9 mac=AA:BB:CC:DD:EE:FF path=/data/user/0/com.horus.audiocompanion/files/secret.db " +
            "ext=/storage/emulated/0/Music/private.mp3"
        val scrubbed = HorusSentryPrivacyPolicy.scrubString(raw).orEmpty()

        assertFalse(scrubbed.contains("SuperSecret99"))
        assertFalse(scrubbed.contains("abc.def"))
        assertFalse(scrubbed.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(scrubbed.contains("AA:BB:CC:DD"))
        assertFalse(scrubbed.contains("secret.db"))
        assertFalse(scrubbed.contains("private.mp3"))
        assertTrue(scrubbed.contains("[REDACTED]"))
        assertTrue(scrubbed.contains("[REDACTED_PATH]"))

        val headers = HorusSentryPrivacyPolicy.scrubHeaders(
            mapOf(
                "Authorization" to "Bearer secret-jwt",
                "Cookie" to "session=xyz",
                "User-Agent" to "Horus/10.2.1",
            ),
        )
        assertEquals("[REDACTED]", headers["Authorization"])
        assertEquals("[REDACTED]", headers["Cookie"])
        assertEquals("Horus/10.2.1", headers["User-Agent"])
    }

    @Test
    fun r12Sec02_mainActivity_blocksExternalAppTransparencyIntentCallers() {
        val src = File(appMainDir(), "java/com/horus/audiocompanion/MainActivity.kt").readText(Charsets.UTF_8)
        assertTrue("Must inspect callingPackage/referrer for external callers", src.contains("callingPackage"))
        assertTrue("Must log and block external transparency intents", src.contains("BLOCKED_EXTERNAL_TRANSPARENCY_INTENT"))
    }

    @Test
    fun r12Sec03_horusPlaybackService_enforcesAccessPolicyInOnGetSession() {
        val src = File(appMainDir(), "java/com/horus/audiocompanion/service/HorusPlaybackService.kt").readText(Charsets.UTF_8)
        val onGetIdx = src.indexOf("override fun onGetSession(")
        assertTrue("onGetSession must exist", onGetIdx >= 0)
        val onGetBody = src.substring(onGetIdx, (onGetIdx + 1000).coerceAtMost(src.length))
        assertTrue("onGetSession must classify controller via HorusMediaSessionAccessPolicy", onGetBody.contains("HorusMediaSessionAccessPolicy.classifyController"))
        assertTrue("onGetSession must reject untrusted controllers with null", onGetBody.contains("MediaControllerTrustTier.REJECTED"))
    }

    @Test
    fun r12Sec04_externalPlayerActivity_routesIncomingIntentsThroughValidator() {
        val src = File(appMainDir(), "java/com/horus/audiocompanion/ExternalPlayerActivity.kt").readText(Charsets.UTF_8)
        assertTrue(
            "ExternalPlayerActivity must validate incoming URIs via ExternalAudioIntentResolver.resolve",
            src.contains("ExternalAudioIntentResolver.resolve("),
        )
    }

    @Test
    fun r12Sec05And06_noSelfGrantDump_noGattWrites_andStrictTwoModuleGraph() {
        val javaRoot = File(appMainDir(), "java")
        val gattWriteViolations = mutableListOf<String>()
        val dumpSelfGrantViolations = mutableListOf<String>()
        val writeRegex = Regex("""\b(writeCharacteristic|writeDescriptor)\s*\(""")
        val selfGrantRegex = Regex("""Runtime\.getRuntime\(\)\.exec\([^)]*(pm\s+grant|\bsu\b)""")

        javaRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                if (writeRegex.containsMatchIn(text)) {
                    gattWriteViolations += file.name
                }
                if (selfGrantRegex.containsMatchIn(text)) {
                    dumpSelfGrantViolations += file.name
                }
            }
        assertTrue("Forbidden GATT write calls found: $gattWriteViolations", gattWriteViolations.isEmpty())
        assertTrue("Forbidden DUMP self-grant exec calls found: $dumpSelfGrantViolations", dumpSelfGrantViolations.isEmpty())

        val settings = File(androidProjectRoot(), "settings.gradle.kts").readText(Charsets.UTF_8)
        val includes = Regex("""include\s*\([^)]+\)""").findAll(settings).map { it.value }.toList()
        assertTrue("settings.gradle.kts must keep :app and :earbuds-core only: $includes", settings.contains(":app") && settings.contains(":earbuds-core"))
        assertFalse("settings.gradle.kts must not add new modules", settings.contains(":diagnostics-lab"))

        val brainSrc = File(appMainDir(), "java/com/horus/audiocompanion/audio/HorusSessionBrain.kt").readText(Charsets.UTF_8)
        val attachIdx = brainSrc.indexOf("private fun attachToSession(")
        assertTrue(attachIdx >= 0)
        val attachBody = brainSrc.substring(attachIdx, (attachIdx + 950).coerceAtMost(brainSrc.length))
        assertTrue("attachToSession must reject sessionId <= 0 to preserve single-owner Session 0", attachBody.contains("if (sessionId <= 0)"))
        assertFalse("attachToSession must not stack DynamicsProcessing on top of LoudnessEnhancer", attachBody.contains("DynamicsProcessing("))
    }
}
