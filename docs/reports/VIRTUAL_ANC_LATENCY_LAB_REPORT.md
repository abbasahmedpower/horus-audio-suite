# HORUS Virtual ANC & Latency Lab — Engineering Evidence & Acceptance Report

**Date:** `2026-12-10`  
**Branch:** `main`  
**Rule:** Zero fabricated latencies. Zero uncalibrated acoustic ANC claims. Negative physical results are reported honestly.

---

## 1. Hard-Coded Latency Removal Audit

Previously, `DualMicrophoneAcquisitionEvaluator` in `HorusVirtualAncEngine.kt` substituted hard-coded numbers (`measuredBufferMs=21.3`, `bluetooth=140`, `builtInMic=10/4`, `headsetMic=30/4`, `dsp=0.25`).

**Fix Verified:**
- All latency fields in `AudioRouteLatencyBreakdown` now default to `null` (`UNMEASURED`).
- `DualMicrophoneAcquisitionEvaluator.evaluate()` returns `DualMicAcquisitionStatus.UNMEASURED` and `antiNoiseGenerationAllowed = false` whenever no loopback impulse measurement exists.
- `FxLmsAncController` (`horus-dsp/src/anc.rs`) starts bypassed with `AncBypassReason::LatencyUnmeasured` until `Some(measured_loop_latency_ms)` AND calibrated secondary path `S_hat(z)` AND verified dual independent microphones are supplied.

---

## 2. Physics Budget & Per-Route Feasibility Matrix

| Device / Route | Measured Loop Latency | Dual-Mic Acquisition | HFP Drops A2DP? | Physics Feasibility Verdict | Acoustic Measurement Classification |
|---|---|---|---|---|---|
| **Xiaomi Redmi Note 13 Pro (`23117RA68G`) — Redmi Buds 4 Lite (Bluetooth Classic A2DP)** | HAL buffer `21.3 ms` observed (`dumpsys media.audio_flinger`, `1024` frames @ 48 kHz, `A2dpOffloadEnabled=false`); full acoustic loopback **`UNMEASURED` (`NEEDS_DEVICE` — phone currently disconnected)**; A2DP SBC transport ~100–300 ms | `ROUTE_CONFLICT_HFP_DROPS_A2DP` (selecting `bt_sco_hs` drops stereo A2DP) | **YES** (verified in `docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md`) | **`INFEASIBLE_HFP_DROPS_A2DP`** / **`INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY`** (`>> 1.5 ms` broadband budget) | `digital-only, acoustic NOT measured` (anti-noise **DISABLED**) |
| **Built-in Speaker (Any Android Device)** | **`UNMEASURED`** (`NEEDS_DEVICE` loopback run via Lab tab) | `DEGRADED_SINGLE_MIC_ONLY` | N/A | **`UNMEASURED`** (anti-noise **DISABLED**) | `digital-only, acoustic NOT measured` |
| **Wired 3.5 mm / USB-C Headset** | **`UNMEASURED`** until user runs Latency Lab loopback (`HorusLatencyLabMeasurer`) | `DualMicrophoneAcquisition` probes simultaneous capture (`DEGRADED_SINGLE_MIC_ONLY` if OS allows only 1 real stream; duplicate streams rejected) | No | **`UNMEASURED`** -> **`CAUSAL_BROADBAND_CANDIDATE`** only if measured `<= 1.5 ms`; **`NARROWBAND_PERIODIC_ONLY_CANDIDATE`** if measured `1.5–25 ms` | `digital-only, acoustic NOT measured` until calibrated in-ear/coupler mic attached |
| **Bluetooth LE Audio (`TYPE_BLE_HEADSET`)** | **`UNMEASURED`** (`NEEDS_DEVICE`) | `UNMEASURED` | Unverified per headset | **`UNMEASURED`** | `digital-only, acoustic NOT measured` |
| **Synthetic Unit-Test Causal Path (Rust `horus-dsp` & Kotlin `HorusNarrowbandAncController`)** | Synthetic `0.6 ms` broadband / `8.0 ms` narrowband `120 Hz` periodic hum | Synthetic 2-channel reference + error with estimated secondary path `S_hat(z)` | No | Synthetic digital convergence **`> 15 dB`** | **`digital-only, acoustic NOT measured`** (explicitly NOT an acoustic ANC claim) |

---

## 3. Strict 4-Engine Separation (Deliverable 4)

| Engine | UI Label | Claims In-Ear ANC? |
|---|---|---|
| **Experimental Virtual ANC** | `Experimental Virtual ANC (Lab — Disabled Until Measured)` | Experimental lab only (requires measured `<= 1.5 ms` + calibrated coupler for acoustic claim) |
| **Adaptive Noise Reduction** | `Adaptive Noise Reduction (Host DSP — NOT ANC)` | **NO** |
| **Call Noise Suppression** | `Call Noise Suppression (Voice ENC — NOT In-Ear ANC)` | **NO** |
| **Ambient Passthrough** | `Ambient Passthrough (Transparency Monitor — NOT ANC)` | **NO** |

---

## 4. Safety Invariants Verified (Deliverable 6)

- Mandatory `-1.0 dBTP` (`0.89125` linear) output ceiling limiter on anti-noise and ENC paths.
- Instant bypass (`anti_noise = 0.0`) on: `LATENCY_UNMEASURED`, `CAUSALITY_EXCEEDED`, `SINGLE_MIC_DEGRADED`, `MIC_LOST`, `ROUTE_CHANGED`, `DEADLINE_MISSED`, `OUTPUT_CLIPPED`, `FILTER_DIVERGED`, `NON_FINITE_SIGNAL`, and `SECONDARY_PATH_UNCALIBRATED`.
- Volume compensation boost invariant: `volumeCompensationBoostDb == 0.0f` (**HORUS never raises playback volume to compensate for noise or ANC bypass**).
