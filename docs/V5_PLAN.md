# HORUS V5 — Plan & Forensic Audit (`android/HorusAudioCompanion`)

> **Status:** Phase 0 Complete — **STOPPED before Phase 1 implementation** due to host Gradle/Android SDK verification blocker (see Section 6).

---

## 1. Current-State Map
- **`MainActivity.kt`:** Directly constructs `BleScannerManager`, `HorusPcmPlayer`, `HorusDspEngine`, `MultipointStatusManager`, and `AndroidMultipointRepository` inside `onCreate()`, holds `hasBluetoothPermissions` and `backgroundMonitoringActive` in `mutableStateOf` (lost on process death / rotation).
- **`HorusApp.kt` (~378 lines):** Single large Composable mixing UI, business logic, `BatteryPredictor` / `TrendPredictor` / `FuzzyConnectionPredictor` orchestration, and raw JSON export rendering.
- **`BleScannerManager.kt`:** Owns `Handler(Looper.getMainLooper())`, `ScanFilter` with empty `byteArrayOf()`, `maxTrackedDevices = 50` without eviction, and `staleThresholdMs = 60_000L` coupled to `SCAN_MODE_LOW_POWER`.
- **`HorusPcmPlayer.kt` / `HorusDspEngine.kt`:** Software DSP (`SoftwarePcmProcessor`) + optional `DynamicsProcessing` session attachment; `appliedConfig` in `HorusApp.kt` is not updated when `digitalGainDb` or `selectedPreset` changes in `SOFTWARE_PCM` mode.
- **`HorusBudsWidget.kt`:** Glance widget reading `SharedPreferences` (`horus_widget_prefs`) updated only when the app is open; no `WorkManager` periodic refresh or Quick Settings Tile.

---

## 2. Target Architecture (MVVM + Hilt + DataStore + Room)

```text
+-------------------------------------------------------------------+
|                        UI Layer (Jetpack Compose)                 |
|  DashboardScreen | EqStudioScreen | MultipointScreen | BleScreen  |
|  InfoScreen      | HorusBudsWidget (Glance) | HorusTileService    |
+-------------------------------------------------------------------+
          |                    |                      |
          v                    v                      v
+-------------------+  +---------------+  +-------------------------+
|  HorusViewModel   |  | DspViewModel  |  |  MultipointViewModel    |
| (StateFlow + SSH) |  |(StateFlow+SSH)|  |   (StateFlow + SSH)     |
+-------------------+  +---------------+  +-------------------------+
          |                    |                      |
          +--------------------+----------------------+
                               | (Hilt DI)
                               v
+-------------------------------------------------------------------+
|                     Domain & Repository Layer                     |
|  BleTelemetryRepository | DspRepository | MultipointRepository    |
|  UserPreferences (DataStore) | TelemetryHistoryDao (Room)         |
+-------------------------------------------------------------------+
          |                    |                      |
          v                    v                      v
  BleScannerManager      HorusPcmPlayer /      BluetoothConnection /
  (ON_START/ON_STOP)     HorusDspEngine        AudioRoute / CallObs
```

---

## 3. Audit: Hardcoded Strings & Rotation-Unsafe State

### State Not Surviving Rotation / Process Death (`HorusApp.kt` & `MainActivity.kt`)
- `MainActivity.kt`: `hasBluetoothPermissions`, `backgroundMonitoringActive` (plain `mutableStateOf`, not in `SavedStateHandle` / `rememberSaveable`).
- `HorusApp.kt`:
  - `selectedTab` (`remember { mutableIntStateOf(0) }`)
  - `selectedAddress` (`remember { mutableStateOf<String?>(null) }`)
  - `selectedPreset` (`remember { mutableStateOf(HorusDspPreset.OPEN_FIT_BALANCED) }`)
  - `digitalGainDb` (`remember { mutableFloatStateOf(...) }`)
  - `adaptiveRules` (`remember { mutableStateOf(false) }`)
  - `dspSelectionMode` (`remember { mutableStateOf(DspSelectionMode.SOFTWARE_PCM) }`)
  - `appliedConfig`, `exportedJson`, `rssiHistory`, `leftPredictor`, `rightPredictor`

### Hardcoded UI Strings (Need Extraction to `values/strings.xml` & `values-ar/strings.xml`)
- Navigation labels: `"Dashboard"`, `"PCM & Gain"`, `"Multipoint"`, `"BLE Scan"`, `"About"`
- Permission & status cards: `"Bluetooth Permissions Required"`, `"Grant Permissions"`, `"BLE Notice: ..."`, `"Selected Device: ..."`, `"None — Select in BLE Scan"`, `"Background BLE Monitoring"`, `"BLE Adv RSSI Variability (0xFE2C Beacon Only)"`, `"App-Local PCM AudioTrack Pipeline"`, `"Play Verified 440Hz PCM"`, `"Stop PCM Audio"`, `"Export Benchmark JSON (Latency: NOT_MEASURED)"`, `"Multipoint Control Center"`, `"Refresh Observed Link"`, `"OS Bluetooth"`, `"Start Passive BLE Scan"`, `"Stop Passive BLE Scan"`
- `InfoScreen.kt`: `"Architecture & Safety Guarantees"` and bullet points.

---

## 4. Risk Register & Prioritized Task List (`User Impact × Safety Risk`)

| Priority | Defect / Task | User Impact × Safety Risk |
|---|---|---|
| **P0-1** | `appliedConfig` stale on preset/gain change (exported benchmark JSON can misreport gain/preamp) | High × High |
| **P0-2** | `BleScannerManager.stopScan()` calls `handler.removeCallbacksAndMessages(null)` (wipes unrelated callbacks) | Medium × High |
| **P0-3** | Empty `ScanFilter` service-data pattern (`byteArrayOf()`) + no stale advertiser eviction | Medium × High |
| **P0-4** | `batteryStatus` threshold (`60s`) coupled to `SCAN_MODE_LOW_POWER` + RSSI freshness decay missing when ads stop | High × Medium |
| **P0-5** | Lifecycle scan leak: `BleScannerManager` not stopped on `ON_STOP` / restarted on `ON_START` | High × Medium |
| **P1-1** | Hilt DI + `HorusViewModel` / `DspViewModel` / `MultipointViewModel` (`StateFlow` + `SavedStateHandle`) + split `HorusApp.kt` `<150` lines/file | High × Medium |
| **P1-2** | Benchmark export via Android SAF (`ActivityResultContracts.CreateDocument`) instead of raw on-screen JSON | Medium × Low |
| **P1-3** | Full string extraction + complete `values-ar/strings.xml` RTL | High × Low |
| **P2-1** | EQ Studio Canvas (`HorusDspMath.evalMagnitudeDb`), Dashboard dual gauges, Multipoint topology, >6 dB warning dialog + fade-in, a11y pass | High × Medium |
| **P2-2** | Glance Widget v2 (`WorkManager` 15-min periodic + tap-to-refresh) + `TileService` | Medium × Low |
| **P3-1** | R8 minify + `proguard-rules.pro`, `VERSION`-linked `versionName`/`versionCode`, CI (`ktlint` + `detekt` + `gradlew test` + `unittest` + `ruff`/`mypy`), DataStore opt-in crash reporting | High × Medium |

---

## 5. Planned New Dependencies (Justification for `docs/V4_IMPLEMENTATION_PLAN.md`)
- **Hilt (`com.google.dagger:hilt-android`):** Eliminates manual manager construction in `MainActivity.kt` and enables scoped ViewModel/Repository injection.
- **Lifecycle ViewModel Compose (`androidx.lifecycle:lifecycle-viewmodel-compose`):** Provides `SavedStateHandle` + `StateFlow` survival across rotation and process death.
- **Preferences DataStore (`androidx.datastore:datastore-preferences`):** Replaces raw `SharedPreferences` for async, type-safe settings (including opt-in crash reporting).
- **Room (`androidx.room:room-runtime`, `room-ktx`):** Persists sanitized BLE/battery telemetry history cleanly with bounded eviction.
- **WorkManager (`androidx.work:work-runtime-ktx`):** Enables reliable 15-minute `PeriodicWorkRequest` updates for the Glance Home Widget.
- **ktlint & detekt Gradle plugins:** Enforces Kotlin formatting and static analysis in CI.

---

## 6. BLOCKER — Cannot Execute `./gradlew clean test` on Current Host

Per the **DEFINITION OF DONE**, every phase must pass `./gradlew clean test` before proceeding. On the current Windows host:
1. **Drive `C:` has only `0.01 GB` free** (`D:` has `7.69 GB` free).
2. **Android SDK licenses are not accepted** for `platforms;android-35` and `build-tools;34.0.0` in `C:\Users\A-ONE\AppData\Local\Android\Sdk`.
3. Because `C:` is full, Gradle cannot download/extract Hilt, DataStore, Room, WorkManager, `ktlint`, `detekt`, or Android SDK platform packages.

### Recommended Fix & Decision Needed
Please confirm how you would like to proceed:
- **Option A (Recommended):** Free at least **8–10 GB** on `C:` (or move `GRADLE_USER_HOME` / `ANDROID_HOME` to `D:`), run `sdkmanager --licenses`, and confirm — then I will implement Phase 1, Phase 2, and Phase 3 and verify `./gradlew clean test` + `ktlint` + `detekt` green after every phase.
- **Option B:** Authorize proceeding with Phase 1–3 code edits on `D:` while deferring `./gradlew clean test` verification to GitHub Actions CI or another build machine.
