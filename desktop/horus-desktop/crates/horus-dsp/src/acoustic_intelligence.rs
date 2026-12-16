//! HORUS Acoustic Intelligence Engine (Nano & Micro Level, P1 -> P3)
//!
//! Strictly obeys physical causality and real-time audio callback discipline:
//! - Zero heap allocations in all per-frame/per-sample analysis and processing methods.
//! - Never claims broadband phase-inversion ANC over high-latency Bluetooth A2DP.
//! - P1: `AcousticIntelligenceAnalyzer` (1024-pt zero-alloc FFT, autocorrelation, spectral flatness,
//!   sub-0.05 Hz harmonic tracker, wind/transient coherence detector, 6-class environment classifier,
//!   honest `Illustrative dB / Not calibrated SPL` telemetry).
//! - P2: `PredictiveTonalAncEngine` (40–400 Hz multi-harmonic PLL + phase-predictive adaptive notch
//!   at `t + tau_total`, immediate freeze on Speech/Wind/Transient, hard `|phi| < 25 deg` safety gate).
//! - P3: `AcousticSafetyController` (`-1.0 dBTP` hard limiter, `< 5 ms` residual-energy divergence
//!   guard, instant safe bypass on route change / headset disconnect / XRun burst / clock drift).

use core::f32::consts::TAU;
use core::f64::consts::TAU as TAU_F64;

use crate::anc::{
    AncBypassReason, ANC_OUTPUT_LIMIT_LINEAR, MAX_CALIBRATION_PHASE_ERROR_DEG,
};

pub const ANALYZER_FFT_SIZE: usize = 1024;
pub const ANALYZER_BINS: usize = ANALYZER_FFT_SIZE / 2 + 1;
/// 4096-sample (~85.3 ms @ 48 kHz) zero-alloc ring buffer resolves 50/100/150 Hz harmonics cleanly (< 0.05 Hz).
pub const TONAL_RING_SIZE: usize = 4096;
pub const MAX_TRACKED_HARMONICS: usize = 3;
pub const TONAL_MIN_HZ: f32 = 40.0;
pub const TONAL_MAX_HZ: f32 = 400.0;

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AcousticEnvironment {
    PeriodicTonal = 0,
    VehicleColored = 1,
    Speech = 2,
    WindNonstationary = 3,
    Transient = 4,
    BroadbandRandom = 5,
}

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AcousticAnalysisSnapshot {
    pub environment: AcousticEnvironment,
    /// Honest digital RMS level in dBFS — NEVER calibrated acoustic dB SPL!
    pub illustrative_dbfs: f32,
    pub calibrated_spl: bool,
    pub spectral_flatness: f32,
    pub autocorrelation_peak: f32,
    pub low_band_wind_ratio: f32,
    pub transient_crest_ratio: f32,
    pub harmonic_count: u8,
    pub dominant_harmonics_hz: [f32; MAX_TRACKED_HARMONICS],
    pub should_freeze_adaptation: bool,
}

impl Default for AcousticAnalysisSnapshot {
    fn default() -> Self {
        Self {
            environment: AcousticEnvironment::BroadbandRandom,
            illustrative_dbfs: -120.0,
            calibrated_spl: false,
            spectral_flatness: 1.0,
            autocorrelation_peak: 0.0,
            low_band_wind_ratio: 0.0,
            transient_crest_ratio: 1.0,
            harmonic_count: 0,
            dominant_harmonics_hz: [0.0; MAX_TRACKED_HARMONICS],
            should_freeze_adaptation: false,
        }
    }
}

/// P1: Zero-allocation real-time acoustic feature extractor & environment classifier.
pub struct AcousticIntelligenceAnalyzer {
    sample_rate_hz: f32,
    window: [f32; ANALYZER_FFT_SIZE],
    tonal_window: [f32; TONAL_RING_SIZE],
    re: [f32; ANALYZER_FFT_SIZE],
    im: [f32; ANALYZER_FFT_SIZE],
    mag_sq: [f32; ANALYZER_BINS],
    ring: [f32; TONAL_RING_SIZE],
    ring_pos: usize,
    samples_seen: usize,
    prev_rms: f32,
    last_snapshot: AcousticAnalysisSnapshot,
}

impl AcousticIntelligenceAnalyzer {
    pub fn new(sample_rate_hz: u32) -> Self {
        let sr = sample_rate_hz.clamp(8_000, 192_000) as f32;
        let mut window = [0.0_f32; ANALYZER_FFT_SIZE];
        let denom = (ANALYZER_FFT_SIZE - 1) as f32;
        for (i, w) in window.iter_mut().enumerate() {
            *w = 0.5 * (1.0 - (TAU * (i as f32) / denom).cos());
        }
        let mut tonal_window = [0.0_f32; TONAL_RING_SIZE];
        let t_denom = (TONAL_RING_SIZE - 1) as f32;
        for (i, w) in tonal_window.iter_mut().enumerate() {
            *w = 0.5 * (1.0 - (TAU * (i as f32) / t_denom).cos());
        }
        Self {
            sample_rate_hz: sr,
            window,
            tonal_window,
            re: [0.0; ANALYZER_FFT_SIZE],
            im: [0.0; ANALYZER_FFT_SIZE],
            mag_sq: [0.0; ANALYZER_BINS],
            ring: [0.0; TONAL_RING_SIZE],
            ring_pos: 0,
            samples_seen: 0,
            prev_rms: 1e-4,
            last_snapshot: AcousticAnalysisSnapshot::default(),
        }
    }

    pub fn last_snapshot(&self) -> AcousticAnalysisSnapshot {
        self.last_snapshot
    }

    /// Zero-allocation in-place radix-2 Cooley-Tukey FFT.
    fn fft_in_place(&mut self) {
        let n = ANALYZER_FFT_SIZE;
        // Bit-reversal permutation
        let mut j = 0usize;
        for i in 1..n {
            let mut bit = n >> 1;
            while j & bit != 0 {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if i < j {
                self.re.swap(i, j);
                self.im.swap(i, j);
            }
        }
        let mut len = 2usize;
        while len <= n {
            let half = len >> 1;
            let ang = -TAU / (len as f32);
            let wlen_re = ang.cos();
            let wlen_im = ang.sin();
            let mut i = 0usize;
            while i < n {
                let mut w_re = 1.0_f32;
                let mut w_im = 0.0_f32;
                for k in 0..half {
                    let u_re = self.re[i + k];
                    let u_im = self.im[i + k];
                    let v_re = self.re[i + k + half] * w_re - self.im[i + k + half] * w_im;
                    let v_im = self.re[i + k + half] * w_im + self.im[i + k + half] * w_re;
                    self.re[i + k] = u_re + v_re;
                    self.im[i + k] = u_im + v_im;
                    self.re[i + k + half] = u_re - v_re;
                    self.im[i + k + half] = u_im - v_im;
                    let next_re = w_re * wlen_re - w_im * wlen_im;
                    w_im = w_re * wlen_im + w_im * wlen_re;
                    w_re = next_re;
                }
                i += len;
            }
            len <<= 1;
        }
    }

    /// Evaluates single-frequency DFT power at arbitrary `freq_hz` over the 4096-sample tonal ring
    /// (zero allocs) so closely spaced harmonics (50/100/150 Hz) resolve to < 0.05 Hz cleanly.
    fn dft_power_at(&self, freq_hz: f32) -> f64 {
        let n = self.samples_seen.min(TONAL_RING_SIZE);
        if n < 64 {
            return 0.0;
        }
        let use_full = n == TONAL_RING_SIZE;
        let start = (self.ring_pos + TONAL_RING_SIZE - n) & (TONAL_RING_SIZE - 1);
        let w = (TAU as f64) * (freq_hz as f64) / (self.sample_rate_hz as f64);
        let cos_w = w.cos();
        let sin_w = w.sin();
        let mut c = 1.0_f64;
        let mut s = 0.0_f64;
        let mut acc_re = 0.0_f64;
        let mut acc_im = 0.0_f64;
        let denom = (n - 1).max(1) as f32;
        for i in 0..n {
            let win = if use_full {
                self.tonal_window[i]
            } else {
                0.5 * (1.0 - (TAU * (i as f32) / denom).cos())
            };
            let x = (self.ring[(start + i) & (TONAL_RING_SIZE - 1)] * win) as f64;
            acc_re += x * c;
            acc_im -= x * s;
            let nc = c * cos_w - s * sin_w;
            s = c * sin_w + s * cos_w;
            c = nc;
        }
        acc_re * acc_re + acc_im * acc_im
    }

    /// Refines a coarse bin frequency to < 0.05 Hz via coarse-to-fine parabolic DFT search (zero allocs).
    fn refine_frequency_sub_005hz(&self, coarse_hz: f32, bin_hz: f32) -> f32 {
        let mut best_f = coarse_hz.clamp(TONAL_MIN_HZ, TONAL_MAX_HZ);
        let mut step = (bin_hz * 0.25).min(8.0).max(0.5);
        for _ in 0..9 {
            let f_minus = (best_f - step).max(TONAL_MIN_HZ);
            let f_plus = (best_f + step).min(TONAL_MAX_HZ);
            let p_m = self.dft_power_at(f_minus);
            let p_0 = self.dft_power_at(best_f);
            let p_p = self.dft_power_at(f_plus);
            if p_m > p_0 && p_m >= p_p {
                best_f = f_minus;
            } else if p_p > p_0 && p_p > p_m {
                best_f = f_plus;
            } else {
                let denom = p_m - 2.0 * p_0 + p_p;
                if denom < -1e-12 {
                    let delta = (0.5 * (p_m - p_p) / denom).clamp(-0.5, 0.5) as f32;
                    best_f = (best_f + delta * step).clamp(TONAL_MIN_HZ, TONAL_MAX_HZ);
                }
            }
            step *= 0.45;
            if step < 0.005 {
                break;
            }
        }
        best_f
    }

    /// Feeds a block of samples (any length) and computes zero-allocation acoustic intelligence telemetry.
    pub fn analyze_block(&mut self, samples: &[f32]) -> AcousticAnalysisSnapshot {
        if samples.is_empty() {
            return self.last_snapshot;
        }
        let mut block_sum_sq = 0.0_f64;
        let mut block_peak = 0.0_f32;
        for &raw in samples {
            let s = if raw.is_finite() { raw } else { 0.0 };
            self.ring[self.ring_pos] = s;
            self.ring_pos = (self.ring_pos + 1) & (TONAL_RING_SIZE - 1);
            if self.samples_seen < TONAL_RING_SIZE {
                self.samples_seen += 1;
            }
            block_sum_sq += (s as f64) * (s as f64);
            let a = s.abs();
            if a > block_peak {
                block_peak = a;
            }
        }
        let block_rms = (block_sum_sq / (samples.len() as f64)).sqrt() as f32;
        let crest_ratio = if block_rms > 1e-6 {
            block_peak / block_rms
        } else {
            1.0
        };
        let energy_jump = block_rms / self.prev_rms.max(1e-5);
        self.prev_rms = 0.85 * self.prev_rms + 0.15 * block_rms;

        // Build contiguous latest 1024-sample windowed frame + DC removal for FFT and autocorrelation
        let fft_start = (self.ring_pos + TONAL_RING_SIZE - ANALYZER_FFT_SIZE) & (TONAL_RING_SIZE - 1);
        let mut mean = 0.0_f64;
        for i in 0..ANALYZER_FFT_SIZE {
            mean += self.ring[(fft_start + i) & (TONAL_RING_SIZE - 1)] as f64;
        }
        mean /= ANALYZER_FFT_SIZE as f64;

        let mut frame_energy = 0.0_f64;
        for i in 0..ANALYZER_FFT_SIZE {
            let centered =
                (self.ring[(fft_start + i) & (TONAL_RING_SIZE - 1)] as f64 - mean) as f32;
            frame_energy += (centered as f64) * (centered as f64);
            self.re[i] = centered * self.window[i];
            self.im[i] = 0.0;
        }
        let frame_rms = (frame_energy / (ANALYZER_FFT_SIZE as f64)).sqrt() as f32;
        let dbfs = if frame_rms > 1e-6 {
            20.0 * frame_rms.log10()
        } else {
            -120.0
        };

        self.fft_in_place();

        let bin_hz = self.sample_rate_hz / (ANALYZER_FFT_SIZE as f32);
        let mut total_power = 1e-12_f64;
        let mut low_wind_power = 0.0_f64;
        let mut vehicle_power = 0.0_f64;
        let mut speech_power = 0.0_f64;
        let mut sfm_power = 0.0_f64;
        let mut log_sum = 0.0_f64;
        let mut sfm_bins = 0usize;

        for k in 1..ANALYZER_BINS {
            let p = self.re[k] * self.re[k] + self.im[k] * self.im[k];
            self.mag_sq[k] = p;
            let pd = (p as f64).max(1e-18);
            let f = (k as f32) * bin_hz;
            total_power += pd;
            if f <= 120.0 {
                low_wind_power += pd;
            }
            if (40.0..=350.0).contains(&f) {
                vehicle_power += pd;
            }
            if (300.0..=3400.0).contains(&f) {
                speech_power += pd;
            }
            if (40.0..=8000.0).contains(&f) {
                sfm_power += pd;
                log_sum += pd.ln();
                sfm_bins += 1;
            }
        }
        self.mag_sq[0] = 0.0;

        let arith_mean = (sfm_power / (sfm_bins.max(1) as f64)).max(1e-18);
        let geom_mean = (log_sum / (sfm_bins.max(1) as f64)).exp();
        let spectral_flatness = (geom_mean / arith_mean).clamp(0.0, 1.0) as f32;

        // Normalized autocorrelation peak over lag range corresponding to 40..400 Hz
        let min_lag = ((self.sample_rate_hz / TONAL_MAX_HZ) as usize).clamp(4, ANALYZER_FFT_SIZE / 2);
        let max_lag = ((self.sample_rate_hz / TONAL_MIN_HZ) as usize).clamp(min_lag + 1, ANALYZER_FFT_SIZE - 64);
        let mut best_autocorr = 0.0_f32;
        if frame_energy > 1e-9 {
            let mut best_lag = min_lag;
            let mut lag = min_lag;
            while lag <= max_lag {
                let mut dot = 0.0_f64;
                let mut e_a = 1e-12_f64;
                let mut e_b = 1e-12_f64;
                let count = ANALYZER_FFT_SIZE - lag;
                let mut i = 0usize;
                while i < count {
                    let a = self.ring[(fft_start + i) & (TONAL_RING_SIZE - 1)] as f64;
                    let b = self.ring[(fft_start + i + lag) & (TONAL_RING_SIZE - 1)] as f64;
                    dot += a * b;
                    e_a += a * a;
                    e_b += b * b;
                    i += 2;
                }
                let r = (dot / (e_a * e_b).sqrt()) as f32;
                if r > best_autocorr {
                    best_autocorr = r;
                    best_lag = lag;
                }
                lag += 2;
            }
            let r_start = best_lag.saturating_sub(2).max(min_lag);
            let r_end = (best_lag + 2).min(max_lag);
            for l in r_start..=r_end {
                let mut dot = 0.0_f64;
                let mut e_a = 1e-12_f64;
                let mut e_b = 1e-12_f64;
                let count = ANALYZER_FFT_SIZE - l;
                for i in 0..count {
                    let a = self.ring[(fft_start + i) & (TONAL_RING_SIZE - 1)] as f64;
                    let b = self.ring[(fft_start + i + l) & (TONAL_RING_SIZE - 1)] as f64;
                    dot += a * b;
                    e_a += a * a;
                    e_b += b * b;
                }
                let r = (dot / (e_a * e_b).sqrt()) as f32;
                if r > best_autocorr {
                    best_autocorr = r;
                }
            }
        }
        best_autocorr = best_autocorr.clamp(0.0, 1.0);

        // Find up to 3 dominant tonal harmonics in 40..400 Hz with sub-0.05 Hz refinement
        let mut harmonics = [0.0_f32; MAX_TRACKED_HARMONICS];
        let mut harmonic_count = 0u8;
        let tonal_start_bin = ((TONAL_MIN_HZ / bin_hz).floor() as usize).max(1);
        let tonal_end_bin = ((TONAL_MAX_HZ / bin_hz).ceil() as usize).min(ANALYZER_BINS - 2);
        let mut used_bins = [false; 64];

        if best_autocorr > 0.45 && spectral_flatness < 0.35 && frame_rms > 1e-4 {
            for h_idx in 0..MAX_TRACKED_HARMONICS {
                let mut peak_bin = 0usize;
                let mut peak_val = 0.0_f32;
                for k in tonal_start_bin..=tonal_end_bin {
                    if k < used_bins.len() && used_bins[k] {
                        continue;
                    }
                    let v = self.mag_sq[k];
                    if v > peak_val && v >= self.mag_sq[k - 1] && v >= self.mag_sq[k + 1] {
                        peak_val = v;
                        peak_bin = k;
                    }
                }
                if peak_bin == 0 || (peak_val as f64) < total_power * 0.04 {
                    break;
                }
                if peak_bin < used_bins.len() {
                    used_bins[peak_bin] = true;
                    if peak_bin > 0 {
                        used_bins[peak_bin - 1] = true;
                    }
                    if peak_bin + 1 < used_bins.len() {
                        used_bins[peak_bin + 1] = true;
                    }
                }
                let coarse_hz = (peak_bin as f32) * bin_hz;
                harmonics[h_idx] = self.refine_frequency_sub_005hz(coarse_hz, bin_hz);
                harmonic_count += 1;
            }
        }

        let low_wind_ratio = (low_wind_power / total_power) as f32;
        let vehicle_ratio = (vehicle_power / total_power) as f32;
        let speech_ratio = (speech_power / total_power) as f32;

        // Classify environment cleanly into the 6 canonical classes
        let environment = if crest_ratio > 6.5 || (energy_jump > 3.5 && crest_ratio > 4.2) {
            AcousticEnvironment::Transient
        } else if low_wind_ratio > 0.65 && best_autocorr < 0.45 {
            AcousticEnvironment::WindNonstationary
        } else if best_autocorr >= 0.55 && spectral_flatness < 0.25 && harmonic_count > 0 {
            AcousticEnvironment::PeriodicTonal
        } else if speech_ratio > 0.60 && spectral_flatness < 0.40 && best_autocorr < 0.65 {
            AcousticEnvironment::Speech
        } else if vehicle_ratio > 0.50 && spectral_flatness < 0.55 {
            AcousticEnvironment::VehicleColored
        } else {
            AcousticEnvironment::BroadbandRandom
        };

        let should_freeze = matches!(
            environment,
            AcousticEnvironment::Speech
                | AcousticEnvironment::WindNonstationary
                | AcousticEnvironment::Transient
        );

        let snap = AcousticAnalysisSnapshot {
            environment,
            illustrative_dbfs: dbfs,
            calibrated_spl: false, // Always honest: no calibrated acoustic coupler!
            spectral_flatness,
            autocorrelation_peak: best_autocorr,
            low_band_wind_ratio: low_wind_ratio,
            transient_crest_ratio: crest_ratio,
            harmonic_count,
            dominant_harmonics_hz: harmonics,
            should_freeze_adaptation: should_freeze,
        };
        self.last_snapshot = snap;
        snap
    }
}

/// P2: Zero-allocation Predictive Tonal ANC Engine (40–400 Hz hum/fan/AC).
/// Uses a phase-locked oscillator per tracked harmonic predicting phase at `t + tau_total`
/// with 2-weight `cos/sin` NLMS adaptation, automatic freeze on Speech/Wind/Transient,
/// hard `|phi| < 25°` calibration safety gate, and `< 5 ms` residual-energy divergence guard.
#[derive(Debug, Clone)]
pub struct PredictiveTonalAncEngine {
    sample_rate_hz: f64,
    tau_total_sec: f64,
    mu: f32,
    leakage: f32,
    freqs_hz: [f64; MAX_TRACKED_HARMONICS],
    phase_inc_rad: [f64; MAX_TRACKED_HARMONICS],
    phases_rad: [f64; MAX_TRACKED_HARMONICS],
    w_cos: [f32; MAX_TRACKED_HARMONICS],
    w_sin: [f32; MAX_TRACKED_HARMONICS],
    sec_re: [f32; MAX_TRACKED_HARMONICS],
    sec_im: [f32; MAX_TRACKED_HARMONICS],
    active_harmonics: usize,
    calibration_passed: bool,
    phase_error_deg: f32,
    adaptation_frozen: bool,
    // Sample-based residual-energy divergence guard with 2-sub-window transient hysteresis
    base_energy: f64,
    res_energy: f64,
    div_count: u32,
    div_limit: u32,
    consecutive_div_windows: u8,
    bypassed: bool,
    bypass_reason: AncBypassReason,
}

impl PredictiveTonalAncEngine {
    pub fn new(sample_rate_hz: u32, mu: f32) -> Self {
        let sr = sample_rate_hz.clamp(8_000, 192_000) as f64;
        Self {
            sample_rate_hz: sr,
            tau_total_sec: 0.0,
            mu: if mu.is_finite() {
                mu.clamp(1e-4, 0.25)
            } else {
                0.05
            },
            leakage: 0.99999,
            freqs_hz: [0.0; MAX_TRACKED_HARMONICS],
            phase_inc_rad: [0.0; MAX_TRACKED_HARMONICS],
            phases_rad: [0.0; MAX_TRACKED_HARMONICS],
            w_cos: [0.0; MAX_TRACKED_HARMONICS],
            w_sin: [0.0; MAX_TRACKED_HARMONICS],
            sec_re: [1.0; MAX_TRACKED_HARMONICS],
            sec_im: [0.0; MAX_TRACKED_HARMONICS],
            active_harmonics: 0,
            calibration_passed: false,
            phase_error_deg: 180.0,
            adaptation_frozen: false,
            base_energy: 0.0,
            res_energy: 0.0,
            div_count: 0,
            div_limit: ((sr * 0.004) as u32).clamp(16, 240), // 2 x sub-window = 4.0 ms @ 48 kHz
            consecutive_div_windows: 0,
            bypassed: true,
            bypass_reason: AncBypassReason::SecondaryPathUncalibrated,
        }
    }

    /// Updates active harmonic frequencies (40..=400 Hz, < 0.49 * Fs).
    /// Rejects empty or all-invalid slices without corrupting existing calibration/state.
    /// When the active harmonic set actually changes, invalidates stale secondary-path
    /// calibration (`calibration_passed = false`, `trigger_bypass(SecondaryPathUncalibrated)`)
    /// until `calibrate()` is called again.
    pub fn set_harmonics(&mut self, freqs: &[f32]) {
        let n = freqs.len().min(MAX_TRACKED_HARMONICS);
        let max_valid = (TONAL_MAX_HZ as f64).min(0.49 * self.sample_rate_hz);
        let mut cand_freqs = [0.0_f64; MAX_TRACKED_HARMONICS];
        let mut cand_count = 0usize;
        for &f in freqs.iter().take(n) {
            let f64_hz = f as f64;
            if f.is_finite() && f64_hz >= (TONAL_MIN_HZ as f64) && f64_hz <= max_valid {
                cand_freqs[cand_count] = f64_hz;
                cand_count += 1;
            }
        }
        // Reject empty/all-invalid updates without corrupting existing valid state
        if cand_count == 0 {
            return;
        }
        let changed = cand_count != self.active_harmonics
            || (0..cand_count).any(|i| (cand_freqs[i] - self.freqs_hz[i]).abs() > 1e-12);
        if !changed {
            return;
        }
        self.freqs_hz.fill(0.0);
        self.phase_inc_rad.fill(0.0);
        for i in 0..cand_count {
            self.freqs_hz[i] = cand_freqs[i];
            self.phase_inc_rad[i] = TAU_F64 * cand_freqs[i] / self.sample_rate_hz;
        }
        self.active_harmonics = cand_count;
        self.sec_re.fill(1.0);
        self.sec_im.fill(0.0);
        self.calibration_passed = false;
        self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated);
    }

    pub fn is_calibrated(&self) -> bool {
        self.calibration_passed
    }

    pub fn phase_rad(&self, idx: usize) -> f64 {
        if idx < self.active_harmonics {
            self.phases_rad[idx]
        } else {
            0.0
        }
    }

    pub fn reset(&mut self) {
        self.phases_rad.fill(0.0);
        self.w_cos.fill(0.0);
        self.w_sin.fill(0.0);
        self.base_energy = 0.0;
        self.res_energy = 0.0;
        self.div_count = 0;
        self.consecutive_div_windows = 0;
        self.adaptation_frozen = false;
    }

    /// Hard safety gate: unlocks anti-noise output ONLY when secondary-path calibration passes
    /// both non-zero response energy and phase-error check `|phi| < 25 deg`.
    pub fn calibrate(
        &mut self,
        secondary_ir: &[f32],
        measured_tau_total_ms: f32,
        estimated_phase_error_deg: f32,
    ) -> bool {
        if !measured_tau_total_ms.is_finite()
            || measured_tau_total_ms < 0.0
            || !estimated_phase_error_deg.is_finite()
            || estimated_phase_error_deg.abs() >= MAX_CALIBRATION_PHASE_ERROR_DEG
        {
            self.calibration_passed = false;
            self.phase_error_deg = estimated_phase_error_deg.abs();
            self.trigger_bypass(AncBypassReason::PhaseCalibrationExceeded);
            return false;
        }
        let mut energy = 0.0_f32;
        for &h in secondary_ir {
            if h.is_finite() {
                energy += h * h;
            }
        }
        if energy <= 1e-6 || self.active_harmonics == 0 {
            self.calibration_passed = false;
            self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated);
            return false;
        }

        self.tau_total_sec = (measured_tau_total_ms as f64) / 1000.0;
        self.phase_error_deg = estimated_phase_error_deg.abs();

        for i in 0..self.active_harmonics {
            let w0 = TAU_F64 * self.freqs_hz[i] / self.sample_rate_hz;
            let mut re = 0.0_f64;
            let mut im = 0.0_f64;
            for (k, &h) in secondary_ir.iter().enumerate() {
                let hk = if h.is_finite() { h as f64 } else { 0.0 };
                let ang = w0 * (k as f64);
                re += hk * ang.cos();
                im -= hk * ang.sin();
            }
            if re * re + im * im <= 1e-6 {
                self.calibration_passed = false;
                self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated);
                return false;
            }
            self.sec_re[i] = re as f32;
            self.sec_im[i] = im as f32;
        }

        self.calibration_passed = true;
        self.bypassed = false;
        self.bypass_reason = AncBypassReason::None;
        true
    }

    pub fn set_environment_freeze(&mut self, env: AcousticEnvironment) {
        self.adaptation_frozen = matches!(
            env,
            AcousticEnvironment::Speech
                | AcousticEnvironment::WindNonstationary
                | AcousticEnvironment::Transient
        );
    }

    pub fn is_adaptation_frozen(&self) -> bool {
        self.adaptation_frozen
    }

    pub fn is_bypassed(&self) -> bool {
        self.bypassed
    }

    pub fn bypass_reason(&self) -> AncBypassReason {
        self.bypass_reason
    }

    pub fn trigger_bypass(&mut self, reason: AncBypassReason) {
        self.bypassed = true;
        self.bypass_reason = reason;
        self.w_cos.fill(0.0);
        self.w_sin.fill(0.0);
        self.base_energy = 0.0;
        self.res_energy = 0.0;
        self.div_count = 0;
        self.consecutive_div_windows = 0;
    }

    /// Predicts phase-compensated anti-noise at `t + tau_total` bounded by `-1.0 dBTP`.
    pub fn predict_anti_noise(&mut self) -> f32 {
        if self.bypassed || !self.calibration_passed {
            return 0.0;
        }
        let mut y = 0.0_f32;
        for i in 0..self.active_harmonics {
            let lead_phase =
                (self.phases_rad[i] + TAU_F64 * self.freqs_hz[i] * self.tau_total_sec)
                    .rem_euclid(TAU_F64);
            y -= self.w_cos[i] * (lead_phase.cos() as f32)
                + self.w_sin[i] * (lead_phase.sin() as f32);
        }
        if !y.is_finite() || y.abs() > 1.25 {
            self.trigger_bypass(AncBypassReason::OutputClipped);
            return 0.0;
        }
        y.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
    }

    /// Adapts harmonic quadrature weights (frozen immediately during Speech/Wind/Transient)
    /// and enforces the `< 5 ms` residual-energy divergence guard when `baseline_sample` is given.
    pub fn adapt_with_error(&mut self, err_sample: f32, baseline_sample: Option<f32>) {
        if self.bypassed || !self.calibration_passed {
            return;
        }
        if !err_sample.is_finite() {
            self.trigger_bypass(AncBypassReason::NonFiniteSignal);
            return;
        }

        if let Some(base) = baseline_sample {
            if !base.is_finite() {
                self.trigger_bypass(AncBypassReason::NonFiniteSignal);
                return;
            }
            let b_f64 = base as f64;
            let e_f64 = err_sample as f64;
            self.base_energy += b_f64 * b_f64;
            self.res_energy += e_f64 * e_f64;
            self.div_count += 1;
            let sub_limit = (self.div_limit / 2).max(8);
            if self.div_count >= sub_limit {
                let b = self.base_energy.max(1e-6);
                let r = self.res_energy;
                self.base_energy = 0.0;
                self.res_energy = 0.0;
                self.div_count = 0;
                if r > b * 16.0 && r > 1e-2 {
                    self.trigger_bypass(AncBypassReason::FilterDiverged);
                    return;
                }
                if r > b * 1.41 && r > 1e-4 {
                    self.consecutive_div_windows = self.consecutive_div_windows.saturating_add(1);
                    if self.consecutive_div_windows >= 2 {
                        self.trigger_bypass(AncBypassReason::FilterDiverged);
                        return;
                    }
                } else {
                    self.consecutive_div_windows = 0;
                }
            }
        }

        for i in 0..self.active_harmonics {
            if !self.adaptation_frozen {
                let lead_phase =
                    (self.phases_rad[i] + TAU_F64 * self.freqs_hz[i] * self.tau_total_sec)
                        .rem_euclid(TAU_F64);
                let c = lead_phase.cos() as f32;
                let s = lead_phase.sin() as f32;
                let xf_c = self.sec_re[i] * c - self.sec_im[i] * s;
                let xf_s = self.sec_re[i] * s + self.sec_im[i] * c;
                let power = (xf_c * xf_c + xf_s * xf_s).max(1e-4);
                self.w_cos[i] = self.w_cos[i] * self.leakage + (self.mu / power) * err_sample * xf_c;
                self.w_sin[i] = self.w_sin[i] * self.leakage + (self.mu / power) * err_sample * xf_s;
                let norm = (self.w_cos[i] * self.w_cos[i] + self.w_sin[i] * self.w_sin[i]).sqrt();
                if !norm.is_finite() || norm > 4.0 {
                    self.trigger_bypass(AncBypassReason::FilterDiverged);
                    return;
                }
            }
            self.phases_rad[i] = (self.phases_rad[i] + self.phase_inc_rad[i]).rem_euclid(TAU_F64);
        }
    }
}

/// P3: Nano-level Acoustic Safety Controller governing hard `-1.0 dBTP` limiting,
/// `< 5 ms` residual-energy divergence tripping, XRun bursts, clock-drift desync, and route changes.
#[derive(Debug, Clone)]
pub struct AcousticSafetyController {
    sample_rate_hz: u32,
    max_drift_ppm: f32,
    max_xrun_burst: u32,
    window_limit: u32,
    window_samples: u32,
    baseline_energy: f64,
    residual_energy: f64,
    consecutive_div_windows: u8,
    pub bypassed: bool,
    pub reason: AncBypassReason,
    pub limited_samples: u64,
}

impl AcousticSafetyController {
    pub fn new(sample_rate_hz: u32) -> Self {
        let sr = sample_rate_hz.clamp(8_000, 192_000);
        // 4.0 ms window (< 5 ms requirement)
        let window_limit = ((sr as f32) * 0.004) as u32;
        Self {
            sample_rate_hz: sr,
            max_drift_ppm: 250.0,
            max_xrun_burst: 3,
            window_limit: window_limit.clamp(16, 240),
            window_samples: 0,
            baseline_energy: 0.0,
            residual_energy: 0.0,
            consecutive_div_windows: 0,
            bypassed: false,
            reason: AncBypassReason::None,
            limited_samples: 0,
        }
    }

    pub fn window_ms(&self) -> f32 {
        (self.window_limit as f32) * 1000.0 / (self.sample_rate_hz as f32)
    }

    pub fn on_route_or_headset_change(&mut self) {
        self.trip(AncBypassReason::RouteChanged);
    }

    pub fn observe_stream_health(&mut self, xrun_burst: u32, drift_ppm: f32) -> bool {
        if xrun_burst >= self.max_xrun_burst || !drift_ppm.is_finite() || drift_ppm.abs() > self.max_drift_ppm {
            self.trip(AncBypassReason::ClockDriftOrXrunDesync);
            return true;
        }
        false
    }

    /// Checks a sample pair `(baseline, residual)` and bounds `anti_noise_out` to `-1.0 dBTP`.
    /// Returns `0.0` immediately on divergence (< 5 ms) or non-finite samples.
    #[inline]
    pub fn guard_output_sample(
        &mut self,
        baseline_sample: f32,
        residual_sample: f32,
        anti_noise_out: f32,
    ) -> f32 {
        if self.bypassed {
            return 0.0;
        }
        if !baseline_sample.is_finite() || !residual_sample.is_finite() || !anti_noise_out.is_finite() {
            self.trip(AncBypassReason::NonFiniteSignal);
            return 0.0;
        }
        let b_f64 = baseline_sample as f64;
        let r_f64 = residual_sample as f64;
        self.baseline_energy += b_f64 * b_f64;
        self.residual_energy += r_f64 * r_f64;
        self.window_samples += 1;
        let sub_limit = (self.window_limit / 2).max(8);
        if self.window_samples >= sub_limit {
            let b = self.baseline_energy.max(1e-6);
            let r = self.residual_energy;
            self.baseline_energy = 0.0;
            self.residual_energy = 0.0;
            self.window_samples = 0;
            if r > b * 16.0 && r > 1e-2 {
                self.trip(AncBypassReason::FilterDiverged);
                return 0.0;
            }
            if r > b * 1.41 && r > 1e-4 {
                self.consecutive_div_windows = self.consecutive_div_windows.saturating_add(1);
                if self.consecutive_div_windows >= 2 {
                    self.trip(AncBypassReason::FilterDiverged);
                    return 0.0;
                }
            } else {
                self.consecutive_div_windows = 0;
            }
        }
        if anti_noise_out.abs() > ANC_OUTPUT_LIMIT_LINEAR {
            self.limited_samples += 1;
            anti_noise_out.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
        } else {
            anti_noise_out
        }
    }

    pub fn trip(&mut self, reason: AncBypassReason) {
        self.bypassed = true;
        self.reason = reason;
        self.baseline_energy = 0.0;
        self.residual_energy = 0.0;
        self.window_samples = 0;
        self.consecutive_div_windows = 0;
    }

    pub fn reset_safe(&mut self) {
        self.bypassed = false;
        self.reason = AncBypassReason::None;
        self.baseline_energy = 0.0;
        self.residual_energy = 0.0;
        self.window_samples = 0;
        self.consecutive_div_windows = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::anc::{FxLmsAncController, MAX_ANC_TAPS, MAX_SECONDARY_TAPS};

    #[test]
    fn analyzer_classifies_tonal_50_100_150_hz_with_sub_005hz_accuracy() {
        let sr = 48_000_u32;
        let mut analyzer = AcousticIntelligenceAnalyzer::new(sr);
        let mut buf = [0.0_f32; TONAL_RING_SIZE];
        for (n, dst) in buf.iter_mut().enumerate() {
            let t = (n as f32) / (sr as f32);
            *dst = 0.35 * (TAU * 100.0 * t).sin()
                + 0.20 * (TAU * 50.0 * t).sin()
                + 0.15 * (TAU * 150.0 * t).sin();
        }
        let snap = analyzer.analyze_block(&buf);

        assert_eq!(snap.environment, AcousticEnvironment::PeriodicTonal);
        assert!(!snap.calibrated_spl, "Must honestly mark calibrated_spl=false");
        assert!(!snap.should_freeze_adaptation);
        assert!(snap.harmonic_count >= 1);
        let f_dom = snap.dominant_harmonics_hz[0];
        assert!(
            (f_dom - 100.0).abs() < 0.05,
            "Expected dominant 100.0 Hz within 0.05 Hz, got {f_dom:.4} Hz"
        );
    }

    #[test]
    fn analyzer_classifies_white_noise_and_impulse_transient() {
        let sr = 48_000_u32;
        let mut analyzer = AcousticIntelligenceAnalyzer::new(sr);
        let mut lcg: u32 = 0xCAFE_BABE;
        let mut white = [0.0_f32; ANALYZER_FFT_SIZE];
        for dst in white.iter_mut() {
            lcg = lcg.wrapping_mul(1664525).wrapping_add(1013904223);
            *dst = (((lcg >> 16) as f32) / 32768.0 - 1.0) * 0.25;
        }
        analyzer.analyze_block(&white);
        let white_snap = analyzer.analyze_block(&white);
        assert_eq!(white_snap.environment, AcousticEnvironment::BroadbandRandom);
        assert!(white_snap.spectral_flatness > 0.35);

        // Impulse transient -> must classify Transient and freeze adaptation!
        let mut impulse = [0.001_f32; ANALYZER_FFT_SIZE];
        impulse[512] = 0.95;
        let imp_snap = analyzer.analyze_block(&impulse);
        assert_eq!(imp_snap.environment, AcousticEnvironment::Transient);
        assert!(imp_snap.should_freeze_adaptation);
    }

    #[test]
    fn predictive_tonal_anc_cancels_50_100_150hz_respects_phase_gate_and_freezes_on_speech() {
        let sr = 48_000_u32;
        let mut eng = PredictiveTonalAncEngine::new(sr, 0.06);
        eng.set_harmonics(&[50.0, 100.0, 150.0]);

        // Uncalibrated -> muted!
        assert!(eng.is_bypassed());
        assert_eq!(eng.predict_anti_noise(), 0.0);

        // Phase error >= 25 deg -> MUST refuse calibration and stay muted!
        assert!(!eng.calibrate(&[0.8, 0.2], 0.5, 26.0));
        assert!(eng.is_bypassed());
        assert_eq!(eng.bypass_reason(), AncBypassReason::PhaseCalibrationExceeded);
        assert_eq!(eng.predict_anti_noise(), 0.0);

        // Valid calibration (|phi| = 8 deg < 25 deg) unlocks engine
        let sec = [0.8_f32, 0.2_f32];
        assert!(eng.calibrate(&sec, 0.0, 8.0));
        assert!(!eng.is_bypassed());

        let mut y_prev = 0.0_f32;
        let mut early_sq = 0.0_f64;
        let mut late_sq = 0.0_f64;
        for n in 0..8_000 {
            let t = (n as f32) / (sr as f32);
            let hum = 0.20 * (TAU * 50.0 * t + 0.3).sin()
                + 0.15 * (TAU * 100.0 * t + 1.1).sin()
                + 0.10 * (TAU * 150.0 * t + 2.0).sin();
            let y_now = eng.predict_anti_noise();
            assert!(y_now.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6);
            let err = hum + sec[0] * y_now + sec[1] * y_prev;
            eng.adapt_with_error(err, Some(hum));
            assert!(!eng.is_bypassed());
            if (50..450).contains(&n) {
                early_sq += (err as f64) * (err as f64);
            }
            if (7200..7800).contains(&n) {
                late_sq += (err as f64) * (err as f64);
            }
            y_prev = y_now;
        }
        let reduction_db = 10.0 * ((early_sq / 400.0) / (late_sq / 600.0).max(1e-12)).log10();
        assert!(
            reduction_db > 15.0,
            "Expected > 15 dB multi-harmonic 50/100/150 Hz cancellation, got {reduction_db:.2} dB"
        );

        // Speech freeze test: weights stay frozen while speech is classified
        eng.set_environment_freeze(AcousticEnvironment::Speech);
        assert!(eng.is_adaptation_frozen());
    }

    #[test]
    fn safety_controller_trips_divergence_in_under_5ms_and_clamps_minus_1dbtp() {
        let sr = 48_000_u32;
        let mut safety = AcousticSafetyController::new(sr);
        assert!(safety.window_ms() < 5.0, "Divergence window must be < 5 ms, got {} ms", safety.window_ms());

        // Hard -1.0 dBTP limiter check on healthy signal
        let limited = safety.guard_output_sample(0.2, 0.1, 1.5);
        assert!((limited - ANC_OUTPUT_LIMIT_LINEAR).abs() < 1e-6);
        assert!(!safety.bypassed);

        // Inject diverging residual energy (residual > baseline) -> must trip within < 5 ms (< 240 samples @ 48 kHz)
        let mut tripped_at: Option<u32> = None;
        for n in 0..240_u32 {
            let out = safety.guard_output_sample(0.15, 0.35, 0.25);
            if safety.bypassed {
                assert_eq!(out, 0.0);
                tripped_at = Some(n + 1);
                break;
            }
        }
        let samples = tripped_at.expect("Expected divergence guard to trip within 5 ms");
        let ms = (samples as f32) * 1000.0 / (sr as f32);
        assert!(ms < 5.0, "Divergence trip took {ms:.2} ms (>= 5 ms)");
        assert_eq!(safety.reason, AncBypassReason::FilterDiverged);

        // XRun burst & clock drift desync bypass
        safety.reset_safe();
        assert!(safety.observe_stream_health(3, 0.0));
        assert_eq!(safety.reason, AncBypassReason::ClockDriftOrXrunDesync);

        safety.reset_safe();
        assert!(safety.observe_stream_health(0, 400.0));
        assert_eq!(safety.reason, AncBypassReason::ClockDriftOrXrunDesync);
    }

    #[test]
    fn fxlms_supports_128_w_64_s_taps_music_subtraction_and_phase_gate() {
        assert_eq!(MAX_ANC_TAPS, 128);
        assert_eq!(MAX_SECONDARY_TAPS, 64);

        let mut anc = FxLmsAncController::new(128, 0.15, 1.5);
        let mut sec64 = [0.0_f32; 64];
        sec64[0] = 0.85;
        sec64[1] = 0.15;

        // Phase error >= 25 deg must keep controller bypassed
        anc.set_secondary_path_with_phase_error(&sec64, 30.0);
        anc.update_measured_telemetry(Some(0.8), true);
        assert!(anc.is_bypassed());
        assert_eq!(anc.bypass_reason(), AncBypassReason::PhaseCalibrationExceeded);

        // Phase error < 25 deg enables 128/64-tap FxLMS
        anc.set_secondary_path_with_phase_error(&sec64, 10.0);
        anc.update_measured_telemetry(Some(0.8), true);
        assert!(!anc.is_bypassed());

        // Music reference subtraction removes known playback from error mic
        let music = 0.4_f32;
        let err_with_music = 0.05 + 0.85 * music;
        let cleaned = anc.subtract_music_reference(err_with_music, music);
        assert!((cleaned - 0.05).abs() < 1e-5);

        // Residual-energy divergence guard on FxLMS trips within < 5 ms (192 samples @ 48 kHz)
        let mut tripped = false;
        for _ in 0..200 {
            if anc.observe_divergence_guard(0.10, 0.30) {
                tripped = true;
                break;
            }
        }
        assert!(tripped);
        assert!(anc.is_bypassed());
        assert_eq!(anc.bypass_reason(), AncBypassReason::FilterDiverged);
    }

    #[test]
    fn predictive_tonal_nco_f64_preserves_phase_continuity_across_freeze_and_reset() {
        let sr = 48_000_u32;
        let mut eng = PredictiveTonalAncEngine::new(sr, 0.05);
        eng.set_harmonics(&[50.0, 100.0, f32::NAN]);
        assert!(eng.calibrate(&[0.8, 0.2], 1.25, 5.0));

        for _ in 0..1_000 {
            let _ = eng.predict_anti_noise();
            eng.adapt_with_error(0.05, None);
        }
        eng.set_environment_freeze(AcousticEnvironment::Speech);
        for _ in 0..1_000 {
            let _ = eng.predict_anti_noise();
            eng.adapt_with_error(0.25, None);
        }
        let expected_50 = (TAU_F64 * 50.0 * 2_000.0 / (sr as f64)).rem_euclid(TAU_F64);
        let mut diff = (eng.phase_rad(0) - expected_50).rem_euclid(TAU_F64);
        if diff > core::f64::consts::PI {
            diff -= TAU_F64;
        }
        assert!(diff.abs() < 1e-9, "PredictiveTonalAncEngine f64 phase error = {:.3e}", diff.abs());

        eng.reset();
        assert_eq!(eng.phase_rad(0), 0.0);
        assert!(!eng.is_adaptation_frozen());
    }

    #[test]
    fn p3_predictive_tonal_harmonic_change_invalidates_calibration_and_invalid_input_preserves_state() {
        let sr = 48_000_u32;
        let ir = [0.0_f32, 0.75, -0.20];
        let mut eng = PredictiveTonalAncEngine::new(sr, 0.05);
        eng.set_harmonics(&[50.0, 100.0]);
        assert!(eng.calibrate(&ir, 0.5, 6.0));
        assert!(eng.is_calibrated());
        assert!(!eng.is_bypassed());

        for _ in 0..16 {
            let _ = eng.predict_anti_noise();
            eng.adapt_with_error(0.02, None);
        }
        assert!(!eng.is_bypassed());
        let phase_before = eng.phase_rad(0);

        // Empty or all-invalid harmonic updates MUST NOT corrupt active calibration
        eng.set_harmonics(&[]);
        assert!(eng.is_calibrated());
        assert!(!eng.is_bypassed());
        eng.set_harmonics(&[f32::NAN, f32::INFINITY, -10.0, 24_000.0]);
        assert!(eng.is_calibrated());
        assert!(!eng.is_bypassed());

        // Identical harmonic set keeps calibration intact
        eng.set_harmonics(&[50.0, 100.0]);
        assert!(eng.is_calibrated());
        assert!(!eng.is_bypassed());

        // Changing harmonics invalidates stale calibration and forces recalibration
        eng.set_harmonics(&[60.0, 120.0]);
        assert!(!eng.is_calibrated());
        assert!(eng.is_bypassed());
        assert_eq!(eng.bypass_reason(), AncBypassReason::SecondaryPathUncalibrated);
        assert_eq!(eng.predict_anti_noise(), 0.0);
        assert_eq!(eng.phase_rad(0), phase_before);

        // Adaptation resumes only after valid recalibration
        assert!(eng.calibrate(&ir, 0.5, 6.0));
        assert!(eng.is_calibrated());
        assert!(!eng.is_bypassed());
    }
}
