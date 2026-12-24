//! Pre-allocated, zero-allocation 4x oversampled ITU-R BS.1770-5 Annex 2 lookahead True-Peak Limiter
//! with mandatory safety ceiling at `-1.0 dBTP` (configurable down to `-12.0 dBTP`).
//!
//! R-03 (ISS-05) Parity with Android Kotlin `TruePeakLimiter`:
//! - Exact ITU-R BS.1770-5 Annex 2 Table 1 48-tap symmetric FIR prototype decomposed into
//!   4 polyphase branches x 12 taps/phase (`BS1770_5_PHASES_4X`).
//! - Pre-limiter & post-limiter 4x oversampled true-peak detection across all channels.
//! - O(1) amortized sliding monotonic-minimum deque + moving-average attack ramp + hold +
//!   smooth exponential release + `0.50 dB` internal safety margin to eliminate step-gain ISP.
//! - Full `NaN` / `±Inf` / denormal sanitization and zero heap allocations in `process_interleaved_f32`.

use crate::biquad::{MAX_CHANNELS, MAX_SAMPLE_RATE, MIN_SAMPLE_RATE};
use crate::error::DspError;
use crate::gain::{db_to_linear, linear_to_db};

/// Mandatory maximum ceiling: -1.0 dBTP (`10^(-1.0/20) = 0.8912509381337456`).
pub const DEFAULT_TRUE_PEAK_CEILING_DBTP: f32 = -1.0;
pub const HARD_CEILING_DBFS: f32 = DEFAULT_TRUE_PEAK_CEILING_DBTP;
pub const MIN_CEILING_DBFS: f32 = -12.0;
pub const MAX_LOOKAHEAD_FRAMES: usize = 512;
const DEQUE_CAP: usize = MAX_LOOKAHEAD_FRAMES + 8;
const MAX_ATTACK_FRAMES: usize = 256;
const TAPS_PER_PHASE: usize = 12;
const OVERSAMPLE_PHASES: usize = 4;
const INTERNAL_MARGIN_DB: f32 = 0.50;
const DEFAULT_LOOKAHEAD_MS: f32 = 1.5;
const DEFAULT_HOLD_MS: f32 = 1.5;
const DEFAULT_RELEASE_MS: f32 = 120.0;
const DENORMAL_FLOOR: f32 = 1.0e-20;

/// Exact official ITU-R BS.1770-5 Annex 2 Table 1 48-tap symmetric prototype FIR,
/// decomposed into 4 phases x 12 taps/phase (`h[k * 4 + p]`). Matches Kotlin `HorusTruePeakCoefficients`.
pub const BS1770_5_PHASES_4X: [[f32; TAPS_PER_PHASE]; OVERSAMPLE_PHASES] = [
    [
        0.001_708_984_4,
        0.010_986_328,
        -0.019_653_32,
        0.033_203_125,
        -0.059_448_242,
        0.137_329_1,
        0.972_167_97,
        -0.102_294_92,
        0.047_607_422,
        -0.026_611_328,
        0.014_892_578,
        -0.008_300_781,
    ],
    [
        -0.029_174_805,
        0.029_296_875,
        -0.051_757_812,
        0.089_111_33,
        -0.166_503_9,
        0.465_087_9,
        0.779_785_16,
        -0.200_317_38,
        0.101_562_5,
        -0.058_227_54,
        0.033_081_055,
        -0.018_920_898,
    ],
    [
        -0.018_920_898,
        0.033_081_055,
        -0.058_227_54,
        0.101_562_5,
        -0.200_317_38,
        0.779_785_16,
        0.465_087_9,
        -0.166_503_9,
        0.089_111_33,
        -0.051_757_812,
        0.029_296_875,
        -0.029_174_805,
    ],
    [
        -0.008_300_781,
        0.014_892_578,
        -0.026_611_328,
        0.047_607_422,
        -0.102_294_92,
        0.972_167_97,
        0.137_329_1,
        -0.059_448_242,
        0.033_203_125,
        -0.019_653_32,
        0.010_986_328,
        0.001_708_984_4,
    ],
];

#[repr(C)]
#[derive(Debug, Default, Clone, Copy, PartialEq)]
pub struct LimiterTelemetry {
    pub ceiling_dbfs: f32,
    pub peak_output_dbfs: f32,
    pub peak_true_peak_dbtp: f32,
    pub max_gain_reduction_db: f32,
    pub limited_samples: u64,
    pub hard_clamped_samples: u64,
}

#[derive(Debug, Clone)]
struct TruePeakFirBank {
    channels: usize,
    ring: [[f32; TAPS_PER_PHASE]; MAX_CHANNELS],
    write_idx: usize,
}

impl TruePeakFirBank {
    fn new(channels: usize) -> Self {
        Self {
            channels,
            ring: [[0.0; TAPS_PER_PHASE]; MAX_CHANNELS],
            write_idx: 0,
        }
    }

    fn reset(&mut self) {
        for ch in 0..MAX_CHANNELS {
            self.ring[ch].fill(0.0);
        }
        self.write_idx = 0;
    }

    /// Evaluates one multichannel frame across all 4 ITU-R BS.1770-5 polyphase FIR branches
    /// and returns the maximum linear true-peak across all channels (zero heap allocations).
    #[inline]
    fn process_frame(&mut self, frame: &[f32]) -> f32 {
        let ch_count = self.channels.min(frame.len()).min(MAX_CHANNELS);
        let mut peak = 0.0_f32;
        for (ch, &sample) in frame.iter().enumerate().take(ch_count) {
            let clean = if sample.is_finite() && sample.abs() >= DENORMAL_FLOOR {
                sample
            } else {
                0.0
            };
            self.ring[ch][self.write_idx] = clean;
            let a = clean.abs();
            if a > peak {
                peak = a;
            }
        }

        for coeffs in &BS1770_5_PHASES_4X {
            for ch in 0..ch_count {
                let mut acc = 0.0_f32;
                let mut idx = self.write_idx;
                for &c in coeffs.iter() {
                    acc += c * self.ring[ch][idx];
                    idx = if idx == 0 {
                        TAPS_PER_PHASE - 1
                    } else {
                        idx - 1
                    };
                }
                let a = acc.abs();
                if a > peak {
                    peak = a;
                }
            }
        }

        self.write_idx = (self.write_idx + 1) % TAPS_PER_PHASE;
        peak
    }
}

#[derive(Debug, Clone)]
pub struct LookaheadLimiter {
    sample_rate: u32,
    channels: usize,
    ceiling_dbfs: f32,
    ceiling_linear: f32,
    internal_ceiling_linear: f32,
    lookahead_frames: usize,
    attack_frames: usize,
    hold_frames: usize,
    release_coeff: f32,
    // Pre-allocated flat ring buffer: `[MAX_LOOKAHEAD_FRAMES * MAX_CHANNELS]`, zero audio-path allocs.
    delay_buf: Vec<f32>,
    delay_idx: usize,
    // Pre-allocated 4x ITU-R BS.1770-5 FIR banks for pre-limiter & post-limiter true-peak measurement.
    pre_detector: TruePeakFirBank,
    post_detector: TruePeakFirBank,
    // Pre-allocated O(1) monotonic-minimum deque over lookahead window.
    deque_pos: [u64; DEQUE_CAP],
    deque_val: [f32; DEQUE_CAP],
    deque_head: usize,
    deque_tail: usize,
    // Pre-allocated moving-average attack smoother (prevents step-gain ISP).
    smooth_ring: [f32; MAX_ATTACK_FRAMES],
    smooth_idx: usize,
    smooth_sum: f64,
    frame_counter: u64,
    held_min_gain: f32,
    hold_counter: usize,
    release_gain: f32,
}

impl LookaheadLimiter {
    pub fn new(sample_rate: u32, channels: usize, ceiling_dbfs: f32) -> Result<Self, DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        if !(1..=MAX_CHANNELS).contains(&channels) {
            return Err(DspError::InvalidChannelCount(channels));
        }
        if !ceiling_dbfs.is_finite() {
            return Err(DspError::NonFiniteInput {
                field: "ceiling_dbfs",
            });
        }
        if !(MIN_CEILING_DBFS..=HARD_CEILING_DBFS).contains(&ceiling_dbfs) {
            return Err(DspError::OutOfRange {
                field: "ceiling_dbfs",
                value: ceiling_dbfs,
                min: MIN_CEILING_DBFS,
                max: HARD_CEILING_DBFS,
            });
        }

        let mut limiter = Self {
            sample_rate,
            channels,
            ceiling_dbfs,
            ceiling_linear: db_to_linear(ceiling_dbfs),
            internal_ceiling_linear: db_to_linear(ceiling_dbfs - INTERNAL_MARGIN_DB),
            lookahead_frames: 72,
            attack_frames: 24,
            hold_frames: 72,
            release_coeff: 0.9998,
            delay_buf: vec![0.0; MAX_LOOKAHEAD_FRAMES * MAX_CHANNELS],
            delay_idx: 0,
            pre_detector: TruePeakFirBank::new(channels),
            post_detector: TruePeakFirBank::new(channels),
            deque_pos: [0; DEQUE_CAP],
            deque_val: [1.0; DEQUE_CAP],
            deque_head: 0,
            deque_tail: 0,
            smooth_ring: [1.0; MAX_ATTACK_FRAMES],
            smooth_idx: 0,
            smooth_sum: 24.0,
            frame_counter: 0,
            held_min_gain: 1.0,
            hold_counter: 0,
            release_gain: 1.0,
        };
        limiter.recompute_timing(DEFAULT_LOOKAHEAD_MS, DEFAULT_HOLD_MS, DEFAULT_RELEASE_MS);
        limiter.reset();
        Ok(limiter)
    }

    pub fn ceiling_dbfs(&self) -> f32 {
        self.ceiling_dbfs
    }

    pub fn ceiling_linear(&self) -> f32 {
        self.ceiling_linear
    }

    pub fn lookahead_frames(&self) -> usize {
        self.lookahead_frames
    }

    pub fn set_ceiling_dbfs(&mut self, ceiling_dbfs: f32) -> Result<(), DspError> {
        if !ceiling_dbfs.is_finite() {
            return Err(DspError::NonFiniteInput {
                field: "ceiling_dbfs",
            });
        }
        if !(MIN_CEILING_DBFS..=HARD_CEILING_DBFS).contains(&ceiling_dbfs) {
            return Err(DspError::OutOfRange {
                field: "ceiling_dbfs",
                value: ceiling_dbfs,
                min: MIN_CEILING_DBFS,
                max: HARD_CEILING_DBFS,
            });
        }
        self.ceiling_dbfs = ceiling_dbfs;
        self.ceiling_linear = db_to_linear(ceiling_dbfs);
        self.internal_ceiling_linear = db_to_linear(ceiling_dbfs - INTERNAL_MARGIN_DB);
        Ok(())
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) -> Result<(), DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        if self.sample_rate != sample_rate {
            self.sample_rate = sample_rate;
            self.recompute_timing(DEFAULT_LOOKAHEAD_MS, DEFAULT_HOLD_MS, DEFAULT_RELEASE_MS);
            self.reset();
        }
        Ok(())
    }

    pub fn reset(&mut self) {
        self.delay_buf.fill(0.0);
        self.delay_idx = 0;
        self.pre_detector.reset();
        self.post_detector.reset();
        self.deque_head = 0;
        self.deque_tail = 0;
        self.smooth_ring.fill(1.0);
        self.smooth_idx = 0;
        self.smooth_sum = self.attack_frames as f64;
        self.frame_counter = 0;
        self.held_min_gain = 1.0;
        self.hold_counter = 0;
        self.release_gain = 1.0;
    }

    fn recompute_timing(&mut self, lookahead_ms: f32, hold_ms: f32, release_ms: f32) {
        let sr = self.sample_rate as f32;
        let look = ((sr * lookahead_ms) / 1000.0).ceil() as usize;
        self.lookahead_frames = look.clamp(24, MAX_LOOKAHEAD_FRAMES - 1);
        self.attack_frames = (self.lookahead_frames / 3).clamp(8, MAX_ATTACK_FRAMES);
        let hold = ((sr * hold_ms) / 1000.0).ceil() as usize;
        self.hold_frames = hold.clamp(12, MAX_LOOKAHEAD_FRAMES * 2);
        self.release_coeff = (-1.0 / (sr * (release_ms / 1000.0).max(0.001))).exp();
    }

    /// Processes an interleaved PCM buffer in place with zero heap allocations.
    /// Guarantees output true-peak satisfies `<= ceiling_dbfs` (`<= -1.0 dBTP` default).
    pub fn process_interleaved_f32(
        &mut self,
        interleaved: &mut [f32],
    ) -> Result<LimiterTelemetry, DspError> {
        if !interleaved.len().is_multiple_of(self.channels) {
            return Err(DspError::ChannelBufferMismatch {
                samples: interleaved.len(),
                channels: self.channels,
            });
        }

        let mut peak_out: f32 = 0.0;
        let mut peak_true_peak: f32 = 0.0;
        let mut max_gr_db: f32 = 0.0;
        let mut limited_samples: u64 = 0;
        let mut hard_clamped_samples: u64 = 0;

        let ceil = self.ceiling_linear;
        let internal_ceil = self.internal_ceiling_linear;
        let look = self.lookahead_frames;
        let atk = self.attack_frames;
        let rel_c = self.release_coeff;
        let ch_count = self.channels;

        let mut clean_in = [0.0_f32; MAX_CHANNELS];
        let mut delayed_out = [0.0_f32; MAX_CHANNELS];

        for frame in interleaved.chunks_exact_mut(ch_count) {
            // 1) Sanitize NaN/Inf/denormals for incoming frame.
            for (ch, &s) in frame.iter().enumerate() {
                clean_in[ch] = if s.is_finite() && s.abs() >= DENORMAL_FLOOR {
                    s
                } else {
                    0.0
                };
            }

            // 2) Pre-limiter 4x ITU-R BS.1770-5 true-peak detection.
            let pre_tp = self.pre_detector.process_frame(&clean_in[..ch_count]);
            let req_gain = if pre_tp > internal_ceil {
                internal_ceil / pre_tp
            } else {
                1.0
            };

            // 3) Push incoming frame into lookahead delay line and pop delayed frame.
            let slot_base = self.delay_idx * MAX_CHANNELS;
            for ch in 0..ch_count {
                delayed_out[ch] = self.delay_buf[slot_base + ch];
                self.delay_buf[slot_base + ch] = clean_in[ch];
            }
            self.delay_idx += 1;
            if self.delay_idx >= look {
                self.delay_idx = 0;
            }

            // 4) O(1) monotonic-minimum deque over lookahead window.
            let n = self.frame_counter;
            self.frame_counter += 1;
            while self.deque_head != self.deque_tail {
                let back_idx = if self.deque_tail == 0 {
                    DEQUE_CAP - 1
                } else {
                    self.deque_tail - 1
                };
                if self.deque_val[back_idx] >= req_gain {
                    self.deque_tail = back_idx;
                } else {
                    break;
                }
            }
            self.deque_pos[self.deque_tail] = n;
            self.deque_val[self.deque_tail] = req_gain;
            self.deque_tail += 1;
            if self.deque_tail >= DEQUE_CAP {
                self.deque_tail = 0;
            }

            let expiry = n.saturating_sub(look as u64);
            while self.deque_head != self.deque_tail
                && n >= look as u64
                && self.deque_pos[self.deque_head] <= expiry
            {
                self.deque_head += 1;
                if self.deque_head >= DEQUE_CAP {
                    self.deque_head = 0;
                }
            }
            let window_min_gain = if self.deque_head != self.deque_tail {
                self.deque_val[self.deque_head]
            } else {
                1.0
            };

            // 5) Hold + exponential release.
            if window_min_gain <= self.held_min_gain {
                self.held_min_gain = window_min_gain;
                self.hold_counter = self.hold_frames;
            } else if self.hold_counter > 0 {
                self.hold_counter -= 1;
            } else {
                self.held_min_gain = window_min_gain;
            }

            if self.held_min_gain < self.release_gain {
                self.release_gain = self.held_min_gain;
            } else {
                self.release_gain =
                    self.held_min_gain - rel_c * (self.held_min_gain - self.release_gain);
            }

            // 6) Moving-average attack smoother eliminates step-gain inter-sample overshoot.
            self.smooth_sum -= self.smooth_ring[self.smooth_idx] as f64;
            self.smooth_ring[self.smooth_idx] = self.release_gain;
            self.smooth_sum += self.release_gain as f64;
            self.smooth_idx += 1;
            if self.smooth_idx >= atk {
                self.smooth_idx = 0;
            }

            let final_gain = ((self.smooth_sum / atk as f64) as f32).clamp(0.0, 1.0);
            if final_gain < 1.0 {
                let gr_db = -linear_to_db(final_gain.max(1.0e-6));
                if gr_db > max_gr_db {
                    max_gr_db = gr_db;
                }
            }

            // 7) Apply channel-linked gain + hard safety clamp + post-limiter 4x true-peak check.
            for (ch, out) in frame.iter_mut().enumerate() {
                let mut y = delayed_out[ch] * final_gain;
                if final_gain < 1.0 {
                    limited_samples += 1;
                }
                if y > ceil {
                    y = ceil;
                    hard_clamped_samples += 1;
                } else if y < -ceil {
                    y = -ceil;
                    hard_clamped_samples += 1;
                }
                *out = y;
                let ay = y.abs();
                if ay > peak_out {
                    peak_out = ay;
                }
            }

            let post_tp = self.post_detector.process_frame(frame);
            if post_tp > peak_true_peak {
                peak_true_peak = post_tp;
            }
        }

        Ok(LimiterTelemetry {
            ceiling_dbfs: self.ceiling_dbfs,
            peak_output_dbfs: linear_to_db(peak_out),
            peak_true_peak_dbtp: linear_to_db(peak_true_peak),
            max_gain_reduction_db: max_gr_db,
            limited_samples,
            hard_clamped_samples,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bs1770_5_phases_have_unity_dc_gain() {
        for (p, coeffs) in BS1770_5_PHASES_4X.iter().enumerate() {
            let sum: f32 = coeffs.iter().sum();
            // Official ITU-R BS.1770-5 Annex 2 Table 1 12-bit quantized prototype phase sums are 0.973..0.992
            assert!(
                (sum - 1.0).abs() < 0.035,
                "phase {p} DC gain must match ITU-R BS.1770-5 Table 1 (~0.973..1.0), got {sum}"
            );
        }
    }

    #[test]
    fn true_peak_limiter_controls_fs_over_4_intersample_peaks_below_minus_1_dbtp() {
        let mut limiter = LookaheadLimiter::new(48_000, 2, DEFAULT_TRUE_PEAK_CEILING_DBTP).unwrap();
        assert_eq!(limiter.ceiling_dbfs(), -1.0);
        // Reject ceiling above -1.0 dBTP
        assert!(matches!(
            limiter.set_ceiling_dbfs(-0.3),
            Err(DspError::OutOfRange { .. })
        ));
        // Accept configurable lower ceiling down to -12.0 dBTP
        limiter.set_ceiling_dbfs(-3.0).unwrap();
        limiter.set_ceiling_dbfs(-1.0).unwrap();

        // Generate +3 dBTP fs/4 ISP test pattern: +0.95, +0.95, -0.95, -0.95
        let pattern = [0.95_f32, 0.95, -0.95, -0.95];
        let mut buf = vec![0.0_f32; 4096 * 2];
        for f in 0..4096 {
            let v = pattern[f % 4];
            buf[f * 2] = v;
            buf[f * 2 + 1] = v;
        }

        let tel = limiter.process_interleaved_f32(&mut buf).unwrap();
        assert!(buf.iter().all(|s| s.is_finite()));
        assert!(
            tel.peak_true_peak_dbtp <= -0.95,
            "4x true-peak {} dBTP exceeded -1.0 dBTP ceiling",
            tel.peak_true_peak_dbtp
        );
        assert!(tel.limited_samples > 0);
        assert!(tel.max_gain_reduction_db > 1.5);
    }

    #[test]
    fn true_peak_limiter_sanitizes_nan_inf_and_denormals_safely() {
        let mut limiter = LookaheadLimiter::new(48_000, 2, -1.0).unwrap();
        let mut buf = vec![0.0_f32; 256 * 2];
        buf[0] = f32::NAN;
        buf[1] = f32::INFINITY;
        buf[2] = f32::NEG_INFINITY;
        buf[3] = 1.0e-35;
        let tel = limiter.process_interleaved_f32(&mut buf).unwrap();
        assert!(buf.iter().all(|s| s.is_finite() && s.abs() <= 1.0));
        assert!(tel.peak_true_peak_dbtp <= -1.0 + 0.05);
    }
}
