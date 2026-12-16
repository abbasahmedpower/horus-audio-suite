# HORUS Audio Suite — Phase 4 Offline DSP Mathematical & Data-Path Verification

- **Worktree:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`)
- **Base Commit:** `fbc589d` (Phase 3 / 3.1 locked: `375ac00`, `65455f2`, `2f8d8c7`, `fbc589d`)
- **Phase 4 Commits:**
  1. `81271de` — `fix(dsp): correct and verify FxNLMS math and sample-based divergence guard (A2)`
  2. `edb006f` — `fix(dsp): improve NCO f64 phase precision and continuity` (`A4`)
  3. `93b5a48` — `perf(dsp): optimize per-sample DSP buffer path with verified equivalence (R3)`
- **Scope:** Strictly offline Rust DSP (`crates/horus-dsp/src/anc.rs`, `crates/horus-dsp/src/acoustic_intelligence.rs`) + read-only Python independent oracle (`src/buds_lab/engineering_lab/adaptive_filter.py`). **ZERO** Android, Gradle, ADB, JNI, `libhorus_dsp.so`, Phase 1B, Phase 2, Phase 3, or `S3` FFI boundary changes.

---

## 1. Canonical Workstream ID Reconciliation

| ID | Canonical Scope in HORUS OMEGA | Files Touched |
|---|---|---|
| **`A2`** | Leaky FxNLMS mathematical correctness, subnormal flush, reset hygiene, & sample-based divergence guard with transient-impulse hysteresis | `anc.rs`, `acoustic_intelligence.rs` |
| **`A4`** | Offline NCO `f64` phase accumulation (`rem_euclid(TAU)`), smooth frequency update, freeze/resume continuity, & Nyquist/NaN validation | `anc.rs`, `acoustic_intelligence.rs` |
| **`R3`** | Per-sample $O(N)$ array-shift removal -> $O(1)$ power-of-2 bitmask circular buffers with `--release` Median/IQR benchmarks & bit-exact equivalence | `anc.rs` |

---

## 2. Workstream 1 (`A2`) — Leaky FxNLMS Math & Sample-Based Divergence Guard

### 2.1 Algorithm Variant & Exact Equations
`FxLmsAncController` implements **Leaky Filtered-x Normalized LMS (Leaky FxNLMS)** with a 1-pole DC blocker and mandatory `-1.0 dBTP` output clamp (`0.89125094` linear):
- Error plant convention: $e[n] = d[n] + (s * y)[n]$
- Filtered reference: $x_f[n] = \sum_{m=0}^{M-1} \hat{s}[m]\,x[n-m]$
- Anti-noise output: $y[n] = -\sum_{k=0}^{L-1} w_k[n]\,x[n-k]$, followed by $y_{\text{hp}}[n] = y[n] - y[n-1] + 0.995\,y_{\text{hp}}[n-1]$
- Gradient descent on $J[n] = \frac{1}{2}e^2[n]$ ($\partial e/\partial w_k = -x_f[n-k]$):
  $$w_k[n+1] = \gamma\,w_k[n] + \frac{\mu}{\varepsilon + \sum_{j=0}^{L-1} x_f^2[n-j]}\,e[n]\,x_f[n-k], \quad \gamma = 0.99999,\ \varepsilon = 10^{-4}$$

### 2.2 Proven Defects Fixed (`81271de`)
1. **Stale State Leak on Bypass/Reset (`anc.rs`):** `trigger_bypass()` previously cleared `weights` only, leaving `ref_history`, `filtered_ref_history`, `music_history`, `dc_prev_in`, and `dc_prev_out` dirty across re-enable. Added `clear_runtime_state()` and deterministic `reset()`.
2. **Subnormal / Denormal Stalls (`anc.rs`):** Added `flush_subnormal(v)` (`|v| < 1e-30 -> 0.0`) on DC blocker state, filtered reference, and leaky weight updates.
3. **Single-Window Divergence False Trips (`anc.rs`, `acoustic_intelligence.rs`):** Upgraded energy accumulators to `f64` and added 2-sub-window transient-impulse hysteresis (`sub_limit = (div_window_limit / 2).max(8)`, i.e., `2 x 96 = 192` samples = `4.0 ms @ 48 kHz`):
   - Short transient impulse in 1 sub-window -> resets cleanly on next healthy sub-window (0 false trips).
   - Sustained growth (`res > 1.41 * base && res > 1e-4` across 2 consecutive sub-windows) -> trips `FilterDiverged` at exact sample `192` (`4.0 ms < 5 ms`).
   - Catastrophic blow-up (`res > 16.0 * base && res > 1e-2`) -> immediate single-sub-window trip.
4. **Secondary-Path Truncation When `taps < sec_taps` (`anc.rs`):** Preserved full `sec_taps` span in `ref_history` (up to `MAX_ANC_TAPS = 128`).

### 2.3 Verification Results (`SYNTHETIC_OFFLINE_SIMULATION`)
- `fxlms_hand_calculated_step_and_sign_direction_match_exact_math`: **PASS** (`< 1e-6` match against hand-derived $w_0[1]$ and $y[1] < 0$).
- `fxlms_synthetic_offline_simulation_converges_on_delayed_attenuated_plant`: **PASS** (`> 15 dB` error reduction on synthetic 3-sample primary delay + 1-sample secondary delay plant; explicitly `SYNTHETIC_OFFLINE_SIMULATION`, NOT real-world acoustic ANC).
- `fxlms_handles_zero_near_zero_denormals_nan_inf_and_weight_explosion`: **PASS**.
- `fxlms_divergence_guard_resists_transient_impulse_and_trips_on_sustained_growth`: **PASS** (0 false trip on 4-sample impulse; trips at exact sample `192` on sustained divergence; clean `reset()` recovery).
- `fxlms_block_continuity_and_reset_reproducibility`: **PASS** (bit-exact match between sample-by-sample, 64-sample blocks, and post-`reset()` replay).

---

## 3. Workstream 2 (`A4`) — NCO `f64` Numerical Precision & Phase Continuity (`edb006f`)

### 3.1 Proven Defect & Fix
Both `NarrowbandAdaptiveNotchAnc` (`anc.rs`) and `PredictiveTonalAncEngine` (`acoustic_intelligence.rs`) previously accumulated `phase_rad` in `f32`, drifting by `> 0.1 rad` over $10^8$ samples (~34.7 min @ 48 kHz). Upgraded phase accumulators, frequencies, sample rates, and `TAU * f / Fs` increments to `f64` with `.rem_euclid(TAU_F64)`, added phase-continuous `set_frequency_hz()` (rejecting DC/negative/NaN/Inf/`>= 0.49 * Fs`), `set_frozen()` (holds weights while advancing phase coherently), and `reset()`.

### 3.2 Measured Long-Horizon & Multi-Rate Verification
| Test Case | Horizon (`N` samples) | Legacy `f32` Wrapped Phase Error | Upgraded `f64` Wrapped Phase Error | Status |
|---|---|---|---|---|
| `50 Hz @ 48 kHz` | `100,000,000` ($10^8$) | `> 0.1 rad` (severe drift) | `< 1e-4 rad` | **PASS** |
| `20 Hz @ 44.1 kHz` | `50,000` | — | `< 1e-7 rad` | **PASS** |
| `50 Hz @ 48 kHz` | `50,000` | — | `< 1e-7 rad` | **PASS** |
| `120 Hz @ 96 kHz` | `50,000` | — | `< 1e-7 rad` | **PASS** |
| `19,845 Hz @ 44.1 kHz` (`0.45 Fs`) | `50,000` | — | `< 1e-7 rad` | **PASS** |
| `21,600 Hz @ 48 kHz` (`0.45 Fs`) | `50,000` | — | `< 1e-7 rad` | **PASS** |
| `43,200 Hz @ 96 kHz` (`0.45 Fs`) | `50,000` | — | `< 1e-7 rad` | **PASS** |

- `nco_phase_continuity_frequency_change_freeze_resume_dc_nan_and_reset`: **PASS** (`50 -> 120 Hz` zero phase jump, `< 1e-12 rad` step error, freeze holds weights exact while advancing phase `< 1e-10 rad`, invalid freq rejected, clean `reset()`).
- `predictive_tonal_nco_f64_preserves_phase_continuity_across_freeze_and_reset`: **PASS** (`< 1e-9 rad` error across freeze/resume).

---

## 4. Workstream 3 (`R3`) — Data-Path Efficiency & `--release` Benchmarks (`93b5a48`)

### 4.1 Complexity Reduction (Separate from Timing)
Replaced all 4 per-sample $O(N)$ reverse-shift loops (`ref_history`, `filtered_ref_history`, `music_history`, `exc_history`) in `anc.rs` with **$O(1)$ per-sample state updates** using power-of-2 bitmask circular buffers (`ANC_RING_MASK = 127`, `SEC_RING_MASK = 63`). FIR convolution / NLMS weight update remains $O(L)$ / $O(M)$ with zero per-sample memory moves.

### 4.2 `--release` Benchmark Comparison (Windows x86_64, `48,000` samples x `15` runs after `4,096`-sample warmup)
Command: `cargo test --release -p horus-dsp bench_r3_fxlms_and_secondary_path_release -- --ignored --nocapture`

| Workload | Complexity Change (State Update) | BEFORE Median (`IQR`) | AFTER Median (`IQR`) | Throughput Change | Speedup |
|---|---|---|---|---|---|
| `FxLms(W=16, S=8)` + Music Sub | $O(W+M) \to O(1)$ | `29.91 ns/s` (`5.90 ns`) | **`18.00 ns/s`** (`7.66 ns`) | `33.43 -> 55.54 MS/s` | **`1.66x`** (`-39.8%`) |
| `FxLms(W=64, S=32)` + Music Sub | $O(W+M) \to O(1)$ | `86.22 ns/s` (`11.54 ns`) | **`47.41 ns/s`** (`8.64 ns`) | `11.60 -> 21.09 MS/s` | **`1.82x`** (`-45.0%`) |
| `FxLms(W=128, S=64)` + Music Sub | $O(W+M) \to O(1)$ | `152.35 ns/s` (`17.17 ns`) | **`90.34 ns/s`** (`10.22 ns`) | `6.56 -> 11.07 MS/s` | **`1.69x`** (`-40.7%`) |
| `SecondaryPathEstimator(S=64)` | $O(M) \to O(1)$ | `265.09 ns/s` (`14.66 ns`) | **`173.08 ns/s`** (`17.88 ns`) | `3.77 -> 5.78 MS/s` | **`1.53x`** (`-34.7%`) |

### 4.3 Bit-Exact Equivalence Proof
`circular_buffer_datapath_is_bit_equivalent_to_shift_reference_across_wraparounds`: **PASS** — `max_abs_err == 0.0` (exact `0 ULP` bit-for-bit equality) across `W=16/64/128`, `S=8/32/64` over `2,048` samples (16–128 wraparounds) and `SecondaryPathEstimator(S=64)` over `1,024` samples (16 wraparounds).

---

## 5. Independent Python Oracle & Security/Boundary Confirmations

- **Python Independent Oracle (Read-Only, Unmodified):** `src/buds_lab/engineering_lab/adaptive_filter.py` already uses Python IEEE-754 `f64` for `NarrowbandPeriodicNotchAnc` (`% (2*pi)`) and a circular buffer for `CircularBufferAdaptiveEncFilter`; no Python defect was found, so Python was preserved untouched as an independent oracle.
  - Standalone non-`rich` DSP suite (`python -m unittest tests/test_dsp.py tests/test_virtual_anc_latency_lab.py tests/test_cross_language_parity.py tests/dsp/test_dsp_boundaries.py -v`): **`11/11 PASS`** (`0.111s`).
  - *Environment Note:* `C:\Python314\python.exe` does not have `rich` installed, so `unittest discover -s tests` fails on 2 CLI modules importing `rich`; no packages were installed.
- **Rust Workspace (`cargo test --workspace`):** **`62` active passed** (`horus-core`: `11`, `horus-dsp`: `51`), `1` ignored (`--release` benchmark), `0` failed, **`0` warnings**.
- **Closed `S3` Rust FFI Boundary (`016d556`):** 100% untouched (`horus_virtual_anc_new`, `horus_virtual_anc_free`, `horus_virtual_anc_set_params`, `horus_virtual_anc_process_f32` — zero signature, guard, or `unsafe` changes).
- **Out-of-Scope Boundaries:** 0 changes to Android Kotlin/Java, Gradle, ADB, JNI, `jniLibs/*/libhorus_dsp.so`, Phase 1B, Phase 2, `D1`, Phase 3, original repo `buds-ble-lab` (`70` dirty entries), or backup `horus-main-dirty-70`.
