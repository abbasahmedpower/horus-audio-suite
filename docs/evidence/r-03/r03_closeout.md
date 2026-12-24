# HORUS R-03 — Audio Effect Arbitrator, Zero-Alloc Real-Time DSP, Multichannel Downmix & True-Peak Parity Closeout

**Product:** HORUS Audio Suite (`com.horus.audiocompanion`)  
**Work Package:** `R-03` — Zero-Clash Audio Effect Arbitrator (`ISS-01`), Multichannel Downmix (`ISS-02`), Zero-Alloc Real-Time DSP (`ISS-03`), Isolated Rust True-Peak Parity (`ISS-05`)  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`)  
**Overall Verification Status:**
- **Android Compile & Unit Tests (`Stage A`):** `VERIFIED` (`COMPILE` + `UNIT`: **248 / 248 PASS** across 55 suites, 0 failures, 0 errors, 0 skipped) → `docs/evidence/r-03/r03_android_tests.txt`
- **Android Debug APK (`Stage A`):** `VERIFIED` (`BUILD SUCCESSFUL`, Gradle stopped) → `docs/evidence/r-03/r03_assemble_debug.txt`
  - **Path:** `android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk`
  - **Size:** `94,097,426` bytes
  - **Timestamp:** `2026-12-23 05:07:00`
  - **SHA-256:** `751CC341757A37FE2CF5497D521371EB3A6D27D7672642424B45A8BFAECADA78`
- **Rust `horus-dsp` Unit Tests (`Stage B`, isolated after `gradlew --stop`):** `VERIFIED` (`UNIT`: **57 passed, 0 failed, 1 release-only benchmark ignored**, `CARGO_EXIT=0`) → `docs/evidence/r-03/r03_rust_dsp_test.txt`
- **Physical Device Verification (Android 15 / 5.1 & 7.1 playback / external session arbitration):** `NEEDS_HUMAN` (zero ADB executed per policy).
- **R-04 Status:** NOT STARTED (stopped cleanly at R-03 gate).

---

## 1. Mandatory Pre-Edit Micro-Verification Proofs

1. **`ISS-01` (Double-Attachment & Control Contention — Proven in `HorusSessionBrain.kt` L645–655 & L1075–1130):**
   - `onExternalEffectSessionEvent(OPEN)` unconditionally invoked `oemDualEngineCoordinator.attachSession(sid, prodGainDb, prodEnabled)` (creating `DynamicsProcessing(0, sid)` or `LoudnessEnhancer(sid)` via `AndroidOemDualEngineFactory`) AND immediately called `handleOpenSession(pkg, sid)` → `HorusSessionAttachCoordinator.openSessionAsync(boostEngine, pkg, sid)` → `AndroidLoudnessEnhancerFactory.createMultiStageStack(sid)`, creating a **second** `DynamicsProcessing(0, sid)` + `LoudnessEnhancer(sid)` + `Equalizer(0, sid)` + `BassBoost(0, sid)` stack on the exact same `audioSessionId`.
   - `syncBoostParameters` simultaneously updated both `boostEngine` and `oemDualEngineCoordinator`, causing duplicated gain staging and HAL control contention (`OnControlStatusChangeListener` revoking `hasControl()` between HORUS's own handles).
2. **`ISS-02` (Hard `channelCount > 2` Rejection — Proven in `HorusMedia3AudioProcessor.kt` L56–64):**
   - `onConfigure()` threw `AudioProcessor.UnhandledAudioFormatException` whenever `inputAudioFormat.channelCount !in 1..2`. In Media3 1.5.1 `DefaultAudioSink.configure()`, `UnhandledAudioFormatException` is wrapped into `AudioSink.ConfigurationException`, forcing playback failure or sink bypass for decoded 5.1 (`6 ch`) and 7.1 (`8 ch`) PCM streams.
3. **`ISS-03` (Real-Time Audio-Thread Allocations & Logging — Proven in `HorusMedia3AudioProcessor.kt` L86–130, `HorusPcmPlayer.kt` L324–391, `HorusTruePeakDsp.kt` L392–506):**
   - `HorusMedia3AudioProcessor.queueInput()` dynamically reallocated `scratchFloats = FloatArray(stereoSamples)` (`L86–88`), allocated a new `PcmMeteringSnapshot` object on every callback via `processStereoInterleavedRange(...)` (`L118–124`), and called `HorusLog.log("HorusAudioDsp", ...)` with string interpolation directly on the audio thread (`L126–130`, corroborated by live logcat thread `32219`).
   - `SoftwarePcmProcessor.processStereoInterleavedInPlace()` (`HorusPcmPlayer.kt:324–326`) dynamically resized `wetScratch = FloatArray(limit)` and called `truePeakLimiter.processStereoInterleavedRange(...)` (`L388`), which allocated a new `TruePeakLimiterMetrics` object on every audio callback (`HorusTruePeakDsp.kt:500`).
4. **`ISS-05` (Rust vs Kotlin Limiter Divergence — Proven in `desktop/horus-desktop/crates/horus-dsp/src/limiter.rs` L9):**
   - Rust `LookaheadLimiter` enforced a 1x sample-peak ceiling at `-0.3 dBFS` (`HARD_CEILING_DBFS = -0.3`), diverging from Kotlin `TruePeakLimiter`'s 4x oversampled ITU-R BS.1770-5 `-1.0 dBTP` ceiling.

---

## 2. Implemented Changes (Strict R-03 Scope)

### Created
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/AudioEffectArbitrator.kt`
  - Single-owner `AudioEffectArbitrator` keyed by `(audioSessionId, DeviceRouteKey, routeGeneration)` behind rollback flag `HorusAudioArbitrationFlags.enableAudioEffectArbitrator = true`.
  - Strict mutual exclusion across `BYPASSED_PASSTHROUGH`, `IN_APP_FLOAT32_PCM_DSP`, `OEM_DUAL_ENGINE`, and `VOLUME_BOOST_ENGINE`, with deterministic prior-owner release before winner attachment, stale `routeGeneration` rejection, and truthful `ExternalEffectState.UNKNOWN_OR_SYSTEM_MANAGED`.
- `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/AudioEffectArbitratorTest.kt` (4 tests)
- `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/HorusDspTestVectorsTest.kt` (4 comprehensive vector/downmix/zero-alloc tests)
- `docs/evidence/r-03/r03_android_tests.txt`
- `docs/evidence/r-03/r03_assemble_debug.txt`
- `docs/evidence/r-03/r03_rust_dsp_test.txt`
- `docs/evidence/r-03/r03_closeout.md`

### Modified
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusSessionBrain.kt`
  - Wired `effectArbitrator` into `onExternalEffectSessionEvent(OPEN/CLOSE)`, `syncBoostParameters`, `handleRouteChangeSafety`, and `release()`; added `claimInternalPcmSession` / `releaseInternalPcmSession`. Eliminates duplicate `OEM_DUAL_ENGINE` + `VOLUME_BOOST_ENGINE` attachment on the same `audioSessionId`, falling back cleanly to `VOLUME_BOOST_ENGINE` only if `OEM_DUAL_ENGINE` fails to attach.
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusMedia3AudioProcessor.kt`
  - Added `HorusMultichannelDownmixer` implementing peak-safe ITU-R BS.775 stereo downmix (`1..8` decoded PCM channels, Center `-3.01 dB`, surrounds/rears `-3.01 dB`, attenuated/optional LFE `-6.02 dB`, peak-safe normalization) while keeping `UnhandledAudioFormatException` explicit bypass for compressed passthrough streams (`AC-3`, `E-AC-3`, `DTS`).
  - Converted `scratchFloats` and `frameChannelScratch` to fixed pre-allocated `val` arrays (`FIXED_CHUNK_FRAMES = 1024`), chunked `queueInput()` in fixed `<= 1024`-frame slices, replaced per-callback `PcmMeteringSnapshot` allocation with `processStereoInterleavedInPlace(...)` + off-thread getter, removed ALL `HorusLog.log()` calls and string formatting from the audio thread, and added NaN/±Inf/denormal sanitization + atomic telemetry counters (`framesProcessed`, `nanSanitizedCount`, `clipCount`, `lastCallbackDurationNs`).
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusPcmPlayer.kt`
  - Converted `SoftwarePcmProcessor.wetScratch` to an immutable fixed-size `val FloatArray(FIXED_CHUNK_STEREO_SAMPLES)` (`2048` samples) with fixed-chunk loop for arbitrary/odd/oversized blocks, zero-allocation `truePeakLimiter.processStereoInterleavedInPlace(...)`, NaN/±Inf/denormal flushing, and atomic/volatile telemetry (`lastClipCount`, `lastNanSanitizedCount`, `lastCallbackDurationNs`, `totalClipCount`, `totalNanSanitizedCount`, `totalBlocksProcessed`).
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/dsp/HorusTruePeakDsp.kt`
  - Added zero-allocation `TruePeakLimiter.processStereoInterleavedInPlace(...)` writing metrics to volatile primitive fields + NaN/±Inf/denormal guard, while retaining `processStereoInterleavedRange(...)` for backward compatibility.
- `desktop/horus-desktop/crates/horus-dsp/src/limiter.rs` & `lib.rs`
  - Upgraded Rust `LookaheadLimiter` from 1x `-0.3 dBFS` to a zero-allocation **4x oversampled ITU-R BS.1770-5 Annex 2 True-Peak Limiter (`-1.0 dBTP` default/max ceiling, configurable down to `-12.0 dBTP`)** using the exact 48-tap 4-phase FIR coefficients (`BS1770_5_PHASES_4X`), O(1) monotonic-minimum lookahead deque, moving-average attack smoother, hold, exponential release, and `NaN`/`±Inf`/denormal sanitization. Zero Android `.so` wiring performed in R-03.

---

## 3. Protected Surface Confirmation

Verified via read-only `git diff --name-only`:
- **R-02 / R-02B device-verified video player files:** UNTOUCHED (`HorusVideoScreen.kt`, `HorusVideoPlayerHost.kt`, `HorusVideoExoPlayerHolder.kt`, `HorusMedia3DecoderPolicies.kt`, `HorusPlaybackFallbackAndSnapshot.kt`, `HorusVideoDecoderTelemetry.kt`, `HorusAudioSessionRebindCoordinator.kt`).
- **WP-03.00–03.06 files:** UNTOUCHED (`:earbuds-core`, `BleScannerManager.kt`, `UniversalCompanionBridge.kt`, `UniversalDeviceHeroStrip.kt`, `AuthoritativeDeviceRepository`, `HorusBudsWidget`, `EarbudsBatteryHeroSection.kt`).
- **ADR-002 4-engine acoustic separation, `HorusSettingsScreen.kt`, `AndroidManifest.xml`, Sentry config, `.cursor/`, `.gemini/`, `AGENTS.md`:** UNTOUCHED.
- **Forbidden operations:** Zero Git write commands, zero ADB commands, zero cache/file deletions, zero `gradlew clean`, zero concurrent Gradle + Cargo runs, zero Android `.so` wiring.

---

## 4. Verification Summary

### Stage A — Android (`android\HorusAudioCompanion`, C1-only JVM profile)
- **Focused Unit Tests (`TEST_EXIT=0`, 55 suites, 248 / 248 PASS):**
  - `AudioEffectArbitratorTest`: **4 / 4 PASS**
  - `HorusDspTestVectorsTest`: **4 / 4 PASS**
  - `HorusOemSessionOrchestratorTest`: **6 / 6 PASS**
  - `HorusTruePeakDspTest`: **5 / 5 PASS**
  - `HorusMedia3AudioProcessorTest`: **1 / 1 PASS**
  - `HorusPcmProcessorDspTest`: **3 / 3 PASS**
  - `HorusVideoHotfixRegressionTest`: **6 / 6 PASS**
  - `HorusUiArchitectureAuditTest`: **7 / 7 PASS**
  - `HorusSecurityAuditTest`: **10 / 10 PASS**
  - `UniversalCompanionBridgeTest`: **4 / 4 PASS**
  - Remaining `audio.*` & `media.*` suites: **198 / 198 PASS**
- **Debug APK (`ASSEMBLE_EXIT=0`):**
  - `app-debug.apk` — `94,097,426` bytes — `2026-12-23 05:07:00`
  - SHA-256: `751CC341757A37FE2CF5497D521371EB3A6D27D7672642424B45A8BFAECADA78`

### Stage B — Rust `horus-dsp` (Isolated after `.\gradlew.bat --stop`)
- **Command:** `cargo test --manifest-path "D:\projects and VS\projects\buds-ble-lab\desktop\horus-desktop\crates\horus-dsp\Cargo.toml"`
- **Result (`CARGO_EXIT=0`):** **57 passed, 0 failed, 1 ignored** (`anc::tests::bench_r3_fxlms_and_secondary_path_release`), including:
  - `limiter::tests::bs1770_5_phases_have_unity_dc_gain` — PASS
  - `limiter::tests::true_peak_limiter_controls_fs_over_4_intersample_peaks_below_minus_1_dbtp` — PASS
  - `limiter::tests::true_peak_limiter_sanitizes_nan_inf_and_denormals_safely` — PASS
  - `tests::test_peak_ceiling_enforced_at_minus_1_0_dbtp` — PASS

---

## 5. Rollback Procedure

1. **Arbitrator Instant Rollback (zero code revert):** Set `HorusAudioArbitrationFlags.enableAudioEffectArbitrator = false` to restore pre-R-03 session-open behavior immediately.
2. **File-Level Rollback:** Revert only the explicit R-03 files listed in Section 2; no database schema, manifest, or R-02B/WP-03 contracts were altered.
