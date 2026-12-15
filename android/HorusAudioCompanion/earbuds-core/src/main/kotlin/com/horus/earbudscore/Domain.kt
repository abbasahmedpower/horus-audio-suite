package com.horus.earbudscore

sealed interface Reading<out T> {
    data class Verified<T>(val value: T, val source: TelemetrySource) : Reading<T>
    data class Unavailable(val reason: String, val source: TelemetrySource = TelemetrySource.UNKNOWN) : Reading<Nothing>
    data class Unknown(val reason: String) : Reading<Nothing>
}

enum class TelemetrySource {
    FAST_PAIR_ADVERTISEMENT,
    GATT_STANDARD,
    AUDIO_MANAGER,
    DRIVER_PACK,
    USER_INPUT,
    UNKNOWN,
}

enum class RiskLevel {
    READ_ONLY,
    REVERSIBLE_CONFIGURATION,
    HARDWARE_WRITE,
    FIRMWARE_FLASH,
}

data class Capability(
    val id: String,
    val state: Reading<Boolean>,
    val risk: RiskLevel = RiskLevel.READ_ONLY,
)

data class EarbudState(
    val identity: Reading<String> = Reading.Unknown("Identity not observed"),
    val leftBattery: Reading<Int> = Reading.Unknown("Left battery not observed"),
    val rightBattery: Reading<Int> = Reading.Unknown("Right battery not observed"),
    val caseBattery: Reading<Int> = Reading.Unknown("Case battery not observed"),
    val codec: Reading<String> = Reading.Unknown("Codec not observed"),
    val capabilities: List<Capability> = emptyList(),
)

data class DriverDescriptor(
    val id: String,
    val modelIds: Set<String> = emptySet(),
    val exactNames: Set<String> = emptySet(),
    val serviceUuids: Set<String> = emptySet(),
    val manufacturerIds: Set<Int> = emptySet(),
)

data class DriverMatch(
    val driverId: String,
    val score: Int,
) {
    init { require(score in 0..100) { "Driver score must be 0..100" } }
}

interface DeviceScanner
interface ControlChannel
interface ProtocolDriver {
    val descriptor: DriverDescriptor
    fun open(channel: ControlChannel): DriverSession
}
interface DriverSession : AutoCloseable
interface PackRepository {
    fun drivers(): List<ProtocolDriver>
}

class DriverRegistry(private val repository: PackRepository) {
    fun match(modelId: String?, name: String?, services: Set<String>, manufacturerIds: Set<Int>): List<DriverMatch> =
        repository.drivers().map { driver ->
            val d = driver.descriptor
            var score = 0
            if (!modelId.isNullOrBlank() && d.modelIds.any { it.equals(modelId, ignoreCase = true) }) score += 50
            if (!name.isNullOrBlank() && d.exactNames.any { it.equals(name, ignoreCase = true) }) score += 25
            if (services.any { service -> d.serviceUuids.any { it.equals(service, ignoreCase = true) } }) score += 15
            if (manufacturerIds.any { it in d.manufacturerIds }) score += 10
            DriverMatch(d.id, score.coerceIn(0, 100))
        }.sortedByDescending { it.score }
}

class SafetyGate {
    fun allow(risk: RiskLevel): Boolean = risk != RiskLevel.FIRMWARE_FLASH
    fun decision(risk: RiskLevel): SafetyDecision =
        if (allow(risk)) SafetyDecision(true, "Allowed by read-only safety policy")
        else SafetyDecision(false, "Firmware flashing is hard-blocked by HORUS safety policy")
}

data class SafetyDecision(val allowed: Boolean, val reason: String)

enum class NoiseControlMode { NORMAL, HARDWARE_ANC, HOST_VIRTUAL_SHIELD, HOST_TRANSPARENCY }
sealed interface NoiseControlRoute {
    data object Normal : NoiseControlRoute
    data object HardwareAnc : NoiseControlRoute
    data class HostVirtualShield(val reason: String) : NoiseControlRoute
    data class HostTransparency(val reason: String) : NoiseControlRoute
    data class Refused(val reason: String) : NoiseControlRoute
}

class NoiseControlRouter {
    fun route(mode: NoiseControlMode, hardwareAncVerified: Boolean): NoiseControlRoute = when (mode) {
        NoiseControlMode.NORMAL -> NoiseControlRoute.Normal
        NoiseControlMode.HARDWARE_ANC -> if (hardwareAncVerified) NoiseControlRoute.HardwareAnc
        else NoiseControlRoute.Refused("Hardware ANC is not verified for this device")
        NoiseControlMode.HOST_VIRTUAL_SHIELD -> NoiseControlRoute.HostVirtualShield("Host-side digital processing; not hardware ANC")
        NoiseControlMode.HOST_TRANSPARENCY -> NoiseControlRoute.HostTransparency("Host microphone processing; not hardware transparency")
    }
}
