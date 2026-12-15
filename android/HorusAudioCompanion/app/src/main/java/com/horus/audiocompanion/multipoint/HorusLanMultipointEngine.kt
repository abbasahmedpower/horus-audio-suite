package com.horus.audiocompanion.multipoint

import android.os.Build
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlin.math.abs

data class LanPeerInfo(
    val peerId: String,
    val hostName: String,
    val platform: String,
    val ipAddress: String,
    val tcpPort: Int,
    val activeHeadset: String,
    val audioActive: Boolean,
    val lastSeenMs: Long,
)

object HorusLanProtocol {
    const val DEFAULT_UDP_PORT = 47821
    const val DEFAULT_TCP_PORT = 47822
    const val MAX_TCP_LINE_BYTES = 4096
    const val HANDOFF_WINDOW_SEC = 30L

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

    fun generatePairingToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun computeHandoffMac(
        sharedToken: String,
        fromPeerId: String,
        fromHost: String,
        targetHeadset: String,
        timestampSec: Long,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sharedToken.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val payload = "$fromPeerId|$fromHost|$targetHeadset|$timestampSec"
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun verifyHandoffMac(
        sharedToken: String,
        fromPeerId: String,
        fromHost: String,
        targetHeadset: String,
        timestampSec: Long,
        providedMacHex: String?,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): Boolean {
        if (sharedToken.isBlank() || providedMacHex.isNullOrBlank()) return false
        if (abs(nowEpochSec - timestampSec) > HANDOFF_WINDOW_SEC) return false
        val expected = computeHandoffMac(sharedToken, fromPeerId, fromHost, targetHeadset, timestampSec)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            providedMacHex.lowercase().toByteArray(Charsets.UTF_8),
        )
    }

    fun isAllowedLanIp(ipAddress: String): Boolean {
        val addr = runCatching { InetAddress.getByName(ipAddress.trim()) }.getOrNull() ?: return false
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress) return true
        return when (addr) {
            is Inet4Address -> {
                val b = addr.address
                val b0 = b[0].toInt() and 0xFF
                val b1 = b[1].toInt() and 0xFF
                b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) || (b0 == 169 && b1 == 254)
            }
            is Inet6Address -> {
                val b0 = addr.address[0].toInt() and 0xFF
                (b0 and 0xFE) == 0xFC // Unique Local Address fc00::/7
            }
            else -> false
        }
    }

    internal fun readLineBounded(input: InputStream, maxBytes: Int = MAX_TCP_LINE_BYTES): String? {
        val out = ByteArrayOutputStream(256)
        var readAny = false
        while (true) {
            val b = input.read()
            if (b == -1) return if (readAny) out.toString(Charsets.UTF_8.name()) else null
            readAny = true
            if (b == '\n'.code) break
            if (b == '\r'.code) continue
            if (out.size() >= maxBytes) return null
            out.write(b)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun buildBeaconJson(
        peerId: String,
        hostName: String,
        platform: String,
        tcpPort: Int,
        headset: String,
        audioActive: Boolean,
    ): String {
        return """{"type":"HORUS_BEACON","peerId":"${escapeJson(peerId)}","hostName":"${escapeJson(hostName)}","platform":"${escapeJson(platform)}","tcpPort":$tcpPort,"headset":"${escapeJson(headset)}","audioActive":$audioActive}"""
    }

    fun parseBeaconJson(raw: String, sourceIp: String, nowMs: Long = System.currentTimeMillis()): LanPeerInfo? {
        return runCatching {
            val obj = HorusMiniJson.parse(raw.trim()) as? Map<*, *> ?: return null
            if (obj["type"]?.toString() != "HORUS_BEACON") return null
            val peerId = obj["peerId"]?.toString()?.ifBlank { null } ?: return null
            val hostName = obj["hostName"]?.toString()?.ifBlank { sourceIp } ?: sourceIp
            val platform = obj["platform"]?.toString()?.ifBlank { "UNKNOWN" } ?: "UNKNOWN"
            val tcpPort = ((obj["tcpPort"] as? Number)?.toInt() ?: DEFAULT_TCP_PORT).coerceIn(1, 65535)
            val headset = obj["headset"]?.toString()?.ifBlank { "None" } ?: "None"
            val audioActive = (obj["audioActive"] as? Boolean) ?: false
            LanPeerInfo(
                peerId = peerId,
                hostName = hostName,
                platform = platform,
                ipAddress = sourceIp,
                tcpPort = tcpPort,
                activeHeadset = headset,
                audioActive = audioActive,
                lastSeenMs = nowMs,
            )
        }.getOrNull()
    }

    fun buildHandoffRequestJson(
        fromPeerId: String,
        fromHost: String,
        targetHeadset: String,
        sharedToken: String = "",
        timestampSec: Long = System.currentTimeMillis() / 1000L,
    ): String {
        val macHex = if (sharedToken.isNotBlank()) {
            computeHandoffMac(sharedToken, fromPeerId, fromHost, targetHeadset, timestampSec)
        } else {
            ""
        }
        return """{"type":"HANDOFF_REQUEST","fromPeerId":"${escapeJson(fromPeerId)}","fromHost":"${escapeJson(fromHost)}","targetHeadset":"${escapeJson(targetHeadset)}","ts":$timestampSec,"mac":"${escapeJson(macHex)}"}"""
    }

    fun buildHandoffAckJson(accepted: Boolean, message: String): String {
        return """{"type":"HANDOFF_ACK","accepted":$accepted,"message":"${escapeJson(message)}"}"""
    }

    fun buildPongJson(peerId: String): String {
        return """{"type":"PONG","peerId":"${escapeJson(peerId)}"}"""
    }
}

/**
 * Real LAN Multipoint discovery & handoff engine:
 * - UDP broadcast beacon + listener on [udpPort]
 * - TCP control server + client on [tcpPort]
 */
class HorusLanMultipointEngine(
    private val localPeerId: String = UUID.randomUUID().toString().take(8),
    private val localHostName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" },
    @Volatile var pairingToken: String = HorusLanProtocol.generatePairingToken(),
) {
    private val running = AtomicBoolean(false)
    private val peers = ConcurrentHashMap<String, LanPeerInfo>()

    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var tcpServerSocket: ServerSocket? = null
    @Volatile private var udpListenThread: Thread? = null
    @Volatile private var udpBeaconThread: Thread? = null
    @Volatile private var tcpAcceptThread: Thread? = null
    @Volatile private var tcpClientPool: ExecutorService? = null

    @Volatile var boundUdpPort: Int = HorusLanProtocol.DEFAULT_UDP_PORT
        private set
    @Volatile var boundTcpPort: Int = HorusLanProtocol.DEFAULT_TCP_PORT
        private set

    @Volatile private var currentHeadsetProvider: () -> String = { "Not Connected" }
    @Volatile private var currentAudioActiveProvider: () -> Boolean = { false }
    @Volatile private var onPeersUpdated: (List<LanPeerInfo>) -> Unit = {}
    @Volatile private var onIncomingHandoff: (fromHost: String, headset: String) -> String = { fromHost, _ ->
        "Handoff accepted for $fromHost"
    }

    fun isRunning(): Boolean = running.get()

    fun currentPeers(nowMs: Long = System.currentTimeMillis()): List<LanPeerInfo> {
        peers.entries.removeIf { nowMs - it.value.lastSeenMs > 12_000L }
        return peers.values.sortedBy { it.hostName }
    }

    fun start(
        udpPort: Int = HorusLanProtocol.DEFAULT_UDP_PORT,
        tcpPort: Int = HorusLanProtocol.DEFAULT_TCP_PORT,
        headsetProvider: () -> String,
        audioActiveProvider: () -> Boolean,
        onPeersChanged: (List<LanPeerInfo>) -> Unit,
        onHandoffRequested: (fromHost: String, headset: String) -> String,
    ): Boolean {
        if (running.get()) return true
        currentHeadsetProvider = headsetProvider
        currentAudioActiveProvider = audioActiveProvider
        onPeersUpdated = onPeersChanged
        onIncomingHandoff = onHandoffRequested

        val server = runCatching { ServerSocket(tcpPort) }.getOrNull() ?: return false
        server.soTimeout = 1000
        boundTcpPort = server.localPort
        tcpServerSocket = server

        val udp = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 1000
                bind(InetSocketAddress(udpPort))
            }
        }.getOrNull()
        if (udp == null) {
            runCatching { server.close() }
            tcpServerSocket = null
            return false
        }
        boundUdpPort = udp.localPort
        udpSocket = udp
        running.set(true)

        udpListenThread = thread(name = "HorusLanUdpListen", isDaemon = true) {
            val buf = ByteArray(2048)
            while (running.get()) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    udp.receive(packet)
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val ip = packet.address?.hostAddress ?: continue
                    val parsed = HorusLanProtocol.parseBeaconJson(msg, ip) ?: continue
                    if (parsed.peerId != localPeerId) {
                        peers[parsed.peerId] = parsed
                        onPeersUpdated(currentPeers())
                    }
                } catch (_: SocketTimeoutException) {
                    onPeersUpdated(currentPeers())
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }

        udpBeaconThread = thread(name = "HorusLanUdpBeacon", isDaemon = true) {
            val broadcastAddr = runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()
            while (running.get()) {
                if (broadcastAddr != null) {
                    val json = HorusLanProtocol.buildBeaconJson(
                        peerId = localPeerId,
                        hostName = localHostName,
                        platform = "ANDROID",
                        tcpPort = boundTcpPort,
                        headset = currentHeadsetProvider(),
                        audioActive = currentAudioActiveProvider(),
                    )
                    val bytes = json.toByteArray(Charsets.UTF_8)
                    val packet = DatagramPacket(bytes, bytes.size, broadcastAddr, boundUdpPort)
                    runCatching { udp.send(packet) }
                }
                try {
                    Thread.sleep(2000L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        val clientPool = Executors.newFixedThreadPool(4) { r ->
            Thread(r, "HorusLanTcpClient").apply { isDaemon = true }
        }
        tcpClientPool = clientPool

        tcpAcceptThread = thread(name = "HorusLanTcpAccept", isDaemon = true) {
            while (running.get()) {
                try {
                    val client = server.accept()
                    runCatching { clientPool.execute { handleTcpClient(client) } }
                        .onFailure { runCatching { client.close() } }
                } catch (_: SocketTimeoutException) {
                    // loop
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }

        return true
    }

    private fun handleTcpClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 3000
            val remoteIp = sock.inetAddress?.hostAddress.orEmpty()
            if (!HorusLanProtocol.isAllowedLanIp(remoteIp)) return
            val input = BufferedInputStream(sock.getInputStream())
            val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
            val line = HorusLanProtocol.readLineBounded(input) ?: return
            val obj = runCatching { HorusMiniJson.parse(line) as? Map<*, *> }.getOrNull() ?: return
            when (obj["type"]?.toString()) {
                "HANDOFF_REQUEST" -> {
                    val fromPeerId = obj["fromPeerId"]?.toString().orEmpty()
                    val fromHost = obj["fromHost"]?.toString()?.ifBlank { null }
                        ?: remoteIp.ifBlank { "Peer" }
                    val headset = obj["targetHeadset"]?.toString()?.ifBlank { "Headset" } ?: "Headset"
                    val ts = (obj["ts"] as? Number)?.toLong() ?: 0L
                    val macHex = obj["mac"]?.toString()
                    val authed = HorusLanProtocol.verifyHandoffMac(
                        sharedToken = pairingToken,
                        fromPeerId = fromPeerId,
                        fromHost = fromHost,
                        targetHeadset = headset,
                        timestampSec = ts,
                        providedMacHex = macHex,
                    )
                    if (!authed) {
                        writer.write(HorusLanProtocol.buildHandoffAckJson(accepted = false, message = "Authentication required"))
                        writer.newLine()
                        writer.flush()
                        return
                    }
                    val replyMsg = onIncomingHandoff(fromHost, headset)
                    writer.write(HorusLanProtocol.buildHandoffAckJson(accepted = true, message = replyMsg))
                    writer.newLine()
                    writer.flush()
                }
                "PING" -> {
                    writer.write(HorusLanProtocol.buildPongJson(localPeerId))
                    writer.newLine()
                    writer.flush()
                }
            }
        }
    }

    fun sendHandoffRequest(
        ipAddress: String,
        tcpPort: Int,
        targetHeadset: String,
        sharedToken: String = pairingToken,
    ): Result<String> = runCatching {
        require(HorusLanProtocol.isAllowedLanIp(ipAddress)) { "Rejected non-LAN peer IP: $ipAddress" }
        require(tcpPort in 1..65535) { "Invalid TCP port: $tcpPort" }
        Socket().use { sock ->
            sock.connect(InetSocketAddress(ipAddress, tcpPort), 3000)
            sock.soTimeout = 3000
            val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
            val input = BufferedInputStream(sock.getInputStream())
            val req = HorusLanProtocol.buildHandoffRequestJson(
                fromPeerId = localPeerId,
                fromHost = localHostName,
                targetHeadset = targetHeadset,
                sharedToken = sharedToken,
            )
            writer.write(req)
            writer.newLine()
            writer.flush()
            val ackLine = HorusLanProtocol.readLineBounded(input) ?: error("Empty response from peer")
            val ackObj = HorusMiniJson.parse(ackLine) as? Map<*, *> ?: error("Invalid JSON response")
            if ((ackObj["accepted"] as? Boolean) == true) {
                ackObj["message"]?.toString()?.ifBlank { "Handoff accepted" } ?: "Handoff accepted"
            } else {
                error(ackObj["message"]?.toString()?.ifBlank { "Handoff declined" } ?: "Handoff declined")
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { udpSocket?.close() }
        runCatching { tcpServerSocket?.close() }
        udpSocket = null
        tcpServerSocket = null
        udpBeaconThread?.interrupt()
        runCatching { udpListenThread?.join(250) }
        runCatching { udpBeaconThread?.join(250) }
        runCatching { tcpAcceptThread?.join(250) }
        runCatching { tcpClientPool?.shutdownNow() }
        tcpClientPool = null
        udpListenThread = null
        udpBeaconThread = null
        tcpAcceptThread = null
        peers.clear()
        onPeersUpdated(emptyList())
    }
}
