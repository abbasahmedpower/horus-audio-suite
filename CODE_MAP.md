# HORUS Audio Suite — Feature & Architecture Code Map

> **Single Version Source of Truth:** [VERSION](VERSION) (`10.1.0`) — enforced across `pyproject.toml`, `desktop/horus-desktop/crates/*/Cargo.toml`, `android/HorusAudioCompanion/app/build.gradle.kts`, `packaging/nfpm.yaml`, `packaging/windows/HorusAudioSuite.wxs`, and `README.md` by [tests/test_version_consistency.py](tests/test_version_consistency.py).

---

## 1. Shared Rust Core (`desktop/horus-desktop/crates/horus-dsp/`) — iOS / macOS / Android / Desktop Ready

| Feature / Responsibility | Exact Path |
|---|---|
| Single-source-of-truth gain policy, boost truth model, limiter ceiling, Fast Pair decoder + C-ABI FFI | `desktop/horus-desktop/crates/horus-dsp/src/policy_truth_catalog.rs` |
| UniFFI interface contract (Kotlin / Python / Swift bindings) | `desktop/horus-desktop/crates/horus-dsp/src/horus_dsp.udl` |
| Lock-free real-time DSP engine, biquads, lookahead true-peak limiter | `desktop/horus-desktop/crates/horus-dsp/src/{lib.rs,gain.rs,biquad.rs,limiter.rs,state.rs}` |
| FxLMS ANC, Secondary-Path estimator, Narrowband periodic hum notch, Dual-stream clock monitor | `desktop/horus-desktop/crates/horus-dsp/src/anc.rs` |
| M3U/M3U8 & XMLTV EPG parser + Arabic/English normalizer | `desktop/horus-desktop/crates/horus-dsp/src/iptv.rs` |
| Desktop core + GT911 touch diagnostics | `desktop/horus-desktop/crates/horus-core/src/` |
| Shared cross-language parity vectors (Rust + Python + Kotlin) | `tests/fixtures/core_parity_vectors.json` |

---

## 2. Android Companion (`android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/`)

| Feature | Exact Files |
|---|---|
| **Boost Tiers & Truth Probe (Tier A/B/C, Shizuku, PlaybackCapture)** | `audio/boost/{HorusBoostPolicy.kt,HorusVolumeBoostEngine.kt,HorusDeviceTruthProbe.kt,HorusBoostStatusMapper.kt,PerAppBoostResult.kt,HorusShizukuSessionDiscovery.kt,HorusPlaybackCaptureTier.kt}` + `audio/HorusSessionBrain.kt` |
| **In-App PCM DSP & True-Peak Limiter** | `audio/{HorusDspEngine.kt,HorusMedia3AudioProcessor.kt,HorusPcmPlayer.kt,MaxBoostController.kt}` |
| **Virtual ANC, Dual-Mic Acquisition, Latency Lab & Acceptance Report** | `audio/anc/{HorusVirtualAncEngine.kt,DualMicrophoneAcquisition.kt,HorusLatencyLab.kt,HorusAncSafetyController.kt,HorusAncAcceptanceReport.kt}` + `ui/components/AncLatencyLabCard.kt` |
| **Ambient Passthrough (Transparency — NOT ANC)** | `audio/TransparencyMonitorEngine.kt` + `ui/HorusNoiseControlCard.kt` |
| **Earbuds BLE Identification, Fast Pair, Codec, Images, Firmware Triage** | `bluetooth/{BleScannerManager.kt,FastPairDecoder.kt,EarbudsIdentityCatalog.kt,EarbudsTelemetryModels.kt,EarbudsImageResolver.kt,BluetoothCodecInspector.kt,FirmwareAnalyzer.kt}` + `capability/DeviceCapabilityRegistry.kt` |
| **Earbuds Assets & Capability Packs** | `app/src/main/assets/{earbuds_catalog.json,device_capabilities_registry.json,oem_quirks.json}` |
| **Local Music & Video Library + Arabic Search + Diagnostics** | `data/{LocalAudioLibraryRepository.kt,HorusTextNormalizer.kt,HorusPreferencesRepository.kt}` + `viewmodel/LibrarySyncUseCase.kt` + `ui/{MusicPlayerScreen.kt,MusicLibraryListComponents.kt,VideoLibraryScreen.kt}` + `ui/components/LibraryDiagnosticsCard.kt` |
| **Video Player (MX-Style) & IPTV (M3U + Xtream)** | `media/video/` + `media/iptv/` |
| **Frozen 4-Tab UI & Single Design System** | `ui/{HorusApp.kt,BoostHeroScreen.kt,EarbudsHubScreen.kt,EarbudsBatteryHeroSection.kt,LibraryHubScreen.kt,LabSettingsHubScreen.kt,DiagnosticsScreen.kt,HorusSettingsScreen.kt,InfoScreen.kt}` + `ui/theme/{Color.kt,Theme.kt,HorusDesignTokens.kt}` + `ui/components/{HorusSwitch.kt,HorusScreenStates.kt,EarbudsIntelligenceSections.kt}` |
| **Home Widget & Quick/External Activities** | `widget/HorusBudsWidget.kt`, `QuickPanelActivity.kt`, `ExternalPlayerActivity.kt`, `ExternalAudioIntentResolver.kt` |
| **Foreground & Media Services** | `service/{HorusBoosterForegroundService.kt,HorusPlaybackService.kt,HorusAudioService.kt,HorusMediaNotificationListener.kt,HorusTileService.kt,OemBatteryGuidance.kt}` |
| **Security & Secret-Redacting Diagnostics Logger** | `AndroidManifest.xml`, `res/xml/network_security_config.xml`, `engine/HorusLog.kt` |

---

## 3. Python Desktop Lab & Device Packs (`src/buds_lab/` & `devices/`)

| Feature | Exact Files |
|---|---|
| Device Adapter SDK & Declarative Pack Loader | `src/buds_lab/core/{device_sdk.py,device_detector.py,capability_registry.py}` |
| Device Packs & Capabilities (`READABLE`/`WRITABLE`/`UNSUPPORTED`/`UNKNOWN`) | `devices/redmi/redmi_buds_4_lite/`, `devices/mock_vendor/mock_buds_pro/` |
| Fast Pair, Case Battery & Lid-Event Decoder | `src/buds_lab/monitoring/{battery_monitor.py,case_battery.py}` |
| Engineering Lab (SafetyGate, Adaptive Filter, Narrowband Notch, Acceptance Report, Firmware Triage) | `src/buds_lab/engineering_lab/{safety_gate.py,adaptive_filter.py,firmware_triage.py,touch_forensics.py}` |
| Windows & Linux Audio Platform Adapters | `src/buds_lab/platforms/{windows/,linux/}` |

---

## 4. Tests, ADRs, Matrices & CI

| Category | Exact Files |
|---|---|
| Architecture Decision Records | `docs/adr/{ADR-001-boost-tier-strategy.md,ADR-002-anc-feasibility-policy.md,ADR-003-device-pack-format.md,ADR-004-security-model.md}` |
| Hardware & Verification Matrices | `docs/DEVICE_MATRIX.md`, `docs/BOOST_DEVICE_MATRIX.md`, `docs/reports/VIRTUAL_ANC_LATENCY_LAB_REPORT.md`, `docs/UI_SPEC.md` |
| Cross-Language Parity Tests | `desktop/horus-desktop/crates/horus-dsp/src/policy_truth_catalog.rs`, `tests/test_cross_language_parity.py`, `android/.../test/.../CrossLanguageParityTest.kt` |
| Security & Version Tests | `android/.../test/.../HorusSecurityAuditTest.kt`, `tests/test_version_consistency.py`, `tests/test_safety.py`, `tests/test_security_hardening.py` |
| CI & GitHub Releases Pipeline | `.github/workflows/ci.yml` |
