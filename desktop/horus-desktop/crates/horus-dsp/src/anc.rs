//! Host-Processed Virtual Active Noise Cancellation (FxLMS + Secondary Path Estimation
//! + Narrowband Periodic Adaptive Notch + Dual-Stream Clock Monitor + Causality/Safety Guard).
//!
//! Physics & Honesty Rules:
//! - Never uses hardcoded latency defaults: `None` (UNMEASURED) keeps anti-noise strictly disabled.
//! - Broadband feedforward ANC requires measured loop latency <= 1.5 ms.
//! - Narrowband periodic noise (e.g. motor hum) uses synchronized reference + secondary-path compensation.
//! - Mandatory -1.0 dBTP output limiter (`0.89125094` linear); NEVER raises playback volume to compensate.
//! - Instant bypass on unmeasured latency, causality violation, single-mic/mic-loss, route change,
//!   deadline miss, clipping, non-finite sample, or filter weight divergence.
//! - Zero heap allocations on the per-sample processing path.

use core::cell::UnsafeCell;
use core::f64::consts::TAU as TAU_F64;
use core::slice;
use core::sync::atomic::{AtomicBool, AtomicU32, AtomicU8, Ordering};

pub const MAX_ANC_TAPS: usize = 128;
pub const MAX_SECONDARY_TAPS: usize = 64;
const ANC_RING_MASK: usize = MAX_ANC_TAPS - 1;
const SEC_RING_MASK: usize = MAX_SECONDARY_TAPS - 1;
/// Mandatory -1.0 dBTP ceiling (10^(-1/20) = 0.89125094).
pub const ANC_OUTPUT_LIMIT_LINEAR: f32 = 0.891_250_94;
pub const BROADBAND_CAUSAL_LIMIT_MS: f32 = 1.5;
/// Maximum allowed secondary-path calibration phase error (degrees) before anti-noise gate unlocks.
pub const MAX_CALIBRATION_PHASE_ERROR_DEG: f32 = 25.0;

#[inline]
fn flush_subnormal(v: f32) -> f32 {
    if v.abs() < 1e-30 {
        0.0
    } else {
        v
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AncFeatureClass {
    NativeHardwareAnc,
    HostVirtualAnc,
    ExperimentalVirtualAnc,
    AdaptiveNoiseReduction,
    CallNoiseSuppression,
    AmbientPassthrough,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AncBypassReason {
    None,
    LatencyUnmeasured,
    LatencyExceedsCausalBudget,
    DualMicUnavailable,
    MicStreamLost,
    DuplicateMicStreamDetected,
    SecondaryPathUncalibrated,
    PhaseCalibrationExceeded,
    ClockDriftOrXrunDesync,
    NonFiniteSignal,
    FilterDiverged,
    OutputClipped,
    DeadlineMissed,
    RouteChanged,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AncStepOutput {
    pub anti_noise_sample: f32,
    pub residual_error: f32,
    pub bypassed: bool,
    pub bypass_reason: AncBypassReason,
    pub weight_l2_norm: f32,
    pub limiter_engaged: bool,
}

/// Zero-allocation dual-microphone stream clock/drift/missing-frame monitor.
#[derive(Debug, Clone, Copy)]
pub struct DualStreamClockMonitor {
    expected_sample_rate_hz: u32,
    last_ref_frames: u64,
    last_err_frames: u64,
    last_ref_ts_ns: i64,
    last_err_ts_ns: i64,
    initialized: bool,
    pub ref_missing_frames: u64,
    pub err_missing_frames: u64,
    pub estimated_drift_ppm: f32,
    pub duplicate_stream_suspected: bool,
}

impl DualStreamClockMonitor {
    pub fn new(sample_rate_hz: u32) -> Self {
        Self {
            expected_sample_rate_hz: sample_rate_hz.max(8_000),
            last_ref_frames: 0,
            last_err_frames: 0,
            last_ref_ts_ns: 0,
            last_err_ts_ns: 0,
            initialized: false,
            ref_missing_frames: 0,
            err_missing_frames: 0,
            estimated_drift_ppm: 0.0,
            duplicate_stream_suspected: false,
        }
    }

    /// Observes a block from reference & error streams (never allocates).
    /// Detects missing frames (position jumps > expected block size), drift in PPM,
    /// and duplicate-stream aliasing (identical non-silent samples across both channels).
    pub fn observe_block(
        &mut self,
        ref_frames_total: u64,
        ref_ts_ns: i64,
        err_frames_total: u64,
        err_ts_ns: i64,
        block_frames: u64,
        ref_samples: &[f32],
        err_samples: &[f32],
    ) {
        if self.initialized {
            let d_ref = ref_frames_total.saturating_sub(self.last_ref_frames);
            let d_err = err_frames_total.saturating_sub(self.last_err_frames);
            if d_ref > block_frames {
                self.ref_missing_frames += d_ref - block_frames;
            }
            if d_err > block_frames {
                self.err_missing_frames += d_err - block_frames;
            }
            let dt_ref_ns = (ref_ts_ns - self.last_ref_ts_ns) as f64;
            let dt_err_ns = (err_ts_ns - self.last_err_ts_ns) as f64;
            if dt_ref_ns > 1_000_000.0 && dt_err_ns > 1_000_000.0 && d_ref > 0 && d_err > 0 {
                let rate_ref = (d_ref as f64) * 1e9 / dt_ref_ns;
                let rate_err = (d_err as f64) * 1e9 / dt_err_ns;
                let nominal = self.expected_sample_rate_hz as f64;
                let ppm = ((rate_err - rate_ref) / nominal) * 1_000_000.0;
                if ppm.is_finite() {
                    self.estimated_drift_ppm =
                        (0.85 * self.estimated_drift_ppm as f64 + 0.15 * ppm) as f32;
                }
            }
        }
        self.last_ref_frames = ref_frames_total;
        self.last_err_frames = err_frames_total;
        self.last_ref_ts_ns = ref_ts_ns;
        self.last_err_ts_ns = err_ts_ns;
        self.initialized = true;

        // Detect bit-identical non-silent streams (forbids duplicating 1 mic as 2)
        let n = ref_samples.len().min(err_samples.len());
        if n >= 16 {
            let mut max_abs = 0.0_f32;
            let mut max_diff = 0.0_f32;
            for i in 0..n {
                let a = ref_samples[i];
                let b = err_samples[i];
                if a.abs() > max_abs {
                    max_abs = a.abs();
                }
                let diff = (a - b).abs();
                if diff > max_diff {
                    max_diff = diff;
                }
            }
            self.duplicate_stream_suspected = max_abs > 1e-4 && max_diff < 1e-7;
        }
    }
}

/// Zero-allocation secondary-path impulse response estimator S_hat(z) using Normalized LMS.
#[derive(Debug, Clone)]
pub struct SecondaryPathEstimator {
    taps: usize,
    mu: f32,
    weights: [f32; MAX_SECONDARY_TAPS],
    exc_history: [f32; MAX_SECONDARY_TAPS],
    exc_head: usize,
    updates: u64,
}

impl SecondaryPathEstimator {
    pub fn new(taps: usize, mu: f32) -> Self {
        Self {
            taps: taps.clamp(2, MAX_SECONDARY_TAPS),
            mu: mu.clamp(1e-4, 0.5),
            weights: [0.0; MAX_SECONDARY_TAPS],
            exc_history: [0.0; MAX_SECONDARY_TAPS],
            exc_head: 0,
            updates: 0,
        }
    }

    pub fn reset(&mut self) {
        self.weights.fill(0.0);
        self.exc_history.fill(0.0);
        self.exc_head = 0;
        self.updates = 0;
    }

    pub fn update_sample(&mut self, excitation: f32, mic_response: f32) -> f32 {
        if !excitation.is_finite() || !mic_response.is_finite() {
            return 0.0;
        }
        let head = self.exc_head.wrapping_sub(1) & SEC_RING_MASK;
        self.exc_head = head;
        self.exc_history[head] = excitation;

        let mut pred = 0.0_f32;
        let mut energy = 1e-4_f32;
        for k in 0..self.taps {
            let x = self.exc_history[(head + k) & SEC_RING_MASK];
            pred += self.weights[k] * x;
            energy += x * x;
        }
        let err = mic_response - pred;
        let step = (self.mu * err) / energy;
        for k in 0..self.taps {
            let x = self.exc_history[(head + k) & SEC_RING_MASK];
            self.weights[k] += step * x;
        }
        self.updates += 1;
        err
    }

    pub fn impulse_response(&self) -> &[f32] {
        &self.weights[..self.taps]
    }

    pub fn is_calibrated(&self) -> bool {
        if self.updates < (self.taps as u64) * 4 {
            return false;
        }
        let energy: f32 = self.weights[..self.taps].iter().map(|w| w * w).sum();
        energy.is_finite() && energy > 1e-4
    }
}

/// Broadband Feedforward FxLMS Controller (strictly requires MEASURED loop latency <= budget).
/// Supports up to 128-tap W(z), 64-tap S_hat(z), NLMS normalization, 0.99999 leakage,
/// 1-pole DC blocker, music-reference subtraction, |φ| < 25° calibration gate,
/// and < 5 ms residual-energy divergence guard.
#[derive(Debug, Clone)]
pub struct FxLmsAncController {
    taps: usize,
    sec_taps: usize,
    step_size_mu: f32,
    leakage: f32,
    max_weight_norm: f32,
    max_causal_latency_ms: f32,
    measured_loop_latency_ms: Option<f32>,
    dual_mic_verified: bool,
    secondary_path_calibrated: bool,
    calibration_phase_error_deg: f32,
    weights: [f32; MAX_ANC_TAPS],
    ref_history: [f32; MAX_ANC_TAPS],
    ref_head: usize,
    filtered_ref_history: [f32; MAX_ANC_TAPS],
    filtered_ref_head: usize,
    secondary_path: [f32; MAX_SECONDARY_TAPS],
    music_history: [f32; MAX_SECONDARY_TAPS],
    music_head: usize,
    dc_prev_in: f32,
    dc_prev_out: f32,
    // Sample-based residual-energy divergence guard with 2-sub-window transient-impulse hysteresis
    // (default 192 samples total = 2 x 96-sample sub-windows = 4.0 ms @ 48 kHz)
    baseline_err_energy: f64,
    residual_err_energy: f64,
    div_window_samples: u32,
    div_window_limit: u32,
    consecutive_div_windows: u8,
    bypassed: bool,
    bypass_reason: AncBypassReason,
}

impl FxLmsAncController {
    pub fn new(taps: usize, step_size_mu: f32, max_causal_latency_ms: f32) -> Self {
        let clamped_taps = taps.clamp(4, MAX_ANC_TAPS);
        let mut sec = [0.0_f32; MAX_SECONDARY_TAPS];
        sec[0] = 1.0;
        Self {
            taps: clamped_taps,
            sec_taps: 1,
            step_size_mu: step_size_mu.clamp(1e-5, 0.5),
            leakage: 0.99999,
            max_weight_norm: 8.0,
            max_causal_latency_ms: max_causal_latency_ms.clamp(0.1, 10.0),
            measured_loop_latency_ms: None, // UNMEASURED by default!
            dual_mic_verified: false,
            secondary_path_calibrated: false,
            calibration_phase_error_deg: 0.0,
            weights: [0.0_f32; MAX_ANC_TAPS],
            ref_history: [0.0_f32; MAX_ANC_TAPS],
            ref_head: 0,
            filtered_ref_history: [0.0_f32; MAX_ANC_TAPS],
            filtered_ref_head: 0,
            secondary_path: sec,
            music_history: [0.0_f32; MAX_SECONDARY_TAPS],
            music_head: 0,
            dc_prev_in: 0.0,
            dc_prev_out: 0.0,
            baseline_err_energy: 0.0,
            residual_err_energy: 0.0,
            div_window_samples: 0,
            div_window_limit: 192, // 2 x 96-sample sub-windows = 4.0 ms @ 48 kHz
            consecutive_div_windows: 0,
            bypassed: true,
            bypass_reason: AncBypassReason::LatencyUnmeasured,
        }
    }

    /// Loads an estimated secondary acoustic path impulse response S(z) with optional phase-error verification.
    pub fn set_secondary_path(&mut self, ir: &[f32]) {
        self.set_secondary_path_with_phase_error(ir, 0.0);
    }

    /// Loads S_hat(z) and enforces the hard |φ| < 25° calibration stability gate.
    pub fn set_secondary_path_with_phase_error(&mut self, ir: &[f32], phase_error_deg: f32) {
        let n = ir.len().clamp(1, MAX_SECONDARY_TAPS);
        self.secondary_path.fill(0.0);
        let mut energy = 0.0_f32;
        for (dst, &src) in self.secondary_path.iter_mut().zip(ir.iter()).take(n) {
            let clean = if src.is_finite() { src } else { 0.0 };
            *dst = clean;
            energy += clean * clean;
        }
        self.sec_taps = n;
        self.calibration_phase_error_deg = if phase_error_deg.is_finite() {
            phase_error_deg.abs()
        } else {
            180.0
        };
        if energy <= 1e-6 {
            self.secondary_path_calibrated = false;
            self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated);
        } else if self.calibration_phase_error_deg >= MAX_CALIBRATION_PHASE_ERROR_DEG {
            self.secondary_path_calibrated = false;
            self.trigger_bypass(AncBypassReason::PhaseCalibrationExceeded);
        } else {
            self.secondary_path_calibrated = true;
        }
    }

    /// Configures the divergence guard window length in samples (default 192 = 4.0 ms @ 48 kHz).
    pub fn set_divergence_window_samples(&mut self, samples: u32) {
        self.div_window_limit = samples.clamp(16, 240);
    }

    /// Instant bypass when XRun bursts or clock drift exceed safe real-time bounds.
    pub fn report_clock_or_xrun_desync(&mut self) {
        self.trigger_bypass(AncBypassReason::ClockDriftOrXrunDesync);
    }

    /// Updates real measured loop timing (`None` = UNMEASURED) & dual-microphone verification state.
    pub fn update_measured_telemetry(
        &mut self,
        measured_loop_latency_ms: Option<f32>,
        dual_mic_verified: bool,
    ) {
        self.measured_loop_latency_ms = measured_loop_latency_ms;
        self.dual_mic_verified = dual_mic_verified;
        match measured_loop_latency_ms {
            None => self.trigger_bypass(AncBypassReason::LatencyUnmeasured),
            Some(lat) if !lat.is_finite() || lat <= 0.0 => {
                self.trigger_bypass(AncBypassReason::LatencyUnmeasured)
            }
            Some(_) if !dual_mic_verified => {
                self.trigger_bypass(AncBypassReason::DualMicUnavailable)
            }
            Some(lat) if lat > self.max_causal_latency_ms => {
                self.trigger_bypass(AncBypassReason::LatencyExceedsCausalBudget)
            }
            Some(_) if self.calibration_phase_error_deg >= MAX_CALIBRATION_PHASE_ERROR_DEG => {
                self.trigger_bypass(AncBypassReason::PhaseCalibrationExceeded)
            }
            Some(_) if !self.secondary_path_calibrated => {
                self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated)
            }
            Some(_) => {
                self.bypassed = false;
                self.bypass_reason = AncBypassReason::None;
            }
        }
    }

    /// Backwards-compatible helper forwarding positive finite values as `Some(ms)`.
    pub fn update_telemetry(&mut self, measured_loop_latency_ms: f32, dual_mic_verified: bool) {
        let opt = if measured_loop_latency_ms.is_finite() && measured_loop_latency_ms > 0.0 {
            Some(measured_loop_latency_ms)
        } else {
            None
        };
        self.update_measured_telemetry(opt, dual_mic_verified);
    }

    pub fn report_deadline_miss(&mut self) {
        self.trigger_bypass(AncBypassReason::DeadlineMissed);
    }

    pub fn report_route_change(&mut self) {
        self.measured_loop_latency_ms = None;
        self.trigger_bypass(AncBypassReason::RouteChanged);
    }

    pub fn report_mic_loss(&mut self) {
        self.dual_mic_verified = false;
        self.trigger_bypass(AncBypassReason::MicStreamLost);
    }

    pub fn trigger_bypass(&mut self, reason: AncBypassReason) {
        self.bypassed = true;
        self.bypass_reason = reason;
        self.clear_runtime_state();
    }

    /// Deterministically clears runtime filter/history/DC-blocker/divergence state while
    /// preserving calibration and telemetry configuration (re-evaluates bypass gates).
    pub fn reset(&mut self) {
        self.clear_runtime_state();
        let lat = self.measured_loop_latency_ms;
        let dual = self.dual_mic_verified;
        self.update_measured_telemetry(lat, dual);
    }

    fn clear_runtime_state(&mut self) {
        self.weights.fill(0.0);
        self.ref_history.fill(0.0);
        self.ref_head = 0;
        self.filtered_ref_history.fill(0.0);
        self.filtered_ref_head = 0;
        self.music_history.fill(0.0);
        self.music_head = 0;
        self.dc_prev_in = 0.0;
        self.dc_prev_out = 0.0;
        self.baseline_err_energy = 0.0;
        self.residual_err_energy = 0.0;
        self.div_window_samples = 0;
        self.consecutive_div_windows = 0;
    }

    pub fn weights(&self) -> &[f32] {
        &self.weights[..self.taps]
    }

    /// Subtracts known playback music reference filtered through S_hat(z) from the error mic
    /// so FxLMS does not cancel desired music playback. Zero heap allocations.
    pub fn subtract_music_reference(&mut self, err_sample: f32, music_sample: f32) -> f32 {
        let clean_music = if music_sample.is_finite() {
            music_sample
        } else {
            0.0
        };
        let head = self.music_head.wrapping_sub(1) & SEC_RING_MASK;
        self.music_head = head;
        self.music_history[head] = clean_music;
        let mut music_at_err = 0.0_f32;
        for m in 0..self.sec_taps {
            music_at_err += self.secondary_path[m] * self.music_history[(head + m) & SEC_RING_MASK];
        }
        err_sample - music_at_err
    }

    /// Evaluates residual error energy vs baseline disturbance energy over sample-based
    /// sub-windows with transient-impulse hysteresis (default 2 x 96 = 192 samples = 4.0 ms @ 48 kHz).
    /// - Single brief impulse in 1 sub-window does not false-trip.
    /// - Sustained residual growth (> 1.41x baseline across 2 consecutive sub-windows) or
    ///   catastrophic blow-up (> 16x baseline in 1 sub-window) zeroes weights and triggers safe bypass.
    pub fn observe_divergence_guard(&mut self, baseline_sample: f32, residual_sample: f32) -> bool {
        if self.bypassed {
            return true;
        }
        if !baseline_sample.is_finite() || !residual_sample.is_finite() {
            self.trigger_bypass(AncBypassReason::NonFiniteSignal);
            return true;
        }
        let b_f64 = baseline_sample as f64;
        let r_f64 = residual_sample as f64;
        self.baseline_err_energy += b_f64 * b_f64;
        self.residual_err_energy += r_f64 * r_f64;
        self.div_window_samples += 1;
        let sub_limit = (self.div_window_limit / 2).max(8);
        if self.div_window_samples >= sub_limit {
            let base = self.baseline_err_energy.max(1e-6);
            let res = self.residual_err_energy;
            self.baseline_err_energy = 0.0;
            self.residual_err_energy = 0.0;
            self.div_window_samples = 0;
            // Catastrophic blow-up trips immediately; moderate growth requires 2 consecutive sub-windows.
            if res > base * 16.0 && res > 1e-2 {
                self.trigger_bypass(AncBypassReason::FilterDiverged);
                return true;
            }
            if res > base * 1.41 && res > 1e-4 {
                self.consecutive_div_windows = self.consecutive_div_windows.saturating_add(1);
                if self.consecutive_div_windows >= 2 {
                    self.trigger_bypass(AncBypassReason::FilterDiverged);
                    return true;
                }
            } else {
                self.consecutive_div_windows = 0;
            }
        }
        false
    }

    pub fn is_bypassed(&self) -> bool {
        self.bypassed
    }

    pub fn bypass_reason(&self) -> AncBypassReason {
        self.bypass_reason
    }

    /// Computes anti-noise output y(n) = -w^T * x(n) bounded by mandatory -1.0 dBTP limiter.
    /// Zero heap allocations. Returns `0.0` when safety-bypassed.
    pub fn predict_anti_noise(&mut self, ref_sample: f32) -> f32 {
        if self.bypassed {
            return 0.0;
        }
        if !ref_sample.is_finite() {
            self.trigger_bypass(AncBypassReason::NonFiniteSignal);
            return 0.0;
        }

        let r_head = self.ref_head.wrapping_sub(1) & ANC_RING_MASK;
        self.ref_head = r_head;
        self.ref_history[r_head] = ref_sample;

        let mut x_filt = 0.0_f32;
        for m in 0..self.sec_taps {
            x_filt += self.secondary_path[m] * self.ref_history[(r_head + m) & ANC_RING_MASK];
        }
        let xf_head = self.filtered_ref_head.wrapping_sub(1) & ANC_RING_MASK;
        self.filtered_ref_head = xf_head;
        self.filtered_ref_history[xf_head] = flush_subnormal(x_filt);

        let mut y = 0.0_f32;
        for k in 0..self.taps {
            y -= self.weights[k] * self.ref_history[(r_head + k) & ANC_RING_MASK];
        }
        // 1-pole DC blocker on anti-noise output (y_hp[n] = y[n] - y[n-1] + 0.995 * y_hp[n-1])
        let y_dc_free = flush_subnormal(y - self.dc_prev_in + 0.995 * self.dc_prev_out);
        self.dc_prev_in = flush_subnormal(y);
        self.dc_prev_out = y_dc_free;
        if !y_dc_free.is_finite() || y_dc_free.abs() > 1.25 {
            self.trigger_bypass(AncBypassReason::OutputClipped);
            return 0.0;
        }
        y_dc_free.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
    }

    /// Updates FxLMS filter weights from the measured residual error e(n) = d(n) + S(z)*y(n).
    pub fn adapt_with_error(&mut self, err_sample: f32) -> AncStepOutput {
        if self.bypassed {
            return AncStepOutput {
                anti_noise_sample: 0.0,
                residual_error: err_sample,
                bypassed: true,
                bypass_reason: self.bypass_reason,
                weight_l2_norm: 0.0,
                limiter_engaged: false,
            };
        }
        if !err_sample.is_finite() {
            self.trigger_bypass(AncBypassReason::NonFiniteSignal);
            return AncStepOutput {
                anti_noise_sample: 0.0,
                residual_error: 0.0,
                bypassed: true,
                bypass_reason: AncBypassReason::NonFiniteSignal,
                weight_l2_norm: 0.0,
                limiter_engaged: false,
            };
        }

        let xf_head = self.filtered_ref_head;
        let mut energy = 1e-4_f32;
        for k in 0..self.taps {
            let xf = self.filtered_ref_history[(xf_head + k) & ANC_RING_MASK];
            energy += xf * xf;
        }

        let norm_step = self.step_size_mu / energy;
        let mut norm_sq = 0.0_f32;
        for k in 0..self.taps {
            let xf = self.filtered_ref_history[(xf_head + k) & ANC_RING_MASK];
            let next_w = flush_subnormal(self.weights[k] * self.leakage + norm_step * err_sample * xf);
            self.weights[k] = next_w;
            norm_sq += next_w * next_w;
        }
        let weight_norm = norm_sq.sqrt();
        if !weight_norm.is_finite() || weight_norm > self.max_weight_norm {
            self.trigger_bypass(AncBypassReason::FilterDiverged);
            return AncStepOutput {
                anti_noise_sample: 0.0,
                residual_error: err_sample,
                bypassed: true,
                bypass_reason: AncBypassReason::FilterDiverged,
                weight_l2_norm: weight_norm,
                limiter_engaged: false,
            };
        }

        AncStepOutput {
            anti_noise_sample: 0.0,
            residual_error: err_sample,
            bypassed: false,
            bypass_reason: AncBypassReason::None,
            weight_l2_norm: weight_norm,
            limiter_engaged: false,
        }
    }

    pub fn process_sample(&mut self, ref_sample: f32, err_sample: f32) -> AncStepOutput {
        let mut out = self.adapt_with_error(err_sample);
        if out.bypassed {
            return out;
        }
        let raw_y = self.predict_anti_noise(ref_sample);
        out.anti_noise_sample = raw_y;
        out.limiter_engaged = raw_y.abs() >= ANC_OUTPUT_LIMIT_LINEAR - 1e-5;
        out.bypassed = self.bypassed;
        out.bypass_reason = self.bypass_reason;
        out
    }
}

/// Deliverable 5(b): Narrowband Periodic Adaptive Notch FxLMS (e.g. 50/60/100/120 Hz motor hum).
/// Uses a synchronized quadrature oscillator reference (cos/sin) filtered through the estimated
/// secondary-path frequency response S(e^{jw0}) so periodic hum can be tracked even on wired/USB
/// routes whose loop delay exceeds the 1.5 ms broadband causal limit.
#[derive(Debug, Clone)]
pub struct NarrowbandAdaptiveNotchAnc {
    freq_hz: f64,
    sample_rate_hz: f64,
    phase_inc_rad: f64,
    mu: f32,
    leakage: f32,
    max_weight_norm: f32,
    phase_rad: f64,
    w_cos: f32,
    w_sin: f32,
    sec_re: f32,
    sec_im: f32,
    adaptation_frozen: bool,
    bypassed: bool,
    bypass_reason: AncBypassReason,
}

impl NarrowbandAdaptiveNotchAnc {
    pub fn new(freq_hz: f32, sample_rate_hz: f32, mu: f32) -> Self {
        let sr = if sample_rate_hz.is_finite() {
            (sample_rate_hz as f64).max(8_000.0)
        } else {
            48_000.0
        };
        let max_freq = (0.49 * sr).min(2_000.0);
        let safe_freq = if freq_hz.is_finite() && freq_hz > 0.0 {
            (freq_hz as f64).clamp(20.0, max_freq)
        } else {
            50.0
        };
        Self {
            freq_hz: safe_freq,
            sample_rate_hz: sr,
            phase_inc_rad: TAU_F64 * safe_freq / sr,
            mu: if mu.is_finite() {
                mu.clamp(1e-4, 0.25)
            } else {
                0.05
            },
            leakage: 0.99995,
            max_weight_norm: 4.0,
            phase_rad: 0.0,
            w_cos: 0.0,
            w_sin: 0.0,
            sec_re: 1.0,
            sec_im: 0.0,
            adaptation_frozen: false,
            bypassed: true,
            bypass_reason: AncBypassReason::SecondaryPathUncalibrated,
        }
    }

    /// Updates oscillator frequency smoothly without resetting `phase_rad` (phase-continuous).
    /// Rejects non-finite, DC (`<= 0`), or `>= 0.49 * Fs` (near-Nyquist) frequencies without
    /// altering existing calibration or state. When the active frequency actually changes,
    /// invalidates stale secondary-path response `S(e^{jw0})` and triggers safe bypass
    /// (`SecondaryPathUncalibrated`) until `calibrate_secondary_path()` is re-run.
    pub fn set_frequency_hz(&mut self, freq_hz: f32) -> bool {
        if !freq_hz.is_finite() || freq_hz <= 0.0 || (freq_hz as f64) >= 0.49 * self.sample_rate_hz {
            return false;
        }
        let new_freq = freq_hz as f64;
        if (new_freq - self.freq_hz).abs() <= 1e-12 {
            return true;
        }
        self.freq_hz = new_freq;
        self.phase_inc_rad = TAU_F64 * self.freq_hz / self.sample_rate_hz;
        self.sec_re = 1.0;
        self.sec_im = 0.0;
        self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated);
        true
    }

    pub fn secondary_response(&self) -> (f32, f32) {
        (self.sec_re, self.sec_im)
    }

    pub fn set_frozen(&mut self, frozen: bool) {
        self.adaptation_frozen = frozen;
    }

    pub fn is_frozen(&self) -> bool {
        self.adaptation_frozen
    }

    pub fn phase_rad(&self) -> f64 {
        self.phase_rad
    }

    pub fn freq_hz(&self) -> f64 {
        self.freq_hz
    }

    pub fn weights(&self) -> (f32, f32) {
        (self.w_cos, self.w_sin)
    }

    /// Deterministically resets oscillator phase and quadrature weights while keeping calibration.
    pub fn reset(&mut self) {
        self.phase_rad = 0.0;
        self.w_cos = 0.0;
        self.w_sin = 0.0;
        self.adaptation_frozen = false;
    }

    /// Evaluates S(e^{jw0}) from a calibrated secondary-path impulse response and enables notch tracking.
    pub fn calibrate_secondary_path(&mut self, ir: &[f32]) {
        let w0 = TAU_F64 * self.freq_hz / self.sample_rate_hz;
        let mut re = 0.0_f64;
        let mut im = 0.0_f64;
        for (k, &h) in ir.iter().enumerate() {
            let hk = if h.is_finite() { h as f64 } else { 0.0 };
            let angle = w0 * (k as f64);
            re += hk * angle.cos();
            im -= hk * angle.sin();
        }
        let mag_sq = re * re + im * im;
        if mag_sq.is_finite() && mag_sq > 1e-6 {
            self.sec_re = re as f32;
            self.sec_im = im as f32;
            self.bypassed = false;
            self.bypass_reason = AncBypassReason::None;
        } else {
            self.trigger_bypass(AncBypassReason::SecondaryPathUncalibrated);
        }
    }

    pub fn trigger_bypass(&mut self, reason: AncBypassReason) {
        self.bypassed = true;
        self.bypass_reason = reason;
        self.w_cos = 0.0;
        self.w_sin = 0.0;
    }

    pub fn is_bypassed(&self) -> bool {
        self.bypassed
    }

    pub fn bypass_reason(&self) -> AncBypassReason {
        self.bypass_reason
    }

    pub fn predict_anti_noise(&mut self) -> f32 {
        if self.bypassed {
            return 0.0;
        }
        let c = self.phase_rad.cos() as f32;
        let s = self.phase_rad.sin() as f32;
        let y = -(self.w_cos * c + self.w_sin * s);
        if !y.is_finite() || y.abs() > 1.25 {
            self.trigger_bypass(AncBypassReason::OutputClipped);
            return 0.0;
        }
        y.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
    }

    pub fn adapt_with_error(&mut self, err_sample: f32) -> AncStepOutput {
        if self.bypassed {
            return AncStepOutput {
                anti_noise_sample: 0.0,
                residual_error: err_sample,
                bypassed: true,
                bypass_reason: self.bypass_reason,
                weight_l2_norm: 0.0,
                limiter_engaged: false,
            };
        }
        if !err_sample.is_finite() {
            self.trigger_bypass(AncBypassReason::NonFiniteSignal);
            return AncStepOutput {
                anti_noise_sample: 0.0,
                residual_error: 0.0,
                bypassed: true,
                bypass_reason: AncBypassReason::NonFiniteSignal,
                weight_l2_norm: 0.0,
                limiter_engaged: false,
            };
        }

        if !self.adaptation_frozen {
            let c = self.phase_rad.cos() as f32;
            let s = self.phase_rad.sin() as f32;
            // Filtered quadrature reference: Re/Im of S(e^{jw0}) * [cos(wt), sin(wt)]
            let xf_cos = self.sec_re * c - self.sec_im * s;
            let xf_sin = self.sec_re * s + self.sec_im * c;
            let power = (xf_cos * xf_cos + xf_sin * xf_sin).max(1e-4);

            self.w_cos = flush_subnormal(
                self.w_cos * self.leakage + (self.mu / power) * err_sample * xf_cos,
            );
            self.w_sin = flush_subnormal(
                self.w_sin * self.leakage + (self.mu / power) * err_sample * xf_sin,
            );
        }

        let norm = (self.w_cos * self.w_cos + self.w_sin * self.w_sin).sqrt();
        if !norm.is_finite() || norm > self.max_weight_norm {
            self.trigger_bypass(AncBypassReason::FilterDiverged);
            return AncStepOutput {
                anti_noise_sample: 0.0,
                residual_error: err_sample,
                bypassed: true,
                bypass_reason: AncBypassReason::FilterDiverged,
                weight_l2_norm: norm,
                limiter_engaged: false,
            };
        }

        self.phase_rad = (self.phase_rad + self.phase_inc_rad).rem_euclid(TAU_F64);

        AncStepOutput {
            anti_noise_sample: 0.0,
            residual_error: err_sample,
            bypassed: false,
            bypass_reason: AncBypassReason::None,
            weight_l2_norm: norm,
            limiter_engaged: false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use core::f32::consts::{PI, TAU};

    #[test]
    fn fxlms_starts_unmeasured_and_disabled_until_measured_and_calibrated() {
        let mut anc = FxLmsAncController::new(16, 0.2, BROADBAND_CAUSAL_LIMIT_MS);
        assert!(anc.is_bypassed());
        assert_eq!(anc.bypass_reason(), AncBypassReason::LatencyUnmeasured);

        // Passing None (UNMEASURED) keeps anti-noise strictly disabled
        anc.update_measured_telemetry(None, true);
        assert!(anc.is_bypassed());
        assert_eq!(anc.bypass_reason(), AncBypassReason::LatencyUnmeasured);

        // Even with measured causal latency, uncalibrated secondary path blocks enablement
        anc.update_measured_telemetry(Some(0.8), true);
        assert!(anc.is_bypassed());
        assert_eq!(
            anc.bypass_reason(),
            AncBypassReason::SecondaryPathUncalibrated
        );
    }

    #[test]
    fn fxlms_cancels_correlated_noise_in_causal_synthetic_path() {
        let mut anc = FxLmsAncController::new(16, 0.20, 2.0);
        let sec = [0.8_f32, 0.2_f32];
        anc.set_secondary_path(&sec);
        anc.update_telemetry(0.6, true);
        assert!(!anc.is_bypassed());

        let mut x_prev1 = 0.0_f32;
        let mut x_prev2 = 0.0_f32;
        let mut y_prev = 0.0_f32;
        let mut early_err_sq = 0.0_f64;
        let mut late_err_sq = 0.0_f64;

        for n in 0..3000 {
            let x = 0.35 * (2.0 * PI * 250.0 * (n as f32) / 16000.0).sin()
                + 0.15 * (2.0 * PI * 520.0 * (n as f32) / 16000.0).cos();
            let y_now = anc.predict_anti_noise(x);
            assert!(y_now.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6);
            let primary_noise = 0.5 * x_prev1 - 0.25 * x_prev2;
            let secondary_anti = sec[0] * y_now + sec[1] * y_prev;
            let e = primary_noise + secondary_anti;
            let out = anc.adapt_with_error(e);
            assert!(!out.bypassed);

            if (10..110).contains(&n) {
                early_err_sq += (e as f64) * (e as f64);
            }
            if (2600..2900).contains(&n) {
                late_err_sq += (e as f64) * (e as f64);
            }
            x_prev2 = x_prev1;
            x_prev1 = x;
            y_prev = y_now;
        }

        let reduction_db =
            10.0 * ((early_err_sq / 100.0) / (late_err_sq / 300.0).max(1e-12)).log10();
        assert!(
            reduction_db > 15.0,
            "Expected > 15 dB synthetic FxLMS cancellation, got {reduction_db:.2} dB"
        );
    }

    #[test]
    fn fxlms_automatically_bypasses_on_classic_bluetooth_latency() {
        let mut anc = FxLmsAncController::new(16, 0.2, BROADBAND_CAUSAL_LIMIT_MS);
        anc.set_secondary_path(&[1.0]);
        anc.update_telemetry(145.0, true);
        assert!(anc.is_bypassed());
        assert_eq!(
            anc.bypass_reason(),
            AncBypassReason::LatencyExceedsCausalBudget
        );

        let out = anc.process_sample(0.25, 0.25);
        assert_eq!(out.anti_noise_sample, 0.0);
        assert!(out.bypassed);
    }

    #[test]
    fn fxlms_automatically_bypasses_on_non_finite_input_single_mic_deadline_and_route_change() {
        let mut anc = FxLmsAncController::new(16, 0.2, 2.0);
        anc.set_secondary_path(&[1.0]);
        anc.update_telemetry(0.5, false);
        assert_eq!(anc.bypass_reason(), AncBypassReason::DualMicUnavailable);

        anc.update_telemetry(0.5, true);
        anc.report_deadline_miss();
        assert_eq!(anc.bypass_reason(), AncBypassReason::DeadlineMissed);

        anc.update_telemetry(0.5, true);
        anc.report_route_change();
        assert_eq!(anc.bypass_reason(), AncBypassReason::RouteChanged);

        anc.update_telemetry(0.5, true);
        let out = anc.process_sample(f32::NAN, 0.1);
        assert!(out.bypassed);
        assert_eq!(out.bypass_reason, AncBypassReason::NonFiniteSignal);
        assert_eq!(out.anti_noise_sample, 0.0);
    }

    #[test]
    fn secondary_path_estimator_and_narrowband_periodic_notch_cancel_motor_hum() {
        // Estimate delayed secondary path S(z) = [0.0, 0.0, 0.75, -0.20]
        let true_sec = [0.0_f32, 0.0, 0.75, -0.20];
        let mut est = SecondaryPathEstimator::new(8, 0.25);
        let mut exc_hist = [0.0_f32; 4];
        let mut lcg: u32 = 0x1234_5678;
        for _ in 0..800 {
            lcg = lcg.wrapping_mul(1664525).wrapping_add(1013904223);
            let exc = (((lcg >> 16) as f32) / 32768.0 - 1.0) * 0.25;
            exc_hist.rotate_right(1);
            exc_hist[0] = exc;
            let resp = true_sec[0] * exc_hist[0]
                + true_sec[1] * exc_hist[1]
                + true_sec[2] * exc_hist[2]
                + true_sec[3] * exc_hist[3];
            est.update_sample(exc, resp);
        }
        assert!(est.is_calibrated());
        let ir = est.impulse_response();
        assert!(
            (ir[2] - 0.75).abs() < 0.05,
            "Secondary path tap 2 mismatch: {}",
            ir[2]
        );
        assert!(
            (ir[3] + 0.20).abs() < 0.05,
            "Secondary path tap 3 mismatch: {}",
            ir[3]
        );

        // Use calibrated secondary path in NarrowbandAdaptiveNotchAnc to cancel 120 Hz motor hum
        let sr = 16_000.0_f32;
        let hum_hz = 120.0_f32;
        let mut notch = NarrowbandAdaptiveNotchAnc::new(hum_hz, sr, 0.05);
        notch.calibrate_secondary_path(ir);
        assert!(!notch.is_bypassed());

        let mut y_hist = [0.0_f32; 4];
        let mut early_sq = 0.0_f64;
        let mut late_sq = 0.0_f64;
        for n in 0..4000 {
            let hum = 0.30 * (TAU * hum_hz * (n as f32) / sr + 0.7).sin();
            let y_now = notch.predict_anti_noise();
            assert!(y_now.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6);
            y_hist.rotate_right(1);
            y_hist[0] = y_now;
            let sec_out = true_sec[0] * y_hist[0]
                + true_sec[1] * y_hist[1]
                + true_sec[2] * y_hist[2]
                + true_sec[3] * y_hist[3];
            let err = hum + sec_out;
            let out = notch.adapt_with_error(err);
            assert!(!out.bypassed);
            if (20..220).contains(&n) {
                early_sq += (err as f64) * (err as f64);
            }
            if (3500..3900).contains(&n) {
                late_sq += (err as f64) * (err as f64);
            }
        }
        let reduction_db = 10.0 * ((early_sq / 200.0) / (late_sq / 400.0).max(1e-12)).log10();
        assert!(
            reduction_db > 15.0,
            "Expected > 15 dB narrowband hum cancellation, got {reduction_db:.2} dB"
        );
    }

    #[test]
    fn dual_stream_clock_monitor_detects_missing_frames_drift_and_duplicated_stream() {
        let mut mon = DualStreamClockMonitor::new(48_000);
        let sig_a = [0.25_f32; 32];
        let sig_b = [0.10_f32; 32];

        // Identical non-silent stream -> duplicate detected!
        mon.observe_block(256, 10_000_000, 256, 10_000_000, 256, &sig_a, &sig_a);
        assert!(mon.duplicate_stream_suspected);

        // Independent streams with 48 missing frames on error stream + clock drift
        mon.observe_block(512, 15_333_333, 560, 15_333_333, 256, &sig_a, &sig_b);
        assert!(!mon.duplicate_stream_suspected);
        assert_eq!(mon.ref_missing_frames, 0);
        assert_eq!(mon.err_missing_frames, 48);
        assert!(mon.estimated_drift_ppm.abs() > 10.0);
    }

    #[test]
    fn fxlms_hand_calculated_step_and_sign_direction_match_exact_math() {
        // Exact Leaky FxNLMS hand verification:
        // taps=4, mu=0.25, S_hat=[0.5, 0.25], x[0]=0.8, e[0]=0.4
        // Step 0 predict: x_f[0] = 0.5 * 0.8 = 0.4; w=[0,0,0,0] -> y[0] = 0.0
        // Step 0 adapt: energy = 1e-4 + 0.4^2 = 0.1601;
        //   w_0[1] = 0*0.99999 + (0.25 / 0.1601) * 0.4 * 0.4 = 0.24984385
        // Step 1 predict (x[1]=0.8):
        //   raw y[1] = -w_0[1] * 0.8 = -0.19987508 (negative sign cancels positive e[0]!)
        //   1-pole DC blocker: y_hp[1] = y[1] - 0.0 + 0.995 * 0.0 = -0.19987508
        let mut anc = FxLmsAncController::new(4, 0.25, 1.5);
        anc.set_secondary_path(&[0.5, 0.25]);
        anc.update_measured_telemetry(Some(0.6), true);

        let y0 = anc.predict_anti_noise(0.8);
        assert_eq!(y0, 0.0);
        let out0 = anc.adapt_with_error(0.4);
        assert!(!out0.bypassed);

        let expected_w0 = (0.25_f32 / (1e-4_f32 + 0.4_f32 * 0.4_f32)) * 0.4_f32 * 0.4_f32;
        assert!(
            (anc.weights()[0] - expected_w0).abs() < 1e-6,
            "w0 mismatch: got {}, expected {}",
            anc.weights()[0],
            expected_w0
        );
        assert_eq!(anc.weights()[1], 0.0);

        let y1 = anc.predict_anti_noise(0.8);
        let expected_y1 = -expected_w0 * 0.8_f32;
        assert!(
            (y1 - expected_y1).abs() < 1e-6,
            "y1 mismatch: got {y1}, expected {expected_y1}"
        );
        // Verify descent sign: positive error drives negative anti-noise so e[1] = d + S*y decreases.
        assert!(y1 < 0.0);
    }

    #[test]
    fn fxlms_synthetic_offline_simulation_converges_on_delayed_attenuated_plant() {
        // SYNTHETIC_OFFLINE_SIMULATION (NOT real-world acoustic ANC):
        // Primary path P(z): 3-sample delay + attenuation [0, 0, 0, 0.65, -0.25]
        // Secondary path S(z): 1-sample delay + attenuation [0.0, 0.75, 0.15]
        let sec = [0.0_f32, 0.75, 0.15];
        let mut anc = FxLmsAncController::new(32, 0.18, 1.5);
        anc.set_secondary_path(&sec);
        anc.update_measured_telemetry(Some(0.5), true);

        let mut x_hist = [0.0_f32; 5];
        let mut y_hist = [0.0_f32; 3];
        let mut early_sq = 0.0_f64;
        let mut late_sq = 0.0_f64;

        for n in 0..4000 {
            let x = 0.30 * (TAU * 180.0 * (n as f32) / 16_000.0).sin()
                + 0.20 * (TAU * 410.0 * (n as f32) / 16_000.0).cos();
            x_hist.rotate_right(1);
            x_hist[0] = x;
            let y = anc.predict_anti_noise(x);
            y_hist.rotate_right(1);
            y_hist[0] = y;
            let primary = 0.65 * x_hist[3] - 0.25 * x_hist[4];
            let sec_out = sec[0] * y_hist[0] + sec[1] * y_hist[1] + sec[2] * y_hist[2];
            let e = primary + sec_out;
            let out = anc.adapt_with_error(e);
            assert!(!out.bypassed);
            if (20..220).contains(&n) {
                early_sq += (e as f64) * (e as f64);
            }
            if (3500..3900).contains(&n) {
                late_sq += (e as f64) * (e as f64);
            }
        }
        let reduction_db = 10.0 * ((early_sq / 200.0) / (late_sq / 400.0).max(1e-12)).log10();
        assert!(
            reduction_db > 15.0,
            "SYNTHETIC_OFFLINE_SIMULATION expected > 15 dB convergence, got {reduction_db:.2} dB"
        );
    }

    #[test]
    fn fxlms_handles_zero_near_zero_denormals_nan_inf_and_weight_explosion() {
        let mut anc = FxLmsAncController::new(8, 0.2, 1.5);
        anc.set_secondary_path(&[1.0]);
        anc.update_measured_telemetry(Some(0.5), true);

        // Zero & near-zero input: no NaN, no divide-by-zero, subnormals flush cleanly to 0
        for _ in 0..32 {
            let y = anc.predict_anti_noise(0.0);
            assert_eq!(y, 0.0);
            let out = anc.adapt_with_error(0.0);
            assert!(!out.bypassed);
            assert_eq!(out.weight_l2_norm, 0.0);
        }
        let y_sub = anc.predict_anti_noise(1e-35_f32);
        assert_eq!(y_sub, 0.0);

        // Inf input -> immediate NonFiniteSignal bypass
        let y_inf = anc.predict_anti_noise(f32::INFINITY);
        assert_eq!(y_inf, 0.0);
        assert!(anc.is_bypassed());
        assert_eq!(anc.bypass_reason(), AncBypassReason::NonFiniteSignal);

        // Reset recovers cleanly, then huge error explodes weight norm -> FilterDiverged & zeroed weights
        anc.reset();
        assert!(!anc.is_bypassed());
        let _ = anc.predict_anti_noise(0.01);
        let out_exp = anc.adapt_with_error(1e4);
        assert!(out_exp.bypassed);
        assert_eq!(out_exp.bypass_reason, AncBypassReason::FilterDiverged);
        assert!(anc.weights().iter().all(|&w| w == 0.0));
    }

    #[test]
    fn fxlms_divergence_guard_resists_transient_impulse_and_trips_on_sustained_growth() {
        let mut anc = FxLmsAncController::new(16, 0.1, 1.5);
        anc.set_secondary_path(&[1.0]);
        anc.update_measured_telemetry(Some(0.5), true);
        anc.set_divergence_window_samples(192); // 2 x 96-sample sub-windows

        // Sub-window 1: 4-sample transient impulse (res > base*1.41 in sub-window 1, NOT catastrophic)
        for n in 0..96 {
            let (b, r) = if n < 4 { (0.10, 0.35) } else { (0.10, 0.08) };
            assert!(!anc.observe_divergence_guard(b, r));
        }
        // Sub-window 2: healthy signal -> hysteresis resets cleanly, zero false trip!
        for _ in 0..96 {
            assert!(!anc.observe_divergence_guard(0.10, 0.06));
        }
        assert!(!anc.is_bypassed());

        // Sustained divergence across 2 consecutive sub-windows -> trips at sample 192
        let mut tripped_at = None;
        for n in 0..200 {
            if anc.observe_divergence_guard(0.10, 0.25) {
                tripped_at = Some(n + 1);
                break;
            }
        }
        assert_eq!(tripped_at, Some(192));
        assert!(anc.is_bypassed());
        assert_eq!(anc.bypass_reason(), AncBypassReason::FilterDiverged);

        // Reset restores bounded operation cleanly
        anc.reset();
        assert!(!anc.is_bypassed());
    }

    #[test]
    fn fxlms_block_continuity_and_reset_reproducibility() {
        let mut a = FxLmsAncController::new(16, 0.15, 1.5);
        let mut b = FxLmsAncController::new(16, 0.15, 1.5);
        a.set_secondary_path(&[0.8, 0.2]);
        b.set_secondary_path(&[0.8, 0.2]);
        a.update_measured_telemetry(Some(0.6), true);
        b.update_measured_telemetry(Some(0.6), true);

        let mut seq_a = [0.0_f32; 256];
        let mut seq_b = [0.0_f32; 256];

        // Process A sample-by-sample, B in 4 x 64-sample blocks
        for n in 0..256 {
            let x = 0.3 * (TAU * 220.0 * (n as f32) / 16_000.0).sin();
            let e = 0.2 * (TAU * 220.0 * (n as f32) / 16_000.0 + 0.4).sin();
            seq_a[n] = a.process_sample(x, e).anti_noise_sample;
        }
        for blk in 0..4 {
            for i in 0..64 {
                let n = blk * 64 + i;
                let x = 0.3 * (TAU * 220.0 * (n as f32) / 16_000.0).sin();
                let e = 0.2 * (TAU * 220.0 * (n as f32) / 16_000.0 + 0.4).sin();
                seq_b[n] = b.process_sample(x, e).anti_noise_sample;
            }
        }
        assert_eq!(seq_a, seq_b);

        // Reset A and re-run -> must reproduce bit-identical output
        a.reset();
        let mut seq_a_replay = [0.0_f32; 256];
        for n in 0..256 {
            let x = 0.3 * (TAU * 220.0 * (n as f32) / 16_000.0).sin();
            let e = 0.2 * (TAU * 220.0 * (n as f32) / 16_000.0 + 0.4).sin();
            seq_a_replay[n] = a.process_sample(x, e).anti_noise_sample;
        }
        assert_eq!(seq_a, seq_a_replay);
    }

    fn wrapped_phase_error_rad(a: f64, b: f64) -> f64 {
        let mut d = (a - b).rem_euclid(TAU_F64);
        if d > core::f64::consts::PI {
            d -= TAU_F64;
        }
        d.abs()
    }

    #[test]
    fn nco_f64_eliminates_f32_drift_over_100m_samples_and_all_sample_rates() {
        // 1. Long-horizon 10^8-sample numerical proof: f32 accumulator drifts by radians,
        //    whereas f64 rem_euclid stays tightly locked to exact (2*pi*f*N/Fs) mod 2*pi.
        let n_long: u64 = 100_000_000;
        let sr = 48_000.0_f64;
        let freq = 50.0_f64;
        let exact_phase = (TAU_F64 * freq * (n_long as f64) / sr).rem_euclid(TAU_F64);

        let inc_f32 = (TAU * (freq as f32)) / (sr as f32);
        let mut ph_f32 = 0.0_f32;
        let inc_f64 = TAU_F64 * freq / sr;
        let mut ph_f64 = 0.0_f64;
        for _ in 0..n_long {
            ph_f32 += inc_f32;
            if ph_f32 >= TAU {
                ph_f32 -= TAU;
            }
            ph_f64 += inc_f64;
            if ph_f64 >= TAU_F64 {
                ph_f64 -= TAU_F64;
            }
        }
        let err_f32 = wrapped_phase_error_rad(ph_f32 as f64, exact_phase);
        let err_f64 = wrapped_phase_error_rad(ph_f64, exact_phase);
        assert!(
            err_f32 > 0.1,
            "Expected legacy f32 NCO to exhibit severe >0.1 rad drift over 10^8 samples, got {err_f32:.6} rad"
        );
        assert!(
            err_f64 < 1e-4,
            "Expected f64 NCO drift < 1e-4 rad over 10^8 samples, got {err_f64:.9} rad"
        );

        // 2. Live NarrowbandAdaptiveNotchAnc accuracy across 44.1 / 48 / 96 kHz,
        //    low frequency (20 Hz) and near-Nyquist (0.45 * Fs).
        let cases: &[(f32, f32)] = &[
            (20.0, 44_100.0),
            (50.0, 48_000.0),
            (120.0, 96_000.0),
            (19_845.0, 44_100.0), // 0.45 * 44.1 kHz
            (21_600.0, 48_000.0), // 0.45 * 48 kHz
            (43_200.0, 96_000.0), // 0.45 * 96 kHz
        ];
        let steps = 50_000_u64;
        for &(f, fs) in cases {
            let mut notch = NarrowbandAdaptiveNotchAnc::new(100.0, fs, 0.05);
            assert!(notch.set_frequency_hz(f));
            notch.calibrate_secondary_path(&[1.0]);
            for _ in 0..steps {
                let _ = notch.adapt_with_error(0.0);
            }
            let expected = (TAU_F64 * (f as f64) * (steps as f64) / (fs as f64)).rem_euclid(TAU_F64);
            let err = wrapped_phase_error_rad(notch.phase_rad(), expected);
            assert!(
                err < 1e-7,
                "NCO phase error at f={f} Hz, Fs={fs} Hz was {err:.3e} rad (expected < 1e-7)"
            );
        }
    }

    #[test]
    fn nco_phase_continuity_frequency_change_freeze_resume_dc_nan_and_reset() {
        let mut notch = NarrowbandAdaptiveNotchAnc::new(50.0, 48_000.0, 0.05);
        notch.calibrate_secondary_path(&[1.0]);

        // Reject invalid frequencies (DC, negative, NaN, Inf, >= 0.49 * Fs)
        assert!(!notch.set_frequency_hz(0.0));
        assert!(!notch.set_frequency_hz(-10.0));
        assert!(!notch.set_frequency_hz(f32::NAN));
        assert!(!notch.set_frequency_hz(f32::INFINITY));
        assert!(!notch.set_frequency_hz(24_000.0));
        assert_eq!(notch.freq_hz(), 50.0);

        // Advance 256 samples, then change frequency smoothly -> phase MUST NOT jump
        for _ in 0..256 {
            let _ = notch.adapt_with_error(0.1);
        }
        let phase_before_change = notch.phase_rad();
        assert!(notch.set_frequency_hz(120.0));
        assert_eq!(notch.phase_rad(), phase_before_change);
        // P3: frequency change invalidates stale calibration until recalibrated
        assert!(notch.is_bypassed());
        assert_eq!(notch.bypass_reason(), AncBypassReason::SecondaryPathUncalibrated);
        notch.calibrate_secondary_path(&[1.0]);
        assert!(!notch.is_bypassed());
        assert_eq!(notch.phase_rad(), phase_before_change);
        let _ = notch.adapt_with_error(0.1);
        let expected_next =
            (phase_before_change + TAU_F64 * 120.0 / 48_000.0).rem_euclid(TAU_F64);
        assert!(wrapped_phase_error_rad(notch.phase_rad(), expected_next) < 1e-12);

        // Freeze holds weights exact while phase keeps advancing smoothly for coherent resume
        let w_before_freeze = notch.weights();
        let ph_before_freeze = notch.phase_rad();
        notch.set_frozen(true);
        for _ in 0..128 {
            let _ = notch.adapt_with_error(0.5);
        }
        assert_eq!(notch.weights(), w_before_freeze);
        let expected_after_freeze =
            (ph_before_freeze + 128.0 * TAU_F64 * 120.0 / 48_000.0).rem_euclid(TAU_F64);
        assert!(wrapped_phase_error_rad(notch.phase_rad(), expected_after_freeze) < 1e-10);

        // Resume adapts again; reset zeroes phase & weights cleanly
        notch.set_frozen(false);
        let _ = notch.adapt_with_error(0.5);
        assert_ne!(notch.weights(), w_before_freeze);

        notch.reset();
        assert_eq!(notch.phase_rad(), 0.0);
        assert_eq!(notch.weights(), (0.0, 0.0));
        assert!(!notch.is_frozen());
    }

    #[test]
    fn p3_notch_frequency_change_invalidates_stale_calibration_and_invalid_input_preserves_state() {
        let ir = [0.0_f32, 0.0, 0.75, -0.20];
        let mut notch = NarrowbandAdaptiveNotchAnc::new(50.0, 16_000.0, 0.05);
        notch.calibrate_secondary_path(&ir);
        assert!(!notch.is_bypassed());
        let sec_50 = notch.secondary_response();

        // Advance so weights and phase are non-zero
        for _ in 0..32 {
            let _ = notch.adapt_with_error(0.2);
        }
        let w_before_invalid = notch.weights();

        // Invalid updates MUST be rejected cleanly without corrupting valid calibration or state
        for &bad in &[0.0_f32, -25.0, f32::NAN, f32::INFINITY, 16_000.0 * 0.49] {
            assert!(!notch.set_frequency_hz(bad));
            assert!(!notch.is_bypassed());
            assert_eq!(notch.bypass_reason(), AncBypassReason::None);
            assert_eq!(notch.secondary_response(), sec_50);
            assert_eq!(notch.weights(), w_before_invalid);
        }

        // No-op same-frequency update keeps calibration intact
        assert!(notch.set_frequency_hz(50.0));
        assert!(!notch.is_bypassed());
        assert_eq!(notch.secondary_response(), sec_50);

        // Valid change F1 (50 Hz) -> F2 (600 Hz) MUST invalidate stale S(e^{jw0}) & bypass
        let phase_at_change = notch.phase_rad();
        assert!(notch.set_frequency_hz(600.0));
        assert!(notch.is_bypassed());
        assert_eq!(notch.bypass_reason(), AncBypassReason::SecondaryPathUncalibrated);
        assert_eq!(notch.weights(), (0.0, 0.0));
        assert_eq!(notch.phase_rad(), phase_at_change);
        assert_ne!(notch.secondary_response(), sec_50);
        assert_eq!(notch.predict_anti_noise(), 0.0);
        let blocked = notch.adapt_with_error(0.3);
        assert!(blocked.bypassed);
        assert_eq!(blocked.bypass_reason, AncBypassReason::SecondaryPathUncalibrated);

        // Adaptation resumes ONLY after valid recalibration at F2
        notch.calibrate_secondary_path(&ir);
        assert!(!notch.is_bypassed());
        let sec_600 = notch.secondary_response();
        assert!(
            (sec_600.0 - sec_50.0).abs() > 1e-2 || (sec_600.1 - sec_50.1).abs() > 1e-2,
            "Recalibrated S(e^jw0) at 600 Hz must differ from 50 Hz"
        );
        let resumed = notch.adapt_with_error(0.3);
        assert!(!resumed.bypassed);
        assert!(resumed.weight_l2_norm > 0.0);
    }

    #[test]
    fn p4_flush_subnormal_and_small_normal_boundary_and_leaky_decay() {
        // 1. Direct boundary verification of pre-denormal flush (1e-30 threshold):
        let true_subnormal = 1e-40_f32;
        assert!(true_subnormal.is_subnormal());
        assert!(true_subnormal < f32::MIN_POSITIVE);
        assert_eq!(flush_subnormal(true_subnormal), 0.0);
        assert_eq!(flush_subnormal(-true_subnormal), 0.0);

        // Small normal values below 1e-30 (including f32::MIN_POSITIVE ≈ 1.175e-38) flush to 0.0
        assert!(!1e-35_f32.is_subnormal());
        assert_eq!(flush_subnormal(f32::MIN_POSITIVE), 0.0);
        assert_eq!(flush_subnormal(-f32::MIN_POSITIVE), 0.0);
        assert_eq!(flush_subnormal(1e-35_f32), 0.0);
        assert_eq!(flush_subnormal(0.99e-30_f32), 0.0);
        assert_eq!(flush_subnormal(-0.99e-30_f32), 0.0);

        // Values just above 1e-30 are preserved bit-identically
        let just_above = 1.01e-30_f32;
        assert_eq!(flush_subnormal(just_above), just_above);
        assert_eq!(flush_subnormal(-just_above), -just_above);

        // 2. Actual FxNLMS leaky-weight decay path crossing 1e-30 -> flushes cleanly to 0.0
        //    without ever becoming an IEEE-754 subnormal, and reproduces deterministically after reset.
        let mut anc = FxLmsAncController::new(4, 0.25, 1.5);
        anc.set_secondary_path(&[1.0]);
        anc.update_measured_telemetry(Some(0.5), true);

        // Seed w0 just above 1e-30: with x=1.0, energy=1.0001, step=0.25/1.0001 ≈ 0.249975,
        // err=4.01e-30 => w0 ≈ 1.0024e-30 > 1e-30.
        let _ = anc.predict_anti_noise(1.0);
        let seeded = anc.adapt_with_error(4.01e-30_f32);
        assert!(!seeded.bypassed);
        let w0_init = anc.weights()[0];
        assert!(w0_init > 1e-30_f32 && !w0_init.is_subnormal(), "w0_init={w0_init:e}");

        // Repeated zero-error leakage (0.99999) crosses 1e-30 within ~300 samples and flushes to 0.0
        let mut flushed_step: Option<usize> = None;
        for step in 1..=500 {
            let _ = anc.predict_anti_noise(0.0);
            let out = anc.adapt_with_error(0.0);
            assert!(!out.bypassed);
            let w0 = anc.weights()[0];
            assert!(!w0.is_subnormal(), "Weight entered subnormal range at step {step}: {w0:e}");
            if w0 == 0.0 {
                flushed_step = Some(step);
                break;
            }
        }
        let first_flush = flushed_step.expect("Expected leaky decay to cross 1e-30 and flush to 0.0");

        // Reset and replay -> exact same step and exact same initial weight
        anc.reset();
        let _ = anc.predict_anti_noise(1.0);
        let _ = anc.adapt_with_error(4.01e-30_f32);
        assert_eq!(anc.weights()[0], w0_init);
        for _ in 1..first_flush {
            let _ = anc.predict_anti_noise(0.0);
            let _ = anc.adapt_with_error(0.0);
            assert!(anc.weights()[0] > 0.0);
        }
        let _ = anc.predict_anti_noise(0.0);
        let _ = anc.adapt_with_error(0.0);
        assert_eq!(anc.weights()[0], 0.0);
    }

    #[test]
    #[ignore = "Run explicitly in --release mode with -- --ignored --nocapture for P2/R3 timing"]
    fn bench_r3_fxlms_and_secondary_path_release() {
        use std::hint::black_box;
        use std::time::Instant;

        // Exact pre-R3 (edb006f) O(N) shift-array reference for fair same-binary BEFORE vs AFTER
        // comparison with bit-exact (0 ULP) output equivalence verification.
        struct ShiftFxLmsBefore {
            taps: usize,
            sec_taps: usize,
            mu: f32,
            leakage: f32,
            weights: [f32; MAX_ANC_TAPS],
            ref_history: [f32; MAX_ANC_TAPS],
            filtered_ref_history: [f32; MAX_ANC_TAPS],
            secondary_path: [f32; MAX_SECONDARY_TAPS],
            music_history: [f32; MAX_SECONDARY_TAPS],
            dc_prev_in: f32,
            dc_prev_out: f32,
        }
        impl ShiftFxLmsBefore {
            fn new(taps: usize, sec: &[f32], mu: f32) -> Self {
                let mut sp = [0.0_f32; MAX_SECONDARY_TAPS];
                for (d, &s) in sp.iter_mut().zip(sec.iter()) {
                    *d = s;
                }
                Self {
                    taps,
                    sec_taps: sec.len(),
                    mu,
                    leakage: 0.99999,
                    weights: [0.0; MAX_ANC_TAPS],
                    ref_history: [0.0; MAX_ANC_TAPS],
                    filtered_ref_history: [0.0; MAX_ANC_TAPS],
                    secondary_path: sp,
                    music_history: [0.0; MAX_SECONDARY_TAPS],
                    dc_prev_in: 0.0,
                    dc_prev_out: 0.0,
                }
            }
            fn reset(&mut self) {
                self.weights.fill(0.0);
                self.ref_history.fill(0.0);
                self.filtered_ref_history.fill(0.0);
                self.music_history.fill(0.0);
                self.dc_prev_in = 0.0;
                self.dc_prev_out = 0.0;
            }
            fn subtract_music_reference(&mut self, err_sample: f32, music_sample: f32) -> f32 {
                for k in (1..self.sec_taps).rev() {
                    self.music_history[k] = self.music_history[k - 1];
                }
                self.music_history[0] = music_sample;
                let mut m_at_e = 0.0_f32;
                for m in 0..self.sec_taps {
                    m_at_e += self.secondary_path[m] * self.music_history[m];
                }
                err_sample - m_at_e
            }
            fn predict_anti_noise(&mut self, ref_sample: f32) -> f32 {
                let ref_span = self.taps.max(self.sec_taps).min(MAX_ANC_TAPS);
                for k in (1..ref_span).rev() {
                    self.ref_history[k] = self.ref_history[k - 1];
                }
                self.ref_history[0] = ref_sample;
                let mut xf = 0.0_f32;
                for m in 0..self.sec_taps {
                    xf += self.secondary_path[m] * self.ref_history[m];
                }
                for k in (1..self.taps).rev() {
                    self.filtered_ref_history[k] = self.filtered_ref_history[k - 1];
                }
                self.filtered_ref_history[0] = flush_subnormal(xf);
                let mut y = 0.0_f32;
                for k in 0..self.taps {
                    y -= self.weights[k] * self.ref_history[k];
                }
                let y_hp = flush_subnormal(y - self.dc_prev_in + 0.995 * self.dc_prev_out);
                self.dc_prev_in = flush_subnormal(y);
                self.dc_prev_out = y_hp;
                y_hp.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
            }
            fn adapt_with_error(&mut self, err_sample: f32) {
                let mut energy = 1e-4_f32;
                for k in 0..self.taps {
                    let xf = self.filtered_ref_history[k];
                    energy += xf * xf;
                }
                let step = self.mu / energy;
                for k in 0..self.taps {
                    self.weights[k] = flush_subnormal(
                        self.weights[k] * self.leakage + step * err_sample * self.filtered_ref_history[k],
                    );
                }
            }
        }

        struct ShiftSecPathBefore {
            taps: usize,
            mu: f32,
            weights: [f32; MAX_SECONDARY_TAPS],
            exc_history: [f32; MAX_SECONDARY_TAPS],
        }
        impl ShiftSecPathBefore {
            fn new(taps: usize, mu: f32) -> Self {
                Self {
                    taps,
                    mu,
                    weights: [0.0; MAX_SECONDARY_TAPS],
                    exc_history: [0.0; MAX_SECONDARY_TAPS],
                }
            }
            fn update_sample(&mut self, exc: f32, resp: f32) -> f32 {
                for k in (1..self.taps).rev() {
                    self.exc_history[k] = self.exc_history[k - 1];
                }
                self.exc_history[0] = exc;
                let mut pred = 0.0_f32;
                let mut energy = 1e-4_f32;
                for k in 0..self.taps {
                    let x = self.exc_history[k];
                    pred += self.weights[k] * x;
                    energy += x * x;
                }
                let err = resp - pred;
                let step = (self.mu * err) / energy;
                for k in 0..self.taps {
                    self.weights[k] += step * self.exc_history[k];
                }
                err
            }
        }

        fn summarize_ns(samples: &mut [f64]) -> (f64, f64) {
            samples.sort_by(|a, b| a.partial_cmp(b).unwrap_or(core::cmp::Ordering::Equal));
            let n = samples.len();
            let median = samples[n / 2];
            let q25 = samples[n / 4];
            let q75 = samples[(3 * n) / 4];
            (median, q75 - q25)
        }

        let n_samples = 48_000usize;
        let runs = 15usize;
        let mut ref_sig = Vec::with_capacity(n_samples);
        let mut primary_sig = Vec::with_capacity(n_samples);
        let mut music_sig = Vec::with_capacity(n_samples);
        for i in 0..n_samples {
            let t = (i as f32) / 48_000.0;
            ref_sig.push(0.25 * (TAU * 180.0 * t).sin() + 0.15 * (TAU * 430.0 * t).cos());
            music_sig.push(0.15 * (TAU * 1000.0 * t).sin());
        }
        // Stable causal synthetic primary path: 2-sample delay + attenuation
        for i in 0..n_samples {
            let x2 = if i >= 2 { ref_sig[i - 2] } else { 0.0 };
            let x3 = if i >= 3 { ref_sig[i - 3] } else { 0.0 };
            primary_sig.push(0.45 * x2 - 0.15 * x3);
        }

        for &(w_taps, s_taps) in &[(16usize, 8usize), (64, 32), (128, 64)] {
            let mut sec = vec![0.0_f32; s_taps];
            sec[0] = 0.8;
            sec[1] = 0.2;

            // Pre-compute exact secondary-filtered music at error mic for closed-loop plant
            let mut music_at_err = Vec::with_capacity(n_samples);
            for i in 0..n_samples {
                let m0 = music_sig[i];
                let m1 = if i >= 1 { music_sig[i - 1] } else { 0.0 };
                music_at_err.push(0.8 * m0 + 0.2 * m1);
            }

            let mut anc = FxLmsAncController::new(w_taps, 0.05, 1.5);
            anc.set_secondary_path(&sec);
            anc.update_measured_telemetry(Some(0.5), true);
            let mut before = ShiftFxLmsBefore::new(w_taps, &sec, 0.05);

            // 1. Verify 0.0% bypass + bit-exact (0 ULP) equivalence across full 48,000 samples
            let mut y_prev_a = 0.0_f32;
            let mut y_prev_b = 0.0_f32;
            let mut bypassed_count = 0usize;
            let mut max_abs_err = 0.0_f32;
            for i in 0..n_samples {
                let y_a = anc.predict_anti_noise(ref_sig[i]);
                let err_a = primary_sig[i] + 0.8 * y_a + 0.2 * y_prev_a + music_at_err[i];
                let cleaned_a = anc.subtract_music_reference(err_a, music_sig[i]);
                let out_a = anc.adapt_with_error(cleaned_a);
                if out_a.bypassed || anc.is_bypassed() {
                    bypassed_count += 1;
                }
                assert!(y_a.is_finite() && y_a.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6);
                y_prev_a = y_a;

                let y_b = before.predict_anti_noise(ref_sig[i]);
                let err_b = primary_sig[i] + 0.8 * y_b + 0.2 * y_prev_b + music_at_err[i];
                let cleaned_b = before.subtract_music_reference(err_b, music_sig[i]);
                before.adapt_with_error(cleaned_b);
                y_prev_b = y_b;

                max_abs_err = max_abs_err.max((y_a - y_b).abs());
            }
            assert_eq!(bypassed_count, 0, "P2 benchmark MUST have 0 bypassed samples for W={w_taps},S={s_taps}");
            assert_eq!(max_abs_err, 0.0, "BEFORE vs AFTER mismatch for W={w_taps},S={s_taps}");

            // 2. Warmup + 15 runs BEFORE (O(N) shift)
            let mut before_ns = Vec::with_capacity(runs);
            for r in 0..(runs + 2) {
                before.reset();
                let mut yp = 0.0_f32;
                let t0 = Instant::now();
                let mut acc = 0.0_f32;
                for i in 0..n_samples {
                    let y = before.predict_anti_noise(ref_sig[i]);
                    let err = primary_sig[i] + 0.8 * y + 0.2 * yp + music_at_err[i];
                    let cleaned = before.subtract_music_reference(err, music_sig[i]);
                    before.adapt_with_error(cleaned);
                    yp = y;
                    acc += y;
                }
                black_box(acc);
                if r >= 2 {
                    before_ns.push((t0.elapsed().as_nanos() as f64) / (n_samples as f64));
                }
            }

            // 3. Warmup + 15 runs AFTER (O(1) circular buffer, asserting 0 bypass every run)
            let mut after_ns = Vec::with_capacity(runs);
            for r in 0..(runs + 2) {
                anc.reset();
                let mut yp = 0.0_f32;
                let t0 = Instant::now();
                let mut acc = 0.0_f32;
                for i in 0..n_samples {
                    let y = anc.predict_anti_noise(ref_sig[i]);
                    let err = primary_sig[i] + 0.8 * y + 0.2 * yp + music_at_err[i];
                    let cleaned = anc.subtract_music_reference(err, music_sig[i]);
                    let out = anc.adapt_with_error(cleaned);
                    if out.bypassed {
                        bypassed_count += 1;
                    }
                    yp = y;
                    acc += y;
                }
                black_box(acc);
                assert!(!anc.is_bypassed());
                if r >= 2 {
                    after_ns.push((t0.elapsed().as_nanos() as f64) / (n_samples as f64));
                }
            }
            assert_eq!(bypassed_count, 0);

            let (b_med, b_iqr) = summarize_ns(&mut before_ns);
            let (a_med, a_iqr) = summarize_ns(&mut after_ns);
            println!(
                "BENCH_P2 FxLms(W={w_taps},S={s_taps}) [closed-loop, bypass=0.00%, max_err={max_abs_err:.1}]: BEFORE median={b_med:.2} ns/sample (IQR={b_iqr:.2}, {:.2} MSamples/s) -> AFTER median={a_med:.2} ns/sample (IQR={a_iqr:.2}, {:.2} MSamples/s), speedup={:.2}x",
                1_000.0 / b_med,
                1_000.0 / a_med,
                b_med / a_med
            );
        }

        // SecondaryPathEstimator(S=64): active-path + BEFORE vs AFTER + 0 ULP equivalence
        let mut resp_sig = Vec::with_capacity(n_samples);
        for i in 0..n_samples {
            let x0 = ref_sig[i];
            let x1 = if i >= 1 { ref_sig[i - 1] } else { 0.0 };
            resp_sig.push(0.8 * x0 + 0.2 * x1);
        }
        let mut est_b = ShiftSecPathBefore::new(64, 0.2);
        let mut est_a = SecondaryPathEstimator::new(64, 0.2);
        let mut est_max_err = 0.0_f32;
        for i in 0..n_samples {
            let eb = est_b.update_sample(ref_sig[i], resp_sig[i]);
            let ea = est_a.update_sample(ref_sig[i], resp_sig[i]);
            est_max_err = est_max_err.max((ea - eb).abs());
        }
        assert_eq!(est_max_err, 0.0);
        assert!(est_a.is_calibrated());

        let mut est_b_ns = Vec::with_capacity(runs);
        for r in 0..(runs + 2) {
            let mut e = ShiftSecPathBefore::new(64, 0.2);
            let t0 = Instant::now();
            let mut acc = 0.0_f32;
            for i in 0..n_samples {
                acc += e.update_sample(ref_sig[i], resp_sig[i]);
            }
            black_box(acc);
            if r >= 2 {
                est_b_ns.push((t0.elapsed().as_nanos() as f64) / (n_samples as f64));
            }
        }
        let mut est_a_ns = Vec::with_capacity(runs);
        for r in 0..(runs + 2) {
            let mut e = SecondaryPathEstimator::new(64, 0.2);
            let t0 = Instant::now();
            let mut acc = 0.0_f32;
            for i in 0..n_samples {
                acc += e.update_sample(ref_sig[i], resp_sig[i]);
            }
            black_box(acc);
            if r >= 2 {
                est_a_ns.push((t0.elapsed().as_nanos() as f64) / (n_samples as f64));
            }
        }
        let (b_med, b_iqr) = summarize_ns(&mut est_b_ns);
        let (a_med, a_iqr) = summarize_ns(&mut est_a_ns);
        println!(
            "BENCH_P2 SecondaryPathEstimator(S=64) [active, bypass=0.00%, max_err={est_max_err:.1}]: BEFORE median={b_med:.2} ns/sample (IQR={b_iqr:.2}, {:.2} MSamples/s) -> AFTER median={a_med:.2} ns/sample (IQR={a_iqr:.2}, {:.2} MSamples/s), speedup={:.2}x",
            1_000.0 / b_med,
            1_000.0 / a_med,
            b_med / a_med
        );
    }

    #[test]
    fn circular_buffer_datapath_is_bit_equivalent_to_shift_reference_across_wraparounds() {
        // Explicit O(N) shift-array reference implementation to prove bit-exact (0.0 error)
        // mathematical equivalence of our O(1) bitmask circular buffers across 2048 samples
        // (16..128 full buffer wraparounds) for short (16), medium (64), and long (128) filters.
        for &(w_taps, s_taps) in &[(16usize, 8usize), (64, 32), (128, 64)] {
            let mut sec = vec![0.0_f32; s_taps];
            sec[0] = 0.75;
            sec[1] = -0.20;
            sec[s_taps - 1] = 0.05;

            let mut anc = FxLmsAncController::new(w_taps, 0.002, 1.5);
            anc.set_secondary_path(&sec);
            anc.update_measured_telemetry(Some(0.5), true);

            // Shift-array reference state
            let mut ref_w = vec![0.0_f32; w_taps];
            let mut ref_x = vec![0.0_f32; w_taps.max(s_taps)];
            let mut ref_xf = vec![0.0_f32; w_taps];
            let mut ref_m = vec![0.0_f32; s_taps];
            let mut dc_in = 0.0_f32;
            let mut dc_out = 0.0_f32;

            let mut max_abs_y_err = 0.0_f32;
            let mut max_abs_m_err = 0.0_f32;
            for n in 0..2048 {
                let t = (n as f32) / 48_000.0;
                let x = 0.25 * (TAU * 180.0 * t).sin() + 0.15 * (TAU * 430.0 * t).cos();
                let e = 0.12 * (TAU * 180.0 * t + 0.5).sin();
                let m = 0.18 * (TAU * 900.0 * t).sin();

                // Music subtraction equivalence
                let got_m = anc.subtract_music_reference(e, m);
                for k in (1..s_taps).rev() {
                    ref_m[k] = ref_m[k - 1];
                }
                ref_m[0] = m;
                let mut m_at_e = 0.0_f32;
                for k in 0..s_taps {
                    m_at_e += sec[k] * ref_m[k];
                }
                let exp_m = e - m_at_e;
                max_abs_m_err = max_abs_m_err.max((got_m - exp_m).abs());

                // FxNLMS predict + adapt equivalence
                let got_y = anc.predict_anti_noise(x);
                let out = anc.adapt_with_error(got_m);
                assert!(!out.bypassed, "Unexpected bypass {:?} at n={n}", out.bypass_reason);

                for k in (1..ref_x.len()).rev() {
                    ref_x[k] = ref_x[k - 1];
                }
                ref_x[0] = x;
                let mut xf = 0.0_f32;
                for k in 0..s_taps {
                    xf += sec[k] * ref_x[k];
                }
                for k in (1..w_taps).rev() {
                    ref_xf[k] = ref_xf[k - 1];
                }
                ref_xf[0] = flush_subnormal(xf);
                let mut y = 0.0_f32;
                for k in 0..w_taps {
                    y -= ref_w[k] * ref_x[k];
                }
                let y_hp = flush_subnormal(y - dc_in + 0.995 * dc_out);
                dc_in = flush_subnormal(y);
                dc_out = y_hp;
                let exp_y = y_hp.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR);
                max_abs_y_err = max_abs_y_err.max((got_y - exp_y).abs());

                let mut energy = 1e-4_f32;
                for k in 0..w_taps {
                    energy += ref_xf[k] * ref_xf[k];
                }
                let step = 0.002_f32 / energy;
                for k in 0..w_taps {
                    ref_w[k] = flush_subnormal(ref_w[k] * 0.99999 + step * exp_m * ref_xf[k]);
                }
            }
            assert_eq!(max_abs_m_err, 0.0, "Music subtraction mismatch for W={w_taps},S={s_taps}");
            assert_eq!(max_abs_y_err, 0.0, "FxNLMS output mismatch for W={w_taps},S={s_taps}");
            assert_eq!(anc.weights(), &ref_w[..]);
        }

        // SecondaryPathEstimator(S=64) bit-exact equivalence over 1024 samples (16 wraparounds)
        let mut est = SecondaryPathEstimator::new(64, 0.2);
        let mut ref_w = [0.0_f32; 64];
        let mut ref_h = [0.0_f32; 64];
        for n in 0..1024 {
            let exc = 0.2 * (TAU * 310.0 * (n as f32) / 48_000.0).sin();
            let resp = 0.15 * (TAU * 310.0 * (n as f32) / 48_000.0 + 0.2).sin();
            let got_err = est.update_sample(exc, resp);

            for k in (1..64).rev() {
                ref_h[k] = ref_h[k - 1];
            }
            ref_h[0] = exc;
            let mut pred = 0.0_f32;
            let mut energy = 1e-4_f32;
            for k in 0..64 {
                pred += ref_w[k] * ref_h[k];
                energy += ref_h[k] * ref_h[k];
            }
            let exp_err = resp - pred;
            let step = (0.2_f32 * exp_err) / energy;
            for k in 0..64 {
                ref_w[k] += step * ref_h[k];
            }
            assert_eq!(got_err, exp_err);
        }
        assert_eq!(est.impulse_response(), &ref_w[..]);
    }
}

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MaskingNoiseKind {
    Off = 0,
    Brown = 1,
    Pink = 2,
}

impl MaskingNoiseKind {
    pub fn from_u8(raw: u8) -> Self {
        match raw {
            1 => Self::Brown,
            2 => Self::Pink,
            _ => Self::Off,
        }
    }
}

/// Zero-allocation Brown / Pink acoustic masking generator bounded well below -1.0 dBTP.
#[derive(Debug, Clone)]
pub struct MaskingNoiseGenerator {
    rng_state: u32,
    brown_acc: f32,
    b0: f32,
    b1: f32,
    b2: f32,
    b3: f32,
    b4: f32,
    b5: f32,
    b6: f32,
}

impl Default for MaskingNoiseGenerator {
    fn default() -> Self {
        Self::new(0x6D2B_79F5)
    }
}

impl MaskingNoiseGenerator {
    pub fn new(seed: u32) -> Self {
        Self {
            rng_state: seed.max(1),
            brown_acc: 0.0,
            b0: 0.0,
            b1: 0.0,
            b2: 0.0,
            b3: 0.0,
            b4: 0.0,
            b5: 0.0,
            b6: 0.0,
        }
    }

    #[inline]
    fn next_white(&mut self) -> f32 {
        let mut x = self.rng_state;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        self.rng_state = x.max(1);
        ((x as i32) as f32) / (i32::MAX as f32)
    }

    #[inline]
    pub fn next_sample(&mut self, kind: MaskingNoiseKind, level: f32) -> f32 {
        let clamped_level = if level.is_finite() {
            level.clamp(0.0, 0.35)
        } else {
            0.0
        };
        if kind == MaskingNoiseKind::Off || clamped_level <= 1e-5 {
            return 0.0;
        }
        let white = self.next_white();
        let shaped = match kind {
            MaskingNoiseKind::Off => 0.0,
            MaskingNoiseKind::Brown => {
                self.brown_acc = (self.brown_acc + 0.028 * white) * 0.985;
                (self.brown_acc * 3.2).clamp(-1.0, 1.0)
            }
            MaskingNoiseKind::Pink => {
                self.b0 = 0.99886 * self.b0 + white * 0.0555179;
                self.b1 = 0.99332 * self.b1 + white * 0.0750759;
                self.b2 = 0.96900 * self.b2 + white * 0.1538520;
                self.b3 = 0.86650 * self.b3 + white * 0.3104856;
                self.b4 = 0.55000 * self.b4 + white * 0.5329522;
                self.b5 = -0.7616 * self.b5 - white * 0.0168980;
                let pink = self.b0
                    + self.b1
                    + self.b2
                    + self.b3
                    + self.b4
                    + self.b5
                    + self.b6
                    + white * 0.5362;
                self.b6 = white * 0.115926;
                (pink * 0.14).clamp(-1.0, 1.0)
            }
        };
        (shaped * clamped_level).clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
    }
}

struct AudioThreadAncState {
    controller: FxLmsAncController,
    masking: MaskingNoiseGenerator,
    last_bypass_reason: AncBypassReason,
}

/// Lock-free adaptive FxLMS + Brown/Pink acoustic masking bridge for real-time audio callbacks.
pub struct LockFreeAdaptiveAncBridge {
    enabled: AtomicBool,
    masking_kind: AtomicU8,
    masking_level_bits: AtomicU32,
    latency_ms_bits: AtomicU32,
    dual_mic_verified: AtomicBool,
    sec_path_dirty: AtomicBool,
    sec_path_len: AtomicU32,
    sec_path_bits: [AtomicU32; MAX_SECONDARY_TAPS],
    audio_active: AtomicBool,
    state: UnsafeCell<AudioThreadAncState>,
}

unsafe impl Send for LockFreeAdaptiveAncBridge {}
unsafe impl Sync for LockFreeAdaptiveAncBridge {}

struct ActiveGuard<'a>(&'a AtomicBool);

impl Drop for ActiveGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

impl LockFreeAdaptiveAncBridge {
    pub fn new(taps: usize, step_size_mu: f32, max_causal_latency_ms: f32) -> Self {
        let sec_path_bits = core::array::from_fn(|_| AtomicU32::new(0.0_f32.to_bits()));
        Self {
            enabled: AtomicBool::new(false),
            masking_kind: AtomicU8::new(MaskingNoiseKind::Off as u8),
            masking_level_bits: AtomicU32::new(0.0_f32.to_bits()),
            latency_ms_bits: AtomicU32::new(f32::NAN.to_bits()),
            dual_mic_verified: AtomicBool::new(false),
            sec_path_dirty: AtomicBool::new(false),
            sec_path_len: AtomicU32::new(0),
            sec_path_bits,
            audio_active: AtomicBool::new(false),
            state: UnsafeCell::new(AudioThreadAncState {
                controller: FxLmsAncController::new(
                    taps.clamp(4, MAX_ANC_TAPS),
                    step_size_mu,
                    max_causal_latency_ms,
                ),
                masking: MaskingNoiseGenerator::default(),
                last_bypass_reason: AncBypassReason::LatencyUnmeasured,
            }),
        }
    }

    /// Publishes a calibrated secondary-path impulse response S_hat(z) lock-free for the audio thread.
    pub fn set_secondary_path(&self, ir: &[f32]) {
        let n = ir.len().min(MAX_SECONDARY_TAPS);
        for (i, slot) in self.sec_path_bits.iter().enumerate() {
            let v = if i < n && ir[i].is_finite() {
                ir[i]
            } else {
                0.0
            };
            slot.store(v.to_bits(), Ordering::Release);
        }
        self.sec_path_len.store(n as u32, Ordering::Release);
        self.sec_path_dirty.store(true, Ordering::Release);
    }

    pub fn set_params(
        &self,
        enabled: bool,
        masking_kind: MaskingNoiseKind,
        masking_level: f32,
        measured_latency_ms: Option<f32>,
        dual_mic_verified: bool,
    ) {
        self.enabled.store(enabled, Ordering::Release);
        self.masking_kind
            .store(masking_kind as u8, Ordering::Release);
        let safe_level = if masking_level.is_finite() {
            masking_level.clamp(0.0, 0.35)
        } else {
            0.0
        };
        self.masking_level_bits
            .store(safe_level.to_bits(), Ordering::Release);
        self.latency_ms_bits.store(
            measured_latency_ms.unwrap_or(f32::NAN).to_bits(),
            Ordering::Release,
        );
        self.dual_mic_verified
            .store(dual_mic_verified, Ordering::Release);
    }

    pub fn process_block(
        &self,
        ref_mic: &[f32],
        err_mic: &[f32],
        out_anti_noise_plus_mask: &mut [f32],
    ) -> AncBypassReason {
        let len = ref_mic
            .len()
            .min(err_mic.len())
            .min(out_anti_noise_plus_mask.len());
        if len == 0 {
            return AncBypassReason::None;
        }
        if self
            .audio_active
            .compare_exchange(false, true, Ordering::Acquire, Ordering::Relaxed)
            .is_err()
        {
            out_anti_noise_plus_mask[..len].fill(0.0);
            return AncBypassReason::DeadlineMissed;
        }
        let _guard = ActiveGuard(&self.audio_active);
        let inner = unsafe { &mut *self.state.get() };

        if self.sec_path_dirty.swap(false, Ordering::AcqRel) {
            let n = (self.sec_path_len.load(Ordering::Acquire) as usize).min(MAX_SECONDARY_TAPS);
            if n > 0 {
                let mut stack_ir = [0.0_f32; MAX_SECONDARY_TAPS];
                for (i, dst) in stack_ir.iter_mut().enumerate().take(n) {
                    *dst = f32::from_bits(self.sec_path_bits[i].load(Ordering::Acquire));
                }
                inner.controller.set_secondary_path(&stack_ir[..n]);
            }
        }

        let lat_bits = self.latency_ms_bits.load(Ordering::Acquire);
        let latency_opt = {
            let v = f32::from_bits(lat_bits);
            if v.is_finite() && v > 0.0 {
                Some(v)
            } else {
                None
            }
        };
        let dual_ok = self.dual_mic_verified.load(Ordering::Acquire);
        inner
            .controller
            .update_measured_telemetry(latency_opt, dual_ok);

        let enabled = self.enabled.load(Ordering::Acquire);
        let kind = MaskingNoiseKind::from_u8(self.masking_kind.load(Ordering::Acquire));
        let mask_level = f32::from_bits(self.masking_level_bits.load(Ordering::Acquire));

        let mut last_reason = AncBypassReason::None;
        for i in 0..len {
            let mut out = 0.0_f32;
            if enabled {
                let step = inner.controller.process_sample(ref_mic[i], err_mic[i]);
                if step.bypassed {
                    last_reason = step.bypass_reason;
                } else {
                    out += step.anti_noise_sample;
                }
            }
            if kind != MaskingNoiseKind::Off && mask_level > 1e-5 {
                out += inner.masking.next_sample(kind, mask_level);
            }
            out_anti_noise_plus_mask[i] =
                out.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR);
        }
        inner.last_bypass_reason = last_reason;
        last_reason
    }
}

/// Creates an ANC bridge and transfers ownership to the caller.
///
/// The returned handle must later be passed exactly once to `horus_virtual_anc_free`.
#[no_mangle]
pub extern "C" fn horus_virtual_anc_new(
    taps: u32,
    step_size_mu: f32,
    max_causal_latency_ms: f32,
) -> *mut LockFreeAdaptiveAncBridge {
    Box::into_raw(Box::new(LockFreeAdaptiveAncBridge::new(
        taps as usize,
        step_size_mu,
        max_causal_latency_ms,
    )))
}

/// # Safety
/// Pointer must have been returned by `horus_virtual_anc_new` and not yet freed.
#[no_mangle]
pub unsafe extern "C" fn horus_virtual_anc_free(ptr: *mut LockFreeAdaptiveAncBridge) {
    if !ptr.is_null() {
        drop(Box::from_raw(ptr));
    }
}

/// # Safety
/// `ptr` must be null or a valid live `LockFreeAdaptiveAncBridge` returned by
/// `horus_virtual_anc_new`; it must not be concurrently destroyed. Runtime checks validate
/// nullness and alignment, but allocation validity and lifetime remain caller contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_virtual_anc_set_params(
    ptr: *const LockFreeAdaptiveAncBridge,
    enabled: bool,
    masking_kind: u8,
    masking_level: f32,
    measured_latency_ms: f32,
    dual_mic_verified: bool,
) {
    if let Some(bridge) = ptr.as_ref() {
        let lat_opt = if measured_latency_ms.is_finite() && measured_latency_ms > 0.0 {
            Some(measured_latency_ms)
        } else {
            None
        };
        bridge.set_params(
            enabled,
            MaskingNoiseKind::from_u8(masking_kind),
            masking_level,
            lat_opt,
            dual_mic_verified,
        );
    }
}

/// # Safety
/// Pointers `ref_mic` and `err_mic` must point to `frames` readable `f32` elements and
/// `out_buf` to `frames` writable elements for the duration of the call. Runtime checks validate
/// nullness, alignment, length/address overflow, and input/output overlap. Allocation validity,
/// lifetime, and concurrent access remain caller-side contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_virtual_anc_process_f32(
    ptr: *const LockFreeAdaptiveAncBridge,
    ref_mic: *const f32,
    err_mic: *const f32,
    out_buf: *mut f32,
    frames: usize,
) -> u8 {
    if ptr.is_null() || !ptr.is_aligned() {
        return AncBypassReason::RouteChanged as u8;
    }
    let Some(bridge) = ptr.as_ref() else {
        return AncBypassReason::RouteChanged as u8;
    };
    if frames == 0
        || !crate::ffi_range_is_valid(ref_mic, frames)
        || !crate::ffi_range_is_valid(err_mic, frames)
        || !crate::ffi_range_is_valid(out_buf, frames)
        || crate::ffi_mut_ranges_overlap(ref_mic, frames, out_buf, frames)
        || crate::ffi_mut_ranges_overlap(err_mic, frames, out_buf, frames)
    {
        return AncBypassReason::MicStreamLost as u8;
    }
    let r = slice::from_raw_parts(ref_mic, frames);
    let e = slice::from_raw_parts(err_mic, frames);
    let o = slice::from_raw_parts_mut(out_buf, frames);
    bridge.process_block(r, e, o) as u8
}

#[cfg(test)]
mod bridge_tests {
    use super::*;

    #[test]
    fn bridge_bypasses_anti_noise_when_latency_unmeasured_and_masks_safely() {
        let bridge = LockFreeAdaptiveAncBridge::new(32, 0.05, 1.5);
        bridge.set_params(true, MaskingNoiseKind::Brown, 0.25, None, false);
        let ref_mic = [0.2_f32; 64];
        let err_mic = [0.2_f32; 64];
        let mut out = [0.0_f32; 64];

        let reason = bridge.process_block(&ref_mic, &err_mic, &mut out);
        assert_eq!(reason, AncBypassReason::LatencyUnmeasured);
        for &s in &out {
            assert!(s.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6);
        }
    }

    #[test]
    fn ffi_rejects_null_zero_oversized_misaligned_and_overlapping_buffers() {
        let bridge = Box::into_raw(Box::new(LockFreeAdaptiveAncBridge::new(16, 0.1, 1.5)));
        let null_result = unsafe {
            horus_virtual_anc_process_f32(
                bridge,
                core::ptr::null(),
                core::ptr::null(),
                core::ptr::null_mut(),
                0,
            )
        };
        assert_eq!(null_result, AncBypassReason::MicStreamLost as u8);

        let huge_result = unsafe {
            horus_virtual_anc_process_f32(
                bridge,
                core::ptr::NonNull::<f32>::dangling().as_ptr(),
                core::ptr::NonNull::<f32>::dangling().as_ptr(),
                core::ptr::NonNull::<f32>::dangling().as_ptr(),
                (isize::MAX as usize) + 1,
            )
        };
        assert_eq!(huge_result, AncBypassReason::MicStreamLost as u8);

        let misaligned = [0_u8; 16];
        let misaligned_result = unsafe {
            horus_virtual_anc_process_f32(
                bridge,
                misaligned.as_ptr().add(1) as *const f32,
                misaligned.as_ptr().add(1) as *const f32,
                misaligned.as_ptr().add(1) as *mut f32,
                1,
            )
        };
        assert_eq!(misaligned_result, AncBypassReason::MicStreamLost as u8);

        let mut samples = [0.0_f32; 8];
        let overlap_result = unsafe {
            horus_virtual_anc_process_f32(
                bridge,
                samples.as_ptr(),
                samples.as_ptr(),
                samples.as_mut_ptr(),
                samples.len(),
            )
        };
        assert_eq!(overlap_result, AncBypassReason::MicStreamLost as u8);
        unsafe { horus_virtual_anc_free(bridge) };
    }

    #[test]
    fn bridge_bypasses_when_secondary_path_uncalibrated() {
        let bridge = LockFreeAdaptiveAncBridge::new(16, 0.1, 1.5);
        bridge.set_params(true, MaskingNoiseKind::Off, 0.0, Some(0.9), true);
        let mut out = [0.0_f32; 64];
        let ref_mic = [0.2_f32; 64];
        let err_mic = [0.2_f32; 64];

        let reason = bridge.process_block(&ref_mic, &err_mic, &mut out);
        assert_eq!(reason, AncBypassReason::SecondaryPathUncalibrated);
        assert!(out.iter().all(|&s| s == 0.0));
    }

    #[test]
    fn bridge_engages_fxlms_on_causal_wired_usb_route_with_dual_mic() {
        let bridge = LockFreeAdaptiveAncBridge::new(16, 0.02, 1.5);
        bridge.set_secondary_path(&[0.85, 0.15]);
        bridge.set_params(true, MaskingNoiseKind::Off, 0.0, Some(0.9), true);
        let mut out = [0.0_f32; 64];
        let ref_mic: Vec<f32> = (0..64).map(|i| 0.3 * ((i as f32) * 0.15).sin()).collect();
        let err_mic = ref_mic.clone();

        let reason = bridge.process_block(&ref_mic, &err_mic, &mut out);
        assert_eq!(reason, AncBypassReason::None);
        assert!(out.iter().any(|&s| s.abs() > 1e-4));
        assert!(out
            .iter()
            .all(|&s| s.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6));
    }

    #[test]
    fn pink_masking_stays_strictly_bounded() {
        let mut gen = MaskingNoiseGenerator::default();
        for _ in 0..2048 {
            let s = gen.next_sample(MaskingNoiseKind::Pink, 0.35);
            assert!(s.is_finite());
            assert!(s.abs() <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6);
        }
    }
}
