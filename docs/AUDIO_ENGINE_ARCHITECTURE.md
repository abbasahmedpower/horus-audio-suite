# HORUS Audio Engine Architecture (OMNI Phase 2)

**Status:** `TESTED` (JVM Unit Tests 37/37 PASS) + `OBSERVED` (Android 16 / SDK 36 live install & cold launch on `23117RA68G`)  
**Scope:** Internal Media3 PCM DSP chain, External Session-0 / Per-Session Android AudioEffect routing, SPL & WHO-ITU H.870 Exposure Guard.

---

## 1. Authoritative Boost Curve (Decision C1)

Defined in `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusExtremeBoostEngine.kt` (`HorusExtremeBoostCurve`):
- `0%` → `+0.0 dB` (zone `OFF`)
- `100%` → `+6.0 dB` (zone `STANDARD`)
- `200%` → `+12.0 dB` (zone `STANDARD`)
- `500%` → `+20.0 dB` (zone `HIGH_BOOST`)
- `1000%` → `+30.0 dB` (zone `EXTREME`, unlocked strictly via explicit user opt-in for `501..1000`)
- `+100 dB` is permanently rejected (`MAX_REQUESTED_GAIN_DB = 30.0f`).

---

## 2. External AudioEffect Routing & API 34+ Real Audible Fix

Defined in `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusLoudnessEnhancerAdapter.kt`:
- **Root Cause Proven in Phase 0.1 + Live Device Evidence:**
  - On Android 14/15/16 (`API >= 34`, e.g. Redmi Note 13 Pro HyperOS SDK 36), `DynamicsProcessing` on Session 0 can be bypassed or muted in AudioFlinger MIXER chains, whereas `LoudnessEnhancer(0)` (`insert pref: first`) applies audible gain directly (`VbService.java:385-392`, `e7/a.java:24, 108-131` in read-only forensic archive).
- **HORUS Single-Effect Policy (`SessionZeroBackendMode.AUTO`):**
  - `AndroidLoudnessEnhancerFactory.shouldPreferLoudnessEnhancerInAuto(apiLevel)` returns `true` for `apiLevel >= 34` (`Build.VERSION_CODES.UPSIDE_DOWN_CAKE`).
  - **API 34+ (`AUTO`):** Instantiates **ONE single `LoudnessEnhancer`** (`0..3000 mB` via `allowFull30DbLeFallback = true` when `dp == null`) with `leLocal.targetGain.toInt()` read-back logging (`HorusBoost: LE_READBACK`).
  - **API 28–33 (`AUTO`) or explicit `DYNAMICS_PROCESSING`:** Instantiates **ONE single `DynamicsProcessing`** (`10` EQ bands, `3` MBC bands, `-1.0 dB` brickwall limiter, zero `LoudnessEnhancer` stacking).
  - **Explicitly Rejected:** `Integer.MAX_VALUE` priority abuse and dummy `Equalizer(Integer.MAX_VALUE, 0)` stacking are never used.

---

## 3. Internal Media3 PCM DSP Pipeline

1. **Multichannel Downmixer (`HorusMedia3AudioProcessor.kt:15-134`):**
   - ITU-R BS.775 peak-safe 1..8 channel → stereo downmix with normalization divisor so coherent full-scale (`±1.0`) inputs never clip before EQ/limiter.
   - Zero heap allocations in `queueInput()`; pre-allocated `scratchFloats` (`FIXED_CHUNK_FRAMES = 1024`) and `frameChannelScratch`.
   - Denormal (`|x| < 1e-20f`) and `NaN`/`±Inf` sanitization with atomic counters.
2. **ITU-R BS.1770-5 True-Peak Detector & Lookahead Limiter (`HorusTruePeakDsp.kt:15-548`):**
   - 48 kHz: official ITU-R BS.1770-5 Annex 2 Table 1 48-tap 4x polyphase FIR (`192 kHz`).
   - ≤ 44.1 kHz: 8x Kaiser-sinc (`352.8 kHz`); ≥ 88.2 kHz: 4x Kaiser-sinc (`384 kHz`).
   - Stereo-linked lookahead delay line (`1.5 ms`), O(1) monotonic-minimum deque, moving-average attack smoother, exponential release, zero allocations in `processStereoInterleavedInPlace()`.

---

## 4. SPL Estimation, Output Ceilings & WHO-ITU H.870 Dose

Defined in `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/dsp/HorusSplAndExposureGuard.kt`:
- **Truthful SPL Model (`SplEstimate`):** `Calibrated` | `Estimated` | `Unknown`.
  - Wired/USB: `SPL = sensitivity_dB_per_mW + 10*log10(P_mW)` with `V_rms = V_max * 10^((volDb + effDspDb)/20)` (DSP gain counted once).
  - Bluetooth: `SPL = referenceMaxSplDb + volDb + effDspDb` (DSP gain counted once).
  - Missing sensitivity/voltage/impedance/reference → `SplEstimate.Unknown` (never fabricated).
- **Output Ceiling Modes (`OutputCeilingMode`):**
  - `PERSONAL` (earbuds/headphones/IEM): selectable `85 / 90 / 95 / 100 dB(A)`, hard-capped at `100.0 dB(A)`.
  - `EXTERNAL_SPEAKER_PA`: `85..120 dB SPL`; `> 100 dB` requires explicit confirmation + Extreme opt-in.
  - Route change to personal audio (or unknown route) automatically reverts to `PERSONAL` (`<= 100 dB(A)`).
- **Bilingual Exposure Warnings (EN + AR):**
  - `< 85.0 dB` → `NONE` (`84.9` = none)
  - `85.0..99.9 dB` → `CAUTION_85_DB`
  - `>= 100.0 dB` → `HIGH_EXPOSURE_100_DB`
  - `SplEstimate.Unknown` with `boostIndex > 500 || mediaVolumeFraction >= 0.80f` → `UNKNOWN_SPL_HIGH_GAIN_HEURISTIC` (never claims `SPL safe`).
- **WHO-ITU H.870 Weekly Exposure Dose (`WhoItuH870DoseTracker`):**
  - `allowedHours(L) = 40.0 * 2^((80.0 - L) / 3.0)` (`80 dB(A)` × `40 h` = `100%`; `+3 dB` halves allowed time).
  - `shouldAttenuatePersonalOutput` triggers at `>= 100%` weekly dose.
