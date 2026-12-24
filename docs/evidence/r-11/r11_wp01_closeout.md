# HORUS R11-WP01 — Unified Device Identity, `E0..E5` Evidence Model & Single-Source Catalog Consolidation Closeout

- **Work Package:** `R11-WP01` (Authorized per owner directive after `R-11 Phase 0`)
- **Product:** HORUS Audio Suite (`com.horus.audiocompanion`)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)
- **Gradle Module Graph:** **Unchanged 2-module graph** (`:earbuds-core`, `:app`) — zero new Gradle modules created (`:diagnostics-lab` deferred until `R11-WP05`).
- **Verification Status:**
  - **`:earbuds-core:test` (`Layer A`):** `VERIFIED` (`COMPILE` + `UNIT`: **12 / 12 PASS**, 3 suites, 0 failures, 0 errors, 0 skipped) → `docs/evidence/r-11/r11_wp01_tests.txt`
  - **Focused `:app:testDebugUnitTest` (`Layer B` + `Layer C` regression):** `VERIFIED` (`COMPILE` + `UNIT`: **69 / 69 PASS**, 15 suites, 0 failures, 0 errors, 0 skipped) → `docs/evidence/r-11/r11_wp01_tests.txt`
  - **`:app:assembleDebug` (`BUILD_VERIFIED`, Gradle stopped):** `VERIFIED` (`ASSEMBLE_EXIT=0`) → `docs/evidence/r-11/r11_wp01_assemble_debug.txt`
    - **APK Path:** `android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk`
    - **APK Size:** `94,097,426` bytes
    - **APK Timestamp:** `2026-12-23 07:37:56`
    - **APK SHA-256:** `507B8B0BDED2F7D05C57F03F744C88E7989F28093AAAB74738ADDC812D7C421A`
  - **Physical Device Verification:** `DEVICE_VERIFICATION_NOT_EXECUTED` (`NEEDS_HUMAN` — zero ADB commands executed per policy).
  - **`R11-WP02` Status:** NOT STARTED (stopped cleanly at `R11-WP01` gate).

---

## 1. Deliverables Implemented

### 1.1 Evidence & Capability Truthfulness Model (`:earbuds-core`)
- Created `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CapabilityEvidenceModel.kt`:
  - `EvidenceLevel` (`E0_UNKNOWN`, `E1_OBSERVED`, `E2_HYPOTHESIZED`, `E3_EXPERIMENTAL`, `E4_VALIDATED`, `E5_VERIFIED`).
  - `CapabilityState` (`UNKNOWN`, `NOT_TESTED`, `OBSERVED`, `HYPOTHESIZED`, `EXPERIMENTAL`, `VALIDATED`, `VERIFIED`, `PARTIAL`, `UNSUPPORTED`, `UNAVAILABLE`, `STALE`, `BLOCKED_BY_HARDWARE`, `BLOCKED_BY_FIRMWARE`, `BLOCKED_BY_SECURITY`, `NEEDS_HUMAN`) with bidirectional mapping to existing `CapabilitySupportState`.
  - `CapabilityEvidenceRecord` separating `confidenceScore` (`0.0..1.0` or `null`) from `evidenceLevel`, plus `CapabilityEvidenceMatrix` storing per-capability state without ever collapsing into a global "Fully Supported" boolean.
  - `EvidencePromotionPolicy` enforcing non-automatic promotion: `canAutoPromoteFromConfidence(...) == false`; `E4_VALIDATED` requires specific model + protocol/transport + capture reference + ISO date; `E5_VERIFIED` requires prior `E4_VALIDATED` plus all 6 verification fields (`deviceModel`, `revisionOrLimitation`, `protocolOrTransport`, `captureReference`, `reproducibleTestRef`, `verifiedDateIso`); `validateRecordConsistency(...)` audits and flags fabricated claims.

### 1.2 Unified Device Identity & Explicit Ambiguity Matching (`:earbuds-core` + `:app` bridge)
- Created `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UnifiedDeviceIdentityEngine.kt`:
  - Deterministic `IdentityMatchResult` supporting all 5 match outcomes:
    1. `EXACT_MODEL_AND_REVISION`
    2. `EXACT_MODEL_UNKNOWN_REVISION`
    3. `RELATED_MODEL_UNVERIFIED`
    4. `UNKNOWN_DEVICE`
    5. `CONFLICTING_IDENTITY_EVIDENCE`
  - Enforces strict honesty invariants: Bluetooth name alone, `0xFE2C` service UUID alone, OUI alone, or manufacturer ID alone NEVER promotes to `EXACT_MODEL_AND_REVISION`; research-only (`E0_UNKNOWN`) models NEVER promote to `EXACT_MODEL_AND_REVISION`; ambiguous multi-model or family matches preserve `candidateModelIds`; contradictory signals deterministically yield `CONFLICTING_IDENTITY_EVIDENCE`.
- Wired into `UniversalCompanionBridge.kt` (exposing additive `identityMatchOutcome`, `identityEvidenceLevel`, and `capabilityEvidence` while preserving 100% of `UniversalCompanionBridgeTest` contracts) and bridged in `DeviceIdentityEvaluator.kt` (`assessUnified(...)` / `toLegacyAssessment(...)`, preserving `BleScannerManager.kt` and `DeviceIdentityEvaluatorTest`).

### 1.3 Single-Source Catalog Consolidation (Resolves `R11-F04` / `R11-F05`)
- **Caller Audit Completed:**
  - `HorusViewModel.kt:97` → `UniversalModelCatalogLoader.loadFromAssets` (`device_catalog/universal_models_v1.json`)
  - `BluetoothAutoDetectMonitor.kt:58`, `EarbudsBatteryHeroSection.kt:81`, `EarbudsIntelligenceSections.kt:63` → `EarbudsCatalogParser.loadFromAssets`
  - `EarbudsIntelligenceSections.kt:72` → `DeviceCapabilityPackParser.loadFromAssets`
  - Direct legacy file unit tests (`EarbudsIdentityCatalogTest`, `Wp5EarbudImagesTest`, `HorusM1RecoveryAndAncTest`, `EarbudsIntelligenceAndFixturesTest`) read `earbuds_catalog.json` / `device_capabilities_registry.json`.
- **Consolidation Proof:**
  - Created `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CanonicalDeviceCatalog.kt` (`CanonicalCatalogLoader` + zero-dependency pure-Kotlin `CoreMiniJson`) so `:earbuds-core` is the single canonical parser and consistency validator for `assets/device_catalog/universal_models_v1.json`.
  - Enriched `app/src/main/assets/device_catalog/universal_models_v1.json` as the ONE canonical source of truth:
    - **Xiaomi Redmi Buds 4 Lite (`XIAOMI_M2231E1` / `M2231E1`):** strictly encoded from `docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md`: `E4_VALIDATED` for identity (`08c750`, SDP `0x02B0:0x042C`), passive L/R Fast Pair battery, SBC-only A2DP codec, `case=-1`/`0x7F` (`UNAVAILABLE`), `0x180F` BAS (`UNSUPPORTED`), `0x180A` DIS (`UNSUPPORTED`), `hardware_anc` (`BLOCKED_BY_HARDWARE`), `charge_cycle_count` (`UNSUPPORTED`); `0x1101` SPP marked `OBSERVED` (`E1_OBSERVED`) + `classic_spp_0x1101_protocol` `NOT_TESTED` (`E0_UNKNOWN`); `firmware_readback` `UNKNOWN` (`E0_UNKNOWN`) and `firmware_flashing` `BLOCKED_BY_SECURITY` (`E0_UNKNOWN`). **Zero fabricated `E5_VERIFIED` claims.**
    - **Untested models & families (`BOSE_NC700_CD8256`, `APPLE_2024`, `GOOGLE_00000A`, `SAMSUNG_GALAXY_BUDS_FAMILY`, `HUAWEI_FREEBUDS_FAMILY`, `SONY_AUDIO_FAMILY`):** truthfully marked `E0_UNKNOWN` / `NOT_TESTED` / `BLOCKED_BY_SECURITY`.
  - Created `app/.../bluetooth/CanonicalCatalogBridge.kt` and routed `UniversalModelCatalogLoader`, `EarbudsCatalogParser.loadFromAssets`, and `DeviceCapabilityPackParser.loadFromAssets` to project from the single canonical `universal_models_v1.json` at runtime, eliminating silent drift across all runtime readers.
  - Preserved legacy assets `earbuds_catalog.json` and `device_capabilities_registry.json` on disk with explicit `"deprecated_notice"` headers for backward-compatible legacy tests, verified against canonical projections in `R11CatalogConsolidationAndIdentityBridgeTest`.

---

## 2. Exact Files Created & Modified

### Created
- `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CapabilityEvidenceModel.kt`
- `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UnifiedDeviceIdentityEngine.kt`
- `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CanonicalDeviceCatalog.kt`
- `android/HorusAudioCompanion/earbuds-core/src/test/kotlin/com/horus/earbudscore/R11EvidenceAndIdentityTest.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/CanonicalCatalogBridge.kt`
- `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/bluetooth/R11CatalogConsolidationAndIdentityBridgeTest.kt`
- `docs/evidence/r-11/r11_wp01_tests.txt`
- `docs/evidence/r-11/r11_wp01_assemble_debug.txt`
- `docs/evidence/r-11/r11_wp01_closeout.md`

### Modified
- `android/HorusAudioCompanion/app/src/main/assets/device_catalog/universal_models_v1.json`
- `android/HorusAudioCompanion/app/src/main/assets/earbuds_catalog.json` (deprecation notice only)
- `android/HorusAudioCompanion/app/src/main/assets/device_capabilities_registry.json` (deprecation notice only)
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/UniversalCompanionBridge.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/EarbudsIdentityCatalog.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/DeviceIdentityEvaluator.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/capability/DeviceCapabilityRegistry.kt`

---

## 3. Protected Boundary Confirmation

Verified via read-only file timestamp and `git diff --cached` check:
- **Gradle build graph & dependencies:** `settings.gradle.kts`, `app/build.gradle.kts`, `earbuds-core/build.gradle.kts` — **UNTOUCHED** (zero new modules, zero new dependencies).
- **`R-02 / R-02B` video files (`media/video/*`):** **UNTOUCHED** (`HorusVideoHotfixRegressionTest`: 6/6 PASS).
- **`R-03` audio/DSP/arbitrator files (`HorusSessionBrain`, `AudioEffectArbitrator`, `HorusMedia3AudioProcessor`, `HorusPcmPlayer`, `HorusTruePeakDsp`, `horus-dsp`):** **UNTOUCHED** (`AudioEffectArbitratorTest`: 4/4 PASS).
- **`WP-02` services, `BleScannerManager.kt`, `HorusSettingsScreen.kt`, `AndroidManifest.xml`, Sentry config, desktop, `.cursor/`, `.gemini/`, `AGENTS.md`:** **UNTOUCHED**.
- **Forbidden operations:** Zero Git write commands, zero ADB commands, zero GATT/firmware writes, zero cache deletions, zero `gradlew clean`.

---

## 4. Verification Breakdown (C1-Only JVM Profile)

### `:earbuds-core:test` (3 suites — 12 / 12 PASS)
| Suite | Passed | Failed | Errors | Skipped |
|---|---|---|---|---|
| `com.horus.earbudscore.CoreTest` | 4 | 0 | 0 | 0 |
| `com.horus.earbudscore.R11EvidenceAndIdentityTest` *(NEW)* | 3 | 0 | 0 | 0 |
| `com.horus.earbudscore.UniversalCompanionCoreTest` | 5 | 0 | 0 | 0 |

### Focused `:app:testDebugUnitTest` (15 suites — 69 / 69 PASS)
| Suite | Passed | Failed | Errors | Skipped |
|---|---|---|---|---|
| `R11CatalogConsolidationAndIdentityBridgeTest` *(NEW)* | 3 | 0 | 0 | 0 |
| `UniversalCompanionBridgeTest` | 4 | 0 | 0 | 0 |
| `EarbudsIdentityCatalogTest` | 4 | 0 | 0 | 0 |
| `EarbudsIntelligenceAndFixturesTest` | 5 | 0 | 0 | 0 |
| `AppleContinuityAndCodecTest` | 5 | 0 | 0 | 0 |
| `EarbudsPhase1CharacterizationTest` | 4 | 0 | 0 | 0 |
| `FirmwareAnalyzerTest` | 3 | 0 | 0 | 0 |
| `Wp4EarbudsIdentityAndCapabilitiesTest` | 4 | 0 | 0 | 0 |
| `Wp5EarbudImagesTest` | 4 | 0 | 0 | 0 |
| `DeviceIdentityEvaluatorTest` | 3 | 0 | 0 | 0 |
| `EarbudsIdentityAndImageTest` | 3 | 0 | 0 | 0 |
| `HorusSecurityAuditTest` | 10 | 0 | 0 | 0 |
| `HorusUiArchitectureAuditTest` | 7 | 0 | 0 | 0 |
| `AudioEffectArbitratorTest` | 4 | 0 | 0 | 0 |
| `HorusVideoHotfixRegressionTest` | 6 | 0 | 0 | 0 |

### Debug APK (`:app:assembleDebug` — `ASSEMBLE_EXIT=0`, Gradle stopped)
- **Path:** `android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk`
- **Size:** `94,097,426` bytes
- **Timestamp:** `2026-12-23 07:37:56`
- **SHA-256:** `507B8B0BDED2F7D05C57F03F744C88E7989F28093AAAB74738ADDC812D7C421A`

---

## 5. Stop Gate

`R11-WP01` is complete and verified (`SOURCE_VERIFIED`, `UNIT_TEST_VERIFIED`, `BUILD_VERIFIED`). Execution is **STOPPED** cleanly before `R11-WP02` awaiting explicit owner approval.
