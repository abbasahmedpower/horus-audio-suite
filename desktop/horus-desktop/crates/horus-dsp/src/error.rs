//! Typed error definitions for `horus-dsp`.

use core::fmt;

#[derive(Debug, Clone, PartialEq)]
pub enum DspError {
    NonFiniteInput {
        field: &'static str,
    },
    OutOfRange {
        field: &'static str,
        value: f32,
        min: f32,
        max: f32,
    },
    InvalidSampleRate(u32),
    InvalidChannelCount(usize),
    UnsupportedBandCount(usize),
    ChannelBufferMismatch {
        samples: usize,
        channels: usize,
    },
    NotInitialized,
    ReentrancyConflict,
}

impl fmt::Display for DspError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DspError::NonFiniteInput { field } => {
                write!(f, "non-finite input (NaN/Inf) for '{field}'")
            }
            DspError::OutOfRange {
                field,
                value,
                min,
                max,
            } => {
                write!(f, "'{field}' value {value} out of range [{min}, {max}]")
            }
            DspError::InvalidSampleRate(sr) => {
                write!(f, "invalid sample rate: {sr} Hz (supported 8000..=384000)")
            }
            DspError::InvalidChannelCount(ch) => {
                write!(f, "invalid channel count: {ch} (supported 1..=8)")
            }
            DspError::UnsupportedBandCount(n) => {
                write!(f, "unsupported EQ band count: {n} (supported 5 or 10)")
            }
            DspError::ChannelBufferMismatch { samples, channels } => {
                write!(
                    f,
                    "interleaved buffer length {samples} is not divisible by channel count {channels}"
                )
            }
            DspError::NotInitialized => write!(f, "DSP engine is not initialized"),
            DspError::ReentrancyConflict => {
                write!(f, "re-entrant audio callback detected on active DSP engine")
            }
        }
    }
}

impl std::error::Error for DspError {}
