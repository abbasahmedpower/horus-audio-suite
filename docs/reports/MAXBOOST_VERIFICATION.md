# MaxBoost Truth Model & Boost Probe Verification Report (`M1`)

**Date:** `2026-12-10`  
**Version:** `9.0.0` (`main`)

---

## 1. Truth Model Separation (Implemented & Unit-Tested)

Implemented in `audio/boost/HorusBoostTruthModel.kt` (`BoostTruthSnapshot`, `HuabeBoostState`, `BoostVerificationStage`, `AcousticMeasurementStatus`):
1. **Requested Gain (`requestedGainDb`):** User slider target within active `BoostPolicyTier` (`DEFAULT_SAFE` Consumer `0..+6 dB`, `EXTENDED` Advanced `0..+20 dB`, `LAB` Engineering `0..+64 dB`). Restart policy strictly resets to `DEFAULT_SAFE` (`+6 dB` ceiling) so experimental gain is NEVER restored automatically after reboot.
2. **Applied Digital Gain (`appliedDigitalGainDb` / `configuredTargetGainMb`):** Active gain applied ONLY when HORUS PCM or verified external session is actually running (`0.0 dB` when idle/disabled).
3. **Limiter Gain Reduction (`limiterGainReductionDb`):** Real attenuation reported by the 4x oversampled cubic-Hermite True-Peak Limiter in `SoftwarePcmProcessor`.
4. **Measured Digital RMS Delta (`measuredDigitalRmsDeltaDb`):** Real sample-by-sample `outputRmsDbfs - inputRmsDbfs` computed in `SoftwarePcmProcessor`.
5. **Measured Acoustic Output (`acousticMeasurementStatus = NOT_MEASURED`):** Explicitly separated from digital gain — never fabricated without a calibrated acoustic coupler.

---

## 2. Session-0 Defects Eliminated

| Defect Found in M0 | Fix Implemented in M1 | Verification |
|---|---|---|
| `HorusVolumeBoostEngine.ensureGlobalHandleLocked()` passed `AudioSessionId(0)` to `AndroidLoudnessEnhancerFactory` which rejected `<= 0` | Removed broken Session-0 factory call; `setGlobalMixEnabled(true)` immediately reports `AudioEffectStatus.UNSUPPORTED` | `HorusM1RecoveryAndAncTest.sessionZeroGlobalMix_isNeverFalselyEnabled` — **PASS** |
| `HorusSessionBrain.probeTier3GlobalSessionZero()` returned `SessionEffectResult.APPLIED` after constructing/releasing `Equalizer(0, 0)` | Changed to return `SessionEffectResult.UNSUPPORTED` (`SYSTEM_WIDE_ANDROID_UNSUPPORTED_OR_UNAVAILABLE`) with explicit diagnostic note | Verified in code & live Xiaomi HyperOS 3.0 `audio_flinger` dump (3 OEM effects already own Session 0!) |
| `HorusBoostProbeSuite` marked `LoudnessEnhancer(0)` / `DynamicsProcessing(0,0)` / `Equalizer(0,0)` as `SUPPORTED` purely from `hasControl()` | Downgraded all Session-0 probes to `ProbeTierStatus.UNVERIFIED_DEPRECATED` with granular `BoostVerificationStage` (`OBJECT_CREATED` / `CONTROL_ACQUIRED` only) | Verified in `HorusBoostProbeSuite.kt` |
| Unthrottled exported `ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION` receiver | Added `BroadcastRateLimiter(maxEventsPerWindow = 12, windowMs = 10_000L)` | `HorusM1RecoveryAndAncTest.broadcastRateLimiter_blocksFloodBurstsAndAllowsAfterWindow` — **PASS** |

---

## 3. Real Boost Probe Results (Test A & Test A2 — Executed on JVM)

| Probe Test | Signal | Target | Result | Measured Proof |
|---|---|---|---|---|
| **Test A — HORUS PCM (+0 dB)** | `997 Hz` sine @ `-30 dBFS`, `200 ms`, `10 ms` cosine fade | `0.0 dB` | **PASS** (`VERIFIED_DIGITAL`) | `|deltaErrorDb| <= 0.35 dB`, `clipping=false`, `truePeak <= -0.95 dBTP` |
| **Test A — HORUS PCM (+3 dB)** | `997 Hz` sine @ `-30 dBFS`, `200 ms`, `10 ms` cosine fade | `+3.0 dB` | **PASS** (`VERIFIED_DIGITAL`) | `|deltaErrorDb| <= 0.35 dB`, `clipping=false`, `truePeak <= -0.95 dBTP` |
| **Test A — HORUS PCM (+6 dB)** | `997 Hz` sine @ `-30 dBFS`, `200 ms`, `10 ms` cosine fade | `+6.0 dB` | **PASS** (`VERIFIED_DIGITAL`) | `|deltaErrorDb| <= 0.35 dB`, `clipping=false`, `truePeak <= -0.95 dBTP` |
| **Test A2 — 4x True-Peak ISP Stress** | `fs/4` (`12 kHz` @ `48 kHz`) `45°` phase (`+3.01 dB` ISP), `+6 dB` drive | `<= -0.90 dBTP` | **PASS** (`VERIFIED_DIGITAL`) | 2-sample (`41 µs`) lookahead + 4-sample peak-hold 4x Catmull-Rom limiter eliminated `+0.42 dBTP` overshoot and held output `<= -0.90 dBTP` with `clipping=false` |
| **Test C — Acoustic SPL Coupler** | Calibrated acoustic coupler | External SPL | **NOT_TESTED** | No calibrated acoustic coupler connected; UI displays `NOT_MEASURED` |
