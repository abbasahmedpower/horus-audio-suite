# HORUS R-11 Phase 0 — Read-Only Architecture, Hardware, Firmware & Protocol Audit

- **Work Package:** `R-11 Phase 0` — Universal TWS Hardware Intelligence, Firmware Preservation & Protocol Research (Read-Only Architecture & Feasibility Audit)
- **Product:** HORUS Audio Suite (`com.horus.audiocompanion`)
- **Owner:** Eng. Abbas Abu Al-Ata — CyberHorus Tech
- **Repository:** `D:\projects and VS\projects\buds-ble-lab`
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion`
- **Execution Mode:** `STRICT READ-ONLY AUDIT` — Zero source edits, zero new Gradle modules, zero Gradle/Cargo builds, zero ADB commands, zero Git writes, zero hardware writes.
- **Audit Scope Boundary:** Only this single audit report (`docs/evidence/r-11/r11_phase0_architecture_audit.md`) was created in Phase 0.

---

## 0. Preflight Baseline & Historical Evidence Reality Check

### 0.1 Verified Local Repository & Module State

| Dimension | Verified Value | Evidence Source |
|---|---|---|
| Git Branch | `main` | Read-only `git branch --show-current` |
| Git `HEAD` | `e787a73a937056e061f6d08afbad9fa2eb3af0b8` | Read-only `git rev-parse HEAD` |
| Staged Files | `0` | Read-only `git diff --cached --name-status` |
| Working Tree State | Dirty (`91` lines in `git status --short`: uncommitted WP-02, WP-03, R-02/R-02B, R-03, Sentry, desktop, and evidence files) | Read-only `git status --short` |
| Active Gradle Modules | **2 modules only:** `:app` and `:earbuds-core` | `android/HorusAudioCompanion/settings.gradle.kts` |
| Android SDK / Toolchain | `compileSdk = 35`, `minSdk = 28`, `targetSdk = 35`, Media3 `1.5.1`, Room `2.6.1`, Glance `1.1.1`, Sentry `6.29.0` | `android/HorusAudioCompanion/app/build.gradle.kts` |
| `:earbuds-core` Dependencies | Pure Kotlin JVM library (`junit:4.13.2` test-only; zero Android SDK, zero JSON/reflection/network dependencies) | `android/HorusAudioCompanion/earbuds-core/build.gradle.kts` |
| Host Build Resource Constraint | Constrained Windows host (`C:` previously hit `0` bytes free during R-02B; Gradle requires C1-only `-Xmx1024m -XX:MaxMetaspaceSize=288m -XX:TieredStopAtLevel=1` with `F:\Temp` and `F:\.gradle`) | `docs/evidence/r-02/r02b_hotfix_closeout.md:9`, `docs/evidence/r-03/r03_closeout.md:74` |

### 0.2 Historical Evidence Review (Strict Truthful Vocabulary)

Per Section 1.2, historical build/test reports are strictly separated from physical-device, runtime-profiling, and cross-language verification:

| Track | Reported / Recorded Evidence | Honest Current Verification Status | Explicit Limitations / Discrepancies |
|---|---|---|---|
| **WP-02 (OEM Audio Boost & Session Tracking)** | `android.permission.DUMP` declared in `AndroidManifest.xml`; `HorusOemSessionOrchestratorTest` 6/6 PASS | `SOURCE_VERIFIED`, `UNIT_TEST_VERIFIED`, `BUILD_VERIFIED`, `DEVICE_VERIFICATION_PARTIAL` (`WP02_DIRECT_PATH_OPTIONAL_WITH_FALLBACK`) | Live USB `pm grant android.permission.DUMP` and physical Vivo/OnePlus/OPPO verification remain `NEEDS_HUMAN` / `NOT_VERIFIED`. |
| **WP-03.00–03.06 (Universal Earbuds Core & Read-Only Seam)** | `:earbuds-core:test` 9/9 PASS; `UniversalCompanionBridgeTest` 4/4 PASS; `BleScannerManager` adds `0x004C` filter; `FastPairDecoder`/`AppleContinuityDecoder` delegate to `:earbuds-core` | `SOURCE_VERIFIED`, `UNIT_TEST_VERIFIED`, `BUILD_VERIFIED`, `DEVICE_VERIFICATION_NOT_EXECUTED` | Only Redmi Buds 4 Lite (`M2231E1`) has prior raw BT/GATT captures (`E4`); post-WP-03.06 live AirPods/Beats and Redmi UI verification on phone remain `NEEDS_HUMAN`. |
| **R-02 / R-02B (Media3 Decoder Engine & Live Video Hotfix)** | `r02_live_video_logcat.txt` proved R-02 black-screen bug (`Render: 0, Drop: 196`); R-02B hotfix achieved `89/89 PASS` (`r02b_unit_tests.txt`), later bundled into R-03 APK | `SOURCE_VERIFIED`, `UNIT_TEST_VERIFIED`, `BUILD_VERIFIED`, `DEVICE_VERIFICATION_NOT_EXECUTED` | **Discrepancy noted:** `r03_closeout.md:65` casually labeled R-02B video files "device-verified", whereas `r02b_hotfix_closeout.md:9-10` explicitly records R-02B APK build & live device re-test as `NEEDS_HUMAN` and no post-R-02B logcat exists. R-02B video is **NOT** `DEVICE_VERIFIED`. |
| **R-03 (AudioEffectArbitrator, Multichannel Downmix, Zero-Alloc DSP, Rust True-Peak)** | Android unit tests `248/248 PASS` (`r03_android_tests.txt`); Debug APK `94,097,426` B (`751CC341757A37FE2CF5497D521371EB3A6D27D7672642424B45A8BFAECADA78`, `2026-12-23 05:07:00`); Rust `horus-dsp` `57 passed, 0 failed, 1 ignored` (`r03_rust_dsp_test.txt`). Flag `HorusAudioArbitrationFlags.enableAudioEffectArbitrator = true`. | `SOURCE_VERIFIED`, `UNIT_TEST_VERIFIED`, `BUILD_VERIFIED`, `DEVICE_VERIFICATION_NOT_EXECUTED` | Physical 5.1/7.1 playback and live session arbitration are `NEEDS_HUMAN`; **no runtime zero-allocation profiler trace** (Perfetto/Android Studio Memory Profiler) exists; **no cross-language Kotlin↔Rust shared-vector parity test** exists (`NOT_VERIFIED`). |

---

## Section A — Existing Capability Inventory

Evidence Levels used throughout: **`E0`** Unverified claim · **`E1`** Documented/public spec · **`E2`** Parser/unit-tested only · **`E3`** Mock/fixture-tested · **`E4`** Real device observed (capture/log) · **`E5`** Repeatedly verified across sessions/firmware.

| Capability | Implementation Summary | Exact File(s) & Line Range | Runtime Integration Status | Test Coverage | Actual Evidence State | Missing Functionality | Protected Dependencies | Status |
|---|---|---|---|---|---|---|---|---|
| **BLE Passive Scanner** | Scans BLE with two hardware `ScanFilter`s: Google Fast Pair `0xFE2C` and Apple Company ID `0x004C` (`LOW_POWER` / `BALANCED` / `LOW_LATENCY`, permission & BT-state aware). | `app/.../bluetooth/BleScannerManager.kt:1-453` (`ScanFilter` at `L409-417`) | **Production-connected** (driven by `HorusViewModel` / `HorusPlaybackService`) | Covered indirectly via decoder & bridge tests; Android BLE stack not unit-testable on JVM | `E4` for Redmi `0xFE2C`; `E2` for Apple `0x004C` | Hardware `ScanFilter` drops all non-Fast-Pair / non-Apple BLE devices (Samsung, Huawei, Sony, JBL, Anker, OnePlus without `0xFE2C`, generic BLE peripherals). No optional unfiltered lab discovery mode. | `BleScannerManager.kt` (WP-03.06 protected) | Production-connected |
| **Classic BT / Audio Route Observer** | Tracks bonded Classic devices, `ACTION_ACL_CONNECTED/DISCONNECTED`, A2DP/HFP profile proxies, and `AudioManager` active communication/media routes. | `app/.../bluetooth/BluetoothAutoDetectMonitor.kt:1-279` (`L128-148` receivers) | **Production-connected** | Covered by existing app unit tests | `E4` (Redmi Buds 4 Lite Classic route) | No `ACTION_VENDOR_SPECIFIC_HEADSET_EVENT` (HFP AT battery/vendor events), no SDP UUID capture persistence, no Classic RFCOMM/SPP client. | WP-02 route safety (`HorusSessionBrain`) | Production-connected |
| **A2DP Codec Inspector** | Read-only reflection inspection of active `BluetoothA2dp` codec config (SBC/AAC/aptX/LDAC/LHDC, sample rate, bit depth, channel mode). | `app/.../bluetooth/BluetoothCodecInspector.kt:1-341` (`L240-310`) | **Production-connected** | App unit tests | `E4` (Redmi Buds 4 Lite SBC confirmed; LDAC/LHDC/aptX `E1/E2`) | No LE Audio / LC3 capability inspection; reflection-dependent across OEM Android 14–16 ROMs. | Read-only audio telemetry | Production-connected |
| **Fast Pair (`0xFE2C`) Decoder** | Delegates raw `0xFE2C` payload parsing (3-byte Model ID + battery frame L/R/Case + charging flags + `0x7F`/`0x0F` unknown handling) to `:earbuds-core` `StandardFastPairParser`. | `app/.../bluetooth/FastPairDecoder.kt:1-118`; `earbuds-core/.../StandardBluetoothParsers.kt:1-145` | **Production-connected** | `UniversalCompanionCoreTest`, `UniversalCompanionBridgeTest`, decoder parity tests | `E4` (Redmi `0x08C750` L/R); `E2/E3` (general Fast Pair frames) | No Account Key decryption, no active GATT Fast Pair characteristics (`0x1234`–`0x1238`), no encrypted battery frames. | `:earbuds-core` + `FastPairDecoder.kt` | Production-connected |
| **Apple Continuity (`0x004C`) Decoder** | Delegates Type `0x07` Proximity Pairing decoding (16-byte AirPods/Beats payload: Model ID, L/R/Case nibbles, lid counter, charging bits; `0x0F` → `percent=null, isCharging=null`) to `:earbuds-core` `AppleContinuityCoreAdapter`. | `app/.../bluetooth/AppleContinuityDecoder.kt:1-77`; `earbuds-core/.../StandardBluetoothParsers.kt:146-260` | **Production-connected** | `UniversalCompanionCoreTest`, parity tests | `E2` (parser/unit-tested ONLY; **0 real AirPods/Beats captures in repo**) | No real hardware capture validation, no Flip/in-ear/ANC status bits validation on real hardware, no encrypted/randomized MAC correlation across rotations. | `:earbuds-core` + `AppleContinuityDecoder.kt` | Production-connected (unverified on hardware) |
| **Universal Companion Bridge & Battery Aggregator** | Loads `assets/device_catalog/universal_models_v1.json`, feeds BLE/Classic/system battery observations into `:earbuds-core` `MultiSourceBatteryAggregator`, `UniversalCapabilityRegistry`, `DeviceVisualAssetResolver`, and `CaseOpenPopupStateMachine`. | `app/.../bluetooth/UniversalCompanionBridge.kt:1-467`; `earbuds-core/.../UniversalBatteryEngine.kt:1-175`; `UniversalStateMachines.kt:1-118` | **Production-connected** (exposed via `HorusViewModel` `StateFlow` into `EarbudsBatteryHeroSection.kt` & `UniversalDeviceHeroStrip.kt`) | `UniversalCompanionBridgeTest` (4/4), `UniversalCompanionCoreTest` (9/9) | `E2/E3` (bridge & unit tests); `E4` for Redmi `M2231E1` catalog entry | Only 3 models in `universal_models_v1.json`; duplicates/coexists with `earbuds_catalog.json` and `device_capabilities_registry.json`; no persistent per-device capability evidence store (`E0..E5`). | `UniversalCompanionBridge.kt`, `AuthoritativeDeviceRepository` schema v3, `HorusBudsWidget` | Production-connected |
| **Legacy Redmi Identity Evaluator & Catalogs** | Evaluates Redmi Buds 4 Lite vs unknown Xiaomi/BT devices; resolves icons/custom local photos (`EarbudsImagePersistence.kt`). | `app/.../bluetooth/DeviceIdentityEvaluator.kt:1-125`; `EarbudsIdentityCatalog.kt:1-431`; `EarbudsImagePersistence.kt:1-370` | **Production-connected** | Legacy unit tests | `E4` (Redmi `M2231E1`) | Parallel `IdentityConfidence` / `TelemetrySource` / `BatteryReading` models diverge from `:earbuds-core` `UniversalDeviceModels.kt`. | `EarbudsBatteryHeroSection.kt`, `AuthoritativeDeviceRepository` | Production-connected (legacy overlap) |
| **Android Firmware Analyzer & Triage UI** | Read-only firmware metadata inspection + SAF `OpenDocument` binary file triage (`<= 8 MiB`: SHA-256, 8-byte hex magic, Shannon entropy, printable ASCII strings). | `app/.../earbuds/FirmwareAnalyzer.kt:1-378`; `app/.../ui/EarbudsIntelligenceSections.kt:1-266` (`L75-101`, `L141-149`) | **Partially wired (STUBBED BLE port)**: `ReadOnlyBlePort` in `EarbudsIntelligenceSections.kt:75-82` returns hardcoded `UnsupportedOperationException("Read-only offline inspection")`; `checkForVendorUpdate` at `L143-148` passes `installedVersion = null` | Unit-tested in `app` | `E2` (triage helper only; **0 real earbud firmware files analyzed**) | No real BLE DIS (`0x2A26`) read, no container/header/partition parser, no signature detection/verification, no `F0..F4` preservation archive/manifest, no immutable original vs derived workspace. | `HorusSettingsScreen.kt` (untouched), read-only UI contract | Experimental / Stubbed |
| **`:earbuds-core` Safety Gate, Adapter Registry, GATT Parsers & Frame Parser** | `UniversalSafetyGate`, `ProtocolAdapterRegistry`, `GenericBluetoothAudioAdapter`, `StandardGattPnpParser` (`0x2A50`), `StandardGattBatteryParser` (`0x2A19`), `BoundedFrameParser`, `SmartPowerStateMachine`, `DriverRegistry`, `DeclarativePacketInterpreter`, `EarbudsFacade`. | `earbuds-core/.../UniversalSafetyAndAdapters.kt:1-187`; `StandardBluetoothParsers.kt:261-315`; `Domain.kt:1-105`; `DeclarativePacketInterpreter.kt:1-46`; `EarbudsFacade.kt` | **DISCONNECTED (0 call sites in `app/src/main/java`)** | `CoreTest.kt`, `UniversalCompanionCoreTest.kt` (9/9) | `E2` (JVM unit-tested only) | Not wired to Android runtime; `UniversalSafetyGate` lacks full operation lifecycle state machine (`REQUESTED..UNKNOWN_RESULT`), backup-tier enforcement (`F0..F4`), and structured audit trail. | `:earbuds-core` existing public API | Disconnected library code |
| **Troubleshooter Engine** | Minimal rule-based troubleshooting helper. | `app/.../earbuds/TroubleshooterEngine.kt:1-41` | Minimal UI helper | Basic | `E2` | Does not consume live transport/GATT/codec/case/battery/firmware evidence. | None | Experimental |
| **Desktop Python GATT Reader, Firmware Triage & Safety Gate** | Windows `Bleak` read-only GATT service/characteristic dumper (`gatt_reader.py`), offline firmware triage (`firmware_triage.py`: SHA-256, block entropy, ELF/AIRO/BES/JL magic, safe Ghidra argv), AI-blocking safety gate (`safety_gate.py`), and 100% simulated `virtual_lab.py`. | `src/buds_lab/core/gatt_reader.py:1-57`; `src/buds_lab/engineering_lab/firmware_triage.py:1-124`; `safety_gate.py:1-75`; `src/buds_lab/firmware/virtual_lab.py:1-106` | **Desktop-only lab scripts** (not connected to Android app) | Desktop lab tests (if any; not executed in Phase 0) | `E4` (`gatt_reader.py` used to capture Redmi `gatt_dump.txt`); `E2` (`firmware_triage.py`); `E0/SIMULATED` (`virtual_lab.py`) | `virtual_lab.py` is purely simulated; no automated BTSnoop ingestion; no shared schema with Android `FirmwareAnalyzer` or `:earbuds-core`. | Desktop workspace (protected) | Desktop Lab / Research |
| **Android Live BLE GATT / Classic RFCOMM / HFP-AT Transports** | **NOT IMPLEMENTED.** Recursive search across `app/src/main/java/**/*.kt` returned **`0` hits** for `BluetoothGatt`, **`0` hits** for `createRfcommSocket`, and **`0` hits** for `ACTION_VENDOR_SPECIFIC_HEADSET_EVENT`. | None in `app/src/main/java` | **Absent** | None | `NOT_VERIFIED` / `UNSUPPORTED` | Cannot read `0x180F` BAS, `0x180A` DIS (`0x2A26`/`0x2A50`), vendor GATT services, Classic SPP/RFCOMM channels, or HFP `AT+IPHONEACCEV` / `+BIND` / vendor AT telemetry on Android. | Must not disrupt active A2DP/HFP audio or Media3 playback | Missing |

---

## Section B — Device and Protocol Evidence Inventory

### 2.1 Ground-Truth Physical Device Evidence Inventory

**Only ONE physical earbud model has verified capture evidence anywhere in this repository:**

| Device Identity | Capture Environment | Observed Identifiers | Observed Protocols & UUIDs | Observed Telemetry | Confirmed Gaps / Unsupported | Evidence Files |
|---|---|---|---|---|---|---|
| **Xiaomi Redmi Buds 4 Lite (`M2231E1`)** *(Owner Unit Only — not assumed identical across all retail hardware revisions)* | Redmi Note 13 Pro (`23117RA68G`, Android 16 / SDK 36, HyperOS 3.0) + Windows 10 `BleakScanner` | BLE Fast Pair Model ID `0x08C750` (`FAST_PAIR_08c750`); Classic SDP `VID=0x02B0 / PID=0x042C`; CoD `0x240404`; Xiaomi Company ID `0x038F` | **Classic SDP:** `0x1101` SPP, `0x110B` A2DP Sink 1.3 (SBC-only, optional codecs `support=0`), `0x110E` AVRCP Controller 1.6, `0x111E` HFP 1.7, `df21fe2c` Fast Pair.<br>**BLE GATT (`gatt_dump.txt`):** ONLY `0x1800` GAP, `0x1801` GATT, `0xFE2C` Fast Pair. | **L/R Battery:** `60%`/`70%` via Windows Bleak `0xFE2C`; `100%`/`100%` via Android `dumpsys` untethered fields.<br>**Case Battery:** `-1` / `0x7F` (`CASE_BATTERY_NOT_EXPOSED` / `UNAVAILABLE`). | **BLE `0x180F` BAS:** `UNSUPPORTED`<br>**BLE `0x180A` DIS (`0x2A26` FW rev):** `UNSUPPORTED`<br>**LE Audio (`LC3`):** `-1` (`UNSUPPORTED`)<br>**Hardware ANC / Transparency:** `UNSUPPORTED_BY_HARDWARE`<br>**SPP `0x1101` protocol:** `UNKNOWN` (no BTSnoop capture)<br>**Firmware version / OTA protocol:** `UNKNOWN` | `docs/evidence/boost/bt_dump_baseline.txt` (L287, L358), `docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md`, `docs/hardware/CASE_BATTERY_COMPATIBILITY_MATRIX.md`, `research_archive/gatt_dump.txt`, `research_archive/traffic_log.txt`, `assets/device_capabilities_registry.json:20-28` |
| **Apple AirPods / Beats (e.g., `APPLE_2024`)** | **None in repo** | Company ID `0x004C`, Continuity Type `0x07` | Passive BLE `0x004C` scan filter + parser (`E2`) | None captured | Zero real hardware captures; model-specific status/lid/in-ear/ANC bytes unverified on real devices | `assets/device_catalog/universal_models_v1.json`, `StandardBluetoothParsers.kt:146-260` |
| **Bose NC 700 (`0xCD8256`) & Google Sample (`0x00000A`)** | **None in repo** | Fast Pair `0xCD8256` (`RESEARCH_ONLY` / `PROBABLE`), `0x00000A` | Catalog entries only (`E1`) | None captured | Zero physical captures; zero GATT/RFCOMM captures | `assets/device_catalog/universal_models_v1.json`, `assets/earbuds_catalog.json` |
| **Samsung, Huawei, OnePlus/OPPO/realme, Sony, JBL, Anker, Nothing, Generic TWS** | **None in repo** | Documented at high level in `manufacturer_companion_feature_matrix.md` only | None implemented beyond generic Classic A2DP/HFP route + Fast Pair `0xFE2C` if advertised | None captured | Filtered out of BLE scan if not advertising `0xFE2C` or `0x004C`; zero GATT/RFCOMM/HFP-AT inspection | `docs/research/manufacturer_companion_feature_matrix.md` |

### 2.2 Protocol Coverage & Capture Tooling Inventory

| Layer / Protocol | Android App Implementation | Desktop Python Lab | Capture & Analysis Tooling Status |
|---|---|---|---|
| **BLE Passive Advertising** | `BleScannerManager.kt` (`0xFE2C` + `0x004C` filters only) | Windows `BleakScanner` (`traffic_log.txt`) | Active on Android (filtered); passive unfiltered capture unavailable in app |
| **BLE GATT Read-Only** | **0 implementations (`BluetoothGatt` = 0 hits)**; `EarbudsIntelligenceSections.kt:75-82` uses a stubbed `ReadOnlyBlePort` | `src/buds_lab/core/gatt_reader.py` (working read-only Bleak dumper) | Android GATT inventory impossible today |
| **Bluetooth Classic SDP / RFCOMM / SPP** | **0 implementations** (`createRfcommSocket` = 0 hits); bonded device names & A2DP/HFP states only | `research_archive/probe_buds.py.disabled` (disabled) | `0x1101` SPP exposed on Redmi `M2231E1` has never been passively observed via BTSnoop |
| **HFP (`AT+IPHONEACCEV`, `+BIND`, vendor AT)** | **0 implementations** (`ACTION_VENDOR_SPECIFIC_HEADSET_EVENT` = 0 hits) | None | Missing universal fallback for Classic-only battery/headset telemetry |
| **A2DP / AVRCP** | `BluetoothAutoDetectMonitor.kt`, `BluetoothCodecInspector.kt` | None | Read-only codec & connection telemetry working (`E4` for SBC) |
| **HCI / BTSnoop Capture & Decoding** | None | None | **Blocked/Pending (`NEEDS_HUMAN`):** On owner's Redmi Note 13 Pro, `persist.bluetooth.btsnooplogmode` was empty; `tshark` is not installed on the Windows host; 6-scenario lid/charging capture in `docs/evidence/earbuds/README_CAPTURE_STEPS.md` has not been captured yet |
| **External Vendor Reference** | **Never imported into HORUS** | Read-only forensic reference only (`D:\projects and VS\New folder\xiaomi earbuds`) | Strictly external research material; zero proprietary code/assets/keys/protocol bytes copied into HORUS |

---

## Section C — Firmware Acquisition and Backup Feasibility Matrix

### Backup Classification Levels
- **`F0` — No Backup Available:** No firmware artifact or metadata exists.
- **`F1` — Metadata Backup Only:** Version string, hardware/board ID, chip ID, codec/capability snapshot.
- **`F2` — Official Package Backup:** Preserved signed official vendor OTA package with SHA-256 and provenance (NOT a full flash/NVRAM backup).
- **`F3` — Partial Logical Backup:** Official package plus exportable non-volatile config/settings (still NOT full SoC flash/calibration).
- **`F4` — Verified Raw Flash / Full Recovery Backup:** Complete verified flash/bootloader/calibration dump + proven hardware recovery path (typically requires open hardware or authorized bench tooling).

### 3.1 Exact 13-Row Matrix — Xiaomi Redmi Buds 4 Lite (`M2231E1`, Owner Unit)

| # | Capability | Status | Backup Tier Applicability | Exact Evidence & Technical Rationale |
|---|---|---|---|---|
| 1 | Current firmware version readout | `UNKNOWN` / `PARTIAL` | `F1` | BLE DIS `0x180A` / `0x2A26` is confirmed `UNSUPPORTED` (`gatt_dump.txt`, `device_capabilities_registry.json:25`). Classic SPP `0x1101` exists (`bt_dump_baseline.txt`), but read-only version query protocol is unverified (`btsnoop_hci.log` not yet captured). |
| 2 | Official OTA package acquisition | `UNKNOWN` | `F2` | No official Xiaomi `M2231E1` OTA file is archived in the repo, and no legitimate user-supplied or authorized capture workflow has acquired one yet. |
| 3 | Official package archival | `PARTIAL` | `F2` | Android `FirmwareAnalyzer.triageFirmwareImage()` (`FirmwareAnalyzer.kt:304-319`) and Python `firmware_triage.py` can hash (`SHA-256`) a user-selected file, **but** no immutable `F2` preservation manifest, quarantine store, or original-vs-derived workspace isolation exists yet. |
| 4 | Official package integrity verification | `PARTIAL` | `F2` | Local `SHA-256` hashing works (`E2`), **but** no expected-digest pinning, container CRC/TLV verification, or reproducible package schema exists. |
| 5 | Signature verification availability | `UNSUPPORTED` (`SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE`) | `F2` | No vendor public key, certificate chain, or signature envelope format is documented or verified for `M2231E1`. |
| 6 | Live firmware readback over BLE/Classic | `UNKNOWN` (expected `UNSUPPORTED`) | `F4` | No readback GATT characteristic or SPP command is observed; consumer Bluetooth TWS SoCs typically disable OTA flash readback via Secure Boot / RDP / JTAG lockout. |
| 7 | Charging case firmware readout / acquisition | `UNKNOWN` | `F1` / `F2` | Case exposes no independent BLE advertisement (`untethered_case_battery=-1` / `0x7F`) and no observed GATT/USB-DFU interface. |
| 8 | Hardware-assisted flash readback feasibility | `UNKNOWN` (`BLOCKED`) | `F4` | Exact SoC part number, flash chip, SWD/UART/SPI test pads, and readout-protection fuses are not verified from physical inspection; destructive teardown is unapproved. |
| 9 | Bootloader / recovery mode documentation | `UNKNOWN` (`BLOCKED`) | `F4` | No verified recovery entry sequence, ROM bootloader protocol, or emergency unbrick procedure exists for `M2231E1`. |
| 10 | Official firmware installation feasibility | `BLOCKED` | Requires `F2` + verified protocol | Blocked: unknown SPP/OTA transport protocol, unverified authentication/signature flow, no battery/thermal/case-link guard, no rollback/recovery path. |
| 11 | Official downgrade feasibility | `BLOCKED` | Requires anti-rollback proof | Blocked: anti-rollback fuse/version-monotonicity behavior is `UNKNOWN`; downgrade attempts risk permanent bricking. |
| 12 | Custom firmware feasibility | `BLOCKED` (`UNSUPPORTED`) | Requires unlocked bootloader + `F4` | Blocked: closed commercial earbud with unverified SoC, likely signed boot chain, zero open SDK/HAL, and zero recovery path. (Contrast with Nordic `nRF5340 Audio DK` open dev kit.) |
| 13 | Brick recovery feasibility | `UNKNOWN` (`BLOCKED`) | `F4` | No verified wireless or wired recovery path exists. Backup availability (`F1/F2`) MUST NEVER be conflated with restoration/recovery capability. |

### 3.2 Cross-Vendor Firmware Acquisition & Backup Feasibility Summary

| Device / Family | FW Version Readout | Official OTA Acquisition | Signature Verification | Live Wireless Readback | Custom FW / Downgrade | Brick Recovery | Highest Realistic Backup Tier Today |
|---|---|---|---|---|---|---|---|
| **Xiaomi / Redmi (`M2231E1`)** | `UNKNOWN` (`0x180A` absent; `0x1101` unverified) | `UNKNOWN` | `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` | `UNKNOWN` (likely `UNSUPPORTED`) | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` (repo has 0 files) -> target `F1/F2` via passive capture & user archive |
| **Apple AirPods / Beats** | `UNKNOWN` on Android (private AAP/L2CAP; not in repo) | `UNKNOWN` (Apple-signed OTA) | `BLOCKED_BY_SIGNATURE_REQUIREMENTS` | `UNSUPPORTED` | `BLOCKED` | `UNSUPPORTED` (Apple proprietary) | `F0` -> target `F1` |
| **Samsung Galaxy Buds** | `UNKNOWN` (RFCOMM vendor frames; not in repo) | `UNKNOWN` | `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` | `UNSUPPORTED` | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` -> target `F1/F2` (research only) |
| **Huawei FreeBuds** | `UNKNOWN` (vendor protocol; not in repo) | `UNKNOWN` | `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` | `UNSUPPORTED` | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` -> target `F1` |
| **OnePlus / OPPO / realme Buds** | `UNKNOWN` (`0x180A` varies by model) | `UNKNOWN` | `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` | `UNSUPPORTED` | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` -> target `F1` |
| **Sony WF / WH Series** | `UNKNOWN` (Sony SPP protocol; not in repo) | `UNKNOWN` | `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` | `UNSUPPORTED` | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` -> target `F1` |
| **JBL / Bose / Anker / Nothing** | `UNKNOWN` (some expose BLE `0x180A` DIS `0x2A26` once GATT client exists) | `UNKNOWN` | `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` | `UNSUPPORTED` | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` -> target `F1` via standard BLE `0x180A` |
| **Generic TWS** | `PARTIAL` once Android BLE `0x180A` DIS reader is built | `UNSUPPORTED` | `UNKNOWN` | `UNSUPPORTED` | `BLOCKED` | `UNKNOWN` (`BLOCKED`) | `F0` -> target `F1` |
| **Nordic `nRF5340 Audio DK`** *(Open Dev Kit)* | `E1` (Zephyr / MCUmgr / SWD documented in `firmware_lab/nrf5340_audio_dk/README.md`) | Open-source buildable | User-controlled signing keys | `E1` (SWD via J-Link) | `E1` (dev kit only; **explicitly incompatible with `M2231E1`**) | `E1` (SWD reflash) | `F4` *if and only if physical DK is acquired* (currently `NEEDS_HUMAN` / no hardware present) |

**Backup vs Restoration Separation Contract:** Every artifact record MUST separately track `backup_state` (`F0..F4`), `package_integrity_state` (`HASH_VERIFIED / INVALID / UNKNOWN`), `signature_state` (`SIGNATURE_VERIFIED / SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE / UNSIGNED_OBSERVED / UNKNOWN`), and `restoration_feasibility` (`VERIFIED_RECOVERABLE / UNVERIFIED / BLOCKED_BY_SIGNATURE_REQUIREMENTS / BLOCKED_BY_NO_RECOVERY_PATH / UNSUPPORTED`). An `F2` OTA archive NEVER implies `VERIFIED_RECOVERABLE`.

---

## Section D — Firmware Security and Recovery Gap Analysis

1. **Zero Real Firmware Artifacts in Repository:** Neither `android/HorusAudioCompanion` nor `src/buds_lab` contains a real earbud firmware binary. `src/buds_lab/firmware/virtual_lab.py:1-106` is 100% synthetic simulation (`E0`).
2. **Signature Presence vs Verification (`FirmwareAnalyzer.kt` & `firmware_triage.py`):**
   - Current Android `FirmwareAnalyzer.kt:304-319` computes only SHA-256, 8-byte hex header, Shannon entropy, and ASCII strings. It cannot detect PKCS#7/CMS, ECDSA/RSA trailers, TLV signature blocks, or vendor headers, and has **no** trust store.
   - Even when future offline parsers detect a signature structure without an authoritative vendor public key, the system MUST emit **`SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE`** and enforce **`BLOCKED_BY_SIGNATURE_REQUIREMENTS`** for any write/install action — never guessing validity or attempting signature bypass.
3. **Secure Boot, Anti-Rollback & Encryption Blind Spots:**
   - High-entropy regions (`> 7.5` bits/byte in `firmware_triage.py`) cannot distinguish AES/ChaCha20 firmware encryption from LZMA/zlib compression without container header inspection.
   - Anti-rollback counters / eFuse monotonic version floors are completely opaque from passive OTA inspection; attempting downgrade can permanently brick hardware.
4. **Live Readback & Bootloader/Recovery Absence:**
   - No live wireless readback mechanism is verified for any commercial TWS device in the repo.
   - No ROM bootloader, emergency DFU button/case-pin sequence, or dual-bank atomic A/B rollback proof exists for `M2231E1` or any other commercial earbud.
5. **Mandatory Permanently Blocked Operations (Unless Separately Verified + Explicitly Approved Per Model):**
   - Firmware flashing, OTA push, or partial partition writes.
   - Firmware downgrade or anti-rollback probing.
   - Custom/modified firmware builds for closed commercial earbuds.
   - Security bypass, signature stripping, or bootloader unlocking.
   - Undocumented vendor GATT/RFCOMM write fuzzing or brute-force probing.
   - Destructive hardware pinout probing, case disassembly, or unverified SWD/UART voltage injection.

---

## Section E — Protocol Research Gap Analysis

1. **Hardware BLE `ScanFilter` Blind Spot (`BleScannerManager.kt:409-417`):**
   - Production scanning filters strictly on `0xFE2C` (Google Fast Pair) and `0x004C` (Apple Continuity). Devices advertising Samsung (`0x0075`), Huawei (`0x027D`), Sony (`0x012D`), Xiaomi vendor payloads (`0x038F` without `0xFE2C`), JBL/Harman, Anker, Nothing, or standard BLE GATT (`0x180F`/`0x180A`) are **invisible** to HORUS BLE discovery.
   - *Fix path (future WP):* Keep low-power `0xFE2C`+`0x004C` as the default background mode; add an explicit, bounded, user-initiated **Read-Only Discovery Lab Scan** (short window, battery-safe, privacy-safe MAC masking via `BluetoothMacMasker`) that captures raw service UUIDs + manufacturer IDs without writing anything.
2. **Zero Android Active Read-Only Transports (`BluetoothGatt`, `RFCOMM/SPP`, `HFP AT`):**
   - `StandardGattPnpParser` (`0x2A50`) and `StandardGattBatteryParser` (`0x2A19`) exist in `:earbuds-core` (`StandardBluetoothParsers.kt:261-315`) but have **0 callers** in `app/src/main/java`.
   - `EarbudsIntelligenceSections.kt:75-82` injects a stub `ReadOnlyBlePort` that always throws `UnsupportedOperationException`.
   - Android cannot currently enumerate GATT services/characteristics, read `0x180A` Device Information (`0x2A24` Model, `0x2A26` Firmware Rev, `0x2A27` Hardware Rev, `0x2A29` Manufacturer, `0x2A50` PnP ID), read `0x180F` Battery Service, or listen for HFP `ACTION_VENDOR_SPECIFIC_HEADSET_EVENT`.
3. **HCI / BTSnoop Ingestion & Analysis Gap:**
   - No BTSnoop `.log` / PCAPNG parser or sanitized capture importer exists in HORUS Android or desktop lab.
   - Owner's phone had `persist.bluetooth.btsnooplogmode` unset and host PC lacked `tshark`; passive observation of official vendor companion apps (the safest clean-room method for `0x1101` SPP and vendor GATT discovery) is currently manual and uncollected (`NEEDS_HUMAN`).
4. **Unknown Vendor Command Classification & Adapter Isolation:**
   - Every vendor command/characteristic MUST be explicitly tagged as `READ_ONLY_VERIFIED`, `READ_ONLY_OBSERVED`, `WRITE_BENIGN_VERIFIED`, `WRITE_CONFIG_SENSITIVE`, `WRITE_FIRMWARE_CRITICAL`, or `UNKNOWN_PROHIBITED`.
   - Unknown vendor characteristics MUST default to **read-only or skip**; `ProtocolAdapterRegistry` (`UniversalSafetyAndAdapters.kt`) exists in `:earbuds-core` but is disconnected and lacks a `VendorAdapterContract` enforcing read-only isolation, timeout/backoff bounds, and zero interference with active A2DP/HFP streaming.

---

## Section F — Charging Case Intelligence Gap Analysis

| Device / Family | Case Detection | Case ID | Lid Open/Close State | Case Battery | L/R Charging State | Telemetry Source | Freshness Model | Evidence Level | Missing Capabilities |
|---|---|---|---|---|---|---|---|---|---|
| **Xiaomi Redmi Buds 4 Lite (`M2231E1`)** | `UNVERIFIED` (inferred only when buds appear/disappear) | `UNSUPPORTED` / `UNKNOWN` | `UNVERIFIED` (6-scenario lid capture pending) | `CASE_BATTERY_NOT_EXPOSED` (`-1` / `0x7F` observed in `bt_dump_baseline.txt` & Bleak) | `PARTIAL` (Fast Pair battery charging bit parsed in `StandardFastPairParser`, not verified across all 6 lid/charging scenarios) | Passive BLE `0xFE2C` + Android `dumpsys` untethered | 5-state (`LIVE/RECENT/STALE/UNAVAILABLE/NOT_SUPPORTED`) in `:earbuds-core` | `E4` (case battery absent); `E2` (charging bit) | 6-scenario real lid/charge capture (`README_CAPTURE_STEPS.md`); verify whether `0x1101` SPP exposes case battery when buds are inside open case |
| **Apple AirPods / Beats** | `PARSER_TESTED` (Continuity `0x07` frame) | Model ID bytes (`0x07`) | `PARSER_TESTED` (lid counter byte in `StandardBluetoothParsers.kt:146-260`) | `PARSER_TESTED` (`0x0F` = unknown) | `PARSER_TESTED` (L/R/Case charging bits; `0x0F` -> `charging=null`) | Passive BLE `0x004C` | 5-state in `:earbuds-core` | `E2` (**0 real device captures**) | Real hardware verification across AirPods 2/3/4/Pro/Max/Beats; handle BLE address rotation & neighbor popup filtering (`CaseOpenPopupStateMachine`) |
| **Samsung / Huawei / OnePlus / Sony / JBL / Bose / Nothing** | `UNKNOWN` | `UNKNOWN` | `UNKNOWN` | `UNKNOWN` | `UNKNOWN` | Fast Pair `0xFE2C` only if supported by model; vendor protocols absent | 5-state (`UNAVAILABLE`) | `E0/E1` | Unfiltered lab BLE discovery, standard GATT `0x180F` multi-instance battery descriptors (`0x2904`/`0x2901`), HFP AT fallback, model-specific clean-room captures |
| **Generic TWS** | `UNSUPPORTED` | `UNSUPPORTED` | `UNSUPPORTED` | `UNSUPPORTED` unless standard multi-BAS or Fast Pair present | `UNSUPPORTED` | Classic single battery (`BluetoothDevice.EXTRA_BATTERY_LEVEL` / HFP) or single `0x2A19` | 5-state | `E1/E2` | Never fabricate L/R/Case splits from a single generic battery integer (enforced in `UniversalCompanionBridge`, must remain invariant) |

---

## Section G — Proposed Low-Overhead Modular Architecture

### 7.1 Module Strategy: Reuse `:earbuds-core` + Cohesive Packages First (NO 9-Module Explosion)

Given the verified Windows host RAM/disk constraint (Gradle requires C1-only `-Xmx1024m -XX:MaxMetaspaceSize=288m`), creating 9 separate Gradle modules would severely increase Gradle configuration overhead, Kotlin daemon memory pressure, and build times without benefit.

Instead, organize R-11 into **clean logical packages inside the existing 2-module graph** (`:earbuds-core` + `:app`), with **strict dependency direction** (`:app` -> `:earbuds-core`, never reverse):

```text
android/HorusAudioCompanion/
├── earbuds-core/                         [PURE KOTLIN JVM — zero Android SDK, fast JVM tests]
│   └── com.horus.earbudscore/
│       ├── (existing protected files: Domain.kt, UniversalDeviceModels.kt,
│       │    UniversalBatteryEngine.kt, StandardBluetoothParsers.kt,
│       │    UniversalSafetyAndAdapters.kt, UniversalStateMachines.kt,
│       │    DeviceVisualAssetResolver.kt, DeclarativePacketInterpreter.kt)
│       ├── evidence/      [R11-WP01]  E0..E5 EvidenceRecord, CapabilityClaim, PromotionPolicy
│       ├── safety/        [R11-WP02]  OperationSafetyController, OperationRequest, AuditLog, StateMachine
│       ├── catalog/       [R11-WP01]  UnifiedDeviceCatalogSchema (replaces 3 overlapping catalogs)
│       ├── protocol/      [R11-WP03/04/07] ReadOnlyTransportContracts, VendorAdapterContract, GattInventoryModel
│       ├── caseintel/     [R11-WP08]  ChargingCaseStateModel, CaseTelemetryCorrelator
│       └── firmware/      [R11-WP05/06] FirmwareArtifactManifest (F0..F4), TriageHeaderParsers, SecurityAssessment
│
└── app/                                  [ANDROID HOST — Compose UI, Android BT/Audio/SAF adapters]
    └── com.horus.audiocompanion/
        ├── bluetooth/     [existing + additive Android read-only GATT/HFP-AT/Lab-Scan adapters in WP03/WP04]
        ├── earbuds/       [existing FirmwareAnalyzer wired to real ReadOnlyBlePort + SAF preservation in WP05/WP06]
        ├── diagnostics/   [R11-WP09]  Offline capture importer (BTSnoop/JSON), Lab Diagnostics UI screens
        └── (STRICTLY PROTECTED: audio/, media/, HorusSettingsScreen.kt, AuthoritativeDeviceRepository v3)
```

### 7.2 Ten-Point Proof Evaluation: Should a New `:diagnostics-lab` Gradle Module Be Created?

| # | Evaluation Criterion | Now (`R11-WP01..WP04`) | At `R11-WP05` (Offline Firmware Binary & BTSnoop Analysis) |
|---|---|---|---|
| 1 | Clear domain boundary separate from `:earbuds-core`? | **NO** — identity, evidence, safety, and protocol parsers belong directly in `:earbuds-core`. | **YES** — heavy offline binary container parsers, entropy/signature analyzers, and BTSnoop parsers are distinct from live companion logic. |
| 2 | Zero circular dependencies? | N/A | **YES** (`:app` -> `:diagnostics-lab` -> `:earbuds-core`). |
| 3 | Independent JVM test execution without Android runtime? | Already provided by `:earbuds-core:test` (`< 5s`). | **YES** — pure JVM module allows fuzz/fixture testing of malformed binaries and BTSnoop files off-device. |
| 4 | Isolates offline binary/capture work from real-time audio/BT paths? | Not needed yet (no binary/BTSnoop parsers in WP01–04). | **YES** — guarantees zero accidental imports of `AudioEffect`, `ExoPlayer`, `BluetoothGatt`, or UI in offline analyzers. |
| 5 | Avoids bloating `:app` APK/runtime when unused? | Already lightweight. | **YES** — keeps offline research parsers modular and optionally separable in future build flavors/desktop reuse. |
| 6 | Build & memory overhead justified under `-Xmx1024m`? | **NO** — extra Gradle project overhead is premature for WP01–04. | **CONDITIONAL YES** — single pure-JVM module adds minimal Kotlin compile overhead ONLY when WP05 actually lands. |
| 7 | Reusable across Android and future desktop/CLI tooling? | `:earbuds-core` already provides this. | **YES** — pure JVM JAR can run from CLI against desktop captures. |
| 8 | Does it avoid duplicating `:earbuds-core` models? | Creating it early risks model duplication. | **YES** — depends on `:earbuds-core` evidence/manifest contracts. |
| 9 | Preserves existing WP-02 / WP-03 / R-02 / R-03 boundaries untouched? | **YES** | **YES** |
| 10 | Explicitly authorized before creation? | **NO** (Phase 0 forbids new modules). | Requires explicit owner approval at `R11-WP05` kickoff. |

**Verdict:** **Zero new Gradle modules for `R11-WP01` through `R11-WP04`** (build cleanly in `:earbuds-core` + additive `:app` adapters). Evaluate creating a single pure-JVM `:diagnostics-lab` module **only at `R11-WP05`** if offline firmware/BTSnoop parsing volume warrants it.

### 7.3 Core Architectural Contracts

1. **Evidence & Capability Promotion Model (`E0..E5`):**
   - Every device capability record stores: `capabilityId`, `deviceModelKey`, `hardwareRevision` (nullable), `firmwareVersion` (nullable), `supportState` (`VERIFIED_SUPPORTED`, `OBSERVED_SUPPORTED`, `UNSUPPORTED_BY_HARDWARE`, `UNSUPPORTED_BY_PROTOCOL`, `UNKNOWN`, `BLOCKED`), `evidenceLevel` (`E0..E5`), `sourceRef` (file/log/capture hash), and `observedTimestampUtc`.
   - Promotion to `E4` requires a persisted raw observation artifact (BLE packet, GATT dump, Classic SDP/HFP log, or BTSnoop snippet); `E5` requires `>= 2` independent sessions. Unit tests can promote at most to `E2`, fixtures to `E3`.
2. **Immutable Firmware Preservation Manifest (`F0..F4`):**
   - Strict separation between **`raw_immutable/`** (read-only original user-imported binary/package + `manifest.json`) and **`derived_analysis/`** (triage JSON, header decode, strings, entropy map — regenerable, never modifying originals).
   - Required manifest fields: `artifact_id`, `backup_tier` (`F0..F4`), `device_model`, `hardware_revision`, `firmware_version_claimed`, `acquisition_method`, `acquired_at_utc`, `sha256`, `size_bytes`, `container_type`, `signature_state` (`SIGNATURE_VERIFIED / SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE / UNSIGNED_OBSERVED / UNKNOWN`), `restoration_feasibility`, `source_provenance`, `original_filename_sanitized`.
3. **Universal Discovery Pipeline (Strictly Non-Invasive by Default):**
   - **Stage 1 — Passive Observation (Always Default):** Classic A2DP/HFP route state + passive BLE `0xFE2C` / `0x004C` (plus user-triggered bounded Lab Scan for raw UUIDs/Manufacturer IDs). Zero connections initiated.
   - **Stage 2 — Standard Read-Only Interrogation (User/Opt-In Bounded):** Standard BLE GATT read-only (`0x1800` GAP, `0x180A` DIS `0x2A24/26/27/29/50`, `0x180F` BAS `0x2A19` + descriptors `0x2901/2904`), Classic SDP UUID list, HFP vendor AT event listener. Strictly read-only, rate-limited, disconnected cleanly after snapshot so A2DP audio is never starved.
   - **Stage 3 — Model-Specific Read-Only Adapter (Evidence-Gated):** Invoked ONLY when `IdentityConfidence >= PROBABLE_MODEL` AND adapter declares `READ_ONLY_VERIFIED` or `READ_ONLY_OBSERVED` operations.
   - **Stage 4 — Controlled Lab / Write Operations:** Disabled by default; routed exclusively through `OperationSafetyController` and permanently blocked for firmware/bootloader/unknown commands.
4. **Universal Operation Safety Controller:**
   - **Request Schema:** `operationId`, `targetDeviceId` (masked), `operationClass` (`READ_ONLY_STANDARD`, `READ_ONLY_VENDOR`, `WRITE_BENIGN_PREF`, `WRITE_CONFIG_SENSITIVE`, `FIRMWARE_PRESERVATION`, `FIRMWARE_INSTALL_BLOCKED`, `HARDWARE_PROBE_BLOCKED`), `requiredEvidenceLevel`, `requiredBackupTier`, `reversibility`, `prerequisites` (battery floor, stable link, exact model match, user confirmation token).
   - **Lifecycle State Machine:**
     `REQUESTED -> POLICY_CHECKED -> PREREQUISITES_VERIFIED -> BACKUP_VERIFIED -> CONFIRMATION_REQUIRED -> APPROVED -> EXECUTING -> POST_CHECK_PENDING -> {VERIFIED_SUCCESS | FAILED | UNKNOWN_RESULT}`
   - Any blocked operation class or unsatisfied prerequisite short-circuits at `POLICY_CHECKED` -> `REJECTED_BY_POLICY` with an immutable audit entry and explicit human-readable reason (`BLOCKED_BY_SIGNATURE_REQUIREMENTS`, `BLOCKED_BY_NO_RECOVERY_PATH`, `UNKNOWN_PROTOCOL_WRITE_PROHIBITED`).
5. **HORUS Internal API vs Closed Commercial Earbud Reality:**
   - HORUS defines a clean internal `EarbudCapabilityAdapter` interface (`readIdentity`, `readBattery`, `readCaseTelemetry`, `readFirmwareMetadata`, `describeUnsupportedCapabilities`).
   - Commercial closed earbuds implement only what is genuinely observed/verified on public or clean-room read-only transports; unsupported controls return explicit `UnsupportedReason(vendorAppRequired = true, explanation = ...)` instead of silently hiding failures or faking controls.
6. **Latency-Sensitive Path Isolation:**
   - All offline firmware triage, hashing, entropy scanning, and BTSnoop parsing MUST run on `Dispatchers.IO` / `Dispatchers.Default` with strict byte-size caps (`<= 32 MiB` streaming SHA-256, never loading unbounded blobs into UI heap) and ZERO runtime coupling to `HorusMedia3AudioProcessor`, `HorusPcmPlayer`, `HorusSessionBrain`, `HorusVolumeBoostEngine`, or `AudioEffectArbitrator`.

---

## Section H — Hardware Compatibility Test Matrix

| Vendor / Family | Documented Public / Companion Features (`E1`) | Currently Implemented in Repo | Project-Observed on Real Hardware (`E4`) | Experimental / Stubbed | Unknown / Unverified | Hardware Required for `E4/E5` Verification |
|---|---|---|---|---|---|---|
| **Xiaomi / Redmi (`M2231E1`)** | Fast Pair `0xFE2C`, SBC A2DP, HFP 1.7, Xiaomi Earbuds app features (model-dependent; no HW ANC on Buds 4 Lite) | Passive `0xFE2C` L/R battery, Classic route/codec, Redmi identity & catalog, custom photo | `0x08C750`, SDP `VID 0x02B0 / PID 0x042C`, SBC-only, L/R battery, `case=-1`, `0x180F`/`0x180A` absent, `0x1101` SPP present | `FirmwareAnalyzer` (stubbed BLE port) | `0x1101` SPP protocol, FW version, 6-scenario lid/charging, OTA format | Owner's Redmi Buds 4 Lite + Android phone with BTSnoop enabled |
| **Apple AirPods / Beats** | Continuity `0x004C` Type `0x07` L/R/Case battery, lid counter, charging bits; private AAP for ANC/ear-detect | Hardware `0x004C` scan filter + `AppleContinuityCoreAdapter` (`E2`) | **None (`0` captures)** | Continuity parser in live bridge (untested on hardware) | Real-device Continuity bytes, MAC rotation correlation, AAP L2CAP behavior on Android | Physical AirPods (Gen 2/3/4 or Pro 2) / Beats + Android phone |
| **Samsung Galaxy Buds** | Proprietary RFCOMM/SPP protocol (Wearable app), SSC codec (Samsung phones), ANC/Ambient/EQ | Generic Classic A2DP/HFP route only | **None** | None | BLE adv format (filtered out today), RFCOMM UUIDs, battery/case/ANC frames | Physical Galaxy Buds2/3/Pro + Android phone |
| **Huawei FreeBuds** | Proprietary vendor BLE/SPP (AI Life), L2HC/LDAC on select models, ANC/EQ | Generic Classic A2DP/HFP route only | **None** | None | BLE adv format (filtered out today), vendor UUIDs, FW/case telemetry | Physical Huawei FreeBuds + Android phone |
| **OnePlus / OPPO / realme Buds** | HeyMelody / Fast Pair `0xFE2C` on select models, LHDC/AAC, ANC/EQ | Passive `0xFE2C` (only if advertised) + Classic route | **None** | None | Vendor GATT/SPP services, case battery exposure, FW readout | Physical OnePlus/OPPO/realme buds + phone |
| **Sony (WF / WH Series)** | Sound Connect SPP protocol, Fast Pair `0xFE2C`, LDAC/DSEE/ANC/EQ | Passive `0xFE2C` + A2DP codec inspector (`LDAC` enum present, untested) | **None** | None | Sony SPP framing, case battery, FW version readout | Physical Sony WF/WH headphones |
| **JBL / Harman** | JBL Headphones app, Fast Pair `0xFE2C` on newer models, ANC/EQ | Passive `0xFE2C` + Classic route | **None** | None | Vendor GATT/SPP services, multi-BAS support | Physical JBL TWS earbuds |
| **Generic TWS** | Classic A2DP/HFP, optional HFP battery / BLE `0x180F` BAS / `0x180A` DIS | Classic route + generic `READ_ONLY` fallback (`UniversalCompanionBridge`) | **None** | `:earbuds-core` `StandardGattBatteryParser` & `StandardGattPnpParser` (0 Android callers) | Live Android GATT `0x180F`/`0x180A` & HFP AT behavior | Any standard BLE BAS/DIS or Classic HFP TWS unit |
| **Unknown Devices** | Unspecified | Classified `UNKNOWN_DEVICE` / `READ_ONLY`, MAC masked via `BluetoothMacMasker` | Protected by unit tests (`UniversalCompanionBridgeTest`, `HorusSecurityAuditTest`) | None | Unfiltered lab scan fingerprinting without false positive model matching | Mixed Bluetooth environment with neighbor devices |

---

## Section I — Incremental Work Packages (`R11-WP01` – `R11-WP10`)

### Four-Layer Testing Strategy Applied Across All Work Packages
- **Layer A — Deterministic Pure-JVM Unit Tests (`:earbuds-core:test`):** Schema validation, `E0..E5` promotion rules, `F0..F4` manifest validation, state machines, safety-gate rejection of blocked ops, byte parsers, malformed/truncated/fuzz packet resilience.
- **Layer B — Fixture & Replay Integration Tests (`:earbuds-core:test` & `:app:testDebugUnitTest`):** Recorded real captures (`bt_dump_baseline.txt`, `fast_pair_conformance.json`, future anonymized BTSnoop & GATT JSON dumps) replayed deterministically without hardware.
- **Layer C — Android Architecture, Security & UI Boundary Tests (`:app:testDebugUnitTest`):** `HorusUiArchitectureAuditTest`, `HorusSecurityAuditTest` (MAC masking, no secret/raw-MAC leaks, EN/AR string parity, no audio-thread coupling).
- **Layer D — Physical Hardware / Human-in-the-Loop Verification (`NEEDS_HUMAN`):** Real earbuds + phone captures, BTSnoop verification, 6-scenario lid/charging checks, thermal/audio-stability checks during read-only GATT interrogation.

| WP ID | Title & Scope | Dependencies | Existing Code to Reuse | New Code & Likely Files | Protected Boundaries (DO NOT TOUCH) | Key Risks | Acceptance Criteria | Tests (Layers A–D) | Build / Memory Impact | Gradle Module Justification | Explicit Authorization Required |
|---|---|---|---|---|---|---|---|---|---|---|---|
| **`R11-WP01`** | **Unified Device Identity, `E0..E5` Capability Evidence Model & Catalog Consolidation** — Consolidate 3 overlapping catalogs (`universal_models_v1.json`, `earbuds_catalog.json`, `device_capabilities_registry.json`) into one evidence-typed schema in `:earbuds-core`, unify legacy `DeviceIdentityEvaluator` confidence mapping without breaking existing callers, and represent `E0..E5` per capability. | None (cleanest foundation) | `UniversalDeviceModels.kt`, `UniversalCompanionBridge.kt`, `DeviceIdentityEvaluator.kt`, `universal_models_v1.json` | `:earbuds-core/.../evidence/CapabilityEvidenceModels.kt`, `CatalogEvidenceValidator.kt`; thin adapter in `UniversalCompanionBridge.kt` | WP-02, R-02/R-02B, R-03, `AuthoritativeDeviceRepository` v3, `HorusSettingsScreen.kt` | Breaking existing `EarbudsBatteryHeroSection` or `HorusBudsWidget` contracts | Single authoritative evidence model (`E0..E5`), zero fabricated capabilities, 100% backward compatibility for Redmi `M2231E1` and unknown devices | **A:** Evidence promotion & schema tests; **B:** Catalog integrity replay (`08c750` `E4`, `cd8256` `E1`); **C:** `HorusSecurityAuditTest` + `HorusUiArchitectureAuditTest`; **D:** None required | Minimal (`:earbuds-core` pure JVM + tiny `:app` seam) | **No new module** (fits `:earbuds-core`) | Owner approval for `R11-WP01` |
| **`R11-WP02`** | **Universal Operation Safety Controller & Immutable Audit Policy** — Upgrade `:earbuds-core` `UniversalSafetyGate` into the full lifecycle state machine (`REQUESTED -> ... -> VERIFIED_SUCCESS/FAILED/UNKNOWN_RESULT`) with `F0..F4` backup enforcement, `BLOCKED_BY_SIGNATURE_REQUIREMENTS`, and persisted read-only audit records. | `R11-WP01` | `UniversalSafetyAndAdapters.kt` | `:earbuds-core/.../safety/OperationSafetyController.kt`, `OperationAuditLog.kt`; wire read-only checks into `app/.../earbuds/FirmwareAnalyzer.kt` | WP-02, R-02, R-03, `AndroidManifest.xml`, `HorusSettingsScreen.kt` | Over-engineering write flows before read-only exists | Every firmware install/downgrade/custom-fw/unknown-write request deterministically rejected at `POLICY_CHECKED` with exact reason code | **A:** Exhaustive state-transition & rejection tests; **B:** Policy replay scenarios; **C:** Security audit; **D:** None | Minimal | **No new module** (fits `:earbuds-core`) | Owner approval for `R11-WP02` |
| **`R11-WP03`** | **Read-Only Android BLE GATT Interrogator (`0x1800`/`0x180A`/`0x180F`)** — Replace stubbed `ReadOnlyBlePort` in `EarbudsIntelligenceSections.kt:75-82` with a bounded, strictly read-only `BluetoothGatt` snapshot client wired to `:earbuds-core` `StandardGattBatteryParser` & `StandardGattPnpParser` (`0x2A50`, `0x2A26`, `0x2A19`), always disconnecting cleanly. | `R11-WP01`, `R11-WP02` | `StandardBluetoothParsers.kt:261-315`, `FirmwareAnalyzer.kt`, `BluetoothMacMasker` | `app/.../bluetooth/ReadOnlyGattInterrogator.kt`; `:earbuds-core/.../protocol/GattInventoryModel.kt` | `BleScannerManager.kt` default filters, WP-02 audio, R-02/R-03 | GATT connection disturbing active A2DP audio or leaking `BluetoothGatt` handles | Bounded timeout (`<= 8s`), explicit `gatt.close()` in `finally`, zero GATT writes (`writeCharacteristic` forbidden by static audit test), real `0x180A`/`0x180F` or truthful `UNSUPPORTED` | **A:** GATT inventory & descriptor parser tests; **B:** Mocked `ReadOnlyBlePort` replay (Redmi no-DIS vs generic BAS+DIS); **C:** Static test banning GATT writes; **D:** Live phone test with Redmi `M2231E1` + 1 generic BLE device | Low | **No new module** | Owner approval + explicit read-only BLE policy |
| **`R11-WP04`** | **Bounded Read-Only Lab Discovery Scan & HFP/SDP Passive Telemetry** — Add opt-in short-window unfiltered BLE Lab Scan (capturing raw service UUIDs + Company IDs with MAC masking) + read-only Classic SDP UUID inventory + `ACTION_VENDOR_SPECIFIC_HEADSET_EVENT` passive listener. | `R11-WP01`, `R11-WP03` | `BleScannerManager.kt`, `BluetoothAutoDetectMonitor.kt`, `BluetoothMacMasker` | `app/.../bluetooth/LabDiscoveryScanner.kt`, `HfpVendorEventObserver.kt` | Default background `0xFE2C`+`0x004C` scan profile, WP-02 audio | Battery drain or neighbor PII exposure if MACs unmasked | Auto-stops after `<= 15s`, zero writes, every exported MAC masked, captures non-Fast-Pair/non-Apple devices truthfully as `UNKNOWN_DEVICE` with observed UUIDs | **A:** Raw adv / HFP AT parser tests; **B:** Replay of Xiaomi/Apple/Samsung/generic frames; **C:** `HorusSecurityAuditTest` MAC masking; **D:** Live multi-device scan | Low | **No new module** | Owner approval |
| **`R11-WP05`** | **Immutable Firmware Preservation Store (`F0..F4`) & Offline Container/Security Triage** — Upgrade `FirmwareAnalyzer` SAF import to store read-only `raw_immutable/` originals + `manifest.json` (`F0..F4`) separate from `derived_analysis/`, add streaming SHA-256, ELF/BES/Airoha/JL/TLV header & signature-presence detection (`SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE`), strictly off audio/BT threads. | `R11-WP01`, `R11-WP02` | `FirmwareAnalyzer.kt`, `src/buds_lab/engineering_lab/firmware_triage.py` (reference logic only) | `:earbuds-core/.../firmware/` (or evaluate single `:diagnostics-lab` pure-JVM module); `app/.../earbuds/FirmwareArchiveStore.kt` | WP-02, R-02, R-03, `HorusSettingsScreen.kt` | Large-file OOM on low-RAM Android devices; false "verified signature" claims | Streaming hash (`<= 32 MiB` cap), immutable original untouched, explicit `SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE` & `restoration_feasibility = BLOCKED`, zero UI-thread I/O | **A:** Streaming hash, header/entropy/signature-presence & malformed-binary tests; **B:** Synthetic container fixtures; **C:** No audio/BT imports; **D:** SAF import smoke test | Low–Medium | **Evaluate single pure-JVM `:diagnostics-lab` module ONLY here** (subject to 10-point proof & owner approval) | Owner approval |
| **`R11-WP06`** | **Passive BTSnoop / Capture Importer & Clean-Room Protocol Evidence Extractor** — Offline parser & sanitized importer for user-provided Android `btsnoop_hci.log` and GATT/SDP JSON dumps to extract ATT/GATT/RFCOMM/SDP metadata into `E4` evidence bundles (zero PII/unmasked MACs). | `R11-WP01`, `R11-WP05` | `docs/evidence/earbuds/README_CAPTURE_STEPS.md`, `research_archive/` | Offline `BtSnoopReadOnlyParser.kt`, `EvidenceBundleExporter.kt` | Live BT/audio runtime, existing historical evidence | Malformed/huge BTSnoop files causing OOM | Bounded streaming BTSnoop reader, extracts ATT UUIDs / SDP / RFCOMM channels without executing or replaying traffic | **A:** BTSnoop framing & fuzz tests; **B:** Replay of real owner `btsnoop_hci.log` once captured; **C:** Sanitization audit; **D:** Owner captures `btsnoop_hci.log` on Redmi Note 13 Pro | Low–Medium | Reuses `:diagnostics-lab` (if approved in WP05) or `:earbuds-core` | Owner approval + owner-supplied capture |
| **`R11-WP07`** | **Read-Only Vendor Adapter Framework (`ProtocolAdapterRegistry` Live Wiring)** — Wire `:earbuds-core` `ProtocolAdapterRegistry` & `GenericBluetoothAudioAdapter` into runtime with strict `READ_ONLY` adapter isolation, per-adapter failure budgets, and clean-room vendor adapters only where `E4` captures exist. | `R11-WP01`–`R11-WP04` | `UniversalSafetyAndAdapters.kt`, `UniversalCompanionBridge.kt` | `:earbuds-core/.../protocol/VendorAdapterContract.kt`; `app/.../bluetooth/AdapterOrchestrator.kt` | WP-02, R-02, R-03, `AuthoritativeDeviceRepository` v3 | Adapter crash or hang impacting audio playback | Isolated coroutine scope, bounded failure budget, automatic fallback to `GenericBluetoothAudioAdapter`, zero undocumented writes | **A:** Registry precedence & fault-isolation tests; **B:** Multi-adapter replay; **C:** Architecture/security tests; **D:** Multi-device smoke test | Low | **No new module** | Owner approval |
| **`R11-WP08`** | **Charging Case Intelligence Engine & 6-Scenario Validation Harness** — Model case identity, lid-state transitions, case battery, and L/R charging states with explicit `CASE_BATTERY_NOT_EXPOSED` vs `STALE` vs `LIVE` semantics, validated against the 6-scenario physical capture protocol. | `R11-WP01`, `R11-WP04`, `R11-WP07` | `UniversalBatteryEngine.kt`, `CaseOpenPopupStateMachine`, `CASE_BATTERY_COMPATIBILITY_MATRIX.md` | `:earbuds-core/.../caseintel/ChargingCaseStateModel.kt`; `app/.../bluetooth/CaseTelemetryCorrelator.kt` | `HorusBudsWidget`, `EarbudsBatteryHeroSection.kt` contracts | False lid-open popups from neighbor devices or invented case percentages | Zero fabricated case % (`-1`/`0x7F` -> `NOT_EXPOSED`), neighbor debounce, 6-scenario test matrix passing on fixtures + real Redmi capture | **A:** Lid/charging state-machine tests; **B:** 6-scenario fixture replay; **C:** UI truth/EN+AR parity; **D:** Owner 6-scenario Redmi & AirPods tests | Low | **No new module** | Owner approval |
| **`R11-WP09`** | **Hardware Intelligence & Diagnostics Lab UI (EN + AR, Read-Only)** — Additive, non-intrusive Compose diagnostics screens displaying Evidence Level (`E0..E5`), GATT/SDP/Codec inventory, Case telemetry truth, Firmware Archive (`F0..F4`) & Safety Policy status, with truthful "Official Vendor App Required" guidance. | `R11-WP01`–`R11-WP05` | `EarbudsIntelligenceSections.kt`, `UniversalDeviceHeroStrip.kt`, `values/strings.xml`, `values-ar/strings.xml` | Additive Compose files under `app/.../ui/diagnostics/` | `HorusSettingsScreen.kt` (untouched), `HorusVideoScreen.kt` | Compose recomposition jank, hardcoded strings, misleading UI claims | Full EN+AR parity, RTL verified, passes `HorusUiArchitectureAuditTest` & `HorusSecurityAuditTest`, zero misleading "universal/flashing" wording | **A/B:** ViewModel state-mapping tests; **C:** `HorusUiArchitectureAuditTest` + `HorusSecurityAuditTest`; **D:** Visual/RTL check on device | Low | **No new module** | Owner approval |
| **`R11-WP10`** | **Open-Hardware Bench Lab Integration (`nRF5340 Audio DK` Optional Track)** — Strictly isolated lab adapter for open-hardware Zephyr/MCUmgr bench testing (`F4` backup/recovery experiments ONLY on owned open dev kit, never on commercial earbuds). | `R11-WP02`, `R11-WP05`, physical nRF5340 DK acquired | `firmware_lab/nrf5340_audio_dk/README.md` | Isolated desktop/lab scripts (`src/buds_lab/`) — NOT bundled into Android production flows | Entire Android production app | Conflating open-DK capabilities with commercial Redmi/AirPods support | Strictly gated to verified open-hardware VID/PID; demonstrates genuine `F4` backup + recovery ONLY on DK | **A/B:** Lab parser tests; **D:** Physical nRF5340 Audio DK bench verification | Zero Android build impact | Desktop/Lab only | Separate owner hardware & lab authorization |

---

## Section J — Ranked Risks, Unresolved Questions & Structured Audit Findings

### 10.1 Ranked Risks & Unresolved Questions

| Rank | Risk / Unresolved Question | Impact | Exact Evidence Needed to Resolve |
|---|---|---|---|
| **1 (Critical)** | **Zero real earbud firmware artifacts & zero recovery/bootloader paths** — Any premature firmware write/flash feature would risk permanently bricking owner hardware. | Hardware bricking | Legitimately acquired official `F2` package + vendor/hardware documentation + verified recovery path (until then: permanently `BLOCKED`). |
| **2 (High)** | **Complete absence of Android live GATT (`0x180A`/`0x180F`), RFCOMM/SPP, and HFP-AT transports** (`0` hits in `app/src/main/java`), plus stubbed `ReadOnlyBlePort` in UI. | Blocks real-device `0x2A26` firmware readout, generic BAS battery, and capability discovery | Implement `R11-WP03` + `R11-WP04` and capture real Android GATT/HFP snapshots on >= 2 devices. |
| **3 (High)** | **BLE hardware `ScanFilter` drops all non-Fast-Pair / non-Apple devices** (`BleScannerManager.kt:409-417`). | Samsung, Huawei, Sony, JBL, Anker, OnePlus (non-FP), and generic BLE earbuds are invisible | Implement bounded opt-in Lab Discovery Scan (`R11-WP04`) and capture real advertisements. |
| **4 (High)** | **Zero physical captures for Apple AirPods/Beats, Samsung, Huawei, Sony, JBL, OnePlus, Bose** (only Redmi Buds 4 Lite `M2231E1` has `E4` evidence). | Unverified parsers (`AppleContinuityCoreAdapter`) could misparse real retail firmware | Physical captures (`btsnoop_hci.log` + BLE adv + GATT dump) per target model (`NEEDS_HUMAN`). |
| **5 (Medium)** | **Three overlapping catalogs + duplicate domain models** (`universal_models_v1.json`, `earbuds_catalog.json`, `device_capabilities_registry.json`; `DeviceIdentityEvaluator` vs `UniversalDeviceModels`). | Conflicting capability claims, drift, maintenance hazard | Complete `R11-WP01` single-source evidence catalog consolidation. |
| **6 (Medium)** | **Redmi Buds 4 Lite `0x1101` SPP protocol & 6-scenario lid/charging behavior remain unobserved** (`persist.bluetooth.btsnooplogmode` unset; `tshark` not installed). | Unknown whether `0x1101` exposes FW version or case battery | Owner enables HCI snoop log on Redmi Note 13 Pro, runs official Xiaomi Earbuds read-only session + 6-scenario capture, and provides `btsnoop_hci.log`. |
| **7 (Medium)** | **Unverified R-02B video & R-03 multichannel/arbitrator on physical hardware + missing Kotlin↔Rust numerical parity & runtime alloc profile.** | Baseline drift if assumed `DEVICE_VERIFIED` | Separate physical device smoke test on R-03 APK (`751CC341...`), Perfetto/Memory Profiler trace, and cross-language test vector check (`NEEDS_HUMAN`). |
| **8 (Medium)** | **Host Windows `C:` disk pressure & low-RAM Gradle ceiling (`-Xmx1024m`).** | Build/tooling stalls if module count or dependency graph expands | Keep 2-module structure through `R11-WP04`; never add heavy Android dependencies or 9 Gradle modules. |

### 10.2 Structured Audit Findings (Section 14 Format)

#### `R11-F01` — Zero Android Live BLE GATT, Classic RFCOMM/SPP, or HFP Vendor-AT Transport
- **Classification:** `VERIFIED`
- **Affected files:** `android/HorusAudioCompanion/app/src/main/java/**/*.kt` (recursive search: `0` hits for `BluetoothGatt`, `createRfcommSocket`, `ACTION_VENDOR_SPECIFIC_HEADSET_EVENT`)
- **Device identity:** All Bluetooth devices on Android
- **Evidence source:** Read-only recursive PowerShell source scan of `app/src/main/java`
- **Test method:** Static source inspection
- **Logs / captures:** Phase 0 recursive search (`0` matches across all Kotlin files under `app/src/main/java`)
- **Verification limitations:** Static inspection proves absence in compiled Android source; runtime behavior cannot exist without code.
- **Risk classification:** `HIGH` (blocks standard `0x180F` BAS, `0x180A` DIS `0x2A26` FW rev, and HFP fallback)
- **Recommended next action:** Implement bounded strictly read-only GATT interrogator (`R11-WP03`) and HFP passive observer (`R11-WP04`) after `R11-WP01`/`R11-WP02`.
- **Required human approval:** Explicit approval of `R11-WP03` and `R11-WP04`.

#### `R11-F02` — Production Firmware Screen Injects a Hardcoded Stub `ReadOnlyBlePort` & Null Installed Version
- **Classification:** `VERIFIED`
- **Affected files:** `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/EarbudsIntelligenceSections.kt:75-82`, `L141-149`; `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/earbuds/FirmwareAnalyzer.kt:1-378`
- **Device identity:** All Bluetooth devices
- **Evidence source:** Direct source code read
- **Test method:** Static source inspection
- **Logs / captures:** `EarbudsIntelligenceSections.kt:77-80` returns `Result.failure(UnsupportedOperationException("Read-only offline inspection"))`; `L143-148` hardcodes `installedVersion = null, installedSource = TelemetrySource.UNKNOWN`.
- **Verification limitations:** Static inspection; live UI screenshots not taken in Phase 0.
- **Risk classification:** `MEDIUM` (UI cannot read live DIS `0x2A26` even on devices that support it)
- **Recommended next action:** Wire real read-only GATT DIS adapter in `R11-WP03` while preserving truthful `UNSUPPORTED` when `0x180A` is absent (e.g., Redmi `M2231E1`).
- **Required human approval:** Explicit approval of `R11-WP03`.

#### `R11-F03` — Hardware BLE `ScanFilter` Excludes All Non-Fast-Pair and Non-Apple BLE Advertisements
- **Classification:** `VERIFIED`
- **Affected files:** `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/BleScannerManager.kt:409-417`
- **Device identity:** Samsung, Huawei, Sony, JBL, Anker, Nothing, OnePlus (non-Fast-Pair), Generic BLE earbuds
- **Evidence source:** Direct source code read
- **Test method:** Static source inspection
- **Logs / captures:** `BleScannerManager.kt:409-417` builds filters solely for `FAST_PAIR_SERVICE_UUID` (`0xFE2C`) and Apple `0x004C`.
- **Verification limitations:** Static proof of filter configuration; real-device OEM scan delivery requires hardware test.
- **Risk classification:** `HIGH` (limits universal discovery beyond Fast Pair + Apple)
- **Recommended next action:** Keep `0xFE2C`+`0x004C` for battery-safe background mode; add bounded user-initiated Lab Discovery Scan in `R11-WP04`.
- **Required human approval:** Explicit approval of `R11-WP04`.

#### `R11-F04` — Three Overlapping Device Catalogs & Divergent Legacy vs Universal Identity Models
- **Classification:** `VERIFIED`
- **Affected files:** `app/src/main/assets/device_catalog/universal_models_v1.json:1-82`; `app/src/main/assets/earbuds_catalog.json:1-98`; `app/src/main/assets/device_capabilities_registry.json:1-96`; `app/.../bluetooth/DeviceIdentityEvaluator.kt:3-125`; `earbuds-core/.../UniversalDeviceModels.kt:1-259`
- **Device identity:** Cross-catalog (`M2231E1`, `0xCD8256`, `0x00000A`, `APPLE_2024`)
- **Evidence source:** Direct source & JSON inspection
- **Test method:** Static cross-file comparison
- **Logs / captures:** `DeviceIdentityEvaluator.kt:3-9` defines Redmi-specific `IdentityConfidence` while `UniversalDeviceModels.kt` defines universal `IdentityConfidence`; capability metadata is split across 3 JSON files without a unified `E0..E5` evidence schema.
- **Verification limitations:** Static inspection.
- **Risk classification:** `MEDIUM` (truth drift and duplicated maintenance)
- **Recommended next action:** Consolidate into a single `E0..E5` evidence-backed catalog contract in `R11-WP01`.
- **Required human approval:** Explicit approval of `R11-WP01`.

#### `R11-F05` — Core Safety, Registry, and Standard GATT Parsers in `:earbuds-core` Are Disconnected from Android Runtime
- **Classification:** `VERIFIED`
- **Affected files:** `earbuds-core/.../UniversalSafetyAndAdapters.kt:1-187`; `StandardBluetoothParsers.kt:261-315`; `Domain.kt:1-105`; `DeclarativePacketInterpreter.kt:1-46`; `EarbudsFacade.kt`
- **Device identity:** N/A (architecture boundary)
- **Evidence source:** Recursive usage scan across `app/src/main/java/**/*.kt`
- **Test method:** Static reference count (`0` production callers in `app/src/main/java`)
- **Logs / captures:** `UniversalSafetyGate`, `ProtocolAdapterRegistry`, `GenericBluetoothAudioAdapter`, `StandardGattPnpParser`, `StandardGattBatteryParser`, `BoundedFrameParser`, `SmartPowerStateMachine`, `DriverRegistry`, `DeclarativePacketInterpreter`, and `EarbudsFacade` all returned `0` hits in `app/src/main/java`.
- **Verification limitations:** Unit-tested inside `:earbuds-core:test` only (`E2`).
- **Risk classification:** `MEDIUM` (dead/unintegrated architecture creates false sense of protection)
- **Recommended next action:** Evolve and wire `UniversalSafetyGate` (`R11-WP02`), standard GATT parsers (`R11-WP03`), and `ProtocolAdapterRegistry` (`R11-WP07`).
- **Required human approval:** Explicit approval of `R11-WP02`, `R11-WP03`, `R11-WP07`.

#### `R11-F06` — Xiaomi Redmi Buds 4 Lite (`M2231E1`) Lacks Standard BLE BAS (`0x180F`), DIS (`0x180A`), LE Audio, and Exposed Case Battery
- **Classification:** `VERIFIED` (for owner's observed unit)
- **Affected files:** `docs/evidence/boost/bt_dump_baseline.txt` (L287, L358); `docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md`; `research_archive/gatt_dump.txt`; `app/src/main/assets/device_capabilities_registry.json:20-28`
- **Device identity:** Xiaomi Redmi Buds 4 Lite (`M2231E1`, Fast Pair `0x08C750`, SDP `VID=0x02B0 / PID=0x042C`)
- **Evidence source:** Real Android `dumpsys` + Windows Bleak GATT dump (`E4`)
- **Test method:** Physical device observation (prior session)
- **Logs / captures:** `gatt_dump.txt` (only `0x1800`, `0x1801`, `0xFE2C`); `bt_dump_baseline.txt` (`untethered_case_battery=-1`, SBC-only, `LE_AUDIO=-1`, `0x1101` SPP present).
- **Verification limitations:** Single owner unit; retail hardware revisions may vary; `0x1101` SPP payload and 6-scenario lid/charging captures remain `NEEDS_HUMAN`.
- **Risk classification:** `LOW` (well-bounded truth when accurately represented; `HIGH` if case battery or ANC were fabricated)
- **Recommended next action:** Preserve `CASE_BATTERY_NOT_EXPOSED` & `UNSUPPORTED_BY_HARDWARE` (ANC) invariants; collect passive `btsnoop_hci.log` (`NEEDS_HUMAN`).
- **Required human approval:** Owner action to enable HCI snoop log and capture 6-scenario trace.

#### `R11-F07` — Apple Continuity (`0x004C`) Parser & All Non-Xiaomi Vendor Models Have Zero Physical Hardware Evidence
- **Classification:** `NOT_VERIFIED`
- **Affected files:** `earbuds-core/.../StandardBluetoothParsers.kt:146-260`; `app/.../bluetooth/AppleContinuityDecoder.kt:1-77`; `app/src/main/assets/device_catalog/universal_models_v1.json:1-82`
- **Device identity:** Apple AirPods/Beats (`APPLE_2024`), Bose NC 700 (`0xCD8256`), Google (`0x00000A`), Samsung, Huawei, OnePlus, Sony, JBL, Anker, Nothing
- **Evidence source:** Repository evidence directory inspection (`docs/evidence/`, `research_archive/`, `devices/`)
- **Test method:** Static artifact & capture inventory
- **Logs / captures:** `0` physical captures exist for any non-Redmi device.
- **Verification limitations:** JVM unit tests (`E2`) cannot validate real-world retail firmware bytes, BLE address rotation, or OEM Android scan quirks.
- **Risk classification:** `MEDIUM`
- **Recommended next action:** Explicitly badge non-observed models as `E1/E2` (`PARSER_TESTED` / `RESEARCH_ONLY`) in `R11-WP01`; collect real captures when hardware is available.
- **Required human approval:** Hardware capture by owner (`NEEDS_HUMAN`).

#### `R11-F08` — Zero Real Earbud Firmware Binaries, Zero Signature Verification, and Zero Brick Recovery Paths Exist
- **Classification:** `BLOCKED`
- **Affected files:** `app/.../earbuds/FirmwareAnalyzer.kt:304-319`; `src/buds_lab/firmware/virtual_lab.py:1-106`; `src/buds_lab/engineering_lab/firmware_triage.py:1-124`; `firmware_lab/nrf5340_audio_dk/README.md`
- **Device identity:** All commercial TWS devices (including Redmi Buds 4 Lite `M2231E1`)
- **Evidence source:** Repository file & code audit
- **Test method:** Static inspection
- **Logs / captures:** `virtual_lab.py` is 100% synthetic simulation; `FirmwareAnalyzer.triageFirmwareImage()` performs hash/magic/entropy/strings only; zero official OTA binaries or vendor signing keys exist.
- **Verification limitations:** Cannot verify signature chains, anti-rollback, or bootloader behavior without real artifacts and hardware specs.
- **Risk classification:** `CRITICAL` (bricking risk if writes/flashing were attempted)
- **Recommended next action:** Keep all firmware install/downgrade/custom-fw/readback/probe operations permanently `BLOCKED`; build read-only `F0..F4` preservation & offline analysis in `R11-WP05`.
- **Required human approval:** Explicit approval of `R11-WP05`; separate per-model safety sign-off for any future non-read-only firmware operation.

#### `R11-F09` — HCI / BTSnoop Capture Pipeline Blocked by Missing Device Snoop Setting and Missing Host `tshark`
- **Classification:** `NEEDS_HUMAN`
- **Affected files:** `docs/evidence/earbuds/README_CAPTURE_STEPS.md`; `docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md`
- **Device identity:** Redmi Note 13 Pro + Xiaomi Redmi Buds 4 Lite (`M2231E1`)
- **Evidence source:** Existing evidence documentation
- **Test method:** Evidence audit
- **Logs / captures:** `persist.bluetooth.btsnooplogmode` was previously observed empty; `tshark` not installed on Windows host.
- **Verification limitations:** Phase 0 prohibits ADB and tool installation.
- **Risk classification:** `MEDIUM` (blocks clean-room observation of `0x1101` SPP and lid/charging transitions)
- **Recommended next action:** Owner enables Bluetooth HCI snoop log in Android Developer Options and provides captured `btsnoop_hci.log` for offline analysis (`R11-WP06`).
- **Required human approval:** Human device action (`NEEDS_HUMAN`).

#### `R11-F10` — Documentation Overstatement: R-02B Video Labeled "Device-Verified" in R-03 Closeout Without Post-R-02B Device Evidence
- **Classification:** `PARTIALLY_VERIFIED` (code/unit tests verified; physical device NOT verified)
- **Affected files:** `docs/evidence/r-03/r03_closeout.md:65` vs `docs/evidence/r-02/r02b_hotfix_closeout.md:9-10`
- **Device identity:** Redmi Note 13 Pro (Android 15/16)
- **Evidence source:** Cross-check of closeout documents
- **Test method:** Evidence provenance audit
- **Logs / captures:** `r02_live_video_logcat.txt` captured the *pre-hotfix* R-02 failure (`Render: 0, Drop: 196`); `r02b_hotfix_closeout.md:9-10` confirms post-hotfix APK build & device re-test were `NEEDS_HUMAN`, and no post-R-02B logcat exists.
- **Verification limitations:** No ADB allowed in Phase 0.
- **Risk classification:** `LOW–MEDIUM` (truthfulness & regression governance)
- **Recommended next action:** Keep R-02B video classified as `BUILD_VERIFIED` + `UNIT_TEST_VERIFIED` + `DEVICE_VERIFICATION_NOT_EXECUTED` until owner runs live video check on R-03 APK (`751CC341...`).
- **Required human approval:** Owner live device smoke test (`NEEDS_HUMAN`).

#### `R11-F11` — R-03 Runtime Zero-Allocation Profiling and Cross-Language Kotlin↔Rust Numerical Parity Are Unverified
- **Classification:** `NOT_VERIFIED`
- **Affected files:** `docs/evidence/r-03/r03_closeout.md:1-99`; `android/.../HorusMedia3AudioProcessor.kt`; `desktop/horus-desktop/crates/horus-dsp/src/limiter.rs`
- **Device identity:** Android phone + Desktop Rust crate
- **Evidence source:** R-03 closeout & test logs (`r03_android_tests.txt`, `r03_rust_dsp_test.txt`)
- **Test method:** Evidence audit
- **Logs / captures:** Android JVM tests (`248/248`) and Rust `cargo test` (`57 passed, 1 ignored`) ran independently; no Perfetto/Android Memory Profiler trace and no shared cross-language PCM vector test harness exist.
- **Verification limitations:** Unit tests prove static code structure and isolated math only.
- **Risk classification:** `LOW` for R-11 (protected boundary; do NOT modify R-03 DSP during R-11)
- **Recommended next action:** Record truthfully as `UNIT_TEST_VERIFIED` only; leave R-03 DSP untouched during R-11.
- **Required human approval:** None for R-11 (separate future R-03 verification if desired).

#### `R11-F12` — Local Working Tree Contains 91 Uncommitted Entries Across Multiple Work Packages
- **Classification:** `OBSERVED`
- **Affected files:** Repository working tree (`D:\projects and VS\projects\buds-ble-lab`, `git status --short` = `91` lines, `0` staged)
- **Device identity:** N/A (repository hygiene)
- **Evidence source:** Read-only `git status --short`
- **Test method:** Read-only Git inspection
- **Logs / captures:** Uncommitted WP-02, WP-03, R-02/R-02B, R-03, Sentry, and desktop modifications coexist on `main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`.
- **Verification limitations:** Phase 0 strictly forbids Git staging/committing.
- **Risk classification:** `MEDIUM` (higher diff-review complexity across future WPs)
- **Recommended next action:** Preserve all existing uncommitted work; consider owner-led checkpoint commit before large R-11 implementation waves (only if owner chooses).
- **Required human approval:** Owner decision on Git checkpoints.

---

## 11. Prioritization & Recommended Next Work Package

### 11.1 Eight-Criteria Prioritization Ranking

Scale: `1` (lowest) to `5` (highest); lower Build/Risk cost = higher score (`Safety & Low Risk`, `Low Build Cost`).

| Rank | WP ID | Safety Value | Evidence Truth Value | Architectural Foundation | User Value | Hardware Independence | Reusability | Low Build/RAM Cost | Zero-Regression Safety | Total (/40) |
|---|---|---|---|---|---|---|---|---|---|---|
| **1** | **`R11-WP01`** (Identity, `E0..E5` Evidence & Catalog Consolidation) | 5 | 5 | 5 | 4 | 5 | 5 | 5 | 5 | **39** |
| **2** | **`R11-WP02`** (Universal Operation Safety Controller) | 5 | 5 | 5 | 3 | 5 | 5 | 5 | 5 | **38** |
| **3** | **`R11-WP03`** (Read-Only Android BLE GATT Interrogator) | 4 | 5 | 5 | 5 | 3 | 5 | 4 | 4 | **35** |
| **4** | **`R11-WP05`** (Immutable `F0..F4` Preservation & Offline Triage) | 5 | 5 | 4 | 4 | 5 | 4 | 3 | 5 | **35** |
| **5** | **`R11-WP04`** (Bounded Lab Scan & HFP/SDP Passive Telemetry) | 4 | 4 | 4 | 5 | 3 | 4 | 4 | 4 | **32** |
| **6** | **`R11-WP07`** (Read-Only Vendor Adapter Framework) | 4 | 4 | 5 | 4 | 4 | 5 | 4 | 4 | **34** |
| **7** | **`R11-WP08`** (Charging Case Intelligence & 6-Scenario Harness) | 4 | 5 | 4 | 5 | 2 | 4 | 4 | 4 | **32** |
| **8** | **`R11-WP06`** (Passive BTSnoop / Capture Importer) | 5 | 5 | 4 | 3 | 4 | 4 | 3 | 5 | **33** |
| **9** | **`R11-WP09`** (Diagnostics Lab UI — EN/AR) | 4 | 4 | 3 | 5 | 4 | 3 | 4 | 4 | **31** |
| **10** | **`R11-WP10`** (Optional Open-Hardware nRF5340 Audio DK Lab) | 5 | 4 | 3 | 2 | 1 | 3 | 5 | 5 | **28** |

### 11.2 Recommended Smallest Valuable Next Work Package

**Recommend: `R11-WP01` — Unified Device Identity, `E0..E5` Capability Evidence Model & Single-Source Catalog Consolidation.**

- **Why `R11-WP01` first:**
  1. **Zero hardware blocker:** 100% buildable and verifiable via pure-JVM `:earbuds-core:test` + focused `:app:testDebugUnitTest` without needing Vivo, AirPods, Samsung, or BTSnoop captures first.
  2. **Eliminates structural debt immediately:** Resolves `R11-F04` (3 overlapping JSON catalogs + conflicting legacy/universal `IdentityConfidence` models) before adding new GATT/HFP/firmware code on top.
  3. **Establishes non-negotiable truthfulness:** Every downstream WP (`R11-WP02` through `R11-WP09`) consumes `E0..E5` capability claims instead of ad-hoc booleans.
  4. **Ultra-low RAM/build cost & zero regression risk:** Adds pure-JVM models/validators in `:earbuds-core` and a minimal backward-compatible bridge in `UniversalCompanionBridge.kt`, leaving WP-02, R-02/R-02B, R-03, `HorusSettingsScreen.kt`, and `AuthoritativeDeviceRepository` schema v3 completely untouched.

### 11.3 Summary of Currently Impossible / Unproven Items, Conflicts & Blocked Operations

- **Currently Impossible / Unproven:**
  - Live Android BLE GATT reads (`0x180A` DIS, `0x180F` BAS), Classic RFCOMM/SPP reads, and HFP vendor AT reads (`0` code implementations).
  - Real hardware verification of Apple AirPods/Beats, Samsung, Huawei, OnePlus, Sony, JBL, Bose, Nothing, or post-R-02B video / R-03 multichannel playback.
  - Real firmware signature verification, live wireless flash readback, and brick recovery on any commercial TWS earbud.
  - Redmi Buds 4 Lite (`M2231E1`) firmware version readout, `0x1101` SPP command structure, and 6-scenario lid/charging behavior.
- **Architectural Conflicts Identified:**
  - Legacy `DeviceIdentityEvaluator.kt` vs `:earbuds-core` `UniversalDeviceModels.kt`, plus 3 overlapping JSON catalogs (`R11-F04`).
  - Disconnected `:earbuds-core` safety/adapter/GATT classes with `0` Android callers (`R11-F05`) alongside a stubbed `ReadOnlyBlePort` in `EarbudsIntelligenceSections.kt:75-82` (`R11-F02`).
  - Premature 9-module split conflicts with verified Windows `-Xmx1024m` / low-disk build constraints.
- **Permanently Blocked Operations (Require Separate Technical Proof + Explicit Per-Model Owner Sign-Off):**
  - Firmware flashing, OTA push, downgrade, or custom firmware installation on commercial TWS earbuds.
  - Security/signature bypass, bootloader unlocking, or undocumented vendor write probing.
  - Hardware pinout probing, case disassembly, or unverified SWD/UART flash readback.

---

## 12. Phase 0 Stop Gate

**R-11 Phase 0 is COMPLETE.** Zero source files, build scripts, manifests, catalogs, or protected subsystems were modified, and zero builds/ADB/Git-write commands were executed.

**Execution is now STOPPED awaiting explicit owner approval** to begin a single next work package (recommended: **`R11-WP01`**).
