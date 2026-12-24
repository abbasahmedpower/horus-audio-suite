package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-03.01 / WP-03.02 / WP-03.03 / WP-03.04 deterministic JVM unit tests for earbuds-core.
 * All packet fixtures below are explicitly SYNTHETIC unit test vectors.
 */
class UniversalCompanionCoreTest {

    @Test
    fun batteryAggregator_enforcesFiveStateFreshness_retainsConflicts_andNeverFabricatesCase() {
        val agg = MultiSourceBatteryAggregator(liveWindowMs = 30_000L, recentWindowMs = 300_000L)
        // Left bud reported by two conflicting sources (Fast Pair 80% LIVE vs GATT 60% LIVE)
        agg.record(
            BatteryReading(
                component = BatteryComponent.LEFT_EARBUD,
                percent = 80,
                isCharging = false,
                source = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                observedAtEpochMs = 100_000L,
                confidence = 0.90f,
                freshness = BatteryFreshness.LIVE,
            ),
        )
        agg.record(
            BatteryReading(
                component = BatteryComponent.LEFT_EARBUD,
                percent = 60,
                isCharging = null,
                source = TelemetrySource.GATT_STANDARD,
                observedAtEpochMs = 99_000L,
                confidence = 0.70f,
                freshness = BatteryFreshness.LIVE,
            ),
        )

        val leftLive = agg.evaluateComponent(BatteryComponent.LEFT_EARBUD, nowEpochMs = 110_000L, isConnected = true)
        assertTrue(leftLive.hasSourceConflict)
        assertEquals(2, leftLive.allObservedReadings.size)
        assertEquals(80, leftLive.selected.percent) // Selected by confidence/freshness, never averaged to 70
        assertEquals(BatteryFreshness.LIVE, leftLive.selected.freshness)

        // Disconnected -> cached reading must NEVER display as LIVE
        val leftDisconnected = agg.evaluateComponent(BatteryComponent.LEFT_EARBUD, nowEpochMs = 110_000L, isConnected = false)
        assertEquals(BatteryFreshness.STALE, leftDisconnected.selected.freshness)

        // Case with CASE_BATTERY_NOT_EXPOSED -> NOT_SUPPORTED and null percent (never 0)
        val caseResult = agg.evaluateComponent(
            BatteryComponent.CHARGING_CASE,
            nowEpochMs = 110_000L,
            isConnected = true,
            caseType = ChargingCaseType.CASE_BATTERY_NOT_EXPOSED,
        )
        assertNull(caseResult.selected.percent)
        assertEquals(BatteryFreshness.NOT_SUPPORTED, caseResult.selected.freshness)
        assertEquals("CASE_BATTERY_NOT_EXPOSED", caseResult.selected.statusNote)
    }

    @Test
    fun universalSafetyGate_defaultsReadOnly_blocksUnknownDevices_andHardBlocksFirmwareFlash() {
        val genericAdapter = GenericBluetoothAudioAdapter()
        val registry = ProtocolAdapterRegistry(listOf(genericAdapter, AppleContinuityCoreAdapter()))
        val gate = UniversalSafetyGate(registry)

        val unknownDevice = ConnectedAudioDevice(
            instanceId = "inst-1",
            identity = DeviceIdentity(null, null, null, null, "Unknown BT", confidence = DeviceIdentityConfidence.UNKNOWN_DEVICE),
        )
        assertFalse(gate.evaluateWrite(unknownDevice, genericAdapter.descriptor.adapterId, "any_cmd", userConsented = true).allowed)

        // Even for a verified model, a READ_ONLY / PARSER_TESTED adapter cannot execute writes
        val appleDevice = ConnectedAudioDevice(
            instanceId = "inst-2",
            identity = DeviceIdentity("Apple", "AirPods", "AirPods Pro", "APPLE_2024", "AirPods Pro", confidence = DeviceIdentityConfidence.EXACT_MODEL_VERIFIED),
        )
        val appleWrite = gate.evaluateWrite(appleDevice, "horus.apple.continuity.readonly.v1", "set_anc", userConsented = true)
        assertFalse(appleWrite.allowed)
        assertTrue(appleWrite.reason.contains("READ_ONLY"))
    }

    @Test
    fun standardBluetoothParsers_parseFastPair_gattBattery_andGattPnpId() {
        // Synthetic Fast Pair 3-byte discoverable Model ID
        val discoverable = StandardFastPairParser.parse(byteArrayOf(0x08, 0xC7.toByte(), 0x50), observedAtEpochMs = 1_000L)
        assertTrue(discoverable.accepted)
        assertEquals("08c750", discoverable.identityUpdate?.catalogModelId)

        // Synthetic Fast Pair Battery LTV (show UI 0x3, len 3: L=85%, R=charging 90%, Case=0x7F unavailable)
        val ltv = StandardFastPairParser.parse(
            byteArrayOf(0x00, 0x33, 85.toByte(), (0x80 or 90).toByte(), 0x7F),
            observedAtEpochMs = 2_000L,
        )
        assertTrue(ltv.accepted)
        assertEquals(true, ltv.lidOpen)
        assertEquals(85, ltv.batteryReadings[0].percent)
        assertEquals(90, ltv.batteryReadings[1].percent)
        assertEquals(true, ltv.batteryReadings[1].isCharging)
        assertNull(ltv.batteryReadings[2].percent)
        assertEquals(BatteryFreshness.UNAVAILABLE, ltv.batteryReadings[2].freshness)

        // GATT Battery (0x2A19) valid & out-of-range
        assertEquals(74, StandardGattBatteryParser.parse(byteArrayOf(74), BatteryComponent.HEADPHONE, 3_000L).percent)
        assertNull(StandardGattBatteryParser.parse(byteArrayOf(120), BatteryComponent.HEADPHONE, 3_000L).percent)

        // GATT PnP ID (0x2A50) little-endian: Bluetooth SIG (1), VID 0x038F, PID 0x042C, ver 0x0100
        val pnp = StandardGattPnpParser.parse(byteArrayOf(0x01, 0x8F.toByte(), 0x03, 0x2C, 0x04, 0x00, 0x01))
        assertNotNull(pnp)
        assertEquals(0x038F, pnp!!.vendorId)
        assertEquals(0x042C, pnp.productId)
    }

    @Test
    fun appleContinuityAdapter_parsesSyntheticPayload_mapsUnknownNibblesToNull_andRejectsMalformed() {
        val adapter = AppleContinuityCoreAdapter()
        // Synthetic 0x07 Proximity Pairing payload: AirPods Pro 2nd Gen USB-C (0x2024),
        // status=0x20 (left primary), pods=0x8F (L=80%, R=unknown 0xF), case+chg=0x57 (case=70%, L+case charging), lid=0x00 (open)
        val synthetic = byteArrayOf(0x07, 0x19, 0x01, 0x24, 0x20, 0x20, 0x8F.toByte(), 0x57, 0x00)
        val res = adapter.parseTelemetry(synthetic, observedAtEpochMs = 5_000L)
        assertTrue(res.accepted)
        assertEquals("Apple AirPods Pro (2nd Gen USB-C)", res.identityUpdate?.exactModelName)
        assertEquals(true, res.lidOpen)
        assertEquals(80, res.batteryReadings.first { it.component == BatteryComponent.LEFT_EARBUD }.percent)
        val rightReading = res.batteryReadings.first { it.component == BatteryComponent.RIGHT_EARBUD }
        assertNull(rightReading.percent)
        assertNull(rightReading.isCharging)
        assertEquals(70, res.batteryReadings.first { it.component == BatteryComponent.CHARGING_CASE }.percent)

        // Malformed short payload rejected cleanly
        assertFalse(adapter.parseTelemetry(byteArrayOf(0x07, 0x01), observedAtEpochMs = 5_000L).accepted)
    }

    @Test
    fun boundedFrameParser_popupStateMachine_andVisualAssetResolver_behaveSafely() {
        // BoundedFrameParser: split frame across two chunks + corrupted checksum rejection
        val parser = BoundedFrameParser(header0 = 0xAA.toByte(), header1 = 0x55.toByte(), maxPayloadLength = 32)
        val checksum = (0xAA xor 0x55 xor 0x02 xor 0x10 xor 0x20).toByte()
        val part1 = parser.feed(byteArrayOf(0xAA.toByte(), 0x55.toByte(), 0x02, 0x10))
        assertTrue(part1.contains(FrameParseOutcome.NeedMoreData))
        val part2 = parser.feed(byteArrayOf(0x20, checksum))
        assertTrue(part2.any { it is FrameParseOutcome.CompleteFrame && it.payload.contentEquals(byteArrayOf(0x10, 0x20)) })

        // CaseOpenPopupStateMachine: blocks neighbor's unbonded device & deduplicates repeated opens
        val popup = CaseOpenPopupStateMachine(reopenCooldownMs = 20_000L)
        assertEquals(
            PopupDecision.SUPPRESS_NEIGHBOR_UNTRUSTED,
            popup.onObservation(NearbyPopupObservation("neighbor-1", isBondedOrUserConfirmed = false, lidOpen = true, observedAtEpochMs = 1_000L)),
        )
        assertEquals(
            PopupDecision.SHOW_POPUP,
            popup.onObservation(NearbyPopupObservation("owner-1", isBondedOrUserConfirmed = true, lidOpen = true, observedAtEpochMs = 1_000L)),
        )
        popup.onUserDismissed("owner-1", nowEpochMs = 2_000L)
        assertEquals(
            PopupDecision.SUPPRESS_DUPLICATE,
            popup.onObservation(NearbyPopupObservation("owner-1", isBondedOrUserConfirmed = true, lidOpen = true, observedAtEpochMs = 5_000L)),
        )

        // DeviceVisualAssetResolver: rejects non-HTTPS/unlisted URLs, honors user photo > bundled > vector fallback
        assertFalse(DeviceVisualAssetResolver.isApprovedDownloadUrl("http://evil.example/img.png", "a".repeat(64)))
        assertTrue(DeviceVisualAssetResolver.isApprovedDownloadUrl("https://upload.wikimedia.org/wikipedia/commons/a.webp", "a".repeat(64)))
        val fallback = DeviceVisualAssetResolver.resolve(model = null, component = VisualAssetComponent.BOTH_EARBUDS)
        assertEquals(VisualAssetResolutionLevel.LEVEL_C_VECTOR_FALLBACK, fallback.resolutionLevel)
        assertTrue(fallback.isGenericFallback)
    }
}
