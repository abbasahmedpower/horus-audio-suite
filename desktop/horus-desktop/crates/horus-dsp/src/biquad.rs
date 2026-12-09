//! Sample-rate-aware, zero-allocation 5/10-band biquad EQ bank (peaking + low/high shelf).
//! Uses double-precision (f64) RBJ Audio EQ Cookbook coefficient design and transposed direct-form II
//! state registers for numerical stability across 8 kHz..=384 kHz.

use crate::error::DspError;
use core::f64::consts::PI;

pub const MAX_BANDS: usize = 10;
pub const MAX_CHANNELS: usize = 8;
pub const MIN_SAMPLE_RATE: u32 = 8_000;
pub const MAX_SAMPLE_RATE: u32 = 384_000;
pub const MIN_EQ_GAIN_DB: f32 = -12.0;
pub const MAX_EQ_GAIN_DB: f32 = 12.0;

pub const FIVE_BAND_FREQUENCIES_HZ: [f64; 5] = [60.0, 230.0, 910.0, 3_600.0, 14_000.0];
pub const TEN_BAND_FREQUENCIES_HZ: [f64; 10] = [
    31.25, 62.5, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0,
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BiquadFilterType {
    Peaking,
    LowShelf,
    HighShelf,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BiquadCoeffs {
    pub b0: f64,
    pub b1: f64,
    pub b2: f64,
    pub a1: f64,
    pub a2: f64,
}

impl Default for BiquadCoeffs {
    fn default() -> Self {
        Self::identity()
    }
}

impl BiquadCoeffs {
    pub const fn identity() -> Self {
        Self {
            b0: 1.0,
            b1: 0.0,
            b2: 0.0,
            a1: 0.0,
            a2: 0.0,
        }
    }

    /// Computes normalized, pole-stable biquad coefficients for peaking or shelf filters.
    pub fn design(
        filter_type: BiquadFilterType,
        freq_hz: f64,
        gain_db: f64,
        q: f64,
        sample_rate_hz: f64,
    ) -> Self {
        if !freq_hz.is_finite()
            || !gain_db.is_finite()
            || !q.is_finite()
            || !sample_rate_hz.is_finite()
            || sample_rate_hz <= 0.0
            || gain_db.abs() < 1.0e-4
        {
            return Self::identity();
        }

        // Clamp strictly below Nyquist so poles remain strictly inside the unit circle.
        let safe_freq = freq_hz.clamp(10.0, sample_rate_hz * 0.45);
        let safe_q = q.clamp(0.1, 18.0);
        let a = 10.0_f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * safe_freq / sample_rate_hz;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / (2.0 * safe_q);

        let (b0, b1, b2, a0, a1, a2) = match filter_type {
            BiquadFilterType::Peaking => (
                1.0 + alpha * a,
                -2.0 * cos_w0,
                1.0 - alpha * a,
                1.0 + alpha / a,
                -2.0 * cos_w0,
                1.0 - alpha / a,
            ),
            BiquadFilterType::LowShelf => {
                let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
                (
                    a * ((a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha),
                    2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0),
                    a * ((a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha),
                    (a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha,
                    -2.0 * ((a - 1.0) + (a + 1.0) * cos_w0),
                    (a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha,
                )
            }
            BiquadFilterType::HighShelf => {
                let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
                (
                    a * ((a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha),
                    -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0),
                    a * ((a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha),
                    (a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha,
                    2.0 * ((a - 1.0) - (a + 1.0) * cos_w0),
                    (a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha,
                )
            }
        };

        if a0.abs() < 1.0e-12 || !a0.is_finite() {
            return Self::identity();
        }
        let inv_a0 = 1.0 / a0;
        let out = Self {
            b0: b0 * inv_a0,
            b1: b1 * inv_a0,
            b2: b2 * inv_a0,
            a1: a1 * inv_a0,
            a2: a2 * inv_a0,
        };
        if out.is_stable() {
            out
        } else {
            Self::identity()
        }
    }

    /// Jury stability criterion for a 2nd-order digital filter: `|a2| < 1` and `|a1| < 1 + a2`.
    pub fn is_stable(&self) -> bool {
        self.b0.is_finite()
            && self.b1.is_finite()
            && self.b2.is_finite()
            && self.a1.is_finite()
            && self.a2.is_finite()
            && self.a2.abs() < 1.0
            && self.a1.abs() < (1.0 + self.a2)
    }
}

#[derive(Debug, Clone)]
pub struct BiquadBank {
    sample_rate: u32,
    channels: usize,
    active_bands: usize,
    gains_db: [f32; MAX_BANDS],
    coeffs: [BiquadCoeffs; MAX_BANDS],
    z1: [[f64; MAX_BANDS]; MAX_CHANNELS],
    z2: [[f64; MAX_BANDS]; MAX_CHANNELS],
}

impl BiquadBank {
    pub fn new(sample_rate: u32, channels: usize, band_count: usize) -> Result<Self, DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        if !(1..=MAX_CHANNELS).contains(&channels) {
            return Err(DspError::InvalidChannelCount(channels));
        }
        if band_count != 5 && band_count != 10 {
            return Err(DspError::UnsupportedBandCount(band_count));
        }
        let mut bank = Self {
            sample_rate,
            channels,
            active_bands: band_count,
            gains_db: [0.0; MAX_BANDS],
            coeffs: [BiquadCoeffs::identity(); MAX_BANDS],
            z1: [[0.0; MAX_BANDS]; MAX_CHANNELS],
            z2: [[0.0; MAX_BANDS]; MAX_CHANNELS],
        };
        bank.recompute_coeffs();
        Ok(bank)
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    pub fn channels(&self) -> usize {
        self.channels
    }

    pub fn active_bands(&self) -> usize {
        self.active_bands
    }

    pub fn coeffs(&self) -> &[BiquadCoeffs] {
        &self.coeffs[..self.active_bands]
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) -> Result<(), DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        if self.sample_rate != sample_rate {
            self.sample_rate = sample_rate;
            self.reset_state();
            self.recompute_coeffs();
        }
        Ok(())
    }

    pub fn set_gains_db(&mut self, gains_db: &[f32]) -> Result<(), DspError> {
        if gains_db.len() != 5 && gains_db.len() != 10 {
            return Err(DspError::UnsupportedBandCount(gains_db.len()));
        }
        for &g in gains_db {
            if !g.is_finite() {
                return Err(DspError::NonFiniteInput {
                    field: "eq_band_db",
                });
            }
            if !(MIN_EQ_GAIN_DB..=MAX_EQ_GAIN_DB).contains(&g) {
                return Err(DspError::OutOfRange {
                    field: "eq_band_db",
                    value: g,
                    min: MIN_EQ_GAIN_DB,
                    max: MAX_EQ_GAIN_DB,
                });
            }
        }
        if self.active_bands != gains_db.len() {
            self.active_bands = gains_db.len();
            self.reset_state();
        }
        self.gains_db = [0.0; MAX_BANDS];
        self.gains_db[..gains_db.len()].copy_from_slice(gains_db);
        self.recompute_coeffs();
        Ok(())
    }

    pub fn reset_state(&mut self) {
        for ch in 0..MAX_CHANNELS {
            self.z1[ch] = [0.0; MAX_BANDS];
            self.z2[ch] = [0.0; MAX_BANDS];
        }
    }

    fn recompute_coeffs(&mut self) {
        let sr = self.sample_rate as f64;
        self.coeffs = [BiquadCoeffs::identity(); MAX_BANDS];
        for i in 0..self.active_bands {
            let (freq, ftype, q) = if self.active_bands == 5 {
                let ft = if i == 0 {
                    BiquadFilterType::LowShelf
                } else if i == 4 {
                    BiquadFilterType::HighShelf
                } else {
                    BiquadFilterType::Peaking
                };
                (
                    FIVE_BAND_FREQUENCIES_HZ[i],
                    ft,
                    if ft == BiquadFilterType::Peaking {
                        1.1
                    } else {
                        0.707
                    },
                )
            } else {
                let ft = if i == 0 {
                    BiquadFilterType::LowShelf
                } else if i == 9 {
                    BiquadFilterType::HighShelf
                } else {
                    BiquadFilterType::Peaking
                };
                (
                    TEN_BAND_FREQUENCIES_HZ[i],
                    ft,
                    if ft == BiquadFilterType::Peaking {
                        1.41
                    } else {
                        0.707
                    },
                )
            };
            self.coeffs[i] = BiquadCoeffs::design(ftype, freq, self.gains_db[i] as f64, q, sr);
        }
    }

    /// Zero-allocation single-sample processing for channel `ch`.
    #[inline]
    pub fn process_sample(&mut self, ch: usize, input: f32) -> f32 {
        let mut x = input as f64;
        for b in 0..self.active_bands {
            let c = &self.coeffs[b];
            let y = c.b0 * x + self.z1[ch][b];
            let mut nz1 = c.b1 * x - c.a1 * y + self.z2[ch][b];
            let mut nz2 = c.b2 * x - c.a2 * y;
            if nz1.abs() < 1.0e-30 {
                nz1 = 0.0;
            }
            if nz2.abs() < 1.0e-30 {
                nz2 = 0.0;
            }
            self.z1[ch][b] = nz1;
            self.z2[ch][b] = nz2;
            x = y;
        }
        x as f32
    }
}
