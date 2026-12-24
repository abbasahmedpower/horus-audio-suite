# HORUS OMNI — Phase 0 Forensic Baseline & Directive Conflict Audit

- **Date:** 2026-12-24
- **Phase Executed:** Phase 0 + Phase 0.1 ONLY (STRICT READ-ONLY — Zero source edits, zero Gradle/Cargo runs, zero Git writes)
- **Primary Repository:** `D:\projects and VS\projects\buds-ble-lab`
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)

---

## A. Baseline (`OBSERVED`)
- **Git Branch:** `main`
- **Git HEAD:** `e787a73a937056e061f6d08afbad9fa2eb3af0b8`
- **Staged Files:** `0`
- **Working Tree:** `134` dirty entries (`46` modified, `88` untracked — protected owner & prior R11/R12 work)
- **Gradle & Build Toolchain:**
  - Gradle Wrapper: `8.12.1` (`android/HorusAudioCompanion/gradle/wrapper/gradle-wrapper.properties:3`)
  - Kotlin: `2.1.20` (`android/HorusAudioCompanion/build.gradle.kts:2,4,5`)
  - AGP: `8.7.2` (`android/HorusAudioCompanion/build.gradle.kts:3`)
  - Hilt: `2.54`, KSP: `2.1.20-1.0.32` (`android/HorusAudioCompanion/build.gradle.kts:6-7`)
  - Java Runtime on PATH: `20.0.1` (`java -version`)
  - Rust (`rustc` / `cargo`): `rustup` present on PATH but **no default toolchain configured** (`rustup could not choose a version of rustc to run`)
  - Android JNI / `.so` in `app/src`: **0 files** (`OBSERVED` — Rust `desktop/horus-desktop` crates `horus-dsp`, `horus-core`, `horus-ui` are NOT bridged to Android yet)
  - Attached ADB Devices: **0 devices** (`F:\Android\Sdk\platform-tools\adb.exe devices -l` returned empty list)
- **Module Graph (`settings.gradle.kts:13-14`):** Strictly 2 modules — `:app` and `:earbuds-core`.
- **Android Dependencies (`app/build.gradle.kts:50-98`):** Jetpack Compose BOM `2024.10.01`, Media3 `1.5.1`, Hilt `2.54`, DataStore `1.1.1`, Room `2.6.1`, Security-Crypto `1.1.0`, WorkManager `2.10.0`, Glance `1.1.1`, Coil `2.7.0`, Sentry plugin `6.29.0`. **Zero** ONNX Runtime, LiteRT/TFLite, MediaPipe, or Sherpa-ONNX AARs are present.

---

## B. Package Inventory & Production Runtime Wiring Honesty (`OBSERVED`)

- **Android Production Kotlin Files (`app/src/main/java/com/horus/audiocompanion/`):**
  - `audio/` (23), `audio/anc/` (9), `audio/boost/` (19), `audio/dsp/` (4), `audio/engine/` (1), `audio/guards/` (10), `ai/` (3), `bluetooth/` (15), `data/` (6), `di/` (1), `earbuds/` (3), `engine/` (7), `media/iptv/` (11), `media/video/` (18), `multipoint/` (9), `service/` (8), `touch/` (2), `ui/` (22), `ui/components/` (17), `viewmodel/` (6), `widget/` (1).
- **Unit Test Files:** `92` files in `app/src/test`, `9` files in `earbuds-core/src/test`.

### Production Call-Site Audit (Section 4 Rule: Uncalled Classes Are Not Working Features)
| Symbol | Production Callers in `app/src/main` | Honest Runtime Status |
|---|---|---|
| `HorusExtremeBoostCurve` | **18** (`HorusSessionBrain.kt`, `HorusExtremeBoostEngine.kt`, `HorusLoudnessEnhancerAdapter.kt`, `HorusVolumeBoostEngine.kt`, `BoostHeroScreen.kt`) | **WIRED** (`OBSERVED`) |
| `HorusAiRuntimeHub` | **2** (`HorusSpeakToChatController.kt` only — no Activity/ViewModel/Service caller) | **UNWIRED TO UI/SERVICE** (`OBSERVED`) |
| `HorusSpeakToChatController` | **0** | **UNWIRED** (`OBSERVED`) |
| `HorusProTransparencyAndNoiseProcessor` | **0** | **UNWIRED** (`OBSERVED`) |
| `HorusAudioIntelligence` | **0** | **UNWIRED** (`OBSERVED`) |
| `HorusVirtualAncEngine` | **0** | **UNWIRED** (`OBSERVED`) |
| `FirmwarePreservationRegistry` (`:earbuds-core`) | **0** in `:app` | **CORE_LIBRARY_ONLY** (`OBSERVED`) |

---

## C. Actual Current System Architecture (Mermaid — Matches Real Source Only)

```mermaid
flowchart LR
  UI["Compose UI (4 Frozen Tabs: Boost | Earbuds | Library | Lab & Settings)"]
  VM["MaxBoostViewModel / HorusViewModel"]
  BRAIN["HorusSessionBrain + AudioEffectArbitrator"]
  ENGINE["HorusVolumeBoostEngine (Single-Thread controlExecutor)"]
  ADAPTER["HorusLoudnessEnhancerAdapter (Single DP or LE Fallback)"]
  CORE[":earbuds-core (Identity, Evidence E0-E5, Case/Diag, Wave4 Firmware)"]
  AI["app/ai/ (HorusAiRuntimeHub, SpeakToChat, ProTransparency - UNWIRED)"]
  RUST["desktop/horus-desktop (Rust horus-dsp, horus-core, horus-ui - DESKTOP ONLY)"]

  UI --> VM
  VM --> BRAIN
  BRAIN --> ENGINE
  ENGINE --> ADAPTER
  VM --> CORE
```

---

## D. Detected Directive Conflicts (Rule #0.0.12 — Must Resolve Before Phase 2)

| # | Conflict | Evidence | Safe Resolution Required |
|---|---|---|---|
| **C1** | **Boost Curve Ceiling (`+30.0 dB` vs `+100.0 dB`)** | Directive Section 1.2 heading, Section 7.3, and Section 27 specify `0 -> +0, 200 -> +12, 500 -> +20, 1000 -> +30 dB` (matching existing `HorusExtremeBoostCurve.kt` & passing tests), whereas Directive Section 1.2 table & Section 29.3 specify `0 -> 0, 200 -> +20, 500 -> +50, 800 -> +80, 1000 -> +100.0 dB`. | Owner confirmation required before Phase 2 edits whether `1000%` maps to `+30.0 dB` or `+100.0 dB`. |
| **C2** | **Navigation Tabs (6 Tabs vs Frozen 4 Tabs)** | Directive Section 19 proposes 6 primary tabs (`Home, Audio Studio, AI Studio, My Devices, Maintenance Lab, Settings`), whereas `HorusApp.kt:71-80` and `HorusUiArchitectureAuditTest.kt:33-41` enforce exactly 4 frozen tabs (`BOOST | EARBUDS | LIBRARY | LAB_SETTINGS`). | Keep 4-tab hierarchy (nesting AI Studio / Maintenance Lab cleanly under existing tabs) unless owner explicitly authorizes updating `HorusUiArchitectureAuditTest`. |
| **C3** | **Legacy Archives Missing (`CAPod.zip`, `PodsBattery.zip`, `revese engineering.zip`)** | Recursive workspace search found 0 matches (`MISSING_INPUT`). | Recorded in `docs/ARCHIVE_FORENSIC_REPORT.md`; no invented archive analysis. |

---

## E. Resource Snapshot (`OBSERVED`)
- **Physical RAM Free:** `1.62 GB / 15.83 GB`
- **Windows Commit Headroom Free:** `0.55 GB` *(below safe Gradle threshold — NO Gradle/Cargo build executed in Phase 0)*
- **Disk Free:** `C: 8.44 GB`, `D: 1.56 GB`, `F: 2.37 GB`

---

## F2. Claim Ledger (Section 28)

| Claim | Label | Evidence (`path:line` or command + output) | Not Proven |
|---|---|---|---|
| Repo on `main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged, `134` dirty | `OBSERVED` | `git rev-parse`, `git status --short` (`task-1718`) | Remote sync state |
| Strict 2-module Gradle graph (`:app`, `:earbuds-core`) | `OBSERVED` | `android/HorusAudioCompanion/settings.gradle.kts:13-14` | — |
| Zero ONNX/LiteRT/MediaPipe/Sherpa-ONNX deps in Android app | `OBSERVED` | `android/HorusAudioCompanion/app/build.gradle.kts:50-98` | Cached jars in `F:\.gradle` |
| Zero Android JNI/C++/`.so` files in `app/src` | `OBSERVED` | `Get-ChildItem app/src -Include *.so,*.cpp,*.c,CMakeLists.txt` returned empty | Desktop Rust `horus_dsp.dll` |
| `HorusAiRuntimeHub` / `SpeakToChat` / `ProTransparency` unwired to UI/Service | `OBSERVED` | `Select-String` across `app/src/main` returned 0 UI/Service callers | Runtime behavior on device |
| Legacy archives (`CAPod.zip`, `PodsBattery.zip`, `revese engineering.zip`) absent | `OBSERVED` | Recursive search under `D:\projects and VS\projects\buds-ble-lab` (`task-1719`) | External folders outside repo |
| ADB devices attached = 0 | `OBSERVED` | `F:\Android\Sdk\platform-tools\adb.exe devices -l` returned empty | Live device audio path |
| Windows `FreeCommit = 0.55 GB` (unsafe for Gradle right now) | `OBSERVED` | `Get-CimInstance Win32_OperatingSystem` (`task-1718`) | Future headroom after closing apps |

---

## G. Final Phase 0 Status
- **Status:** `COMPLETE` (Phase 0 + Phase 0.1 read-only forensic baseline).
- **Next Authorized Phase:** **Phase 1 — `HorusAudioPathInspector`** (once Windows `FreeCommit` headroom is freed for Gradle and Conflicts C1/C2 are confirmed for subsequent phases).
