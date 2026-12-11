# HUABE — HORUS Universal Audio Boost Engine Baseline Audit

**Timestamp:** `2026-12-10T14:15:28+02:00`  
**Scope:** Pre-refactor audit of every MaxBoost, DSP, and AudioEffect component in `buds-ble-lab` (`v9.0.0`).

---

## 1. Component Dependency & Ownership Graph

| File | Current Role | Duplicated / Conflicting Responsibility |
|---|---|---|
| `audio/MaxBoostController.kt` | Owns `MaxBoostUiState`, `AudioManager.STREAM_MUSIC`, persists `maxBoostEnabled`/`maxBoostPercent` | Computes `appliedGainDb = sliderPercentToGainDb(pct)` directly from slider (up to `64 dB`) — conflates **Requested Gain** with **Applied Gain** |
| `audio/boost/HorusBoostPolicy.kt` | Defines `BoostPolicyTier`, `applyBoost`, `dbToMillibels`, `LIMITER_CEILING_DBTP = -1.0f` | Advertises `-1.0 dBTP` true-peak even though `SoftwarePcmProcessor` was sample-peak only |
| `audio/boost/HorusBoostStatusMapper.kt` | Maps UI state to AR/EN headlines | Reports `effectiveDb = safeReq` when `horusPcmActive` or `SESSION_EFFECT`, without checking actual measured digital gain or limiter reduction |
| `audio/boost/HorusVolumeBoostEngine.kt` | Serialized executor for Tier 2 third-party `LoudnessEnhancer` handles | `ensureGlobalHandleLocked()` calls `createForSession(AudioSessionId(0))` which `AndroidLoudnessEnhancerFactory` always rejects |
| `audio/boost/HorusLoudnessEnhancerAdapter.kt` | Wraps Android `LoudnessEnhancer` | Correctly rejects `sessionId <= 0`; lacks explicit capability/verification stage separation |
| `audio/HorusSessionBrain.kt` | Receives `ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`, probes Tier 3 | `probeTier3GlobalSessionZero()` returns `APPLIED` purely from `Equalizer(0, 0)` construction; lacks broadcast rate-limiting |
| `audio/boost/HorusBoostProbeSuite.kt` | Probes T0..T5 (`STREAM_MUSIC`, Session-0 effects, `AudioPlaybackCapture`) | Marks Session-0 effects `SUPPORTED` from `hasControl()` alone; has NO HORUS-owned PCM RMS/True-Peak signal verification test |
| `audio/HorusPcmPlayer.kt` (`SoftwarePcmProcessor`) | 10-band biquad EQ + limiter on PCM float buffers | Sample-peak limiter only; `PcmMeteringSnapshot` lacks `inputRmsDbfs`, `outputRmsDbfs`, `measuredDeltaDb`, `truePeakDbfs`, `intersampleOvershootDb` |
| `audio/HorusMedia3AudioProcessor.kt` | Media3 `BaseAudioProcessor` wrapping `SoftwarePcmProcessor` | Reliable Tier A PCM insertion point for Music, Video, IPTV, and `ExternalPlayerActivity` |
| `desktop/horus-desktop/crates/horus-dsp/` | Shared Rust DSP (`gain.rs`, `biquad.rs`, `limiter.rs`, `HorusAtomicDspBridge`) | Sample-peak lookahead limiter (`-0.3 dBFS`); clean zero-allocation callback |

---

## 2. Recovery Plan (`M1` -> `M2`)
1. Introduce authoritative **`BoostTruthSnapshot`** and **`HuabeBoostState`** (`DISABLED`, `ARMED`, `HORUS_IN_APP_ACTIVE`, `EXTERNAL_SESSION_ACTIVE`, `SYSTEM_ENDPOINT_ACTIVE`, `PARTIAL_SUPPORT`, `SUSPENDED`, `RECOVERING`, `UNSUPPORTED`, `ERROR`) separating all 4 gain concepts (`Requested`, `Applied Digital`, `Limiter GR`, `Measured Digital RMS Delta`) + `AcousticMeasurementStatus = NOT_MEASURED`.
2. Fix Session-0 across `HorusVolumeBoostEngine`, `HorusSessionBrain`, and `HorusBoostProbeSuite`: never return `APPLIED` or `SUPPORTED` from constructor/`hasControl()`; classify Session-0 honestly as `DEPRECATED_UNVERIFIED` / `UNSUPPORTED`.
3. Add rate limiting & validation to `HorusSessionBrain` external session broadcasts.
4. Upgrade `SoftwarePcmProcessor` with a genuine **4x oversampled cubic-Hermite true-peak detector + lookahead true-peak limiter** and full RMS/True-Peak metering, proven by unit tests on inter-sample overshoot waveforms.
5. Add **Test A (HORUS-owned PCM 997 Hz @ -30 dBFS, 0/+3/+6 dB)** into `HorusBoostProbeSuite` and run it both in JVM unit tests and on the real connected Xiaomi Redmi Note 13 Pro (Android 16 / HyperOS 3.0).
6. Rework MaxBoost policy tiers into **Consumer (`0..+6 dB`)**, **Advanced (`0..+15 dB`)**, and **Engineering Lab (`0..+36 dB` experimental)** so consumer UI never defaults to a `0..64 dB` control.
