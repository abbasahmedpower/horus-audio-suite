# ADR-003: HORUS Universal Earbuds Companion Architecture (WP-03.00 – WP-03.04)

- **Status:** Accepted
- **Date:** 2026-12-22
- **Work Packages:** `WP-03.00`, `WP-03.01`, `WP-03.02`, `WP-03.03`, `WP-03.04`

## Context

HORUS already has a verified pure-Kotlin `earbuds-core` JVM module (`Domain.kt`, `DeclarativePacketInterpreter.kt`, `CoreTest.kt`), Android BLE/Fast Pair/Apple Continuity decoders (`FastPairDecoder.kt`, `AppleContinuityDecoder.kt`), and a versioned `earbuds_catalog.json` (v2). WP-03 expands HORUS into a cross-vendor Universal Earbuds Companion platform without breaking any existing WP-02 audio/session recovery or Xiaomi Redmi Buds 4 Lite behavior.

## Decision

1. **Extend `earbuds-core` Additively (Zero Competing Models):**
   - Preserve all existing types in `com.horus.earbudscore.Domain.kt` (`Reading`, `TelemetrySource`, `RiskLevel`, `Capability`, `EarbudState`, `DriverRegistry`, `SafetyGate`, `NoiseControlRouter`) unchanged for 100% backward compatibility.
   - Add universal domain types in `earbuds-core`:
     - `UniversalDeviceModels.kt`: `EarbudModelDefinition`, `ConnectedAudioDevice`, `DeviceIdentity`, `DeviceIdentityEvidence`, `DeviceIdentityConfidence`, `DeviceFirmwareInfo`, `DeviceConnectionState`, `DeviceTransport`, `DeviceVisualAsset`, `DeviceOperationResult`, `DeviceDiagnosticRecord`.
     - `UniversalCapabilityRegistry.kt`: 12-state `CapabilitySupportState` (`SUPPORTED_AND_VERIFIED` .. `FAILED`), `DeviceCapabilityId`, `CapabilityRecord`, `UniversalCapabilityRegistry` (no giant vendor switch statements).
     - `UniversalBatteryEngine.kt`: 5-state `BatteryFreshness` (`LIVE`, `RECENT`, `STALE`, `UNAVAILABLE`, `NOT_SUPPORTED`), `BatteryComponent`, `ChargingCaseType`, `BatteryReading`, `MultiSourceBatteryAggregator` (per-component waterfall, retains conflicting sources, never averages, never substitutes `0` for `null`).
     - `UniversalSafetyGate.kt`: `READ_ONLY` default, `WriteOperationDescriptor`, explicit `CommandTransactionResult`, hard-blocking unknown devices, DFU/firmware flashing, bootloader writes, and arbitrary AT/RFCOMM commands.
     - `ProtocolAdapterContracts.kt`: `EarbudProtocolAdapter`, `AdapterVerificationLevel` (`RESEARCH_ONLY`, `PARSER_TESTED`, `READ_ONLY_VERIFIED`, `CONTROL_VERIFIED`, `DEVICE_VERIFIED`), static `ProtocolAdapterRegistry`, `BoundedFrameParser` (for fragmented/partial/oversized/malformed RFCOMM frames).
     - `UniversalStateMachines.kt`: `CaseOpenPopupStateMachine` (configurable deduplication, RPA-safe, neighbor-device protection) and `SmartPowerStateMachine` (adaptive BLE scan/poll policy).
     - `StandardBluetoothParsers.kt`: Verified Bluetooth SIG assigned constants (`0xFE2C`, `0x004C`, `0x180F`, `0x2A19`, `0x180A`, `0x2A50`, `0x1200` strictly separated), pure-Kotlin `StandardFastPairParser`, `StandardGattBatteryParser`, `StandardGattPnpParser`, `GenericBluetoothAudioAdapter` (`READ_ONLY_VERIFIED`), and `AppleContinuityCoreAdapter` (`PARSER_TESTED`, read-only, `0x0F` -> `null`, no speculative ANC/Find My/firmware writes).
2. **Versioned Device Catalog & 4-Level Visual Asset Pipeline (`WP-03.03`):**
   - Keep `assets/earbuds_catalog.json` intact for existing callers/tests.
   - Add `assets/device_catalog/universal_models_v1.json` with versioned schema, verified fingerprints, `ChargingCaseType`, capability declarations, and license metadata.
   - Add `DeviceVisualAssetResolver` in `earbuds-core` implementing the 4-level hierarchy (`LEVEL_A_BUNDLED`, `LEVEL_B_APPROVED_DOWNLOAD`, `LEVEL_C_VECTOR_FALLBACK`, `LEVEL_D_USER_PHOTO`) with HTTPS allowlist + hash verification + bounded cache eviction policy.
3. **Zero-Regression Protection:**
   - Do not modify WP-02.01B/C/D audio/session files, Sentry work, desktop work, or existing Room/DataStore schemas.
   - Verify sequentially via `:earbuds-core:test` and `:app:testDebugUnitTest`.

## Consequences

- All universal domain logic, capability classification, battery freshness waterfall, SafetyGate, protocol parsers, and state machines are 100% pure-Kotlin JVM-testable in `earbuds-core` with sub-second test execution and zero Android framework mocking.
- Android app layers can adopt these contracts incrementally behind feature flags without risking Xiaomi or existing UI regressions.
- **Decoder Consolidation Roadmap:** `app/` currently retains `FastPairDecoder.kt` and `AppleContinuityDecoder.kt` (aligned on `0x0F` unknown nibble -> `percent = null, charging = null`). Consolidating `app/` callers onto `earbuds-core`'s `StandardBluetoothParsers` is explicitly scheduled for **WP-03.06** alongside Device UI/ViewModel integration.
