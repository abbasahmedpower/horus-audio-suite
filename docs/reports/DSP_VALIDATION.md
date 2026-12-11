# DSP & Host-Processed Virtual ANC Validation Report (`M1` / `M5`)

**Date:** `2026-12-10`

## 1. Shared Rust Core (`desktop/horus-desktop/crates/horus-dsp` & `horus-core`)
- **Formatting Gate:** `cargo fmt --check` — **PASS (`FMT_EXIT=0`)**
- **Test Gate:** `cargo test --workspace --offline` — **PASS (`32/32`, `0` failures)**
  - `horus-dsp` (`18/18`):
    - `test_nan_and_inf_rejected_and_sanitized`
    - `test_monotonic_gain_mapping_and_millibels`
    - `test_sine_sweep_through_eq_and_limiter`
    - `test_impulse_response_stability_and_tail_decay`
    - `test_white_noise_sustained_processing`
    - `test_peak_ceiling_enforced_at_minus_0_3_dbfs`
    - `test_channel_mismatch_rejected_cleanly`
    - `test_sample_rate_change_recomputes_filters_cleanly`
    - `test_lock_free_atomic_bridge_concurrent_updates`
    - `iptv` M3U/XMLTV/Arabic search/C-ABI tests (`6`)
    - **`anc::tests::fxlms_cancels_correlated_noise_in_causal_synthetic_path`** — **PASS (`> 15 dB` cancellation in causal plant `P(z)`, `S(z)`)**
    - **`anc::tests::fxlms_automatically_bypasses_on_classic_bluetooth_latency`** — **PASS (`145 ms` BT Classic triggers `LatencyExceedsCausalBudget` bypass)**
    - **`anc::tests::fxlms_automatically_bypasses_on_non_finite_input_and_single_mic`** — **PASS**
  - `horus-core` (`14/14`): FE2C decoder, HFP hijack detection, noise gate, APO text export, GT911 touch safety gate, lock-free DSP bridge.

## 2. Android Software PCM 4x True-Peak Limiter (`SoftwarePcmProcessor`)
- **Upgrade Implemented:** 4x oversampled Catmull-Rom cubic-Hermite true-peak detector + 2-sample (`41 µs`) lookahead + 4-sample peak-hold + instantaneous-attack / 120 ms smooth-release envelope (zero heap allocations in audio loop).
- **Verified Catch & Fix:** Worst-case `fs/4 @ 45°` (`+3.01 dB` inter-sample peak) test caught `+0.42 dBTP` overshoot on the pre-lookahead version; after adding 2-sample lookahead + 4-sample peak-hold, test passed cleanly (`truePeakDbfs <= -0.90 dBTP`, `clippingDetected = false`, active gain reduction `> 0.5 dB`).
- **Real-Time Guarantees:** Zero allocations, zero locks, zero network/LLM calls on the PCM processing callback.
