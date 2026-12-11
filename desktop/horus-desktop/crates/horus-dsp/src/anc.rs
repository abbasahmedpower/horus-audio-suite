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

use core::f32::consts::TAU;

pub const MAX_ANC_TAPS: usize = 64;
pub const MAX_SECONDARY_TAPS: usize = 32;
/// Mandatory -1.0 dBTP ceiling (10^(-1/20) = 0.89125094).
pub const ANC_OUTPUT_LIMIT_LINEAR: f32 = 0.891_250_94;
pub const BROADBAND_CAUSAL_LIMIT_MS: f32 = 1.5;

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
    updates: u64,
}

impl SecondaryPathEstimator {
    pub fn new(taps: usize, mu: f32) -> Self {
        Self {
            taps: taps.clamp(2, MAX_SECONDARY_TAPS),
            mu: mu.clamp(1e-4, 0.5),
            weights: [0.0; MAX_SECONDARY_TAPS],
            exc_history: [0.0; MAX_SECONDARY_TAPS],
            updates: 0,
        }
    }

    pub fn update_sample(&mut self, excitation: f32, mic_response: f32) -> f32 {
        if !excitation.is_finite() || !mic_response.is_finite() {
            return 0.0;
        }
        for k in (1..self.taps).rev() {
            self.exc_history[k] = self.exc_history[k - 1];
        }
        self.exc_history[0] = excitation;

        let mut pred = 0.0_f32;
        let mut energy = 1e-4_f32;
        for k in 0..self.taps {
            let x = self.exc_history[k];
            pred += self.weights[k] * x;
            energy += x * x;
        }
        let err = mic_response - pred;
        let step = (self.mu * err) / energy;
        for k in 0..self.taps {
            self.weights[k] += step * self.exc_history[k];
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
    weights: [f32; MAX_ANC_TAPS],
    ref_history: [f32; MAX_ANC_TAPS],
    filtered_ref_history: [f32; MAX_ANC_TAPS],
    secondary_path: [f32; MAX_SECONDARY_TAPS],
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
            weights: [0.0_f32; MAX_ANC_TAPS],
            ref_history: [0.0_f32; MAX_ANC_TAPS],
            filtered_ref_history: [0.0_f32; MAX_ANC_TAPS],
            secondary_path: sec,
            bypassed: true,
            bypass_reason: AncBypassReason::LatencyUnmeasured,
        }
    }

    /// Loads an estimated secondary acoustic path impulse response S(z).
    pub fn set_secondary_path(&mut self, ir: &[f32]) {
        let n = ir.len().clamp(1, MAX_SECONDARY_TAPS);
        self.secondary_path.fill(0.0);
        let mut energy = 0.0_f32;
        for (dst, &src) in self.secondary_path.iter_mut().zip(ir.iter()).take(n) {
            let clean = if src.is_finite() { src } else { 0.0 };
            *dst = clean;
            energy += clean * clean;
        }
        self.sec_taps = n;
        self.secondary_path_calibrated = energy > 1e-6;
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
        self.weights.fill(0.0);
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

        for k in (1..self.taps).rev() {
            self.ref_history[k] = self.ref_history[k - 1];
        }
        self.ref_history[0] = ref_sample;

        let mut x_filt = 0.0_f32;
        for m in 0..self.sec_taps.min(self.taps) {
            x_filt += self.secondary_path[m] * self.ref_history[m];
        }
        for k in (1..self.taps).rev() {
            self.filtered_ref_history[k] = self.filtered_ref_history[k - 1];
        }
        self.filtered_ref_history[0] = x_filt;

        let mut y = 0.0_f32;
        for k in 0..self.taps {
            y -= self.weights[k] * self.ref_history[k];
        }
        if !y.is_finite() || y.abs() > 1.25 {
            self.trigger_bypass(AncBypassReason::OutputClipped);
            return 0.0;
        }
        y.clamp(-ANC_OUTPUT_LIMIT_LINEAR, ANC_OUTPUT_LIMIT_LINEAR)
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

        let mut energy = 1e-4_f32;
        for k in 0..self.taps {
            let xf = self.filtered_ref_history[k];
            energy += xf * xf;
        }

        let norm_step = self.step_size_mu / energy;
        let mut norm_sq = 0.0_f32;
        for k in 0..self.taps {
            let next_w = self.weights[k] * self.leakage
                + norm_step * err_sample * self.filtered_ref_history[k];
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
    freq_hz: f32,
    sample_rate_hz: f32,
    mu: f32,
    leakage: f32,
    max_weight_norm: f32,
    phase_rad: f32,
    w_cos: f32,
    w_sin: f32,
    sec_re: f32,
    sec_im: f32,
    bypassed: bool,
    bypass_reason: AncBypassReason,
}

impl NarrowbandAdaptiveNotchAnc {
    pub fn new(freq_hz: f32, sample_rate_hz: f32, mu: f32) -> Self {
        Self {
            freq_hz: freq_hz.clamp(20.0, 2000.0),
            sample_rate_hz: sample_rate_hz.max(8_000.0),
            mu: mu.clamp(1e-4, 0.25),
            leakage: 0.99995,
            max_weight_norm: 4.0,
            phase_rad: 0.0,
            w_cos: 0.0,
            w_sin: 0.0,
            sec_re: 1.0,
            sec_im: 0.0,
            bypassed: true,
            bypass_reason: AncBypassReason::SecondaryPathUncalibrated,
        }
    }

    /// Evaluates S(e^{jw0}) from a calibrated secondary-path impulse response and enables notch tracking.
    pub fn calibrate_secondary_path(&mut self, ir: &[f32]) {
        let w0 = TAU * self.freq_hz / self.sample_rate_hz;
        let mut re = 0.0_f32;
        let mut im = 0.0_f32;
        for (k, &h) in ir.iter().enumerate() {
            let hk = if h.is_finite() { h } else { 0.0 };
            let angle = w0 * (k as f32);
            re += hk * angle.cos();
            im -= hk * angle.sin();
        }
        let mag_sq = re * re + im * im;
        if mag_sq.is_finite() && mag_sq > 1e-6 {
            self.sec_re = re;
            self.sec_im = im;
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
        let c = self.phase_rad.cos();
        let s = self.phase_rad.sin();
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

        let c = self.phase_rad.cos();
        let s = self.phase_rad.sin();
        // Filtered quadrature reference: Re/Im of S(e^{jw0}) * [cos(wt), sin(wt)]
        let xf_cos = self.sec_re * c - self.sec_im * s;
        let xf_sin = self.sec_re * s + self.sec_im * c;
        let power = (xf_cos * xf_cos + xf_sin * xf_sin).max(1e-4);

        self.w_cos = self.w_cos * self.leakage + (self.mu / power) * err_sample * xf_cos;
        self.w_sin = self.w_sin * self.leakage + (self.mu / power) * err_sample * xf_sin;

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

        self.phase_rad += TAU * self.freq_hz / self.sample_rate_hz;
        if self.phase_rad >= TAU {
            self.phase_rad -= TAU;
        }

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
    use core::f32::consts::PI;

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
}
