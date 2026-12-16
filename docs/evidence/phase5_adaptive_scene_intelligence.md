# HORUS Audio Suite — OMEGA Phase 5 Verification: Off-Thread Spectral Scene Classifier (`P2`) & Bounded Opt-In Adaptive Policy (`P4`)

- **Worktree:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`)
- **Base Commit:** `c1f4aea` (Phase 4.1 locked: `9c8f78b`, `8869441`, `7b7139f`, `c1f4aea`)
- **Phase 5 Commits:**
  1. `74cbf06` — `feat(intelligence): harden P2 off-thread spectral scene classifier with hysteresis`
  2. `60cf7d3` — `feat(intelligence): enforce P4 bounded opt-in adaptive policy and safety interlocks`
  3. *(this commit)* — `docs(evidence): add Phase 5 off-thread scene classifier and adaptive policy verification`

---

## 1. Code Facts

### 1.1 Pre-Edit Audit Classification (on `c1f4aea`)
- `HorusEnvironmentAnalyzer.kt` (`P1`): **NO DEFECT FOUND** in real-time hot-path `submitFromAudioThread` (`0 net bytes`). **DESIGN GAP**: `EnvironmentBandSnapshot` lacked off-thread `clippedSampleCount` / `clippingDetected` flags for `P2` invalid/clipping gating (added strictly off-thread inside `EnvironmentBandAnalyzer.analyzeFrame()`).
- `P2` Off-Thread Spectral Scene Classifier: **DESIGN GAP** — no stateful enter/exit hysteresis or dwell-time classifier existed over `P1` `EnvironmentBandSnapshot`s. Implemented cleanly in `HorusSpectralSceneClassifier.kt`.
- `P4` Bounded Opt-In Adaptive Policy Controller: **DESIGN GAP** — no strictly opt-in (`enabled = false` default) control-path policy controller with monotonic-clock cooldown and fail-safe interlocks existed. Implemented cleanly in `HorusAdaptivePolicyController.kt`.

### 1.2 Exact Symbols, Constants & State Machines
- **`HorusSpectralSceneClassifier.kt` (`P2`):**
  - Symbols: `SpectralScene` (6 rule-based band-energy scenes — NOT ML speech recognition / NOT AI VAD), `SceneStabilityState` (`INSUFFICIENT_SIGNAL`, `TRANSITIONING`, `STABLE`, `CLIPPED_OR_INVALID`), `NormalizedBandShares`, `SpectralSceneDecision`, `OffThreadSpectralSceneClassifier`.
  - Hysteresis & Dwell Constants: `QUIET_ENTER_DBFS = -65.0f`, `QUIET_EXIT_DBFS = -60.0f` (`5.0 dB` deadband), `DOMINANCE_ENTER_MARGIN_DB = 6.0f`, `DOMINANCE_EXIT_MARGIN_DB = 3.5f` (`2.5 dB` deadband), `DEFAULT_DWELL_FRAMES = 3`, `CLIPPING_TOTAL_DBFS_CEILING = -0.05f`, `RULE_MODEL_VERSION = "horus-spectral-rules-p2-v1"`.
  - State Machine:
    ```mermaid
    stateDiagram-v2
      [*] --> INSUFFICIENT_SIGNAL
      INSUFFICIENT_SIGNAL --> TRANSITIONING : valid snapshot (dwell < 3)
      TRANSITIONING --> STABLE : 3 consecutive matching snapshots
      STABLE --> TRANSITIONING : new candidate breaks hysteresis
      TRANSITIONING --> STABLE : candidate reverts OR reaches dwell=3
      STABLE --> CLIPPED_OR_INVALID : NaN/Inf/clipped/total>=-0.05dBFS
      TRANSITIONING --> CLIPPED_OR_INVALID : NaN/Inf/clipped
      CLIPPED_OR_INVALID --> TRANSITIONING : valid snapshot resumes
    ```
- **`HorusAdaptivePolicyController.kt` (`P4`):**
  - Symbols: `AdaptivePolicyInterlocks`, `AdaptivePolicyStateReason`, `AdaptivePolicyOutput` (`NEUTRAL`), `HorusAdaptivePolicyController`.
  - Constants & Ceilings: `optInEnabled = false` by default, `DEFAULT_COOLDOWN_MS = 2_500L` (injectable monotonic clock), `MAX_EQ_DELTA_DB = 3.0f` (`[-3.0, +3.0]` dB), `MAX_OVERALL_GAIN_DELTA_DB = 0.0f` (strictly forbids automatic gain escalation), `MAX_SUGGESTED_MASKING_LEVEL = 0.25f` (`<= 0.35f` hearing cap), `transparencyNsEnabled = false`, `transparencyAecEnabled = false`, `LOCKED_SAMPLE_RATE_HZ = 48_000`.
  - Fail-Safe Interlocks (bypass cooldown immediately -> `NEUTRAL`, require clear interlocks + fresh `STABLE` decision to recover): `FAILSAFE_MIC_PERMISSION_REVOKED`, `FAILSAFE_ROUTE_LOST`, `FAILSAFE_ANALYZER_STOPPED`, `FAILSAFE_CLIPPING`, `FAILSAFE_INVALID_SNAPSHOT`.
- **Real-Time Hot-Path Proof (`P1`):**
  - `OffThreadEnvironmentAnalyzer.submitFromAudioThread()` was **0 lines modified**.
  - `HorusEnvironmentAnalyzerP1Test.hotPathSubmitFromAudioThread_allocatesZeroBytesOnWarmedJvmThread` (JIT warmup `10,000` calls, `ThreadMXBean.getThreadAllocatedBytes()`): **`0 net bytes`** over `2,000` invocations AND **`0 net bytes`** over `10,000` invocations (**PASS**).

---

## 2. Deterministic Simulation Results

| Suite / Command | Exit Code | Result | Notes |
|---|---|---|---|
| Targeted `P1 + P2 + P4`: `.\gradlew.bat :app:testDebugUnitTest --tests "...HorusEnvironmentAnalyzerP1Test" --tests "...HorusSpectralSceneClassifierP2Test" --tests "...HorusAdaptivePolicyP4Test" ...` | `0` | **`13/13 PASS`** | `P1` `6/6` (`0 net bytes`), `P2` `3/3` (6 scenes, 20x boundary flicker immunity, dwell=3, NaN/Inf/clipped/teardown), `P4` `4/4` (opt-in off default, fake-clock cooldown, hard ceilings + zero low-SNR gain escalation, 5 interlocks + recovery) |
| Full Android Gradle (in-process, `--no-daemon --max-workers=1`): `.\gradlew.bat :earbuds-core:test :app:testDebugUnitTest :app:assembleDebug ...` | `0` | **`261/261 PASS`**, `BUILD SUCCESSFUL` | `:earbuds-core:test` `4/4` (`1` suite) + `:app:testDebugUnitTest` `257/257` (`62` suites), `0` failures/errors/skipped |
| Read-Only Rust Workspace: `cargo test --workspace --quiet` | `0` | **`65` active passed**, `1` ignored, `0` failed, `0` warnings | `horus-core`: `11/11`, `horus-dsp`: `54/54` (100% untouched from `c1f4aea`) |
| Read-Only Python Non-`rich` DSP Suite: `python -m unittest tests/test_dsp.py tests/test_virtual_anc_latency_lab.py tests/test_cross_language_parity.py tests/dsp/test_dsp_boundaries.py` | `0` | **`11/11 PASS`** | `C:\Python314` lacks `rich` (unmodified); standalone DSP suite only |

---

## 3. Live Device Smoke (`qwwkus4tca9xvwj7`, Optional Non-Blocking)
- **Device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`, Android 16 / SDK 36, screen unlocked).
- **Install:** `adb -s qwwkus4tca9xvwj7 install -r -t app-debug.apk` -> `Performing Streamed Install -> Success`.
- **Cold Launch:** `am start -W -n com.horus.audiocompanion/.MainActivity` -> `Status: ok`, `LaunchState: COLD`, `TotalTime: 4387 ms`, `PID_ALIVE: 32238` (clean launch, zero crash; cleanly stopped after smoke).

---

## 4. Unverified Items & Remaining Risks
1. **Human-Listening Preference & Real-World ANC:** Deterministic spectral band-energy profiling (`P2`) and bounded opt-in EQ/masking recommendations (`P4`) do **NOT** prove human-listening preference and do **NOT** constitute real-world active noise cancellation.
2. **Absolute Sound Pressure Level (`dB SPL`):** `absoluteSplStatus = "UNVERIFIED"` across `P1`, `P2`, and `P4` (digital `dBFS` only; uncalibrated phone microphone).
3. **Phase 3.1 Physical Acoustic Loopback (`Redmi Buds 4 Lite`):** Remains `UNMEASURED / BLOCKED_EXTERNAL_EQUIPMENT` (requires sealed acoustic coupler or higher-SNR reference fixture without raising gain).
4. **On-Device ART Allocation Profiler Trace:** Remains `UNVERIFIED_ART_PROFILER` (hot-path zero allocation proven via static audit + JVM `ThreadMXBean` `0 net bytes`).
5. **Deferred Tracks Preserved Untouched:** `D1` (`androidx.security:security-crypto:1.1.0` -> Tink/Keystore migration), Phase 4.1 deferred `P5` offline DSP items (`DC blocker` loop placement, `1-sample alignment`, `Fs`-dependent divergence window, `4×` ITU-R BS.1770 oversampled true-peak limiter, cross-language ANC vector parity), Phase 1B locked Transparency defaults (`NS=OFF, AEC=OFF`, `48 kHz`), `S3` Rust FFI (`016d556`), JNI, and `jniLibs/*/libhorus_dsp.so`.
