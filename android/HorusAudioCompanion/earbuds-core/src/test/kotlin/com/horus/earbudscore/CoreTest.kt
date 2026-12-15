package com.horus.earbudscore

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private class Driver(override val descriptor: DriverDescriptor) : ProtocolDriver {
        override fun open(channel: ControlChannel): DriverSession = error("not used")
    }

    @Test fun driverRegistry_scoresAndSortsWithinZeroToHundred() {
        val registry = DriverRegistry(object : PackRepository {
            override fun drivers() = listOf(
                Driver(DriverDescriptor("redmi", setOf("08c750"), setOf("Redmi Buds 4 Lite"), setOf("0000fe2c"), setOf(0x038F))),
                Driver(DriverDescriptor("generic")),
            )
        })
        val matches = registry.match("08C750", "Redmi Buds 4 Lite", setOf("0000FE2C"), setOf(0x038F))
        assertEquals(100, matches.first().score)
        assertEquals("redmi", matches.first().driverId)
        assertTrue(matches.all { it.score in 0..100 })
    }

    @Test fun declarativeInterpreter_honorsOffsetMaskAndSentinel() {
        val interpreter = DeclarativePacketInterpreter.fromProtocolJson("""
            {"packets":[
              {"field":"left","byte_offset":0,"mask":127,"sentinels":[127]},
              {"field":"right","offset":1,"mask":127,"sentinels":[127]}
            ]}
        """.trimIndent())
        val result = interpreter.interpret(byteArrayOf(0x7F, 0x55))
        assertTrue(result["left"] is Reading.Unavailable)
        assertEquals(85, (result["right"] as Reading.Verified).value)
    }

    @Test fun safetyGate_hardBlocksFirmwareFlash() {
        val decision = SafetyGate().decision(RiskLevel.FIRMWARE_FLASH)
        assertFalse(decision.allowed)
        assertTrue(decision.reason.contains("hard-blocked"))
    }

    @Test fun noiseControlRouter_neverLabelsHostProcessingAsHardwareAnc() {
        val router = NoiseControlRouter()
        assertTrue(router.route(NoiseControlMode.HARDWARE_ANC, false) is NoiseControlRoute.Refused)
        assertTrue(router.route(NoiseControlMode.HOST_VIRTUAL_SHIELD, false) is NoiseControlRoute.HostVirtualShield)
        assertTrue(router.route(NoiseControlMode.HOST_TRANSPARENCY, false) is NoiseControlRoute.HostTransparency)
    }
}
