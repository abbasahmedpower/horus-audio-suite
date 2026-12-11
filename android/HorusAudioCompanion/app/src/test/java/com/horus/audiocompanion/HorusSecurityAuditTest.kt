package com.horus.audiocompanion

import com.horus.audiocompanion.engine.HorusLog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Task 4 Security Audit Test:
 * - Verifies AndroidManifest exported components & permission protections
 * - Verifies network_security_config enforces HTTPS by default
 * - Verifies ExternalAudioIntentResolver blocks path traversal & private app storage URIs
 * - Verifies HorusLog redacts credentials/tokens automatically
 */
class HorusSecurityAuditTest {

    private fun appMainDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(File(cwd, "src/main"), File(cwd, "app/src/main"))
        return candidates.firstOrNull { it.exists() } ?: error("Cannot locate app/src/main from ${cwd.absolutePath}")
    }

    @Test
    fun androidManifest_enforcesMinimumExportsAndSystemPermissions() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))

        // WP2.1: MainActivity is the MAIN/LAUNCHER activity; internal services MUST NOT be exported
        assertTrue(manifest.contains("""android:name=".MainActivity""""))
        assertTrue(manifest.contains("""android:name=".service.HorusAudioService""""))
        assertTrue(manifest.contains("""android:name=".service.HorusBoosterForegroundService""""))
        assertTrue(manifest.contains("""android:name=".service.QuickBoostOverlayService""""))
        assertTrue(manifest.contains("""android:exported="false""""))

        // Sensitive exported services MUST require official Android system permissions
        assertTrue(manifest.contains("""android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE""""))
        assertTrue(manifest.contains("""android:permission="android.permission.BIND_QUICK_SETTINGS_TILE""""))
        // No legacy dangerous WRITE_EXTERNAL_STORAGE or CALL_PHONE permissions
        assertFalse(manifest.contains("WRITE_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("READ_SMS"))
    }

    @Test
    fun networkSecurityConfig_requiresHttpsGloballyAndScopesCleartext() {
        val nsc = File(appMainDir(), "res/xml/network_security_config.xml").readText(Charsets.UTF_8)
        assertTrue(nsc.contains("""<base-config cleartextTrafficPermitted="false">"""))
        assertFalse(nsc.contains("""<base-config cleartextTrafficPermitted="true">"""))
    }

    @Test
    fun intentValidator_blocksTraversalPrivatePathsAndUnsafeSchemes() {
        assertTrue(
            ExternalAudioIntentResolver.resolve("android.intent.action.VIEW", "content://media/external/audio/1", "audio/mpeg")
                is ExternalAudioUriResolution.Allowed,
        )
        assertTrue(
            ExternalAudioIntentResolver.resolve("android.intent.action.VIEW", "file:///data/data/com.horus.audiocompanion/shared_prefs/x.xml", "audio/mpeg")
                is ExternalAudioUriResolution.Rejected,
        )
        assertTrue(
            ExternalAudioIntentResolver.resolve("android.intent.action.VIEW", "file:///sdcard/Music/../../data/secret.mp3", "audio/mpeg")
                is ExternalAudioUriResolution.Rejected,
        )
        assertTrue(
            ExternalAudioIntentResolver.resolve("android.intent.action.VIEW", "javascript:alert(1)", "audio/mpeg")
                is ExternalAudioUriResolution.Rejected,
        )
        assertFalse(ExternalAudioIntentResolver.isSafeMediaUri("file:///proc/self/environ"))
        assertFalse(ExternalAudioIntentResolver.isSafeMediaUri("data:audio/wav;base64,AAAA"))
    }

    @Test
    fun horusLog_automaticallyRedactsPasswordsAndTokens() {
        val sanitized = HorusLog.redactSecrets("GET /player_api.php?username=demo&password=SuperSecret123 token=abc.def Bearer eyJhbGciOi")
        assertFalse(sanitized.contains("SuperSecret123"))
        assertFalse(sanitized.contains("abc.def"))
        assertFalse(sanitized.contains("eyJhbGciOi"))
        assertTrue(sanitized.contains("[REDACTED]"))
    }
}
