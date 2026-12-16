package com.horus.audiocompanion

import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.media.iptv.HorusXtreamConfig
import com.horus.audiocompanion.media.iptv.IptvNetworkHelper
import com.horus.audiocompanion.multipoint.HorusLanProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread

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
        assertTrue(manifest.contains("""android:fullBackupContent="@xml/backup_rules""""))
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
        // S3: BLUETOOTH_SCAN must declare neverForLocation and debug receivers must never enter src/main manifest
        assertTrue(manifest.contains("""android:usesPermissionFlags="neverForLocation""""))
        assertFalse(manifest.contains("HorusDebugVerificationReceiver"))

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

        val extractionRules = File(appMainDir(), "res/xml/data_extraction_rules.xml").readText(Charsets.UTF_8)
        assertTrue(extractionRules.contains("""<exclude domain="sharedpref" path="." />"""))
        assertTrue(extractionRules.contains("""<exclude domain="database" path="." />"""))
        assertTrue(extractionRules.contains("""<exclude domain="file" path="datastore/" />"""))

        val backupRules = File(appMainDir(), "res/xml/backup_rules.xml").readText(Charsets.UTF_8)
        assertTrue(backupRules.contains("""<exclude domain="sharedpref" path="." />"""))
        assertTrue(backupRules.contains("""<exclude domain="database" path="." />"""))
        assertTrue(backupRules.contains("""<exclude domain="file" path="datastore/" />"""))

        // S1: Safe redirect resolver must block protocol downgrades and unsafe schemes
        assertEquals(
            "https://iptv.local/new/list.m3u",
            IptvNetworkHelper.resolveSafeRedirect("https://iptv.local/old.m3u", "/new/list.m3u"),
        )
        assertTrue(
            "HTTPS -> HTTP downgrade redirect must be rejected",
            IptvNetworkHelper.resolveSafeRedirect("https://iptv.local/old.m3u", "http://iptv.local/list.m3u") == null,
        )
        assertTrue(
            "file:// redirect must be rejected",
            IptvNetworkHelper.resolveSafeRedirect("https://iptv.local/old.m3u", "file:///etc/hosts") == null,
        )
    }

    private class LoopbackHttpServer(private val responder: (String) -> String) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val worker = thread(isDaemon = true, name = "horus-test-http") {
            while (!socket.isClosed) {
                runCatching {
                    socket.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader()
                        val request = reader.readLine().orEmpty()
                        while (reader.readLine()?.isNotEmpty() == true) { }
                        client.getOutputStream().use { out ->
                            out.write(responder(request).toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                    }
                }
            }
        }

        fun url(path: String): String = "http://127.0.0.1:${socket.localPort}$path"

        override fun close() {
            socket.close()
            worker.join(1_000L)
        }
    }

    @Test
    fun iptvLocalHttpServers_enforceRedirectOriginHopStatusAndSizePolicies() {
        val target = LoopbackHttpServer {
            val body = "#EXTM3U\n"
            "HTTP/1.1 200 OK\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
        }
        val redirector = LoopbackHttpServer {
            "HTTP/1.1 302 Found\r\nLocation: ${target.url("/target")}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        }
        try {
            assertEquals(null, IptvNetworkHelper.resolveSafeRedirect(redirector.url("/cross?username=alice&password=secret"), target.url("/target")))
            assertTrue(runCatching { runBlocking { IptvNetworkHelper.fetchM3uText(redirector.url("/cross"), "test") } }.isFailure)
        } finally {
            redirector.close()
            target.close()
        }

        val local = LoopbackHttpServer { request ->
            val path = request.substringAfter(" ").substringBefore(" ")
            when {
                path.startsWith("/hop") -> {
                    val hop = path.removePrefix("/hop").toIntOrNull() ?: 0
                    if (hop < 4) {
                        "HTTP/1.1 302 Found\r\nLocation: /hop${hop + 1}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    } else {
                        "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    }
                }
                path == "/status" -> "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                path == "/large" -> {
                    val body = "x".repeat(16 * 1024 * 1024 + 1)
                    "HTTP/1.1 200 OK\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                }
                else -> "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            }
        }
        try {
            assertTrue(runCatching { runBlocking { IptvNetworkHelper.fetchM3uText(local.url("/hop0"), "test") } }.isFailure)
            assertTrue(runCatching { runBlocking { IptvNetworkHelper.fetchM3uText(local.url("/status"), "test") } }.isFailure)
            assertTrue(runCatching { runBlocking { IptvNetworkHelper.fetchM3uText(local.url("/large"), "test") } }.isFailure)
            assertTrue(runCatching { runBlocking { IptvNetworkHelper.fetchM3uText("http://127.0.0.1:1/unreachable", "test") } }.isFailure)
        } finally {
            local.close()
        }
    }

    @Test
    fun horusLog_redactsRuntimeEncodedCredentialAndBearerExceptions() {
        val synthetic = IOException(
            "GET https://alice%40tenant:Top%3ASecret@127.0.0.1/live/alice%2Fuser/pa%3Ass/1.ts?username=alice%40tenant&password=Top%3ASecret&token=abc%2Edef Bearer eyJhbGciOiJIUzI1NiJ9",
        )
        val safe = HorusLog.redactSecrets(synthetic.message.orEmpty())
        assertFalse(safe.contains("Top%3ASecret"))
        assertFalse(safe.contains("alice%40tenant"))
        assertFalse(safe.contains("pa%3Ass"))
        assertFalse(safe.contains("abc%2Edef"))
        assertFalse(safe.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(safe.contains("[REDACTED]"))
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
        val sanitized = HorusLog.redactSecrets(
            "GET https://bob:TopSecret99@iptv.local/live/alice/s3cr3t/101.m3u8?username=demo&password=SuperSecret123&pass=HiddenPass&auth=AuthVal99 token=abc.def Bearer eyJhbGciOi mac=AA:BB:CC:DD:EE:FF",
        )
        assertFalse(sanitized.contains("SuperSecret123"))
        assertFalse(sanitized.contains("TopSecret99"))
        assertFalse(sanitized.contains("HiddenPass"))
        assertFalse(sanitized.contains("AuthVal99"))
        assertFalse(sanitized.contains("demo"))
        assertFalse(sanitized.contains("alice"))
        assertFalse(sanitized.contains("s3cr3t"))
        assertFalse(sanitized.contains("abc.def"))
        assertFalse(sanitized.contains("eyJhbGciOi"))
        assertFalse(sanitized.contains("AA:BB:CC:DD"))
        assertTrue(sanitized.contains("XX:XX:XX:XX:EE:FF"))
        assertTrue(sanitized.contains("https://[REDACTED]@iptv.local"))
        assertTrue(sanitized.contains("[REDACTED]"))
    }

    @Test
    fun releaseSourceLogs_neverEmitRawBluetoothMacOrCredentials() {
        val roots = listOfNotNull(
            File(appMainDir(), "java"),
            appMainDir().parentFile?.parentFile?.parentFile?.let { File(it, "earbuds-core/src/main") },
        ).filter { it.exists() }
        val logCallRe = Regex("""\bLog\.(v|d|i|w|e|wtf)\s*\(""")
        val unsafeLeakRe = Regex("""\b(xtreamPass|xtreamPassword|selectedDeviceAddress)\b|device\??\.address""")
        val violations = mutableListOf<String>()
        roots.forEach { root ->
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    file.readLines(Charsets.UTF_8).forEachIndexed { idx, line ->
                        if (logCallRe.containsMatchIn(line) &&
                            unsafeLeakRe.containsMatchIn(line) &&
                            !line.contains("BluetoothMacMasker.mask")
                        ) {
                            violations += "${file.name}:${idx + 1}: ${line.trim()}"
                        }
                    }
                }
        }
        assertTrue("Unredacted sensitive data in Log.* calls: $violations", violations.isEmpty())

        val settingsSrc = File(appMainDir(), "java/com/horus/audiocompanion/ui/HorusSettingsScreen.kt").readText(Charsets.UTF_8)
        assertTrue(
            "Settings feedback exporter must mask Bluetooth MAC address via BluetoothMacMasker.mask",
            settingsSrc.contains("BluetoothMacMasker.mask(selectedDeviceAddress)"),
        )
    }

    @Test
    fun lanMultipointProtocol_enforcesHmacAuthTimestampAndPrivateLanIp() {
        val token = "horus-shared-token-1234"
        val now = 1_765_000_000L
        val mac = HorusLanProtocol.computeHandoffMac(token, "peer-a", "Phone", "Redmi Buds 4 Lite", now)
        assertTrue(HorusLanProtocol.verifyHandoffMac(token, "peer-a", "Phone", "Redmi Buds 4 Lite", now, mac, now + 5))
        assertFalse(HorusLanProtocol.verifyHandoffMac(token, "peer-a", "Phone", "Redmi Buds 4 Lite", now, "deadbeef", now + 5))
        assertFalse(HorusLanProtocol.verifyHandoffMac(token, "peer-a", "Phone", "Redmi Buds 4 Lite", now - 120, mac, now))

        assertTrue(HorusLanProtocol.isAllowedLanIp("192.168.1.25"))
        assertTrue(HorusLanProtocol.isAllowedLanIp("10.0.0.8"))
        assertTrue(HorusLanProtocol.isAllowedLanIp("127.0.0.1"))
        assertFalse(HorusLanProtocol.isAllowedLanIp("8.8.8.8"))
    }

    @Test
    fun xtreamToM3uUrl_encodesCredentialsAndRejectsUnsafeScheme() {
        val encoded = HorusXtreamConfig("https://iptv.local:8443", "user&x=1", "p@ss#2").toM3uUrl()
        assertEquals(
            "https://iptv.local:8443/get.php?username=user%26x%3D1&password=p%40ss%232&type=m3u_plus&output=ts",
            encoded,
        )
        assertTrue(HorusXtreamConfig("javascript:alert(1)", "u", "p").toM3uUrl() == null)
    }

    @Test
    fun debugTransparencyExtras_areStrictlyGatedBehindBuildConfigDebugAndDefaultFalse() {
        val mainActivity = File(appMainDir(), "java/com/horus/audiocompanion/MainActivity.kt").readText(Charsets.UTF_8)
        val fgsService = File(appMainDir(), "java/com/horus/audiocompanion/service/HorusBoosterForegroundService.kt").readText(Charsets.UTF_8)

        // 1. MainActivity debug extra path must be strictly guarded by BuildConfig.DEBUG and default to false
        assertTrue(mainActivity.contains("if (BuildConfig.DEBUG && incoming.getBooleanExtra(EXTRA_START_TRANSPARENCY, false))"))
        assertTrue(mainActivity.contains("incoming.getBooleanExtra(HorusBoosterForegroundService.EXTRA_NS_ENABLED, false)"))
        assertTrue(mainActivity.contains("incoming.getBooleanExtra(HorusBoosterForegroundService.EXTRA_AEC_ENABLED, false)"))

        // 2. ForegroundService debug toggle must be strictly guarded by BuildConfig.DEBUG, check hasExtra, and default to false
        assertTrue(fgsService.contains("if (BuildConfig.DEBUG && intent != null &&"))
        assertTrue(fgsService.contains("intent.getBooleanExtra(EXTRA_NS_ENABLED, false)"))
        assertTrue(fgsService.contains("intent.getBooleanExtra(EXTRA_AEC_ENABLED, false)"))
        // 3. Permission check must precede debug extras in startTransparencyFromService
        val permIdx = fgsService.indexOf("if (!transparencyMonitor.hasMicPermission())")
        val debugIdx = fgsService.indexOf("intent.getBooleanExtra(EXTRA_NS_ENABLED, false)")
        assertTrue("RECORD_AUDIO check must execute before reading debug NS/AEC extras", permIdx in 0 until debugIdx)
    }
}
