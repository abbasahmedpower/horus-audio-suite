//! HORUS Shared Rust DSP & IPTV Core (`horus-dsp`)
//! Engineered by Eng. Abbas AboAlatta.
//!
//! Real-Time Audio Callback Rules (enforced by design):
//! - Zero `Mutex` locks on the audio processing path.
//! - Zero heap allocations inside `process_interleaved_f32` (all EQ & lookahead delay buffers pre-allocated).
//! - Zero logging / I/O on the audio processing path.
//! - Mandatory hard peak ceiling at `-0.3 dBFS` (configurable down to `-12.0 dBFS`, never above `-0.3 dBFS`).
//! - Lock-free control-to-audio parameter snapshot updates via `AtomicU32` / `AtomicBool` in `HorusAtomicDspBridge`.

pub mod acoustic_intelligence;
pub mod anc;
pub mod biquad;
pub mod error;
pub mod gain;
pub mod iptv;
pub mod limiter;
pub mod policy_truth_catalog;
pub mod rust_dsp_bridge;
pub mod state;

use core::cell::UnsafeCell;
use core::slice;
use core::sync::atomic::{AtomicBool, AtomicU32, Ordering};

/// Runtime guards shared by the C-ABI entry points before constructing Rust slices.
/// Allocation validity, lifetime, and aliasing remain caller-side contracts.
pub(crate) fn ffi_range_is_valid<T>(ptr: *const T, count: usize) -> bool {
    if ptr.is_null() || !ptr.is_aligned() {
        return false;
    }
    let Some(byte_len) = count.checked_mul(core::mem::size_of::<T>()) else {
        return false;
    };
    byte_len <= isize::MAX as usize && (ptr as usize).checked_add(byte_len).is_some()
}

pub(crate) fn ffi_mut_ranges_overlap<T, U>(
    a_ptr: *const T,
    a_count: usize,
    b_ptr: *const U,
    b_count: usize,
) -> bool {
    let Some(a_bytes) = a_count.checked_mul(core::mem::size_of::<T>()) else {
        return true;
    };
    let Some(b_bytes) = b_count.checked_mul(core::mem::size_of::<U>()) else {
        return true;
    };
    let Some(a_end) = (a_ptr as usize).checked_add(a_bytes) else {
        return true;
    };
    let Some(b_end) = (b_ptr as usize).checked_add(b_bytes) else {
        return true;
    };
    (a_ptr as usize) < b_end && (b_ptr as usize) < a_end
}

use crate::biquad::{BiquadBank, MAX_BANDS, MAX_CHANNELS, MAX_SAMPLE_RATE, MIN_SAMPLE_RATE};
use crate::error::DspError;
use crate::gain::{db_to_linear, linear_to_db, sanitize_sample, GainCurveConfig};
use crate::limiter::{LimiterTelemetry, LookaheadLimiter, HARD_CEILING_DBFS};
use crate::state::{EngineFaultReason, EngineState};

const GAIN_SMOOTH_TAU_SEC: f32 = 0.010;

#[repr(C)]
#[derive(Debug, Default, Clone, Copy, PartialEq)]
pub struct ProcessTelemetry {
    pub requested_gain_db: f32,
    pub input_peak_dbfs: f32,
    pub output_peak_dbfs: f32,
    pub max_gain_reduction_db: f32,
    pub limited_samples: u64,
    pub hard_clamped_samples: u64,
    pub sanitized_non_finite_samples: u64,
    pub engine_state_code: u32,
}

#[derive(Debug, Clone)]
pub struct HorusDspEngine {
    sample_rate: u32,
    channels: usize,
    gain_curve: GainCurveConfig,
    boost_percent: f32,
    requested_gain_db: f32,
    target_linear_gain: f32,
    current_linear_gain: f32,
    gain_smooth_coeff: f32,
    bypass: bool,
    biquad_bank: BiquadBank,
    limiter: LookaheadLimiter,
    state: EngineState,
}

impl HorusDspEngine {
    pub fn new(sample_rate: u32, channels: usize, band_count: usize) -> Result<Self, DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        if !(1..=MAX_CHANNELS).contains(&channels) {
            return Err(DspError::InvalidChannelCount(channels));
        }
        let biquad_bank = BiquadBank::new(sample_rate, channels, band_count)?;
        let limiter = LookaheadLimiter::new(sample_rate, channels, HARD_CEILING_DBFS)?;
        let gain_smooth_coeff = (-1.0_f32 / (sample_rate as f32 * GAIN_SMOOTH_TAU_SEC)).exp();
        Ok(Self {
            sample_rate,
            channels,
            gain_curve: GainCurveConfig::default(),
            boost_percent: 0.0,
            requested_gain_db: 0.0,
            target_linear_gain: 1.0,
            current_linear_gain: 1.0,
            gain_smooth_coeff,
            bypass: false,
            biquad_bank,
            limiter,
            state: EngineState::Configured,
        })
    }

    pub fn state(&self) -> EngineState {
        self.state
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    pub fn channels(&self) -> usize {
        self.channels
    }

    pub fn requested_gain_db(&self) -> f32 {
        self.requested_gain_db
    }

    pub fn limiter_ceiling_dbfs(&self) -> f32 {
        self.limiter.ceiling_dbfs()
    }

    pub fn set_gain_curve(&mut self, curve: GainCurveConfig) -> Result<(), DspError> {
        self.gain_curve = curve;
        self.set_boost_percent(self.boost_percent)?;
        Ok(())
    }

    pub fn set_boost_percent(&mut self, percent: f32) -> Result<f32, DspError> {
        let db = self.gain_curve.percent_to_db(percent)?;
        self.boost_percent = percent;
        self.requested_gain_db = db;
        self.target_linear_gain = db_to_linear(db);
        Ok(db)
    }

    pub fn set_eq_bands_db(&mut self, gains_db: &[f32]) -> Result<(), DspError> {
        self.biquad_bank.set_gains_db(gains_db)
    }

    pub fn set_limiter_ceiling_dbfs(&mut self, ceiling_dbfs: f32) -> Result<(), DspError> {
        self.limiter.set_ceiling_dbfs(ceiling_dbfs)
    }

    pub fn set_bypass(&mut self, bypass: bool) {
        self.bypass = bypass;
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) -> Result<(), DspError> {
        if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
            return Err(DspError::InvalidSampleRate(sample_rate));
        }
        self.biquad_bank.set_sample_rate(sample_rate)?;
        self.limiter.set_sample_rate(sample_rate)?;
        self.sample_rate = sample_rate;
        self.gain_smooth_coeff = (-1.0_f32 / (sample_rate as f32 * GAIN_SMOOTH_TAU_SEC)).exp();
        Ok(())
    }

    /// Zero-allocation, lock-free real-time PCM block processing.
    /// Sanitizes NaN/Inf/denormals, applies smoothed gain + 5/10-band EQ + lookahead limiter @ <= -0.3 dBFS.
    pub fn process_interleaved_f32(
        &mut self,
        interleaved: &mut [f32],
    ) -> Result<ProcessTelemetry, DspError> {
        if !interleaved.len().is_multiple_of(self.channels) {
            self.state = EngineState::Failed {
                reason: EngineFaultReason::ChannelMismatch,
            };
            return Err(DspError::ChannelBufferMismatch {
                samples: interleaved.len(),
                channels: self.channels,
            });
        }

        let mut input_peak: f32 = 0.0;
        let mut sanitized_non_finite: u64 = 0;

        if self.bypass {
            for s in interleaved.iter_mut() {
                let (clean, non_finite) = sanitize_sample(*s);
                if non_finite {
                    sanitized_non_finite += 1;
                }
                let a = clean.abs();
                if a > input_peak {
                    input_peak = a;
                }
                *s = clean.clamp(-1.0, 1.0);
            }
            self.state = if sanitized_non_finite > 0 {
                EngineState::Degraded {
                    reason: EngineFaultReason::NonFiniteSamplesSanitized,
                }
            } else {
                EngineState::Active
            };
            return Ok(ProcessTelemetry {
                requested_gain_db: 0.0,
                input_peak_dbfs: linear_to_db(input_peak),
                output_peak_dbfs: linear_to_db(input_peak.min(1.0)),
                max_gain_reduction_db: 0.0,
                limited_samples: 0,
                hard_clamped_samples: 0,
                sanitized_non_finite_samples: sanitized_non_finite,
                engine_state_code: self.state.code(),
            });
        }

        let target_gain = self.target_linear_gain;
        let smooth = self.gain_smooth_coeff;
        let ch_count = self.channels;

        for frame in interleaved.chunks_exact_mut(ch_count) {
            self.current_linear_gain =
                smooth * self.current_linear_gain + (1.0 - smooth) * target_gain;
            let g = self.current_linear_gain;
            for (ch, sample) in frame.iter_mut().enumerate() {
                let (clean, non_finite) = sanitize_sample(*sample);
                if non_finite {
                    sanitized_non_finite += 1;
                }
                let a = clean.abs();
                if a > input_peak {
                    input_peak = a;
                }
                let gained = clean * g;
                let eq_out = self.biquad_bank.process_sample(ch, gained);
                let (post_eq, eq_nf) = sanitize_sample(eq_out);
                if eq_nf {
                    sanitized_non_finite += 1;
                }
                *sample = post_eq;
            }
        }

        let lim: LimiterTelemetry = self.limiter.process_interleaved_f32(interleaved)?;
        self.state = if sanitized_non_finite > 0 {
            EngineState::Degraded {
                reason: EngineFaultReason::NonFiniteSamplesSanitized,
            }
        } else {
            EngineState::Active
        };

        Ok(ProcessTelemetry {
            requested_gain_db: self.requested_gain_db,
            input_peak_dbfs: linear_to_db(input_peak),
            output_peak_dbfs: lim.peak_output_dbfs,
            max_gain_reduction_db: lim.max_gain_reduction_db,
            limited_samples: lim.limited_samples,
            hard_clamped_samples: lim.hard_clamped_samples,
            sanitized_non_finite_samples: sanitized_non_finite,
            engine_state_code: self.state.code(),
        })
    }
}

/// Lock-free control-to-audio snapshot bridge (no Mutex, no heap allocations on audio thread).
/// Control threads publish target boost/ceiling/EQ atomically; the real-time audio callback
/// loads the latest snapshot and applies it cleanly on its own thread.
pub struct HorusAtomicDspBridge {
    boost_percent_bits: AtomicU32,
    ceiling_dbfs_bits: AtomicU32,
    bypass: AtomicBool,
    eq_dirty: AtomicBool,
    eq_band_bits: [AtomicU32; MAX_BANDS],
    eq_band_count: AtomicU32,
    audio_active: AtomicBool,
    engine: UnsafeCell<HorusDspEngine>,
}

// SAFETY:
// - All control fields are atomics (`AtomicU32`/`AtomicBool`).
// - `engine` is mutated exclusively while `audio_active` CAS guard is held (`Acquire`/`Release`),
//   preventing data races between control threads and the real-time audio callback.
unsafe impl Send for HorusAtomicDspBridge {}
unsafe impl Sync for HorusAtomicDspBridge {}

struct BusyGuard<'a>(&'a AtomicBool);
impl Drop for BusyGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

impl HorusAtomicDspBridge {
    pub fn new(sample_rate: u32, channels: usize, band_count: usize) -> Result<Self, DspError> {
        let engine = HorusDspEngine::new(sample_rate, channels, band_count)?;
        let eq_band_bits = core::array::from_fn(|_| AtomicU32::new(0.0_f32.to_bits()));
        Ok(Self {
            boost_percent_bits: AtomicU32::new(0.0_f32.to_bits()),
            ceiling_dbfs_bits: AtomicU32::new(HARD_CEILING_DBFS.to_bits()),
            bypass: AtomicBool::new(false),
            eq_dirty: AtomicBool::new(false),
            eq_band_bits,
            eq_band_count: AtomicU32::new(band_count as u32),
            audio_active: AtomicBool::new(false),
            engine: UnsafeCell::new(engine),
        })
    }

    /// Lock-free update safe to call from any UI/control thread.
    pub fn publish_boost_and_ceiling(&self, boost_percent: f32, ceiling_dbfs: f32, bypass: bool) {
        let safe_pct = if boost_percent.is_finite() {
            boost_percent.clamp(0.0, 100.0)
        } else {
            0.0
        };
        let safe_ceil = if ceiling_dbfs.is_finite() {
            ceiling_dbfs.clamp(limiter::MIN_CEILING_DBFS, HARD_CEILING_DBFS)
        } else {
            HARD_CEILING_DBFS
        };
        self.boost_percent_bits
            .store(safe_pct.to_bits(), Ordering::Release);
        self.ceiling_dbfs_bits
            .store(safe_ceil.to_bits(), Ordering::Release);
        self.bypass.store(bypass, Ordering::Release);
    }

    /// Lock-free EQ band snapshot update safe to call from any UI/control thread.
    pub fn publish_eq_bands(&self, gains_db: &[f32]) -> Result<(), DspError> {
        if gains_db.len() != 5 && gains_db.len() != 10 {
            return Err(DspError::UnsupportedBandCount(gains_db.len()));
        }
        for (i, &g) in gains_db.iter().enumerate() {
            if !g.is_finite() {
                return Err(DspError::NonFiniteInput {
                    field: "eq_band_db",
                });
            }
            let clamped = g.clamp(biquad::MIN_EQ_GAIN_DB, biquad::MAX_EQ_GAIN_DB);
            self.eq_band_bits[i].store(clamped.to_bits(), Ordering::Release);
        }
        self.eq_band_count
            .store(gains_db.len() as u32, Ordering::Release);
        self.eq_dirty.store(true, Ordering::Release);
        Ok(())
    }

    /// Real-time audio callback: zero locks, zero heap allocations.
    pub fn process_audio_callback(
        &self,
        interleaved: &mut [f32],
    ) -> Result<ProcessTelemetry, DspError> {
        if self
            .audio_active
            .compare_exchange(false, true, Ordering::Acquire, Ordering::Relaxed)
            .is_err()
        {
            return Err(DspError::ReentrancyConflict);
        }
        let _guard = BusyGuard(&self.audio_active);
        // SAFETY: unique access guaranteed by `audio_active` CAS guard.
        let engine = unsafe { &mut *self.engine.get() };

        let pct = f32::from_bits(self.boost_percent_bits.load(Ordering::Acquire));
        let ceil = f32::from_bits(self.ceiling_dbfs_bits.load(Ordering::Acquire));
        let bypass = self.bypass.load(Ordering::Acquire);

        let _ = engine.set_boost_percent(pct);
        let _ = engine.set_limiter_ceiling_dbfs(ceil);
        engine.set_bypass(bypass);

        if self.eq_dirty.swap(false, Ordering::AcqRel) {
            let count = (self.eq_band_count.load(Ordering::Acquire) as usize).min(MAX_BANDS);
            let mut stack_bands = [0.0_f32; MAX_BANDS];
            for (i, band) in stack_bands.iter_mut().enumerate().take(count) {
                *band = f32::from_bits(self.eq_band_bits[i].load(Ordering::Acquire));
            }
            let _ = engine.set_eq_bands_db(&stack_bands[..count]);
        }

        engine.process_interleaved_f32(interleaved)
    }
}

// ------------------------- C ABI FFI Exports (Android JNI / Desktop) -------------------------

/// Converts a percentage/ceiling pair to millibels without pointer or ownership contracts.
#[no_mangle]
pub extern "C" fn horus_dsp_percent_to_millibels(percent: f32, ceiling_db: f32) -> i32 {
    GainCurveConfig::new(ceiling_db)
        .and_then(|c| c.percent_to_millibels(percent))
        .unwrap_or(-1)
}

/// Allocates a bridge; the returned ownership handle must be destroyed exactly once by the caller.
#[no_mangle]
pub extern "C" fn horus_dsp_bridge_create(
    sample_rate: u32,
    channels: u32,
    band_count: u32,
) -> *mut HorusAtomicDspBridge {
    match HorusAtomicDspBridge::new(sample_rate, channels as usize, band_count as usize) {
        Ok(bridge) => Box::into_raw(Box::new(bridge)),
        Err(_) => core::ptr::null_mut(),
    }
}

/// # Safety
/// `handle` must be null or a valid pointer previously returned by `horus_dsp_bridge_create`
/// and must not be destroyed more than once.
#[no_mangle]
pub unsafe extern "C" fn horus_dsp_bridge_destroy(handle: *mut HorusAtomicDspBridge) {
    if !handle.is_null() {
        drop(Box::from_raw(handle));
    }
}

/// # Safety
/// `handle` must be null or a valid live pointer previously returned by
/// `horus_dsp_bridge_create`; it must not be concurrently destroyed. Runtime checks cover
/// nullness and alignment, while lifetime and allocation validity remain caller contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_dsp_bridge_set_params(
    handle: *const HorusAtomicDspBridge,
    boost_percent: f32,
    ceiling_dbfs: f32,
    bypass: bool,
) {
    if let Some(bridge) = handle.as_ref() {
        bridge.publish_boost_and_ceiling(boost_percent, ceiling_dbfs, bypass);
    }
}

/// # Safety
/// `handle` must be a valid live pointer from `horus_dsp_bridge_create`, `data` must point to at
/// least `len` writable `f32` samples when non-null, and `out_telemetry` must be null or valid
/// for writes. Runtime checks validate nullness, alignment, bounds, and address overflow;
/// allocation validity, lifetime, aliasing, and thread exclusivity remain caller contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_dsp_bridge_process_f32(
    handle: *const HorusAtomicDspBridge,
    data: *mut f32,
    len: usize,
    out_telemetry: *mut ProcessTelemetry,
) -> i32 {
    if handle.is_null() || !handle.is_aligned() {
        return -1;
    }
    let Some(bridge) = handle.as_ref() else {
        return -1;
    };
    if data.is_null() || len == 0 {
        return 0;
    }
    if !ffi_range_is_valid(data, len) {
        return -1;
    }
    if !out_telemetry.is_null() && !ffi_range_is_valid(out_telemetry, 1) {
        return -1;
    }
    let buf = slice::from_raw_parts_mut(data, len);
    match bridge.process_audio_callback(buf) {
        Ok(tel) => {
            if let Some(out) = out_telemetry.as_mut() {
                *out = tel;
            }
            0
        }
        Err(_) => -2,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::rust_dsp_bridge::{horus_dsp_create, horus_dsp_destroy, horus_dsp_process_f32};
    use core::f32::consts::PI;

    #[test]
    fn ffi_dsp_process_rejects_null_misaligned_and_overflow_ranges() {
        let handle = horus_dsp_create(48_000, 2);
        assert_eq!(
            unsafe {
                horus_dsp_process_f32(handle, core::ptr::null_mut(), 0, core::ptr::null_mut())
            },
            -1
        );
        let mut misaligned = [0_u8; 16];
        assert_eq!(
            unsafe {
                horus_dsp_process_f32(
                    handle,
                    misaligned.as_mut_ptr().add(1) as *mut f32,
                    1,
                    core::ptr::null_mut(),
                )
            },
            -1
        );
        let dangling = core::ptr::NonNull::<f32>::dangling().as_ptr();
        assert_eq!(
            unsafe {
                horus_dsp_process_f32(
                    handle,
                    dangling,
                    (isize::MAX as usize) + 1,
                    core::ptr::null_mut(),
                )
            },
            -2
        );
        unsafe { horus_dsp_destroy(handle) };
    }

    #[test]
    fn ffi_atomic_bridge_rejects_invalid_ranges() {
        let handle = horus_dsp_bridge_create(48_000, 2, 5);
        assert_eq!(
            unsafe {
                horus_dsp_bridge_process_f32(
                    handle,
                    core::ptr::null_mut(),
                    0,
                    core::ptr::null_mut(),
                )
            },
            0
        );
        let mut misaligned = [0_u8; 16];
        assert_eq!(
            unsafe {
                horus_dsp_bridge_process_f32(
                    handle,
                    misaligned.as_mut_ptr().add(1) as *mut f32,
                    1,
                    core::ptr::null_mut(),
                )
            },
            -1
        );
        unsafe { horus_dsp_bridge_destroy(handle) };
    }
    use std::sync::Arc;
    use std::thread;

    fn rms(buf: &[f32]) -> f32 {
        if buf.is_empty() {
            return 0.0;
        }
        let sum_sq: f64 = buf.iter().map(|&x| (x as f64) * (x as f64)).sum();
        (sum_sq / buf.len() as f64).sqrt() as f32
    }

    #[test]
    fn test_nan_and_inf_rejected_and_sanitized() {
        let curve = GainCurveConfig::default();
        assert!(matches!(
            curve.percent_to_db(f32::NAN),
            Err(DspError::NonFiniteInput { .. })
        ));
        assert!(matches!(
            curve.percent_to_db(f32::INFINITY),
            Err(DspError::NonFiniteInput { .. })
        ));
        assert!(matches!(
            curve.percent_to_db(f32::NEG_INFINITY),
            Err(DspError::NonFiniteInput { .. })
        ));
        assert!(matches!(
            curve.percent_to_db(-1.0),
            Err(DspError::OutOfRange { .. })
        ));
        assert!(matches!(
            curve.percent_to_db(101.0),
            Err(DspError::OutOfRange { .. })
        ));

        let mut engine = HorusDspEngine::new(48_000, 2, 10).unwrap();
        let mut bad_eq = [0.0_f32; 10];
        bad_eq[3] = f32::NAN;
        assert!(matches!(
            engine.set_eq_bands_db(&bad_eq),
            Err(DspError::NonFiniteInput { .. })
        ));
        bad_eq[3] = f32::INFINITY;
        assert!(matches!(
            engine.set_eq_bands_db(&bad_eq),
            Err(DspError::NonFiniteInput { .. })
        ));

        let mut buf = vec![
            f32::NAN,
            f32::INFINITY,
            f32::NEG_INFINITY,
            1.0e-30,
            0.25,
            -0.25,
            0.0,
            0.0,
        ];
        let tel = engine.process_interleaved_f32(&mut buf).unwrap();
        assert_eq!(tel.sanitized_non_finite_samples, 3);
        assert!(buf.iter().all(|s| s.is_finite()));
        assert_eq!(
            engine.state(),
            EngineState::Degraded {
                reason: EngineFaultReason::NonFiniteSamplesSanitized
            }
        );
    }

    #[test]
    fn test_monotonic_gain_mapping_and_millibels() {
        let curve = GainCurveConfig::new(20.0).unwrap();
        let mut prev_db = -1.0_f32;
        let mut prev_mb = -1_i32;
        for pct in 0..=100 {
            let db = curve.percent_to_db(pct as f32).unwrap();
            let mb = curve.percent_to_millibels(pct as f32).unwrap();
            assert!(
                db >= prev_db,
                "gain dB must be monotonic at {pct}%: {db} < {prev_db}"
            );
            assert!(
                mb >= prev_mb,
                "millibels must be monotonic at {pct}%: {mb} < {prev_mb}"
            );
            assert!(db <= 20.0 + 1.0e-5);
            prev_db = db;
            prev_mb = mb;
        }
        assert_eq!(curve.percent_to_millibels(0.0).unwrap(), 0);
        assert_eq!(curve.percent_to_millibels(100.0).unwrap(), 2000);
        assert_eq!(horus_dsp_percent_to_millibels(100.0, 12.0), 1200);
        assert_eq!(horus_dsp_percent_to_millibels(f32::NAN, 12.0), -1);
    }

    #[test]
    fn test_sine_sweep_through_eq_and_limiter() {
        let sr = 48_000_u32;
        let mut engine = HorusDspEngine::new(sr, 2, 10).unwrap();
        // Boost 1 kHz (band 5) by +6 dB, cut 16 kHz (band 9) by -6 dB
        engine
            .set_eq_bands_db(&[0.0, 0.0, 0.0, 0.0, 0.0, 6.0, 0.0, 0.0, 0.0, -6.0])
            .unwrap();
        let frames = 24_000; // 0.5 s log sweep 20 Hz -> 20 kHz
        let f0 = 20.0_f64;
        let f1 = 20_000.0_f64;
        let duration = frames as f64 / sr as f64;
        let k = (f1 / f0).ln() / duration;

        let mut sweep = vec![0.0_f32; frames * 2];
        for n in 0..frames {
            let t = n as f64 / sr as f64;
            let phase = 2.0 * core::f64::consts::PI * f0 * ((k * t).exp() - 1.0) / k;
            let s = (0.35 * phase.sin()) as f32;
            sweep[n * 2] = s;
            sweep[n * 2 + 1] = s;
        }

        let tel = engine.process_interleaved_f32(&mut sweep).unwrap();
        assert!(sweep.iter().all(|s| s.is_finite()));
        assert!(tel.output_peak_dbfs <= HARD_CEILING_DBFS + 0.01);
        assert!(
            rms(&sweep) > 0.1,
            "sine sweep energy should survive EQ + limiter cleanly"
        );
    }

    #[test]
    fn test_impulse_response_stability_and_tail_decay() {
        let mut engine = HorusDspEngine::new(48_000, 2, 10).unwrap();
        engine
            .set_eq_bands_db(&[4.0, 3.0, 2.0, 0.0, -2.0, 3.0, 1.0, -1.0, 2.0, 4.0])
            .unwrap();
        let mut buf = vec![0.0_f32; 4096 * 2];
        buf[0] = 1.0;
        buf[1] = 1.0;

        let tel = engine.process_interleaved_f32(&mut buf).unwrap();
        assert!(buf.iter().all(|s| s.is_finite()));
        assert!(tel.output_peak_dbfs <= HARD_CEILING_DBFS + 0.01);
        // Verify impulse tail decays close to zero by end of 4096-frame window (BIBO stability)
        let tail_peak = buf[buf.len() - 256..]
            .iter()
            .map(|s| s.abs())
            .fold(0.0_f32, f32::max);
        assert!(
            tail_peak < 1.0e-3,
            "impulse tail must decay stably, got {tail_peak}"
        );
    }

    #[test]
    fn test_white_noise_sustained_processing() {
        let mut engine = HorusDspEngine::new(48_000, 2, 5).unwrap();
        engine
            .set_gain_curve(GainCurveConfig::new(20.0).unwrap())
            .unwrap();
        engine.set_boost_percent(100.0).unwrap(); // +20 dB into white noise
        engine.set_eq_bands_db(&[4.0, 2.0, 0.0, 3.0, 4.0]).unwrap();

        // Deterministic xorshift32 white noise in [-1.0, 1.0]
        let mut seed: u32 = 0x1357_9BDF;
        let mut noise = vec![0.0_f32; 16_384 * 2];
        for s in noise.iter_mut() {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            *s = ((seed as f32) / (u32::MAX as f32)) * 2.0 - 1.0;
        }

        let tel = engine.process_interleaved_f32(&mut noise).unwrap();
        let ceil = db_to_linear(HARD_CEILING_DBFS);
        let max_sample = noise.iter().map(|s| s.abs()).fold(0.0_f32, f32::max);
        assert!(noise.iter().all(|s| s.is_finite()));
        assert!(
            max_sample <= ceil + 1.0e-6,
            "white noise peak {max_sample} exceeded -0.3 dBFS ceiling ({ceil})"
        );
        assert!(tel.limited_samples > 0);
        assert!(tel.max_gain_reduction_db > 6.0);
    }

    #[test]
    fn test_peak_ceiling_enforced_at_minus_1_0_dbtp() {
        let mut engine = HorusDspEngine::new(48_000, 2, 10).unwrap();
        assert_eq!(engine.limiter_ceiling_dbfs(), -1.0);
        // Reject ceiling above -1.0 dBTP
        assert!(matches!(
            engine.set_limiter_ceiling_dbfs(0.0),
            Err(DspError::OutOfRange { .. })
        ));
        engine
            .set_gain_curve(GainCurveConfig::new(64.0).unwrap())
            .unwrap();
        engine.set_boost_percent(100.0).unwrap(); // +64 dB drive into full-scale 0 dBFS sine

        let mut sine = vec![0.0_f32; 8_192 * 2];
        for n in 0..8_192 {
            let s = (2.0 * PI * 440.0 * n as f32 / 48_000.0).sin();
            sine[n * 2] = s;
            sine[n * 2 + 1] = s;
        }

        let tel = engine.process_interleaved_f32(&mut sine).unwrap();
        let expected_linear_ceiling = db_to_linear(-1.0); // 0.89125094
        let observed_peak = sine.iter().map(|s| s.abs()).fold(0.0_f32, f32::max);
        assert!(
            observed_peak <= expected_linear_ceiling + 1.0e-5,
            "observed linear peak {observed_peak} exceeded -1.0 dBTP ({expected_linear_ceiling})"
        );
        assert!(
            tel.output_peak_dbfs <= -1.0 + 0.01,
            "telemetry output peak {} dBFS exceeded -1.0 dBTP",
            tel.output_peak_dbfs
        );
        assert!(tel.limited_samples > 0);
    }

    #[test]
    fn test_channel_mismatch_rejected_cleanly() {
        let mut engine = HorusDspEngine::new(48_000, 2, 10).unwrap();
        let mut odd_buf = vec![0.1_f32; 5];
        let err = engine.process_interleaved_f32(&mut odd_buf).unwrap_err();
        assert_eq!(
            err,
            DspError::ChannelBufferMismatch {
                samples: 5,
                channels: 2
            }
        );
        assert_eq!(
            engine.state(),
            EngineState::Failed {
                reason: EngineFaultReason::ChannelMismatch
            }
        );
    }

    #[test]
    fn test_sample_rate_change_recomputes_filters_cleanly() {
        let mut engine = HorusDspEngine::new(44_100, 2, 10).unwrap();
        engine
            .set_eq_bands_db(&[3.0, 2.0, 1.0, 0.0, 0.0, 2.0, 2.0, 1.0, 0.0, 3.0])
            .unwrap();

        for &sr in &[44_100_u32, 48_000, 96_000, 192_000] {
            engine.set_sample_rate(sr).unwrap();
            assert_eq!(engine.sample_rate(), sr);
            let mut block = vec![0.0_f32; 1024 * 2];
            for n in 0..1024 {
                let v = 0.5 * (2.0 * PI * 1000.0 * n as f32 / sr as f32).sin();
                block[n * 2] = v;
                block[n * 2 + 1] = v;
            }
            let tel = engine.process_interleaved_f32(&mut block).unwrap();
            assert!(block.iter().all(|s| s.is_finite()));
            assert!(tel.output_peak_dbfs <= HARD_CEILING_DBFS + 0.01);
        }
        assert!(matches!(
            engine.set_sample_rate(0),
            Err(DspError::InvalidSampleRate(0))
        ));
    }

    #[test]
    fn test_lock_free_atomic_bridge_concurrent_updates() {
        let bridge = Arc::new(HorusAtomicDspBridge::new(48_000, 2, 10).unwrap());
        let writer = Arc::clone(&bridge);
        let control_thread = thread::spawn(move || {
            for step in 0..200 {
                let pct = (step % 101) as f32;
                writer.publish_boost_and_ceiling(pct, HARD_CEILING_DBFS, false);
                let _ =
                    writer.publish_eq_bands(&[1.0, 0.0, 0.0, 0.0, 0.0, 2.0, 0.0, 0.0, 0.0, 1.0]);
            }
        });

        let ceil = db_to_linear(HARD_CEILING_DBFS);
        let mut block = vec![0.0_f32; 512 * 2];
        for _ in 0..150 {
            for (i, s) in block.iter_mut().enumerate() {
                *s = 0.7 * (2.0 * PI * 440.0 * (i / 2) as f32 / 48_000.0).sin();
            }
            let tel = bridge.process_audio_callback(&mut block).unwrap();
            assert!(block
                .iter()
                .all(|s| s.is_finite() && s.abs() <= ceil + 1.0e-5));
            assert!(tel.output_peak_dbfs <= HARD_CEILING_DBFS + 0.01);
        }
        control_thread.join().unwrap();
    }

    #[test]
    fn test_iptv_arabic_normalization_matches_phase2_rules() {
        assert_eq!(
            iptv::normalize_search_text("أحمد"),
            iptv::normalize_search_text("احمد")
        );
        assert_eq!(
            iptv::normalize_search_text("مدرسة"),
            iptv::normalize_search_text("مدرسه")
        );
        assert_eq!(
            iptv::normalize_search_text("كِتَاب"),
            iptv::normalize_search_text("كتاب")
        );
    }
}
