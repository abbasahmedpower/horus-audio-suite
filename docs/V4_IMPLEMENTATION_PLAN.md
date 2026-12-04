# HORUS V4 — Implementation Plan

## Phase 1 — Audit, Safety Hardening & Baseline (Current)
- Complete repository audit (file map, dependency map, build/test status, security findings).
- Publish `docs/SAFETY_AND_CAPABILITY_BOUNDARIES.md` and `docs/V4_IMPLEMENTATION_PLAN.md`.
- Quarantine `research_archive/probe_buds.py` -> `research_archive/probe_buds.py.disabled`.
- Enforce Registry target allowlist in `windows_audio.py` (checksums are not authorization).
- Eliminate PowerShell string interpolation from external BLE/device names in `audio_audit.py` and `multipoint_manager.py`.
- Add unit tests for allowlist enforcement and quarantine checks.

## Phase 2 — Shared Schemas & Cross-Platform Contract
- Define canonical JSON schemas (`device_capabilities`, `telemetry_evidence`, `profile_metadata`, `benchmark_report`) shared across Python, Rust, and Kotlin.

## Phase 3 — Audio & DSP Hardening (SW+ / HW+)
- Flat/neutral default profile, biquad peak/headroom verification, and explicit output-path / scope labelling on Windows, Fedora, and Android.

## Phase 4 — Android Toolchain & UI/UX Contract
- Align JDK 17 + compatible AGP/Gradle pair (`AGP 8.7.2`, `Kotlin 2.1.20`, `Gradle 8.12.1`), verify `:app:testDebugUnitTest` and `:app:assembleDebug` once SDK licenses are accepted, and implement all required UI/UX states (`Live`, `Recorded`, `Simulated`, `Estimated`).
- **Approved Android Dependencies (V5 Justification):**
  - `com.google.dagger:hilt-android` + `androidx.hilt:hilt-navigation-compose`: Scoped DI for repositories/managers outside `MainActivity`.
  - `androidx.lifecycle:lifecycle-viewmodel-compose`: `SavedStateHandle` + `StateFlow` survival across rotation/process death.
  - `androidx.datastore:datastore-preferences`: Async type-safe persistence for opt-in crash reporting and user preferences.
  - `androidx.work:work-runtime-ktx`: Reliable 15-minute `PeriodicWorkRequest` updates for Glance Widget v2.

## Phase 5 — Rust Core & Fedora Validation
- Verify `cargo test` and `cargo clippy` on a complete Rust toolchain; validate PipeWire/WirePlumber/EasyEffects on Fedora.

## Phase 6 — Physical Hardware Verification
- Capture exact model/build strings from Xiaomi Redmi Note 13 Pro 4G, vivo V31 Plus, OnePlus 16, Windows 10, and Fedora Linux, plus external-mic latency (`cap_off.wav`, `cap_on.wav`) and two-host multipoint tests.

## Phase 7 — Reproducible Release
- Clean release archive, SHA-256 checksum, changelog, and known-limitations report.
