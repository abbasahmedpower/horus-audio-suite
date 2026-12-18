![HORUS Audio Suite Banner](docs/assets/horus_banner.png)

# HORUS Audio Suite (v10.2.1) — حورس للصوتيات

> **Designed & Engineered by Eng. Abbas AboAlatta — المهندس عباس أبو العطا | سيبرحورس تك (CyberHorus Tech)**
> **Evidence-First, Read-Only-by-Default Cross-Platform Audio Intelligence, DSP, and Bluetooth Earbuds Diagnostics Suite.**

---

## 1. Platform Audio Reality & Honest Limits (READ THIS FIRST)

HORUS never fabricates capabilities or hides OS sandboxing limits:

| Platform | System-Wide / External-App Boost | In-App Player DSP (`-1.0 dBTP` Limiter + 10-Band EQ) | Notes & Architectural Boundary |
|---|---|---|---|
| **Android** | **Partial (NOT every app)** — Tier B works only for apps announcing `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` (`<= 20 dB`); Tier C (`Session 0`, `<= 12 dB`) is opt-in and unlocked **only** if `HorusDeviceTruthProbe` measures a real digital delta on that device+route. OEMs (Xiaomi HyperOS, vivo, OnePlus) frequently restrict or drop global effects. | **100% Reliable (Tier A)** — HORUS Music, Video & IPTV playback runs through `HorusMedia3AudioProcessor` + ITU-R BS.1770-5 true-peak limiter. | Per-app UI always reports truthful states (`NOT_ANNOUNCED`, `PENDING`, `APPLIED(+dB)`, `REFUSED`, `UNSUPPORTED`). |
| **iOS (Planned)** | **NOT POSSIBLE** — iOS `AVAudioSession` sandboxing prohibits any third-party app from modifying or boosting audio from other apps. | **Supported via shared Rust core (`horus-dsp` staticlib / UniFFI)** — in-app media player only. | HORUS on iOS will strictly be an in-app audio/media DSP player + read-only BLE companion. |
| **macOS (Planned)** | **Requires a Virtual Audio Driver** — system-wide EQ/boost on macOS requires a signed CoreAudio `AudioServerPlugIn` HAL virtual audio driver installed with explicit user consent. | **Supported via shared Rust core (`horus-dsp`)** | Plain sandboxed macOS apps cannot intercept system audio without a virtual driver. |
| **Windows** | **Equalizer APO / WASAPI** (manual or guarded config with backup/rollback). | **Supported (`horus-dsp` + Python desktop tools)** | `horus_dsp.dll` is a DSP library, not a registered Windows APO driver. |
| **Linux** | **PipeWire filter-chain / EasyEffects** (guarded config with rollback). | **Supported (`horus-dsp` + Python desktop tools)** | Native PipeWire integration verified via unit tests. |

---

## 2. Core Engineering Principles

- **Single Source of Truth (`VERSION` = `10.2.1`):** `VERSION` drives `pyproject.toml`, all Rust `Cargo.toml` crates (`horus-core`, `horus-dsp`, `horus-ui`), Android `app/build.gradle.kts`, and CI releases (`tests/test_version_consistency.py`).
- **Shared Rust Core (`desktop/horus-desktop/crates/horus-dsp/`):** Gain policy, boost truth model, ITU-R BS.1770-5 limiter math, FxLMS/narrowband ANC safety engine, IPTV parser, and Fast Pair decoder live in Rust with a UniFFI contract (`horus_dsp.udl`) and cross-language parity tests (`tests/fixtures/core_parity_vectors.json`) executed on Rust, Python, and Kotlin.
- **Read-Only Hardware Default (`SafetyGate`):** Zero undocumented GATT writes and zero firmware flashing. Every earbuds telemetry field displays its provenance (`Fast Pair 0xFE2C`, `GATT 0x180F`, `GATT 0x180A`, `Android Audio/BT API`, or `UNKNOWN`).
- **Virtual ANC Physics Honesty:** Zero hard-coded latency defaults (`UNMEASURED` keeps anti-noise disabled). Broadband feedforward ANC requires measured loop delay `<= 1.5 ms`; Bluetooth A2DP (`~100–300 ms`) is physically infeasible and reported honestly. Any reduction without a calibrated in-ear/coupler mic is labelled **`digital-only, acoustic NOT measured`**.
- **Release Artifacts Policy:** Build artifacts (`dist/**`, `.apk`, `.aab`, `.exe`, `.dll`, `.deb`, `.rpm`, `.zip`) are **never committed to git**; they are published exclusively via GitHub Releases with `SHA256SUMS.txt`.

---

## 3. Architecture Decisions & Navigation

- **Code Map:** See [CODE_MAP.md](CODE_MAP.md) (and bilingual guide [docs/CODE_MAP_WHERE_TO_EDIT.md](docs/CODE_MAP_WHERE_TO_EDIT.md)).
- **ADRs (`docs/adr/`):**
  - [ADR-001: Boost Tier Strategy](docs/adr/ADR-001-boost-tier-strategy.md)
  - [ADR-002: ANC Feasibility Policy](docs/adr/ADR-002-anc-feasibility-policy.md)
  - [ADR-003: Device Pack Format](docs/adr/ADR-003-device-pack-format.md)
  - [ADR-004: Security Model](docs/adr/ADR-004-security-model.md)
- **Hardware & Audio Matrices:** [docs/DEVICE_MATRIX.md](docs/DEVICE_MATRIX.md), [docs/BOOST_DEVICE_MATRIX.md](docs/BOOST_DEVICE_MATRIX.md), [docs/reports/VIRTUAL_ANC_LATENCY_LAB_REPORT.md](docs/reports/VIRTUAL_ANC_LATENCY_LAB_REPORT.md).

---

## 4. Quick Verification Commands

```powershell
# Python unit, fixture, version-consistency, and cross-language parity tests
$env:PYTHONPATH = "src"
python -m unittest discover -s tests -v

# Rust formatting & workspace tests (horus-core, horus-dsp, horus-ui)
Set-Location desktop\horus-desktop
cargo fmt --check
cargo test --workspace

# Android lint, unit tests, and debug APK
Set-Location ..\..\android\HorusAudioCompanion
.\gradlew.bat lintDebug testDebugUnitTest assembleDebug --no-daemon --console=plain
```
