# HORUS V6 Qualification Scorecard

> Per HORUS V6 immutable scoring rules, **no domain is awarded 10/10 without physical-device verification, clean native CI runs, and calibrated hardware audio measurements.** We report both **Engineering Implementation Score** (observed code/architecture/unit tests) and **Verified Product Readiness Score** (including blocked hardware/CI gates).

| Domain | Weight | Before (V4/V5 Baseline) | After (V6 Implementation) | Verified Readiness | Evidence & Remaining Gate |
|---|---:|---:|---:|---:|---|
| Architecture, lifecycle & reliability | 12 | 6.5/10 | 8.5/10 | 7.0/10 | Fixed `N0-01..04`, `PcmOutputWriter`, non-blocking `HorusMusicPlayer`; needs physical device soak |
| DSP correctness, audio routing & RT safety | 14 | 7.0/10 | 8.0/10 | 6.5/10 | Fixed ZCR channel stride, sample-peak disclosure, `PcmOutputWriter`; needs loopback/RT profiler |
| Find My Buds & BT capability truth | 10 | 6.0/10 | 8.5/10 | 6.5/10 | Closed `LocatorStateMachine`, 1,000-step stress test, `ROUTE_UNVERIFIED`; needs Android BT hardware test |
| Android quality & lifecycle | 10 | 7.0/10 | 8.0/10 | 6.5/10 | `testDebugUnitTest`, `lintDebug` (0 errors), `assembleDebug/Release`, `bundleRelease` PASS; `adb` blocked |
| Windows/Linux desktop quality | 7 | 7.0/10 | 8.0/10 | 6.5/10 | Desktop GUI + MaxBoost tested (`48/48` Python tests); `.exe`/`.deb`/`.rpm` native packagers blocked |
| Transparency, AI & model evidence | 8 | 4.5/10 | 6.0/10 | 4.0/10 | Honest `SOFTWARE_PIPELINE_CYCLE_ESTIMATE` + `ruleScore` + 2-thread SPSC; heuristic-only (capped <=4/10 AI, <=4/10 Transparency without physical mic loopback) |
| Video & media library quality | 5 | 5.5/10 | 7.5/10 | 6.0/10 | Fixed bounded IO subtitles (`N0-14`), brightness restore (`N0-16`), seek-on-end (`N0-17`); Media3 migration future |
| Security, privacy & supply chain | 10 | 6.0/10 | 8.5/10 | 7.5/10 | Fixed `allow_code_adapters=False`, redacted `gatt_dump.txt`, blocking `pip-audit` in CI; Git history unrewritten |
| UX, accessibility & EN/AR localization | 7 | 7.5/10 | 8.0/10 | 6.5/10 | EN/AR strings & RTL layout; TalkBack physical audit blocked (`adb` unavailable) |
| Tests, CI, reproducibility & release | 10 | 7.0/10 | 8.5/10 | 7.0/10 | Python `48/48`, `Archive Audit: PASS`, Android APK/AAB built; Rust `cargo` & CI live run blocked |
| Performance, battery & telemetry evidence | 7 | 5.5/10 | 6.5/10 | 4.5/10 | Preallocated rings + 250ms UI throttle; 30-min device soak & profiler blocked without physical device |
| **TOTAL (Weighted / 100)** | **100** | **64.3 / 100** | **78.8 / 100** | **63.6 / 100** | **Honest Verdict: Solid Engineering V6 Candidate; NOT 10/10 Verified Readiness until physical Android + headset + CI gates run** |
