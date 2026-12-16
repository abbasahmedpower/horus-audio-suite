# HORUS Audio Suite — Phase 4 / 4.1 Offline DSP Mathematical & Data-Path Verification

- **Worktree:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`)
- **Base Commit:** `fbc589d` (Phase 3 / 3.1 locked: `375ac00`, `65455f2`, `2f8d8c7`, `fbc589d`)
- **Phase 4 Commits:**
  1. `81271de` — `fix(dsp): correct and verify FxNLMS math and sample-based divergence guard (A2)`
  2. `edb006f` — `fix(dsp): improve NCO f64 phase precision and continuity` (`A4`)
  3. `93b5a48` — `perf(dsp): optimize per-sample DSP buffer path with verified equivalence (R3)`
  4. `b860354` — `docs(evidence): add Phase 4 offline DSP mathematical and benchmark verification`
- **Phase 4.1 Closure Commits (`P3`, `P4`, `P2`, `P1`):**
  5. `9c8f78b` — `fix(dsp): invalidate secondary-path calibration on frequency/harmonic change (P3)`
  6. `8869441` — `test(dsp): verify IEEE-754 subnormal and small-normal flush boundaries (P4)`
  7. `7b7139f` — `perf(dsp): validate active-path non-bypassed FxLMS release benchmark (P2)`
  8. *(this commit)* — `docs(evidence): finalize Phase 4.1 metrics, units, and deferred P5 backlog (P1)`
- **Scope:** Strictly offline Rust DSP (`crates/horus-dsp/src/anc.rs`, `crates/horus-dsp/src/acoustic_intelligence.rs`) + read-only Python verification. **ZERO** Android, Gradle, ADB, JNI, `libhorus_dsp.so`, Phase 1B, Phase 2, Phase 3, `D1`, or `S3` FFI boundary changes.

---

## 1. Canonical Workstream ID Reconciliation

| ID | Canonical Scope in HORUS OMEGA | Files Touched |
|---|---|---|
| **`A2`** | Leaky FxNLMS mathematical correctness, pre-denormal near-zero flush, reset hygiene, & sample-based divergence guard with transient-impulse hysteresis | `anc.rs`, `acoustic_intelligence.rs` |
| **`A4`** | Offline NCO `f64` phase accumulation (`rem_euclid(TAU)`), smooth frequency update with calibration invalidation (`P3`), freeze/resume continuity, & Nyquist/NaN validation | `anc.rs`, `acoustic_intelligence.rs` |
| **`R3`** | Per-sample history state-update $O(N) \to O(1)$ circular buffers (FIR/NLMS remain $O(W)$/$O(S)$), closed-loop `0%`-bypass `--release` benchmarks (`P2`), & bit-exact equivalence | `anc.rs` |

---

## 2. Workstream 1 (`A2`) — Leaky FxNLMS Math & Sample-Based Divergence Guard

### 2.1 Algorithm Variant & Exact Equations
`FxLmsAncController` implements **Leaky Filtered-x Normalized LMS (Leaky FxNLMS)** with a 1-pole DC blocker and a **sample-peak `-1.0 dBFS` clamp** (`0.89125094` linear):
- Error plant convention: $e[n] = d[n] + (s * y)[n]$
- Filtered reference: $x_f[n] = \sum_{m=0}^{M-1} \hat{s}[m]\,x[n-m]$
- Anti-noise output: $y[n] = -\sum_{k=0}^{L-1} w_k[n]\,x[n-k]$, followed by $y_{\text{hp}}[n] = y[n] - y[n-1] + 0.995\,y_{\text{hp}}[n-1]$
- Gradient descent on $J[n] = \frac{1}{2}e^2[n]$ ($\partial e/\partial w_k = -x_f[n-k]$):
  $$w_k[n+1] = \gamma\,w_k[n] + \frac{\mu}{\varepsilon + \sum_{j=0}^{L-1} x_f^2[n-j]}\,e[n]\,x_f[n-k], \quad \gamma = 0.99999,\ \varepsilon = 10^{-4}$$

### 2.2 Output Ceiling Honesty Note (`sample-peak -1.0 dBFS`, NOT True-Peak)
- **Important Correction (`P1`):** All limiters/clamps currently in `horus-dsp` (`ANC_OUTPUT_LIMIT_LINEAR = 0.89125094`, `anc.rs`, `acoustic_intelligence.rs`, `rust_dsp_bridge.rs`, `policy_truth_catalog.rs`) enforce a **sample-peak `-1.0 dBFS` ceiling**. There is **no ITU-R BS.1770 oversampled true-peak detector** in the crate today; inter-sample peaks can exceed `-1.0 dBFS` (e.g., `+3.01 dB` worst case for a `Fs/4` sine at `45°` phase). Implementing a `4×` oversampled true-peak limiter is tracked in **P5 (DEFERRED)**.

### 2.3 Pre-Denormal Guard Margin (`1e-30`) vs IEEE-754 `f32` Subnormals (`P4`)
- IEEE-754 `f32` smallest normal positive value is `f32::MIN_POSITIVE ≈ 1.1755e-38`; true subnormals span `[1.4e-45, 1.1755e-38)`.
- `flush_subnormal(v)` uses a **pre-denormal guard threshold of `1e-30`** (`-600 dBFS`), which intentionally zeroes both true subnormals (`< 1.1755e-38`) and very small normal values in `[1.1755e-38, 1e-30)`. Because `1e-30` is `-600 dBFS`, discarding coefficients below `1e-30` has zero audible effect while giving ~38 s of geometric leaky-decay margin before subnormals could occur. Note that this flushes stored state only (intermediates and raw `ref_sample` inputs are not flushed; no CPU FTZ/DAZ flags are toggled).
- Verified by `p4_flush_subnormal_and_small_normal_boundary_and_leaky_decay` (`8869441`): tests true IEEE-754 subnormal `1e-40_f32`, `f32::MIN_POSITIVE`, small normal `1e-35_f32`, `0.99e-30_f32` vs `1.01e-30_f32`, actual repeated `0.99999` leaky-weight decay crossing `1e-30` to `0.0` without ever entering subnormal range, and deterministic `reset()` replay.

### 2.4 Sample-Based Divergence Guard Bounds (`2 × 96` Sub-Windows)
- `sub_limit = (div_window_limit / 2).max(8)` (`96` samples for default `div_window_limit = 192`).
- **Moderate sustained divergence (`res > 1.41 * base && res > 1e-4` across 2 consecutive sub-windows):**
  - Aligned onset @ `48 kHz`: **`192` samples = `4.00 ms`**.
  - Worst-case onset (immediately after a sub-window boundary) @ `48 kHz`: `95 + 192` = **`287` samples = `5.98 ms`**.
  - Because `FxLmsAncController` uses a fixed sample count (`192`), at `16 kHz` the same window spans **`12.0–17.9 ms`** (making the window `Fs`-dependent is tracked in **P5 (DEFERRED)**).
- **Catastrophic blow-up (`res > 16.0 * base && res > 1e-2` in 1 sub-window):** `96` samples aligned (`2.00 ms @ 48 kHz`), up to `191` samples worst case (`3.98 ms @ 48 kHz`).
- **Hysteresis:** A brief transient impulse contained inside a single sub-window resets cleanly on the next healthy sub-window (0 false trips).

### 2.5 Verification Results (`SYNTHETIC_OFFLINE_SIMULATION`)
- `fxlms_hand_calculated_step_and_sign_direction_match_exact_math`: **PASS**.
- `fxlms_synthetic_offline_simulation_converges_on_delayed_attenuated_plant`: **PASS** (`> 15 dB` error reduction on synthetic 3-sample primary + 1-sample secondary plant; explicitly `SYNTHETIC_OFFLINE_SIMULATION`, NOT real-world acoustic ANC).
- `fxlms_handles_zero_near_zero_denormals_nan_inf_and_weight_explosion`, `p4_flush_subnormal_and_small_normal_boundary_and_leaky_decay`, `fxlms_divergence_guard_resists_transient_impulse_and_trips_on_sustained_growth`, `fxlms_block_continuity_and_reset_reproducibility`: **ALL PASS**.

---

## 3. Workstream 2 (`A4` + `P3`) — NCO `f64` Precision & Calibration Invalidation

- **NCO `f64` Precision (`edb006f`):** Upgraded `NarrowbandAdaptiveNotchAnc` and `PredictiveTonalAncEngine` phase accumulators to `f64` with `.rem_euclid(TAU_F64)`. Independently verified against an exact-rational (`fractions.Fraction`) oracle:
  - `20 Hz @ 44.1 kHz` (`50,000` samples): `2.42e-12 rad` wrapped error
  - `50 Hz @ 48 kHz` (`50,000` / `10,000,000` samples): `1.66e-12 rad` / `3.33e-10 rad` (vs legacy `f32` `5.1e-2 rad` at `10^6` samples)
  - `120 Hz @ 96 kHz` (`50,000` samples): `5.99e-12 rad`
  - Near-Nyquist (`0.45 * Fs` at `44.1 / 48 / 96 kHz`, `50,000` samples): `0` / `8.88e-12 rad` / `8.88e-12 rad`
  - Smooth phase-continuous frequency switch (`50 -> 120 Hz`): `0` phase jump (`6e-15 rad` step error).
- **Calibration Invalidation on Frequency / Harmonic Change (`P3`, `9c8f78b`):**
  - `NarrowbandAdaptiveNotchAnc::set_frequency_hz()` and `PredictiveTonalAncEngine::set_harmonics()` now deterministically invalidate stale $S(e^{j\omega_0})$ (`sec_re`/`sec_im` reset + `trigger_bypass(SecondaryPathUncalibrated)`) whenever active frequencies/harmonics actually change, requiring valid recalibration before adaptive processing resumes.
  - Invalid/empty updates (`NaN`, `Inf`, `<= 0`, `>= 0.49 * Fs`, empty slice) and no-op identical updates are rejected/ignored cleanly without corrupting existing valid calibration or state.
  - Verified by `p3_notch_frequency_change_invalidates_stale_calibration_and_invalid_input_preserves_state` and `p3_predictive_tonal_harmonic_change_invalidates_calibration_and_invalid_input_preserves_state` (**PASS**).

---

## 4. Workstream 3 (`R3` + `P2`) — Data-Path Complexity & Valid `0%`-Bypass `--release` Benchmarks

### 4.1 Complexity Clarification (`P1`)
- **ONLY the per-sample history state update** (`ref_history`, `filtered_ref_history`, `music_history`, `exc_history`) changed from **$O(W+S)$ / $O(S)$ array shifts to $O(1)$ bitmask circular-buffer head updates**.
- FIR convolution (`x_f`: $O(S)$, `y`: $O(W)$, music subtraction: $O(S)$), NLMS energy norm ($O(W)$), and coefficient updates ($O(W)$ / $O(S)$) retain their linear algorithmic complexity.

### 4.2 Invalidated Prior `b860354` Rows (Audit Record)
- The earlier `b860354` FxLMS benchmark rows (`29.91 -> 18.00`, `86.22 -> 47.41`, `152.35 -> 90.34 ns/sample`, previously misprinted as `ns/s`) are marked **`INVALID_BYPASS_DOMINATED`** because the open-loop stimulus triggered `OutputClipped` after ~320–572 samples (~`98.8%–99.3%` bypass fast path) and must NOT be cited.

### 4.3 Validated Closed-Loop `0.00%`-Bypass `--release` Benchmark (`P2`, `7b7139f`)
Command: `cargo test --release -p horus-dsp bench_r3_fxlms_and_secondary_path_release -- --ignored --nocapture`
Setup: Windows x86_64, stable closed-loop synthetic plant (`primary = 0.45*x[n-2] - 0.15*x[n-3]`, `S = [0.8, 0.2, 0...]`, `mu = 0.05`, music subtraction active), `48,000` samples × `15` measured runs after 2 warmup runs, asserting **`bypassed_count == 0` (`0.00%` bypass)** and **`max_abs_err == 0.0` (`0 ULP` bit-exact equivalence)** between pre-R3 `O(N)` shift and post-R3 `O(1)` circular buffer in the same `--release` binary:

| Workload | Bypass % | Output Equivalence | BEFORE `O(N)` Shift Median (`IQR`) | AFTER `O(1)` Ring Median (`IQR`) | Throughput (`MSamples/s`) | Speedup |
|---|---|---|---|---|---|---|
| `FxLms(W=16, S=8)` + Music Sub | **`0.00%`** | `0.0` (`0 ULP`) | `125.66 ns/sample` (`8.54`) | **`104.10 ns/sample`** (`6.67`) | `7.96 -> 9.61 MSamples/s` | **`1.21x`** (`-17.2%`) |
| `FxLms(W=64, S=32)` + Music Sub | **`0.00%`** | `0.0` (`0 ULP`) | `508.96 ns/sample` (`20.49`) | **`362.76 ns/sample`** (`25.51`) | `1.96 -> 2.76 MSamples/s` | **`1.40x`** (`-28.7%`) |
| `FxLms(W=128, S=64)` + Music Sub | **`0.00%`** | `0.0` (`0 ULP`) | `1124.57 ns/sample` (`167.49`) | **`731.99 ns/sample`** (`71.58`) | `0.89 -> 1.37 MSamples/s` | **`1.54x`** (`-34.9%`) |
| `SecondaryPathEstimator(S=64)` | **`0.00%`** | `0.0` (`0 ULP`) | `268.39 ns/sample` (`18.02`) | **`215.44 ns/sample`** (`13.26`) | `3.73 -> 4.64 MSamples/s` | **`1.25x`** (`-19.7%`) |

*(At `48 kHz`, a single sample period is `20,833 ns`; even the heaviest `W=128, S=64` active FxNLMS + music subtraction path takes `731.99 ns/sample` ≈ `3.5%` of one sample budget.)*

---

## 5. Python Test Coverage Honesty & Boundary Confirmations

- **Python Test Suite (`11/11 PASS` read-only):** `tests/test_dsp.py` (5 EQ/APO/loudness), `tests/test_virtual_anc_latency_lab.py` (3 Python-only `SecondaryPathEstimator`, `NarrowbandPeriodicNotchAnc` convergence, plain-NLMS `CircularBufferAdaptiveEncFilter`, acceptance report), `tests/test_cross_language_parity.py` (1 gain policy/intensity/ceiling/Fast Pair via `ctypes`), `tests/dsp/test_dsp_boundaries.py` (2 fixtures/biquad NaN).
  - **Honest Coverage Statement (`P1`):** None of the 11 Python tests independently cross-verifies Rust `A2` (FxNLMS + 2-sub-window guard), `A4` (long-horizon NCO / freq-change / freeze), or `R3` (bit-exact circular-buffer equivalence) vectors against Rust; those remain **Rust-verified only** until cross-language ANC vector parity is added in **P5**.
  - *Environment Note:* `C:\Python314\python.exe` does not have `rich` installed; no packages were installed.
- **Closed `S3` Rust FFI Boundary (`016d556`):** 100% untouched (0 diff lines in `extern "C"` functions, pointer guards, or `unsafe` blocks).
- **Out-of-Scope Boundaries:** 0 changes to Android, Gradle, ADB, Python, JNI, `jniLibs/*/libhorus_dsp.so`, Phase 1B, Phase 2, `D1`, Phase 3, original `buds-ble-lab` (`70` dirty), or backup `horus-main-dirty-70`.

---

## 6. Deferred Backlog — `P5` (`OPEN / DEFERRED` — Not Implemented in Phase 4.1)

1. **`P5-a` (In-Loop DC Blocker Modeling):** Account for the 1-pole DC blocker $H(z)=(1-z^{-1})/(1-0.995z^{-1})$ (`f_c ≈ 38 Hz @ 48 kHz`) inside the `x_f` path or move it outside the FxNLMS feedback loop.
2. **`P5-b` (`process_sample` 1-Sample Alignment):** Explicitly document or align the 1-sample `adapt_with_error` -> `predict_anti_noise` ordering with calibrated $\hat{S}(z)$.
3. **`P5-c` (`Fs`-Dependent FxLMS Divergence Window):** Derive `FxLmsAncController`'s divergence sub-window length from `sample_rate_hz` instead of fixed `192` samples.
4. **`P5-d` (True-Peak vs Sample-Peak Honesty):** Either rename `dBTP` references to `sample-peak dBFS` across comments/UI or implement an ITU-R BS.1770 `4×` oversampled true-peak detector.
5. **`P5-e` (Cross-Language ANC Vector Parity):** Add deterministic Rust ↔ Python independent oracle parity vectors for `A2`/`A4`/`R3`.
