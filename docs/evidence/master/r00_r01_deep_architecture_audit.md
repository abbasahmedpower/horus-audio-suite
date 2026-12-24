# HORUS Audio Suite — R-00 & R-01 Deep Architecture Audit & R-02/R-03 Blueprint

- **Audit Date:** `2026-12-22`
- **Scope Executed:** `R-00` (Baseline Preservation, Artifact Verification, Git Ownership & Staging Analysis) + `R-01` (Deep Technical Architecture, Media3, DSP, Bluetooth, AI & License Audit) ONLY
- **Execution Mode:** `STRICT READ-ONLY` (Zero source/test/Gradle/manifest/resource edits; zero Gradle/Cargo/ADB executions; zero Git mutations)
- **Repository Root:** `D:\projects and VS\projects\buds-ble-lab`
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Primary Reference Device:** Xiaomi Redmi Buds 4 Lite (`M2231E1`, Fast Pair `08c750`, owner-unit SDP VID `0x02B0`, `untethered_case_battery = -1`)
- **Single Next-Gate Decision:** **`R00_COMMIT_RECOMMENDED_THEN_R02`** *(with mandatory pre-build disk/RAM recovery on `C:`/`D:` before executing R-02 Gradle builds)*

---

## 1. Executive Summary

- **Verified Baseline Condition (`E1`):** Local branch `main` (`ahead 39`) at `e787a73a937056e061f6d08afbad9fa2eb3af0b8` matches the expected WP-03.06 debug APK SHA-256 (`122265E496FED7CF6A1ED7613B95DD6475BC8A9A5CE268EE8A245178A5A290D9`, `94,097,426` bytes, `2026-12-22 16:25:25`, `com.horus.audiocompanion`, `versionCode=100201`, `versionName=10.2.1`). Staging area is empty (`0` staged files), with `28` modified tracked files and `38` untracked entries spanning pre-existing owner/Sentry/desktop work, WP-02, WP-03.00–03.04, and WP-03.06.
- **Primary Preservation Concerns:**
  1. Uncommitted working tree combines 4 distinct change streams (`USER_EXISTING_CHANGE`, `WP-02`, `WP-03.00–03.04`, `WP-03.06`) including **8 mixed-ownership tracked files** that must NOT be blindly staged with `git add`.
  2. Host storage/memory is severely constrained right now: **`C:` = `0.17 GB` free**, **`D:` = `0.95 GB` free**, **`F:` = `2.55 GB` free**, **`RAM:` = `0.66 GB` free / `15.83 GB`**.
  3. Three separate `adb.exe` binaries exist on the host (duplicate ADB version conflict risk during future device validation).
- **Top Confirmed Architecture Defects (`E1`):**
  1. **P1 (`ISS-01`) Double `AudioEffect` attachment / gain-stacking race** in `HorusSessionBrain.onExternalEffectSessionEvent()` (`HorusSessionBrain.kt:645-655` + `handleOpenSession:1075-1110`): attaches BOTH `oemDualEngineCoordinator` AND `HorusVolumeBoostEngine` to the same external `audioSessionId`.
  2. **P1 (`ISS-02`) Multichannel (`>2 ch`) DSP bypass** in `HorusMedia3AudioProcessor.onConfigure()` (`HorusMedia3AudioProcessor.kt:57-59`): throws `UnhandledAudioFormatException` on 5.1/7.1 audio tracks.
  3. **P1 (`ISS-03`) Audio-callback heap allocation & logging** in `HorusMedia3AudioProcessor.queueInput()` (`scratchFloats` growth, per-buffer `PcmMeteringSnapshot` allocation, `HorusLog.log()` string formatting) and `SoftwarePcmProcessor.processStereoInterleavedInPlace()` (`wetScratch` growth).
  4. **P1 (`ISS-04`) Media3 `HW`/`HW+`/`SW` conflates audio & video decoding with zero bundled FFmpeg extension** (`HorusVideoExoPlayerHolder.kt:81-110`, `app/build.gradle.kts:88-93`): `HW+` only enables async codec queueing, no `AUTO` mode exists, and `DecoderSwitchSnapshot` drops audio/subtitle track selections and mute/volume state.
  5. **P1 (`ISS-05`) Rust `horus-dsp` limiter parity gap**: Rust `LookaheadLimiter` (`limiter.rs:9`) is 1x sample-peak (`-0.3 dBFS`) rather than ITU-R BS.1770-5 oversampled true-peak (`-1.0 dBTP`) like Kotlin `SoftwarePcmProcessor`, and zero `.so` native libs are wired into Android.
- **Readiness Verdict:** Source architecture is thoroughly mapped and ready for R-02/R-03 design, but **owner commits of verified WP-02 / WP-03 baselines + disk cleanup on `C:`/`D:` must precede R-02 implementation**.

---

## 2. R-00 — Repository, Artifact, Compose, Resource & ADB Evidence

### 2.1 Git Identity (`E1`)
| Field | Verified Value |
|---|---|
| Repository Top-Level | `D:/projects and VS/projects/buds-ble-lab` |
| Branch | `main` (`main...origin/main [ahead 39]`) |
| `HEAD` | `e787a73a937056e061f6d08afbad9fa2eb3af0b8` (`fix(notif): stop redundant 4077 foreground reposts`) |
| Remote (`origin`) | `https://github.com/abbasahmedpower/horus-audio-suite.git` (fetch & push; zero embedded credentials) |
| Staged Files | `0` (`git diff --cached --stat` empty) |
| Tracked Modified Files | `28` (`+955 / -446` lines across working tree) |
| Untracked Entries | `38` files/directories |
| Historical Evidence Dirs | `docs/evidence/wp-01-16/`, `wp-02-01/`, `wp-02-01b/`, `wp-02-01c/`, `wp-02-01d/`, `wp-02-final/`, `wp-03-00/`, `wp-03-01/`, `wp-03-06/`, `master/` |
| Line-Ending Warning | Git reports LF→CRLF warnings on 8 modified files (`AGENTS.md`, `earbuds_catalog.json`, `AppleContinuityDecoder.kt`, `BleScannerManager.kt`, `FastPairDecoder.kt`, `LabSettingsHubScreen.kt`, `HorusPerformanceBenchmarkTest.kt`, `AppleContinuityAndCodecTest.kt`) |

### 2.2 File Ownership Classification (`E1`)
| Class | Files |
|---|---|
| **`USER_EXISTING_CHANGE`** (Pre-existing Sentry / Desktop / Agent tooling) | `AGENTS.md` (M), `android/HorusAudioCompanion/app/build.gradle.kts` (M), `HorusApplication.kt` (M), `HorusPerformanceBenchmarkTest.kt` (M), `requirements.txt` (M), `src/buds_lab/desktop_gui.py` (M), `src/buds_lab/engineering_lab/cli.py` (M), `src/buds_lab/sentry_init.py` (??), `.cursor/` (??), `.cursorignore` (??), `.roorules` (??), `AGENT_BOOTSTRAP_PROMPT.txt` (??), `GEMINI.md` (??), `Python/` (??), `appdata/` (??), `docs/agent/` (??), `docs/evidence/booster_and_feature_regression_audit.md` (??), `docs/evidence/wp-01-16/` (??) |
| **`WP-02`** (Clean single-WP ownership: WP-02.01B/C/D) | `MainActivity.kt` (M), `audio/HorusSessionBrain.kt` (M), `audio/boost/HorusLoudnessEnhancerAdapter.kt` (M), `audio/boost/HorusVolumeBoostEngine.kt` (M), `service/HorusPlaybackService.kt` (M), `ui/HorusSettingsScreen.kt` (M), `ui/LabSettingsHubScreen.kt` (M), `viewmodel/MaxBoostViewModel.kt` (M), `audio/boost/HorusEnhancedSessionTracker.kt` (??), `audio/boost/HorusOemAudioDiagnostics.kt` (??), `audio/boost/HorusOemSessionOrchestrator.kt` (??), `ui/HorusSettingsSections.kt` (??), `ui/components/HorusEnhancedSessionTrackingSection.kt` (??), `ui/components/HorusOemAudioDiagnosticsSection.kt` (??), `test/.../HorusEnhancedSessionTrackerTest.kt` (??), `test/.../HorusOemSessionOrchestratorTest.kt` (??), `docs/evidence/wp-02-01b/`, `wp-02-01c/`, `wp-02-01d/`, `wp-02-final/` |
| **`WP-03`** (`WP-03.00–03.04` foundation & P2 hygiene) | `assets/earbuds_catalog.json` (M), `assets/device_catalog/universal_models_v1.json` (??), `earbuds-core/.../DeviceVisualAssetResolver.kt` (??), `UniversalBatteryEngine.kt` (??), `UniversalDeviceModels.kt` (??), `UniversalSafetyAndAdapters.kt` (??), `UniversalStateMachines.kt` (??), `earbuds-core/src/test/.../UniversalCompanionCoreTest.kt` (??), `docs/adr/ADR-003-universal-earbuds-companion.md` (??), `docs/research/` (??), `docs/evidence/wp-03-00/`, `wp-03-01/` |
| **`WP-03.06`** (Clean single-WP ownership: Core-to-App Vertical Slice) | `bluetooth/BleScannerManager.kt` (M), `bluetooth/FastPairDecoder.kt` (M), `bluetooth/UniversalCompanionBridge.kt` (??), `ui/EarbudsBatteryHeroSection.kt` (M), `ui/EarbudsHubScreen.kt` (M), `ui/components/UniversalDeviceHeroStrip.kt` (??), `viewmodel/HorusViewModel.kt` (M), `test/.../UniversalCompanionBridgeTest.kt` (??), `docs/evidence/wp-03-06/` |
| **MIXED OWNERSHIP (Exclude from simple path staging — use `git add -p` or owner review)** | `AndroidManifest.xml` (`USER_EXISTING_CHANGE` Sentry + `WP-02` `DUMP` permission), `bluetooth/AppleContinuityDecoder.kt` (`WP-03` P2 `0x0F` alignment + `WP-03.06` core delegation), `test/.../AppleContinuityAndCodecTest.kt` (`WP-03` P2 `0x0F` test), `earbuds-core/.../StandardBluetoothParsers.kt` (`WP-03.02/04` creation + `WP-03.06` multi-TLV/short-frame tweak), `ui/HorusApp.kt` (`WP-02` diagnostics/tracker wiring + `WP-03.06` `universalState` wiring), `res/values/strings.xml` (`WP-02` + `WP-03.06`), `res/values-ar/strings.xml` (`WP-02` + `WP-03.06`), `docs/PROGRESS.md` (`WP-02` + `WP-03`) |
| **`GENERATED_ARTIFACT`** | `android/HorusAudioCompanion/app/build/outputs/apk/debug/app-debug.apk`, `app-release-unsigned.apk`, `app-debug-androidTest.apk`, `dist/*.apk` |
| **`UNKNOWN_OWNERSHIP` / Meta** | `docs/evidence/master/phase_00_repository_forensics.md` (Phase 0 forensics), `docs/evidence/master/r00_r01_deep_architecture_audit.md` (this R-00/R-01 report) |

### 2.3 APK Identity & Comparison (`E1`)
| Artifact Path | Size (bytes) | Timestamp | Package / Version (`aapt2 dump badging`) | Full SHA-256 | Verdict |
|---|---|---|---|---|---|
| `android/HorusAudioCompanion/app/build/outputs/apk/debug/app-debug.apk` | `94,097,426` | `2026-12-22 16:25:25` | `com.horus.audiocompanion` / `versionCode=100201` / `versionName=10.2.1` / `compileSdk=35` | `122265E496FED7CF6A1ED7613B95DD6475BC8A9A5CE268EE8A245178A5A290D9` | **VERIFIED — Exact WP-03.06 baseline match** |
| `dist/HORUS-v10.2.3-WP03-06-UNIVERSAL-UI-debug.apk` | `94,097,426` | `2026-12-22 16:25:25` | `com.horus.audiocompanion` / `100201` / `10.2.1` | `122265E496FED7CF6A1ED7613B95DD6475BC8A9A5CE268EE8A245178A5A290D9` | **Byte-identical copy** *(discrepancy: filename says `v10.2.3` while manifest `versionName` is `10.2.1`)* |
| `dist/HORUS-v10.2.3-WP02-CLOSEOUT-WP03-FOUNDATION-debug.apk` | `94,097,426` | `2026-12-22 12:42:33` | `com.horus.audiocompanion` / `100201` / `10.2.1` | `02D6BC451820EBA59083A8FB374EFA3E0BD83F894CA4A9617AE8C9C3280A24E4` | **Stale pre-WP-03.06 artifact** (matches expected historical `02D6BC45...`) |
| `android/HorusAudioCompanion/app/build/outputs/apk/release/app-release-unsigned.apk` | `12,589,018` | `2026-12-18 05:26:33` | `com.horus.audiocompanion` / `100201` / `10.2.1` | `DE3BBB8EFFDCE9EEE31B5FAFE21C140F883AA3993A5B2BC1CEDA6029EE8E18FA` | **Stale unsigned release** (pre-WP-02/WP-03) |
| `android/HorusAudioCompanion/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `805,999` | `2026-12-11 02:52:33` | `com.horus.audiocompanion.test` | `C3AC4C576B31D41D8E6A8ED510691878EB3C53D1328C74C3381DC2B81E2EFCC3` | **Stale androidTest APK** |
| Older `dist/*.apk` (`13` files, `2026-12-15` to `2026-12-20`) | `8.3 MB – 123.1 MB` | `2026-12-15` – `2026-12-20` | `10.1.0` / `10.2.0` / `10.2.1` | Distinct historical hashes | **Historical archive copies** |

### 2.4 Compose Architecture Audit (`E1`)
- **Fresh physical line recounts:**
  - `ui/HorusSettingsScreen.kt`: **`320` lines** (budget `<= 325`)
  - `ui/EarbudsBatteryHeroSection.kt`: **`305` lines** (audited in `splitFiles`, budget `<= 325`)
  - `ui/components/UniversalDeviceHeroStrip.kt`: **`208` lines**
  - `media/video/HorusVideoScreen.kt`: **`325` lines** (exact ceiling — achieved via semicolon-packed lines such as lines 83, 85, 88–97, 167!)
  - `ui/EarbudsHubScreen.kt`: **`653` lines** (not in `splitFiles` 325-line list)
  - `ui/HorusApp.kt`: **`599` lines** (not in `splitFiles` 325-line list)
- **Audit Critique of `HorusUiArchitectureAuditTest.kt`:**
  - **What works well:** Enforces 4 bottom tabs, forbids nested `TabRow`, validates WCAG AA `>= 4.5:1` contrast, checks EN/AR `strings.xml` key parity and mixed AR+EN sentences, forbids ad-hoc `Color(0x...)` outside theme, prevents nested `verticalScroll` + `LazyColumn`.
  - **Where the 325-line rule misfires:** It measures raw physical line count on a fixed 15-file list. As directly observed in `HorusVideoScreen.kt` (lines 83–97, 105, 121–170), this encourages **artificial semicolon compression** while failing to catch real architectural boundary violations:
    - `HorusVideoScreen.kt` (`@Composable`) directly instantiates `HorusPreferencesRepository(context)` (line 105), owns `ExoPlayer` creation/release, mutates `HorusIptvRepository`, and drives `HorusMedia3AudioProcessor`.
    - `EarbudsBatteryHeroSection.kt` (`@Composable`) directly parses `EarbudsCatalogParser.loadFromAssets(context)` and constructs `EarbudsIdentityResolver`.
  - **Proposed Future Replacement Assertions (Deferred to approved R-10/R-02 WP — NOT edited in R-00/R-01):** Keep contrast/i18n/scroll/tab checks; replace rigid line-count pressure with structural boundary tests forbidding `ExoPlayer`, `MediaCodec`, `BluetoothGatt`, `AudioEffect`, `HorusPreferencesRepository(`, and `SoftwarePcmProcessor` instantiation inside `ui/` `@Composable` files, and verifying unidirectional ViewModel state ownership.

### 2.5 Resource Assessment (`E1`)
| Resource | Measured Value | Status |
|---|---|---|
| `C:` Free / Used | **`0.17 GB`** free / `237.72 GB` used | **CRITICAL — Near-zero OS drive headroom** |
| `D:` Free / Used | **`0.95 GB`** free / `299.88 GB` used (`app/build` = `716.0 MB`, `earbuds-core/build` = `1.1 MB`) | **LOW — Repo/build output drive tight** |
| `F:` Free / Used | **`2.55 GB`** free / `162.38 GB` used (`F:\.gradle` = `8,532.7 MB`, `F:\Temp` = `51.2 MB`) | Above `1.5 GB` hard-stop threshold, but monitor closely |
| Physical / Free RAM | `15.83 GB` total / **`0.66 GB` free** at inspection time | **CRITICAL — High OOM risk unless background apps freed before Gradle** |

### 2.6 ADB Candidate Discovery (`E1` — `NOT_EXECUTED`)
| Candidate Path | Exists | Size (bytes) | Modified | Version |
|---|---|---|---|---|
| `F:\Android\Sdk\platform-tools\adb.exe` *(Preferred)* | `True` | `8,659,608` | `2026-12-06 18:36:51` | `NOT_EXECUTED` |
| `C:\Program Files (x86)\Android\android-sdk\platform-tools\adb.exe` | `True` | `6,641,760` | `2025-04-23 18:33:52` | `NOT_EXECUTED` |
| `C:\Users\A-ONE\AppData\Local\Android\Sdk\platform-tools\adb.exe` | `True` | `8,485,016` | `2026-06-23 23:10:29` | `NOT_EXECUTED` |

**Risk:** Three distinct `adb.exe` builds exist on this machine. Future authorized device validation MUST invoke `F:\Android\Sdk\platform-tools\adb.exe` exclusively to avoid ADB server-version thrashing (`adb server version mismatch`).

### 2.7 Proposed Separate Git Staging Recommendations (Recommendations Only — NOT Executed)
> **Rule:** Never run `git add .` or `git add -A`. Mixed-ownership files are excluded from simple path lists and listed separately for hunk review (`git add -p`).

- **Commit Candidate A — WP-02 (`WP-02.01B / C / D` Clean Paths Only):**
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/MainActivity.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusSessionBrain.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusLoudnessEnhancerAdapter.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusVolumeBoostEngine.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusEnhancedSessionTracker.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusOemAudioDiagnostics.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusOemSessionOrchestrator.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/service/HorusPlaybackService.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/HorusSettingsScreen.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/HorusSettingsSections.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/LabSettingsHubScreen.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/components/HorusEnhancedSessionTrackingSection.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/components/HorusOemAudioDiagnosticsSection.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/viewmodel/MaxBoostViewModel.kt`
  - `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/boost/HorusEnhancedSessionTrackerTest.kt`
  - `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/boost/HorusOemSessionOrchestratorTest.kt`
  - `docs/evidence/wp-02-01b/`, `docs/evidence/wp-02-01c/`, `docs/evidence/wp-02-01d/`, `docs/evidence/wp-02-final/`
- **Commit Candidate B — WP-03.00–03.04 Foundation (Clean Paths Only):**
  - `android/HorusAudioCompanion/app/src/main/assets/earbuds_catalog.json`
  - `android/HorusAudioCompanion/app/src/main/assets/device_catalog/universal_models_v1.json`
  - `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/DeviceVisualAssetResolver.kt`
  - `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalBatteryEngine.kt`
  - `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalDeviceModels.kt`
  - `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalSafetyAndAdapters.kt`
  - `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalStateMachines.kt`
  - `android/HorusAudioCompanion/earbuds-core/src/test/kotlin/com/horus/earbudscore/UniversalCompanionCoreTest.kt`
  - `docs/adr/ADR-003-universal-earbuds-companion.md`, `docs/research/`, `docs/evidence/wp-03-00/`, `docs/evidence/wp-03-01/`
- **Commit Candidate C — WP-03.06 Core-to-App Vertical Slice (Clean Paths Only):**
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/BleScannerManager.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/FastPairDecoder.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/UniversalCompanionBridge.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/EarbudsBatteryHeroSection.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/EarbudsHubScreen.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/components/UniversalDeviceHeroStrip.kt`
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/viewmodel/HorusViewModel.kt`
  - `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/bluetooth/UniversalCompanionBridgeTest.kt`
  - `docs/evidence/wp-03-06/`
- **Mixed-Ownership Files (Owner Hunk-Level Review / `git add -p` Required):**
  - `android/HorusAudioCompanion/app/src/main/AndroidManifest.xml` (Sentry + WP-02 `DUMP`)
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/HorusApp.kt` (WP-02 + WP-03.06)
  - `android/HorusAudioCompanion/app/src/main/res/values/strings.xml` & `values-ar/strings.xml` (WP-02 + WP-03.06)
  - `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/AppleContinuityDecoder.kt` & `AppleContinuityAndCodecTest.kt` (WP-03 P2 + WP-03.06)
  - `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/StandardBluetoothParsers.kt` (WP-03.02/04 + WP-03.06)
  - `docs/PROGRESS.md` (WP-02 + WP-03)
- **Leave Excluded / Separate Owner Decision (`USER_EXISTING_CHANGE`):** `AGENTS.md`, `app/build.gradle.kts`, `HorusApplication.kt`, `HorusPerformanceBenchmarkTest.kt`, `requirements.txt`, `src/buds_lab/*`, `.cursor*`, `.roorules`, `GEMINI.md`, `Python/`, `appdata/`, `docs/agent/`.

---

## 3. R-01 — Deep Technical Architecture Audit (`E1`)

### 3.1 Audio & DSP Call Graphs & Findings
- **Video Playback DSP Call Graph:**
  `HorusVideoPlayerScreen` → `HorusVideoExoPlayerFactory.build()` → `DefaultRenderersFactory.buildAudioSink()` (`OFFLOAD_MODE_DISABLED`) → `HorusMedia3AudioProcessor` (`AppModule` singleton) → `SoftwarePcmProcessor.processStereoInterleavedRange()` → `10-band biquad + HP(28 Hz) + dual low-shelf bass (+24 dB)` → `TruePeakLimiter` (ITU-R BS.1770-5 Annex 2, `-1.0 dBTP`) → `AudioTrack`.
- **Music Playback DSP Call Graph (Separate Engine!):**
  `HorusMusicPlayer` (`HorusMusicPlayer.kt:129-148`) runs a custom `MediaExtractor + MediaCodec + AudioTrack` worker thread with its **own private** `SoftwarePcmProcessor` instance (`line 136`), even though `sharedMedia3Processor` is passed into its constructor!
- **External Session Boost Call Graph (Double-Attachment Bug Confirmed!):**
  `HorusPlaybackService` (`BroadcastReceiver`, `RECEIVER_EXPORTED`) → `HorusSessionBrain.onExternalEffectSessionEvent()` (`HorusSessionBrain.kt:634-670`):
  1. `oemOrchestrator.open(...)` → `oemDualEngineCoordinator.attachSession(sessionId, prodGainDb, prodEnabled)` (`line 649`, attaches `DynamicsProcessing` or `LoudnessEnhancer`).
  2. **Simultaneously** calls `handleOpenSession(pkg, sessionId)` (`line 654`) → `HorusSessionAttachCoordinator.openSessionAsync(boostEngine, ...)` (`line 1099`), attaching a **second** `AudioEffect` handle to the exact same `sessionId`.
- **Real-Time & Signal Integrity Analysis:**
  - `HorusMedia3AudioProcessor.queueInput()` (`lines 86-88, 118, 127-130`): dynamically reallocates `scratchFloats = FloatArray(stereoSamples)` on buffer growth, allocates a new `PcmMeteringSnapshot` object on every buffer via `processStereoInterleavedRange()` (even though `SoftwarePcmProcessor` already provides zero-alloc `processStereoInterleavedInPlace()`!), and calls `HorusLog.log(...)` with string interpolation inside `queueInput()`.
  - `SoftwarePcmProcessor.processStereoInterleavedInPlace()` (`HorusPcmPlayer.kt:324-326`): dynamically reallocates `wetScratch = FloatArray(limit)` on block-size growth.
  - `HorusMedia3AudioProcessor.onConfigure()` (`lines 57-59`): throws `UnhandledAudioFormatException` for `channelCount !in 1..2`, completely bypassing HORUS DSP on 5.1/7.1 media.
  - **Limiter Parity:** Kotlin `SoftwarePcmProcessor` implements a true-peak oversampled limiter (`TruePeakLimiter`, `-1.0 dBTP`). Rust `horus-dsp` (`limiter.rs:9, 157-231`) implements a 1x sample-peak lookahead limiter (`-0.3 dBFS`, no oversampling) and is **not compiled or linked into Android** (`0` `.so` files in `app/src`).
  - **ADR-002 Compliance:** Preserved (`HorusAncSafetyController` / `HorusAncAcceptanceReport` keep `UNMEASURED` gating and 4-engine separation intact).

### 3.2 Media3 & Decoder Wiring Analysis
- **Packaged Dependencies (`app/build.gradle.kts:89-93`):** `media3-exoplayer`, `media3-exoplayer-hls`, `media3-exoplayer-dash`, `media3-ui`, `media3-session` (all `1.5.1`). **Zero FFmpeg / Jellyfin / Media3 decoder extensions are declared or packaged.**
- **Player Construction & Selection (`HorusVideoExoPlayerHolder.kt:74-126`):**
  - Single `MediaCodecSelector` delegates to `HorusDecoderSwitch.orderByVerifiedPreference(all, decoderPref, isSoftware, isHardware)`.
  - `mimeType` is **ignored** in `orderByVerifiedPreference` — switching video to `SW` forces audio codecs to software too, and audio decoder failures trigger full video player rebuilds.
  - `HW+` is only `renderersFactory.forceEnableMediaCodecAsynchronousQueueing()` (hardware-first MediaCodec), **not** HW video + bundled SW audio.
  - `AUTO` mode does not exist in `VideoDecoderPreference` (`HW`, `HW_PLUS`, `SW`).
- **State Preservation on Switch (`HorusVideoDecoderSwitch.kt:7-13`, `HorusVideoScreen.kt:185-189`):**
  - `DecoderSwitchSnapshot` captures `mediaItemIndex`, `positionMs`, `playWhenReady`, `speed`, `repeatMode`.
  - **Omitted:** selected audio track, selected embedded subtitle track, mute/volume state, DRM error classification (`ERROR_CODE_DRM_*` vs decoder failure).
- **Arabic Subtitle Support (`HorusVideoModels.kt:153-195`):**
  - `SrtVttSubtitleParser` already handles `.srt`, `.vtt`, and basic `.ass` `Dialogue:` lines with UTF-8 BOM stripping and automatic `UTF-8` → `windows-1256` fallback (`E1` observed; runtime RTL rendering & ASS styling require device verification).

### 3.3 Bluetooth & Earbuds Analysis
- **Call Graph:** `BleScannerManager` (`0xFE2C` + `0x004C` hardware `ScanFilter`s) → `FastPairDecoder` / `AppleContinuityDecoder` (delegated to `:earbuds-core` `StandardBluetoothParsers`) → `AuthoritativeDeviceRepository` (v3) → `HorusViewModel.universalCompanionState` (`UniversalCompanionBridge` + `universal_models_v1.json`) → `UniversalDeviceHeroStrip`.
- **Gaps Identified (`E1`):**
  - **AirPods RPA Rotation:** `BleScannerManager._devices` keys strictly by `dev.address` (`BleScannerManager.kt:212, 240`), causing rotating Apple BLE RPAs to create duplicate entries and break continuity tracking. `AppleContinuityCoreAdapter` assumes a single `0x07` bit layout (`statusFlags & 0x20` primary-left, `lidByte & 0x08` lid-closed) without generation-specific validation captures.
  - **GATT & `btsnoop_hci.log` on Android:** `FirmwareAnalyzer.kt` defines `0x180F`/`0x2A19`/`0x180A` UUID constants, but `app/` has **no active `BluetoothGatt` read-only telemetry client** and **no Android `btsnoop_hci.log` parser** (only desktop `src/buds_lab/core/gatt_reader.py`).
  - **Redmi Buds 4 Lite (`M2231E1`):** `08c750` and `CASE_BATTERY_NOT_EXPOSED` (`untethered_case_battery = -1`) are accurately modeled in `universal_models_v1.json` and unit-tested (`E2`/`E3`); live Android GATT/HFP fusion remains `NEEDS_DEVICE_TEST`.

### 3.4 AI Architecture & External Reference Availability
- **Current AI Footprint (`E1`):** Zero ML inference runtime (`onnxruntime-android`, LiteRT, `sherpa-onnx`) exists in `app/build.gradle.kts` or `app/src`. Existing `engine/BatteryPredictor.kt`, `FuzzyConnectionPredictor.kt`, and `TrendPredictor.kt` are deterministic heuristic/fuzzy math classes. Desktop `src/buds_lab/engineering_lab/ai_diagnostic.py` is deterministic rule-based triage (`CASE_BATTERY_0X7F`, `TOUCH_MISSING_RELEASE`) with prompt-injection sanitization. No `model_manifest.json` exists yet.
- **External Reference Availability (`E1`):**
  - `D:\projects and VS\New folder\xiaomi earbuds`: **ACCESSIBLE** (read-only inspected in Phase 0; zero files copied).
  - MX Player reference path: **NOT SUPPLIED / NOT INSPECTED**.
  - `StreamLinkWear_Phase1.zip`: **NOT FOUND** at candidate paths (`D:\projects and VS\projects\`, `D:\projects and VS\`, `D:\projects and VS\New folder\`) — StreamLinkWear pipeline comparison recorded as **`BLOCKED_BY_EVIDENCE` / unavailable** (no findings invented).

### 3.5 P0–P3 Issue Table (`E1` Verified)
| ID | Prio | Evid | Location | Observation | Impact | Root Cause | Minimal Fix | Regression Risk | Acceptance Test | Rollback |
|---|---|---|---|---|---|---|---|---|---|---|
| **ISS-01** | **P1** | E1 | `HorusSessionBrain.kt:645-655, 1075-1110` | `onExternalEffectSessionEvent()` attaches `oemDualEngineCoordinator` AND calls `handleOpenSession()` which attaches `HorusVolumeBoostEngine` to the same `sessionId`. | Double gain stacking (`2x dB`) or `CONTROL_NOT_GRANTED` fighting between two HORUS `AudioEffect` handles. | WP-02.01C wired `oemDualEngineCoordinator` alongside legacy `handleOpenSession` without single-owner arbitration. | Introduce `AudioEffectArbitrator` (R-03) granting exclusive ownership per `(sessionId, routeKey)` so only one HORUS effect attaches. | External-app boost regression on Xiaomi/OEMs. | Unit test asserting exactly 1 active effect handle per `sessionId` across OPEN/route-change/CLOSE. | Feature-flag fallback to prior coordinator path. |
| **ISS-02** | **P1** | E1 | `HorusMedia3AudioProcessor.kt:57-59` | `onConfigure()` throws `UnhandledAudioFormatException` when `channelCount !in 1..2`. | 5.1/7.1 video tracks completely bypass HORUS EQ, bass, boost, and true-peak limiter. | Processor only handles mono-to-stereo and stereo input. | Add ITU-R BS.775 stereo downmix (5.1/7.1 → 2.0) in `HorusMedia3AudioProcessor` with pre-allocated scratch (R-03). | Channel level/clipping distortion if downmix weights unnormalized. | DSP unit tests with 6ch & 8ch sine/impulse vectors verifying phase, gain, and `<= -1.0 dBTP`. | Reject `>2 ch` via feature flag. |
| **ISS-03** | **P1** | E1 | `HorusMedia3AudioProcessor.kt:86-88, 118, 127-130`; `HorusPcmPlayer.kt:324-326` | `queueInput()` resizes `scratchFloats`, allocates `PcmMeteringSnapshot` per buffer, and logs via `HorusLog.log()`. `SoftwarePcmProcessor` resizes `wetScratch`. | GC pauses & audio glitches under low RAM / large Media3 buffers. | `onConfigure()` does not pre-size buffers and `queueInput()` calls allocating helper + logger. | Pre-allocate bounded scratch in `onConfigure()`, process in fixed chunks, call `processStereoInterleavedInPlace()`, move telemetry logging off audio thread (R-03). | Buffer slicing boundary bug. | Zero-allocation benchmark + odd/oversized buffer boundary unit tests. | Revert processor chunk loop. |
| **ISS-04** | **P1** | E1 | `HorusVideoExoPlayerHolder.kt:81-110`; `HorusVideoDecoderSwitch.kt:49-101`; `app/build.gradle.kts:88-93` | Single `VideoDecoderPreference` governs both audio & video; no FFmpeg extension bundled; `HW+` is async MediaCodec only; no `AUTO` mode; `DecoderSwitchSnapshot` drops track/volume state. | Unsupported audio codecs (AC3/EAC3/DTS) fail or force unnecessary video decoder switch; track selection lost on switch. | Decoder policy not split by track type and no verified SW audio extension integrated. | Implement split `AudioDecoderPolicy` + `VideoDecoderPolicy` + `AUTO` + full `PlaybackStateSnapshot` + license-reviewed FFmpeg audio extension check (R-02). | Player rebuild regressions on MediaTek/TextureView. | Unit tests for independent A/V fallback, state preservation, DRM non-fallback, and playback matrix. | Feature flag reverting to `HorusVideoExoPlayerFactory`. |
| **ISS-05** | **P1** | E1 | `desktop/.../horus-dsp/src/limiter.rs:9, 157-231` | Rust `LookaheadLimiter` enforces 1x sample peak (`-0.3 dBFS`), not 4x/8x oversampled true peak (`-1.0 dBTP`), and is unwired on Android. | Inter-sample peaks can exceed `-1.0 dBTP` on Desktop/future Rust FFI; Android/Desktop DSP divergence. | Rust crate lacks BS.1770-5 oversampling stage and Android `.so` build. | Add oversampled true-peak detector/ceiling parity in `horus-dsp` (R-03/later Rust WP) with differential vector tests vs Kotlin. | CPU regression on Desktop. | Cross-platform test vectors (near-Nyquist inter-sample +3 dB peak) proving `<= -1.0 dBTP`. | Keep Kotlin `TruePeakLimiter` authoritative on Android. |
| **ISS-06** | **P2** | E1 | `HorusMusicPlayer.kt:129-148` | Music player uses custom `MediaExtractor+MediaCodec+AudioTrack` + separate `SoftwarePcmProcessor` instead of Media3. | Duplicate playback/DSP state and inconsistent format/stream support between Music and Video. | Historical player predates shared Media3 pipeline. | Strangler-fig: align behind shared playback/DSP policy interface in later WP (do not rewrite blindly). | Local music playback / MediaSession regression. | Characterization tests on SAF MP3/FLAC/OGG playback & AudioFocus. | Keep legacy `HorusMusicPlayer` behind flag. |
| **ISS-07** | **P2** | E1 | `HorusVideoScreen.kt:83-170`; `EarbudsBatteryHeroSection.kt:74-105` | `@Composable` files instantiate repositories/resolvers/ExoPlayer directly and compress statements with `;` to satisfy 325-line check. | Fragile recomposition, harder testing, reduced readability. | Rigid line-count test without architectural boundary assertions. | Extract `HorusVideoPlayerController` (R-02) and replace pure line-count enforcement with dependency-boundary tests (approved WP). | UI state/lifecycle breakage during extraction. | `HorusUiArchitectureAuditTest` + controller unit tests. | Restore composable state holder. |
| **ISS-08** | **P2** | E1 | `BleScannerManager.kt:212, 240`; `StandardBluetoothParsers.kt:194-289`; `FirmwareAnalyzer.kt:93-98` | Raw MAC keying breaks AirPods RPA tracking; `0x07` bit layout unverified across generations; no live Android GATT BAS/DIS or `btsnoop_hci.log` parser. | Duplicate AirPods entries on RPA rotation; generic GATT battery unavailable on Android. | Passive BLE scan only; no RPA correlation or Android GATT/btsnoop reader. | Implement RPA-aware AirPods adapter (R-06) + read-only GATT BAS/DIS & btsnoop analyzer (R-07/R-08). | Duplicate popup notifications or BLE connection overhead. | Unit tests with rotating RPA & captured btsnoop fixtures. | Gate behind read-only adapter flags. |
| **ISS-09** | **P2** | E1 | `app/build.gradle.kts`; `engine/*Predictor.kt` | No ONNX Runtime, `model_manifest.json`, or Edge-AI core exists yet; StreamLinkWear archive unavailable. | Cannot run verified on-device speech enhancement or ML telemetry yet. | Planned for R-04 / R-09; not yet built. | Introduce `HorusAiCore` + ONNX Runtime CPU baseline + manifest schema in R-04 after license/ABI check. | APK size bloat (`>20 MB` per ABI). | Manifest checksum, shape, NaN-guard, and CPU latency benchmark tests. | Optional module/flag disabled by default. |
| **ISS-10** | **P3** | E1 | `dist/HORUS-v10.2.3-WP03-06-UNIVERSAL-UI-debug.apk`; `docs/adr/ADR-003-*.md` | `dist/` filename says `v10.2.3` while `VERSION`/manifest is `10.2.1`; two `ADR-003` docs exist. | Confusing release artifact tracking & ADR citations. | Manual copy naming & uncoordinated ADR numbering. | Standardize artifact naming from root `VERSION` and renumber/cross-link ADR docs in hygiene pass. | None. | Verify `aapt2` `versionName` matches filename. | N/A (metadata/docs). |

---

## 4. Blueprint for R-02 — Media3 `HW` / `HW+` / `SW` / `AUTO` Engine (Design Only — NOT Implemented)

### 4.1 Scope & Minimal Target Files
- **New Cohesive Policy/Controller Files (`media/video/`):**
  - `HorusPlaybackPolicies.kt`: `PlaybackModePolicy` (`HW`, `HW_PLUS`, `SW`, `AUTO`), `VideoDecoderPolicy`, `AudioDecoderPolicy`, `DecoderErrorClass` (`VIDEO_DECODER_INIT_FAILED`, `AUDIO_DECODER_INIT_FAILED`, `UNSUPPORTED_FORMAT`, `CODEC_CRASH`, `SURFACE_FAILURE`, `AUDIO_SINK_FAILURE`, `RESOURCE_EXHAUSTION`, `DRM_RESTRICTION`), `DecoderFallbackStateMachine` (bounded, independent A/V fallback, never treats DRM as decoder retry).
  - `HorusPlaybackStateSnapshot.kt`: Captures media URI/index, positionMs, `playWhenReady`, speed, repeatMode, volume/mute, selected audio track group/language, selected subtitle track group/language + external subtitle offset, `audioSessionId`, surface readiness.
  - `HorusAudioSessionRebindCoordinator.kt`: Atomic detach/rebind of `audioSessionId` to `HorusSessionBrain` without session loss or duplicate attach.
- **Minimal Modifications:**
  - `HorusVideoDecoderSwitch.kt`: Extend `VideoDecoderPreference` with `AUTO`; make `orderByVerifiedPreference` **track-type-aware** (`mimeType.startsWith("video/")` vs `audio/`).
  - `HorusVideoExoPlayerHolder.kt`: Use split A/V `MediaCodecSelector` + verified `DefaultRenderersFactory` (`EXTENSION_RENDERER_MODE_PREFER` ONLY if a license-cleared FFmpeg audio extension is explicitly approved and packaged; otherwise report `HW+` software-audio extension as `UNSUPPORTED`/`REQUIRES_LICENSE_REVIEW` honestly).
  - `HorusVideoScreen.kt` / `HorusVideoPlayerHost.kt`: Preserve full `HorusPlaybackStateSnapshot` across decoder switch and keep `TextureView` surface readiness gating (`a799b49`).

### 4.2 Acceptance Matrix (`HW` / `HW+` / `SW` / `AUTO`)
| Mode | Video Decoder | Audio Decoder | Truthful Classification & Fallback |
|---|---|---|---|
| `HW` | Platform `hardwareAccelerated && !softwareOnly` preferred | Platform `MediaCodec` | Display actual codec name & `hardwareAccelerated` flag (never claim HW when unknown). Audio failure falls back to audio SW only; video failure falls back to video SW. |
| `HW+` | Platform HW video (`hardwareAccelerated`) | Verified bundled SW audio extension (e.g., Media3 FFmpeg audio **only after LGPL/license & ABI verification**) -> PCM -> `HorusMedia3AudioProcessor` | If no verified FFmpeg extension is packaged, `HW+` MUST truthfully report `EXTENSION_UNAVAILABLE` rather than pretending SW audio is active. |
| `SW` | Platform `softwareOnly` (`c2.android.*` / `OMX.google.*`) or verified SW extension | SW audio decoder -> `HorusMedia3AudioProcessor` | Never silently switches video when only audio SW was requested. |
| `AUTO` | Inspects `MediaCodecList` capabilities, profile/level, DRM, thermal/previous failure history | Selects platform or verified SW audio extension per MIME/channel count | Bounded single-pass fallback per track type; zero infinite loops; DRM errors surface directly. |

### 4.3 Licensing, Tests & Rollback
- **License Gate (Mandatory Before Any FFmpeg Addition):** Any FFmpeg audio decoder (e.g., `androidx.media3:media3-decoder-ffmpeg` or Jellyfin Media3 FFmpeg) MUST be audited for LGPL v2.1+ dynamic linking / source-offer obligations and excluded codecs (no GPL/x264/non-free). Until approved, R-02 Phase 1 ships split A/V MediaCodec policies + state preservation + truthful capability detection with zero new native licenses.
- **Tests:** Pure JVM unit tests for `DecoderFallbackStateMachine` (independent A/V fallback, DRM non-retry, retry cap), `HorusPlaybackStateSnapshot` round-trip, Arabic subtitle `UTF-8`/`UTF-8 BOM`/`windows-1256` + RTL/offset tests, and existing `Media3HlsAndDashSupportTest`.
- **Rollback:** Feature flag `useSplitDecoderPolicies` defaults safely; reverting restores existing `HorusVideoExoPlayerFactory.build()` without schema or UI loss.

---

## 5. Blueprint for R-03 — `AudioEffectArbitrator` & Zero-Clash DSP Hardening (Design Only — NOT Implemented)

### 5.1 Scope & Minimal Target Files
- **New Cohesive Arbitrator (`audio/boost/`):**
  - `AudioEffectArbitrator.kt`: Single authoritative HORUS effect-ownership registry keyed by `(audioSessionId, DeviceRouteKey, routeGeneration)`. Enforces **strict mutual exclusion** across:
    1. Tier 1 `HORUS_PCM_DSP` (`HorusMedia3AudioProcessor` / `SoftwarePcmProcessor`) — NEVER stacks Android `AudioEffect` on HORUS's own sessions.
    2. Tier 2 External Session — grants exclusive ownership to **either** `HorusOemDualEngineCoordinator` **or** `HorusVolumeBoostEngine`, NEVER both on the same `sessionId` (resolves `ISS-01`).
    3. Tier 3 Opt-In Session-0 — explicitly models external/OEM effects as `UNKNOWN_EXTERNAL_EFFECT` (never claims OEM effects were disabled).
- **DSP Hardening (`audio/`):**
  - `HorusMedia3AudioProcessor.kt` & `HorusPcmPlayer.kt`:
    - Pre-allocate fixed-size `scratchFloats` & `wetScratch` in `onConfigure()` (e.g., 4096-frame chunking loop in `queueInput()` so arbitrary input `ByteBuffer` sizes never trigger `FloatArray` allocation).
    - Replace per-buffer `processStereoInterleavedRange()` call in `queueInput()` with zero-allocation `processStereoInterleavedInPlace()` + throttled off-thread metering snapshot/logging (eliminates `ISS-03`).
    - Add normalized ITU-R BS.775 stereo downmix for 5.1 (`6 ch`) and 7.1 (`8 ch`) inputs in `onConfigure()`/`queueInput()` (eliminates `ISS-02`).
    - Guard all samples against `NaN`/`Inf`/denormals and preserve `ADR-002` 4-engine separation.
- **Rust `horus-dsp` Parity (Tracked Follow-Up / Separate Cargo Gate):**
  - Align `limiter.rs` with 4x/8x oversampled true-peak detection (`-1.0 dBTP`) only when Rust build resources are cleared; keep Kotlin `TruePeakLimiter` authoritative on Android during R-03.

### 5.2 DSP Test Vectors, Benchmarks & Rollback
- **Deterministic Unit Test Vectors:** Silence, 1 kHz sine, frequency sweep, Dirac impulse, white/pink noise, `-60 dBFS` low-level, clipped `+6 dBFS` input, DC offset, near-Nyquist `fs/4` inter-sample peak (`+3 dBTP`), `NaN`/`Inf`, odd/oversized `ByteBuffer` boundaries, `1/2/6/8` channels, sample-rate transitions (`44.1 → 48 → 96 kHz`), and rapid bypass crossfades.
- **Arbitrator Tests:** Verify 1 handle max per `sessionId`, zero stacking on HORUS PCM session, clean release on `AudioDeviceCallback` route change, and truthful external-effect representation.
- **Rollback:** Feature flag `enableAudioEffectArbitrator` + keeping legacy `processStereoInterleavedRange()` intact for existing callers.

---

## 6. Explicit Limitations (`NEEDS_HUMAN` / `UNKNOWN` / `BLOCKED_BY_EVIDENCE`)

1. **Physical Hardware Unverified:** No Android phone, Vivo/OnePlus phone, Redmi Buds 4 Lite (`M2231E1`), or AirPods unit was connected or tested during R-00/R-01 (`NEEDS_HUMAN`).
2. **ADB Version `NOT_EXECUTED`:** Per Section 2.6, `adb.exe` was discovered via filesystem metadata only and not executed.
3. **StreamLinkWear & MX Player Unavailable:** `StreamLinkWear_Phase1.zip` was not found at local candidate paths (`BLOCKED_BY_EVIDENCE`); no MX Player reference path was supplied (`NOT_INSPECTED`).
4. **Live Builds/Tests Not Re-Executed in R-00/R-01:** Existing WP-03.06 test logs (`9/9` `:earbuds-core:test`, `61/61` focused `:app:testDebugUnitTest`) and APK SHA-256 (`122265E4...`) were inspected statically without running Gradle or Cargo.
5. **Disk/RAM Ceiling:** `C:` (`0.17 GB` free) and `RAM` (`0.66 GB` free) currently make live Gradle/Cargo execution unsafe until space and memory are reclaimed.

---

## 7. Single Next-Gate Decision

**Selected Gate:** **`R00_COMMIT_RECOMMENDED_THEN_R02`**

**Evidence Supporting Selection:**
1. WP-02 closeout (`WP02_DIRECT_PATH_OPTIONAL_WITH_FALLBACK`), WP-03.00–03.04 foundation, and WP-03.06 vertical slice (`app-debug.apk` SHA-256 `122265E496FED7CF6A1ED7613B95DD6475BC8A9A5CE268EE8A245178A5A290D9` verified) currently sit uncommitted across `28` tracked modified files and `38` untracked entries (including 8 mixed-ownership files). Layering R-02 Media3 changes onto this uncommitted working tree would severely complicate rollback and diff review.
2. In parallel with committing the verified baselines using the separate staging lists in Section 2.7, the owner should free disk space on **`C:` (`0.17 GB` free)** and **`D:` (`0.95 GB` free)** and close heavy background processes (**`0.66 GB` RAM free**) before authorizing R-02 Gradle builds.

**STOPPING HERE FOR EXPLICIT OWNER APPROVAL.** No implementation of R-02 or R-03 has been started.
