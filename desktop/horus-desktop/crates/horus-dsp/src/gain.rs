//! Validated, monotonic gain mapping (percent -> dB -> millibels -> linear) and sample sanitization.
//!
//! Curve specification:
//!   `gain_db(p) = ceiling_db * (p / 100.0)^CURVE_EXPONENT`
//! where `CURVE_EXPONENT = 1.35` gives finer low-level resolution while staying strictly
//! monotonic on `0.0..=100.0` and bounded by `ceiling_db`.

use crate::error::DspError;

pub const DEFAULT_SAFE_CEILING_DB: f32 = 12.0;
pub const EXTENDED_CEILING_DB: f32 = 20.0;
pub const HARD_MAX_CEILING_DB: f32 = 64.0;
pub const MIN_PERCENT: f32 = 0.0;
pub const MAX_PERCENT: f32 = 100.0;
pub const CURVE_EXPONENT: f64 = 1.35;
pub const DENORMAL_FLOOR: f32 = 1.0e-20;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct GainCurveConfig {
    pub ceiling_db: f32,
}

impl Default for GainCurveConfig {
    fn default() -> Self {
        Self {
            ceiling_db: DEFAULT_SAFE_CEILING_DB,
        }
    }
}

impl GainCurveConfig {
    pub fn new(ceiling_db: f32) -> Result<Self, DspError> {
        if !ceiling_db.is_finite() {
            return Err(DspError::NonFiniteInput {
                field: "ceiling_db",
            });
        }
        if !(0.0..=HARD_MAX_CEILING_DB).contains(&ceiling_db) {
            return Err(DspError::OutOfRange {
                field: "ceiling_db",
                value: ceiling_db,
                min: 0.0,
                max: HARD_MAX_CEILING_DB,
            });
        }
        Ok(Self { ceiling_db })
    }

    /// Maps boost percentage (`0.0..=100.0`) to gain in dB using the documented non-linear curve.
    pub fn percent_to_db(&self, percent: f32) -> Result<f32, DspError> {
        if !percent.is_finite() {
            return Err(DspError::NonFiniteInput {
                field: "boost_percent",
            });
        }
        if !(MIN_PERCENT..=MAX_PERCENT).contains(&percent) {
            return Err(DspError::OutOfRange {
                field: "boost_percent",
                value: percent,
                min: MIN_PERCENT,
                max: MAX_PERCENT,
            });
        }
        if percent == 0.0 || self.ceiling_db == 0.0 {
            return Ok(0.0);
        }
        let norm = (percent as f64) / 100.0;
        let db = (self.ceiling_db as f64) * norm.powf(CURVE_EXPONENT);
        Ok((db as f32).clamp(0.0, self.ceiling_db))
    }

    /// Maps boost percentage (`0.0..=100.0`) to Android AudioEffect millibels (`1 dB = 100 mB`).
    pub fn percent_to_millibels(&self, percent: f32) -> Result<i32, DspError> {
        let db = self.percent_to_db(percent)?;
        Ok(db_to_millibels(db))
    }
}

#[inline]
pub fn db_to_millibels(db: f32) -> i32 {
    if !db.is_finite() {
        return 0;
    }
    (db * 100.0).round() as i32
}

#[inline]
pub fn db_to_linear(db: f32) -> f32 {
    if !db.is_finite() {
        return 1.0;
    }
    10.0_f32.powf(db * 0.05)
}

#[inline]
pub fn linear_to_db(linear: f32) -> f32 {
    if !linear.is_finite() || linear <= 1.0e-6 {
        -120.0
    } else {
        20.0 * linear.log10()
    }
}

/// Sanitizes non-finite (`NaN`/`Inf`) and subnormal values on the real-time audio path.
/// Returns `(clean_sample, was_non_finite)`.
#[inline]
pub fn sanitize_sample(sample: f32) -> (f32, bool) {
    if !sample.is_finite() {
        (0.0, true)
    } else if sample.abs() < DENORMAL_FLOOR {
        (0.0, false)
    } else {
        (sample, false)
    }
}
