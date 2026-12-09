//! Pre-allocated, zero-allocation lookahead peak limiter with attack/release envelope
//! and mandatory hard safety ceiling at `-0.3 dBFS` (or lower, configurable down to `-12.0 dBFS`).

use crate::biquad::{MAX_CHANNELS, MAX_SAMPLE_RATE, MIN_SAMPLE_RATE};
use crate::error::DspError;
use crate::gain::{db_to_linear, linear_to_db};

/// Mandatory maximum ceiling: -0.3 dBFS (`10^(-0.3/20) = 0.9660508789898134`).
pub const HARD_CEILING_DBFS: f32 = -0.3;
pub const MIN_CEILING_DBFS: f32 = -12.0;
pub const MAX_LOOKAHEAD_FRAMES: usize = 512;
const DEFAULT_LOOKAHEAD_MS: f32 = 1.5;
const DEFAULT_ATTACK_MS: f32 = 1.0;
const DEFAULT_RELEASE_MS: f32 = 60.0;

#[repr(C)]
#[derive(Debug, Default, Clone, Copy, PartialEq)]
pub struct LimiterTelemetry {
    pub ceiling_dbfs: f32,
    pub peak_output_dbfs: f32,
    pub max_gain_reduction_db: f32,
    pub limited_samples: u64,
    pub hard_clamped_samples: u64,
}

#[derive(Debug, Clone)]
pub struct LookaheadLimiter {
    sample_rate: u32,
    channels: usize,
    ceiling_dbfs: f32,
    ceiling_linear: f32,
    lookahead_frames: usize,
    attack_coeff: f32,
    release_coeff: f32,
    envelope: f32,
    // Pre-allocated flat ring buffer: `[MAX_LOOKAHEAD_FRAMES * MAX_CHANNELS]`, zero audio-path allocs.
    delay_buf: Vec<f32>,
    write_frame: usize,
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
            lookahead_frames: 1,
            attack_coeff: 0.0,
            release_coeff: 0.0,
            envelope: 0.0,
            delay_buf: vec![0.0; MAX_LOOKAHEAD_FRAMES * MAX_CHANNELS],
            write_frame: 0,
        };
        limiter.recompute_timing(DEFAULT_LOOKAHEAD_MS, DEFAULT_ATTACK_MS, DEFAULT_RELEASE_MS);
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
        Ok(())
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) -> Result<(), DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        if self.sample_rate != sample_rate {
            self.sample_rate = sample_rate;
            self.reset();
            self.recompute_timing(DEFAULT_LOOKAHEAD_MS, DEFAULT_ATTACK_MS, DEFAULT_RELEASE_MS);
        }
        Ok(())
    }

    pub fn reset(&mut self) {
        self.envelope = 0.0;
        self.write_frame = 0;
        self.delay_buf.fill(0.0);
    }

    fn recompute_timing(&mut self, lookahead_ms: f32, attack_ms: f32, release_ms: f32) {
        let sr = self.sample_rate as f32;
        let frames = ((sr * lookahead_ms) / 1000.0).round() as usize;
        self.lookahead_frames = frames.clamp(1, MAX_LOOKAHEAD_FRAMES - 1);
        self.attack_coeff = (-1.0 / (sr * (attack_ms / 1000.0).max(0.0001))).exp();
        self.release_coeff = (-1.0 / (sr * (release_ms / 1000.0).max(0.001))).exp();
    }

    /// Processes an interleaved PCM buffer in place with zero heap allocations.
    /// Guarantees every output sample satisfies `|sample| <= ceiling_linear` (strictly `<= -0.3 dBFS`).
    pub fn process_interleaved_f32(
        &mut self,
        interleaved: &mut [f32],
    ) -> Result<LimiterTelemetry, DspError> {
        if interleaved.len() % self.channels != 0 {
            return Err(DspError::ChannelBufferMismatch {
                samples: interleaved.len(),
                channels: self.channels,
            });
        }

        let mut peak_out: f32 = 0.0;
        let mut max_gr_db: f32 = 0.0;
        let mut limited_samples: u64 = 0;
        let mut hard_clamped_samples: u64 = 0;
        let ceil = self.ceiling_linear;
        let cap = MAX_LOOKAHEAD_FRAMES;
        let ch_count = self.channels;

        for frame in interleaved.chunks_exact_mut(ch_count) {
            // 1) Measure incoming lookahead peak across all channels in this frame.
            let mut in_peak = 0.0_f32;
            let write_base = self.write_frame * MAX_CHANNELS;
            for (ch, s) in frame.iter().enumerate() {
                let clean = if s.is_finite() { *s } else { 0.0 };
                let a = clean.abs();
                if a > in_peak {
                    in_peak = a;
                }
                self.delay_buf[write_base + ch] = clean;
            }

            // 2) Compute delayed read frame index (`lookahead_frames` behind `write_frame`).
            let read_frame = (self.write_frame + cap - self.lookahead_frames) % cap;
            let read_base = read_frame * MAX_CHANNELS;
            let mut delayed_peak = 0.0_f32;
            for ch in 0..ch_count {
                let a = self.delay_buf[read_base + ch].abs();
                if a > delayed_peak {
                    delayed_peak = a;
                }
            }

            // 3) Smooth attack/release detector driven by max(incoming, delayed) peak.
            let detector = in_peak.max(delayed_peak);
            if detector > self.envelope {
                self.envelope =
                    self.attack_coeff * self.envelope + (1.0 - self.attack_coeff) * detector;
                if detector > self.envelope {
                    // Instantaneous peak floor guarantees delayed transient never overshoots ceiling.
                    self.envelope = self.envelope.max(delayed_peak);
                }
            } else {
                self.envelope =
                    self.release_coeff * self.envelope + (1.0 - self.release_coeff) * detector;
                self.envelope = self.envelope.max(delayed_peak);
            }

            let gain = if self.envelope > ceil {
                ceil / self.envelope
            } else {
                1.0
            };

            if gain < 1.0 {
                let gr_db = -linear_to_db(gain);
                if gr_db > max_gr_db {
                    max_gr_db = gr_db;
                }
            }

            // 4) Emit attenuated delayed frame with final brickwall ceiling clamp.
            for (ch, out) in frame.iter_mut().enumerate() {
                let delayed = self.delay_buf[read_base + ch];
                let mut y = delayed * gain;
                if gain < 1.0 {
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

            self.write_frame = (self.write_frame + 1) % cap;
        }

        Ok(LimiterTelemetry {
            ceiling_dbfs: self.ceiling_dbfs,
            peak_output_dbfs: linear_to_db(peak_out),
            max_gain_reduction_db: max_gr_db,
            limited_samples,
            hard_clamped_samples,
        })
    }
}
