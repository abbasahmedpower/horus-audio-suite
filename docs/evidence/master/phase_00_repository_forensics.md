# HORUS Audio Suite — Phase 0: Repository Forensics & Baseline Gate

- **Generated:** `2026-12-22`
- **Mode:** `STRICT READ-ONLY FORENSICS` (No code edits, no Gradle/Cargo builds, no ADB commands, no Git staging/commits/pushes)
- **Repository Root:** `D:\projects and VS\projects\buds-ble-lab`
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Primary Reference Device:** Xiaomi Redmi Buds 4 Lite (`M2231E1`)
- **WP-02 Gate Classification:** `WP02_DIRECT_PATH_OPTIONAL_WITH_FALLBACK`
- **Next Gate Recommendation:** `WP03_06_READY`

---

## 1. Repository, Git, Build Artifact & Resource Baseline (`E1`)

| Field | Verified Value |
|---|---|
| Git Top-Level | `D:/projects and VS/projects/buds-ble-lab` |
| Branch | `main` (`main...origin/main [ahead 39]`) |
| HEAD Commit | `e787a73a937056e061f6d08afbad9fa2eb3af0b8` (`fix(notif): stop redundant 4077 foreground reposts`) |
| Staged Files | `0` (`git diff --cached --stat` empty) |
| Tracked Modified Files | `24` (WP-02, WP-03 P2 hygiene, and pre-existing unrelated Sentry/desktop/agent files — all preserved) |
| Untracked Files/Dirs | `34` entries (WP-02/WP-03 new files & evidence + pre-existing `.cursor/`, `.gemini`, `Python/`, `appdata/`, `docs/agent/`, `src/buds_lab/sentry_init.py`) |
| Debug APK | `android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk` |
| APK Size / Timestamp | `94,097,426` bytes / `2026-12-22 12:42:33` |
| APK SHA-256 | `02D6BC451820EBA59083A8FB374EFA3E0BD83F894CA4A9617AE8C9C3280A24E4` |
| Android SDK / NDK | `compileSdk = 35`, `targetSdk = 35`, `minSdk = 28`; `ANDROID_SDK = F:\Android\Sdk`; NDK `25.1.8937393` |
| Disk Free | `C: 2.74 GB`, `D: 1.04 GB`, `F: 0.95 GB` |
| Physical RAM | `15.83 GB` total / `3.10 GB` free at inspection time |

### Protected Pre-Existing State (Untouched)
- Sentry & desktop modifications: `app/build.gradle.kts`, `HorusApplication.kt`, `HorusPerformanceBenchmarkTest.kt`, `requirements.txt`, `src/buds_lab/desktop_gui.py`, `src/buds_lab/engineering_lab/cli.py`, `src/buds_lab/sentry_init.py`.
- Agent/workspace/evidence artifacts: `AGENTS.md`, `GEMINI.md`, `.cursor/`, `.cursorignore`, `.roorules`, `AGENT_BOOTSTRAP_PROMPT.txt`, `Python/`, `appdata/`, `docs/agent/`, `docs/evidence/wp-01-16/`.
- UI line-count guardrail: `HorusSettingsScreen.kt` remains at `320 / 325` physical lines (must not grow).

---

## 2. WP-02 Closeout & Protection Gate (`E1` / `E2`)

Existing raw evidence reused (not re-executed):
- `docs/evidence/wp-02-01b/` (`gate_a_compile.txt`, `gate_b_tests.txt`, `javap_api35_signatures.txt`, `compose_line_counts.txt`)
- `docs/evidence/wp-02-01c/gate_c_tests.txt`
- `docs/evidence/wp-02-01d/gate_d_focused_tests.txt`
- `docs/evidence/wp-02-final/` (`closeout_earbuds_core_test.txt`, `closeout_app_focused_tests.txt`, `closeout_assemble_debug.txt`, `xiaomi_smoke_test.txt`)

| Work Package | Highest Independently Supported Status | Notes |
|---|---|---|
| `WP-02.01B` | `UNIT_TEST_VERIFIED` (`E2`) | Multi-session OEM orchestrator, dual-engine `DynamicsProcessing`/`LoudnessEnhancer`, diagnostics & A/B limiter toggle. Physical Vivo/OnePlus behavior remains `NEEDS_HUMAN`. |
| `WP-02.01C` | `UNIT_TEST_VERIFIED` (`E2`) | Single `BroadcastReceiver` ownership in `HorusPlaybackService.kt` (`RECEIVER_EXPORTED`), production boost engine wiring. |
| `WP-02.01D` | `UNIT_TEST_VERIFIED` + `APK_VERIFIED` (`E2`) | `android.permission.DUMP` declared in `AndroidManifest.xml` and verified in fresh `app-debug.apk` (`02D6BC45...`). `HorusEnhancedSessionTracker` is opt-in (`enabled = false` by default) and safely degrades (`SELINUX_OR_DUMP_DENIED`) when `DUMP` is not granted. |
| Live Xiaomi `pm grant` / DUMP smoke | `NEEDS_HUMAN` | Requires owner-connected physical phone (`adb devices` was offline in prior smoke check). Standard broadcast + `HorusMediaNotificationListener` + reflective `HorusShizukuSessionDiscovery` fallbacks remain active. |

**Classification:** `WP02_DIRECT_PATH_OPTIONAL_WITH_FALLBACK` — does **not** block `WP03_06_READY`.

---

## 3. Rust Toolchain & Existing Crates Audit (`E1`)

### Toolchain & Environment Findings
- Binaries on `PATH`: `F:\cargo\bin\rustc.exe`, `F:\cargo\bin\cargo.exe`, `F:\cargo\bin\rustup.exe`.
- **Environment Path Mismatch Discovered:** The shell inherits `CARGO_HOME=F:\AI-Tools\Rust\.cargo` and `RUSTUP_HOME=F:\AI-Tools\Rust\.rustup` (which has no default toolchain configured, causing bare `rustc`/`cargo` calls to fail with `rustup could not choose a version`). The actual installed toolchain lives in **`F:\rustup`** (`RUSTUP_HOME=F:\rustup`, `CARGO_HOME=F:\cargo`):
  - `rustc 1.99.1 (58cf8f9c3 2026-10-13)`
  - `cargo 1.99.1 (5f94df478 2026-08-27)`
  - Installed targets: `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-pc-windows-msvc`
- Android NDK: `25.1.8937393` at `F:\Android\Sdk\ndk\25.1.8937393`.
- Missing FFI build tools: `cargo-ndk` (`NOT_FOUND`), `uniffi-bindgen` (`NOT_FOUND`).

### Existing Cargo Workspace & Native Artifacts
- Workspace root: `desktop/horus-desktop/Cargo.toml` (members: `crates/horus-dsp`, `crates/horus-core`, `crates/horus-ui`).
- `crates/horus-dsp/Cargo.toml`: `version = "10.2.1"`, `crate-type = ["rlib", "cdylib", "staticlib"]`, `[dependencies]` is **currently empty** (no `uniffi` dependency wired yet).
- `crates/horus-dsp/src/horus_dsp.udl`: Existing 71-line UniFFI interface sketch covering boost policy/limiter math and `decode_fast_pair_bytes(bytes data) -> FastPairDecoded`.
- Android JNI/native libraries: **0 `.so` files** exist under `android/HorusAudioCompanion/app/src`.
- Python-to-Rust bridge: **None** (`src/buds_lab/` uses `ctypes` only for Windows Win32 `user32`/`shell32` APIs, not `horus_dsp`).

**Implication:** Rust Android FFI (`horus-core` / `uniffi` / `cargo-ndk`) is feasible later once `RUSTUP_HOME=F:\rustup` is targeted and `cargo-ndk`/`uniffi` are provisioned, but **WP-03.06 must remain pure-Kotlin integration on top of `:earbuds-core`** (`implementation(project(":earbuds-core"))` is already wired in `app/build.gradle.kts:57`) with zero Rust FFI blocker.

---

## 4. Exact WP-03.06 Call Graph & Duplication Audit (`E1`)

| # | Call-Graph Dimension | Current Production Implementation |
|---|---|---|
| 1 | **Scanner Owner** | Hilt `@Singleton` in `di/AppModule.kt` (`provideBleScannerManager` injects `AuthoritativeDeviceRepository`); consumed by `HorusViewModel` (`viewmodel/HorusViewModel.kt:75`) and `BluetoothAutoDetectMonitor` (`bluetooth/BluetoothAutoDetectMonitor.kt:52`). |
| 2 | **BLE Scan Callback & Filter** | `BleScannerManager.callback.onScanResult` (`bluetooth/BleScannerManager.kt:208-353`). **Key Finding (`E1`):** `startScanWithOutcome` (`BleScannerManager.kt:409-414`) registers **only** a single `ScanFilter` for Fast Pair `0xFE2C` service data (`fastPairParcelUuid`). Although `onScanResult` parses Apple Continuity (`0x004C`, lines 217–230), non-Fast-Pair Apple devices are filtered out at the BLE hardware filter layer unless a second `ScanFilter` for manufacturer ID `0x004C` is added. |
| 3 | **Advertisement Decode Site** | `BleScannerManager.onScanResult` invokes `FastPairDecoder.decode(svcBytes)` and `AppleContinuityDecoder.decode(appleBytes)`, then `DeviceIdentityEvaluator.assess(...)`. |
| 4 | **Identity Storage & Resolution** | Dual path: (a) `BleScannerManager` -> `DeviceIdentityEvaluator.assess(...)` (Redmi Buds 4 Lite-centric `IdentityConfidence`); (b) `BluetoothAutoDetectMonitor` (ACL/A2DP/HFP/AudioDeviceCallback) -> `EarbudsIdentityResolver` (`EarbudsIdentityCatalog.kt` reading `assets/earbuds_catalog.json`). Both write to `AuthoritativeDeviceRepository` (`SharedPreferences` `"horus_authoritative_state"`, schema v3). |
| 5 | **Battery Source & Persistence** | `BleScannerManager` writes `leftPercent/rightPercent/casePercent`, `leftCharging/rightCharging/caseCharging` (non-null `Boolean` in `AuthoritativeBatterySnapshot`, collapsing `Boolean?` unknown to `false` on unbound devices), `lidEvent`, `freshness`, `batterySource`, `batteryTelemetrySource` into `AuthoritativeDeviceRepository`, and triggers `HorusBudsWidget().updateAll(context)` (15s throttle). |
| 6 | **ViewModel** | `HorusViewModel` holds `scanner`, `authoritativeRepo`, and `autoDetectMonitor`; exposes `selectManualCatalogModel(EarbudsCatalogEntry?)` (`HorusViewModel.kt:169`); feeds `leftPredictor`/`rightPredictor` from `dev.fastPair` (`HorusViewModel.kt:299-300`). |
| 7 | **UI Observers** | `EarbudsHubScreen.kt` -> `EarbudsBatteryHeroSection.kt` & `EarbudsIntelligenceSections.kt`. Both child UI files also instantiate `EarbudsIdentityResolver(catalogEntries)` directly. |
| 8 | **Authoritative vs Duplicate Parsers** | `:app` depends on `project(":earbuds-core")` (`app/build.gradle.kts:57`), but `app/src/main/java` has **0 references** to the WP-03 `earbuds-core` classes (`StandardBluetoothParsers`, `UniversalDeviceModels`, `UniversalBatteryEngine`, `UniversalSafetyAndAdapters`, `UniversalStateMachines`, `DeviceVisualAssetResolver`) or `assets/device_catalog/universal_models_v1.json`. Duplication exists across: `FastPairDecoder` vs `StandardFastPairParser`, `AppleContinuityDecoder` vs `AppleContinuityCoreAdapter`, and `DeviceIdentityEvaluator`/`EarbudsIdentityResolver` vs `UniversalDeviceModels`. |
| 9 | **Test Coverage (`E2`)** | `:earbuds-core:test` (`9/9 PASS` — `closeout_earbuds_core_test.txt`); `:app` focused regression (`HorusEnhancedSessionTrackerTest`, `HorusUiArchitectureAuditTest`, `HorusSecurityAuditTest`, `AppleContinuityAndCodecTest` all `PASS` — `closeout_app_focused_tests.txt`); full `:app:testDebugUnitTest` (`321/321 PASS` across 76 suites — `docs/evidence/wp-03-01/app_regression_test.txt`); plus `FastPairDecoderTest.kt`. |
| 10 | **Minimal WP-03.06 Integration Seam** | Keep `AuthoritativeDeviceRepository` schema v3, `HorusBudsWidget`, and `HorusSettingsScreen.kt` (`320/325` lines) intact. Delegate `FastPairDecoder` and `AppleContinuityDecoder` core byte parsing to `earbuds-core`'s `StandardFastPairParser` and `AppleContinuityCoreAdapter`, add an additive `ScanFilter` for Apple `0x004C` in `BleScannerManager`, and expose an additive universal device/capability/battery state bridge from `HorusViewModel` backed by `universal_models_v1.json` + `MultiSourceBatteryAggregator` + `UniversalSafetyGate` (`READ_ONLY` default). |
| 11 | **Identifier Provenance** | `08c750` & `0x02B0:042C` (`M2231E1`): physically captured (`docs/evidence/boost/bt_dump_baseline.txt` lines 287 & 358, `untethered_case_battery=-1`). `cd8256` (Bose NC 700): downgraded to `RESEARCH_ONLY` / `PROBABLE` in both `universal_models_v1.json` and `earbuds_catalog.json`. |

---

## 5. External Xiaomi Reference Directory Inspection (`E1`, Clean-Room Read-Only)

- **Path:** `D:\projects and VS\New folder\xiaomi earbuds` (external to Git repo; **never** extracted or copied into HORUS).
- **Contents Observed:** `resources/` (assets, lottie, manifest), `sources/` (already decompiled Java tree), `sources.zip` (`16,765,570` bytes — left untouched).
- **Clean-Room Architectural Observations:**
  - App packages split into `com.mi.earphone.*` (`audio`, `bluetoothsdk`, `device`, `appupgrade`, `schema`, `settings`, `superaivs`), `com.xiaomi.aivsbluetoothsdk.*`, and `com.xiaomi.bluetooth.mma` (`IMMAServiceFunctionStatusCallback`).
  - Protocol implementations under `com.xiaomi.aivsbluetoothsdk.protocol.*` are partitioned by OEM/SoC vendor family: `rcsp`, `vendorJieLi`, `vendorJLS18`, `vendorOneMore`, `vendorZiMi`.
  - Searching `com.mi.earphone` for `M2231E1` / `08c750` / `02B0` matched only resource IDs (`R.java`), confirming that Xiaomi's own companion app relies on modular per-SoC/per-OEM protocol adapters rather than a single universal Xiaomi wire protocol.
  - **Architectural Validation:** This directly supports HORUS's `ProtocolAdapterRegistry` + `READ_ONLY` `UniversalSafetyGate` design and confirms we must never send speculative Xiaomi RFCOMM/GATT writes to `M2231E1` without `E3`/`E4` protocol verification.

---

## 6. Safety Review & Gate Decision

- **No files were modified** outside creating this forensics artifact (`docs/evidence/master/phase_00_repository_forensics.md`).
- **No secrets, keys, or raw MACs** were printed or exposed.
- **No Gradle, Cargo, or ADB mutations** were executed.
- **Gate Verdict:** **`WP03_06_READY`** (with WP-02 classified as `WP02_DIRECT_PATH_OPTIONAL_WITH_FALLBACK` and live Xiaomi `pm grant` tracked as `NEEDS_HUMAN`).
