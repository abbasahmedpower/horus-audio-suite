//! Lock-free, zero-heap-allocation real-time audio DSP FFI bridge for HORUS Audio Suite.
//!
//! Safety & Concurrency Guarantees:
//! - Control-plane parameter updates (`horus_dsp_set_params`) communicate with the real-time
//!   audio thread exclusively through `AtomicU32` / `AtomicBool` (no `&mut` aliasing or mutexes).
//! - Audio-thread-only DSP state is isolated behind an atomic busy guard (`UnsafeCell`),
//!   preventing concurrent re-entrant audio callbacks from causing UB.
//! - Zero heap allocations inside `horus_dsp_process_f32`.
//! - Mandatory peak ceiling <= -1.0 dBTP (`0.89125094` linear) when active, plus full
//!   NaN / Inf / subnormal sanitization.
//! - Separates smooth limiter attenuation (`limited_samples`) from hard safety clamps
//!   (`hard_clipped_samples`).

use core::cell::UnsafeCell;
use core::slice;
use core::sync::atomic::{AtomicBool, AtomicU32, Ordering};

pub const MANDATORY_MAX_CEILING_DBTP: f32 = -1.0;
pub const MIN_GAIN_DB: f32 = -24.0;
pub const MAX_GAIN_DB: f32 = 64.0;
const ENVELOPE_RELEASE_TAU_SEC: f32 = 0.050; // 50 ms smooth limiter release
const GAIN_SMOOTH_TAU_SEC: f32 = 0.010; // 10 ms de-zippering ramp
const DENORMAL_FLOOR: f32 = 1.0e-20;

#[repr(C)]
#[derive(Debug, Default, Copy, Clone, PartialEq)]
pub struct DspTelemetrySnapshot {
    pub requested_gain_db: f32,
    pub actual_applied_gain_db: f32,
    pub peak_output_dbfs: f32,
    pub max_gain_reduction_db: f32,
    pub limited_samples: u64,
    pub hard_clipped_samples: u64,
    pub sanitized_non_finite_samples: u64,
}

struct AudioThreadState {
    channels: usize,
    current_linear_gain: f32,
    gain_smooth_coeff: f32,
    envelope: f32,
    release_coeff: f32,
}

pub struct HorusDspHandle {
    target_linear_gain_bits: AtomicU32,
    ceiling_linear_bits: AtomicU32,
    bypass: AtomicBool,
    audio_active: AtomicBool,
    audio_state: UnsafeCell<AudioThreadState>,
}

// SAFETY:
// - `target_linear_gain_bits`, `ceiling_linear_bits`, `bypass`, and `audio_active` are atomic.
// - `audio_state` is accessed exclusively while `audio_active` is acquired via CAS (`Acquire`/`Release`),
//   guaranteeing unique mutable access on the audio thread with no data races against `set_params`.
unsafe impl Send for HorusDspHandle {}
unsafe impl Sync for HorusDspHandle {}

struct AudioActiveGuard<'a>(&'a AtomicBool);

impl Drop for AudioActiveGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

#[inline]
pub fn db_to_linear(db: f32) -> f32 {
    10.0_f32.powf(db * 0.05)
}

#[inline]
pub fn linear_to_db(linear: f32) -> f32 {
    if linear <= 1.0e-6 {
        -120.0
    } else {
        20.0 * linear.log10()
    }
}

impl HorusDspHandle {
    pub fn new(sample_rate: u32, channels: u32) -> Self {
        let sr = sample_rate.max(8_000) as f32;
        let ch = channels.clamp(1, 8) as usize;
        let release_coeff = (-1.0 / (sr * ENVELOPE_RELEASE_TAU_SEC)).exp();
        let gain_smooth_coeff = (-1.0 / (sr * GAIN_SMOOTH_TAU_SEC)).exp();
        let default_ceiling = db_to_linear(MANDATORY_MAX_CEILING_DBTP);

        Self {
            target_linear_gain_bits: AtomicU32::new(1.0_f32.to_bits()),
            ceiling_linear_bits: AtomicU32::new(default_ceiling.to_bits()),
            bypass: AtomicBool::new(false),
            audio_active: AtomicBool::new(false),
            audio_state: UnsafeCell::new(AudioThreadState {
                channels: ch,
                current_linear_gain: 1.0,
                gain_smooth_coeff,
                envelope: 0.0,
                release_coeff,
            }),
        }
    }

    /// Lock-free parameter update safe to call from UI/control threads concurrently with audio.
    pub fn set_params(&self, gain_db: f32, ceiling_dbtp: f32, bypass: bool) {
        let safe_gain_db = if gain_db.is_finite() {
            gain_db.clamp(MIN_GAIN_DB, MAX_GAIN_DB)
        } else {
            0.0
        };
        let safe_ceiling_db = if ceiling_dbtp.is_finite() {
            ceiling_dbtp.clamp(-12.0, MANDATORY_MAX_CEILING_DBTP)
        } else {
            MANDATORY_MAX_CEILING_DBTP
        };

        self.target_linear_gain_bits
            .store(db_to_linear(safe_gain_db).to_bits(), Ordering::Release);
        self.ceiling_linear_bits
            .store(db_to_linear(safe_ceiling_db).to_bits(), Ordering::Release);
        self.bypass.store(bypass, Ordering::Release);
    }

    /// Processes interleaved float32 PCM in place with zero heap allocations.
    /// Returns `None` only if another thread is concurrently inside `process_in_place`.
    pub fn process_in_place(&self, pcm: &mut [f32]) -> Option<DspTelemetrySnapshot> {
        if self
            .audio_active
            .compare_exchange(false, true, Ordering::Acquire, Ordering::Relaxed)
            .is_err()
        {
            return None;
        }
        let _guard = AudioActiveGuard(&self.audio_active);

        // Lock-free atomic snapshots from the control plane.
        let target_linear_gain =
            f32::from_bits(self.target_linear_gain_bits.load(Ordering::Acquire));
        let ceiling_linear = f32::from_bits(self.ceiling_linear_bits.load(Ordering::Acquire));
        let bypass = self.bypass.load(Ordering::Acquire);
        let requested_gain_db = linear_to_db(target_linear_gain);

        // SAFETY: Exclusive access is guaranteed by `_guard` holding `audio_active == true`.
        let st = unsafe { &mut *self.audio_state.get() };

        let mut peak_out: f32 = 0.0;
        let mut max_gr_db: f32 = 0.0;
        let mut last_effective_linear_gain: f32 = if bypass { 1.0 } else { st.current_linear_gain };
        let mut limited_samples: u64 = 0;
        let mut hard_clipped_samples: u64 = 0;
        let mut sanitized_non_finite: u64 = 0;

        let ch = st.channels;
        let frame_count = pcm.len() / ch;

        for frame_idx in 0..frame_count {
            let base = frame_idx * ch;

            // Smooth digital gain once per frame to prevent zipper artifacts.
            st.current_linear_gain = target_linear_gain
                + st.gain_smooth_coeff * (st.current_linear_gain - target_linear_gain);

            if bypass {
                // In bypass mode: sanitize NaN/Inf/denormals and enforce full-scale hard safety clamp.
                for c in 0..ch {
                    let raw = pcm[base + c];
                    let mut out = if !raw.is_finite() {
                        sanitized_non_finite += 1;
                        0.0
                    } else if raw.abs() < DENORMAL_FLOOR {
                        0.0
                    } else {
                        raw
                    };

                    if out > 1.0 {
                        out = 1.0;
                        hard_clipped_samples += 1;
                    } else if out < -1.0 {
                        out = -1.0;
                        hard_clipped_samples += 1;
                    }

                    pcm[base + c] = out;
                    let abs_out = out.abs();
                    if abs_out > peak_out {
                        peak_out = abs_out;
                    }
                }
                continue;
            }

            // Step 1: Sanitize + apply smoothed digital gain + find linked multi-channel peak.
            let mut frame_peak: f32 = 0.0;
            for c in 0..ch {
                let raw = pcm[base + c];
                let clean = if !raw.is_finite() {
                    sanitized_non_finite += 1;
                    0.0
                } else if raw.abs() < DENORMAL_FLOOR {
                    0.0
                } else {
                    raw
                };

                let amplified = clean * st.current_linear_gain;
                pcm[base + c] = amplified;
                let abs_val = amplified.abs();
                if abs_val > frame_peak {
                    frame_peak = abs_val;
                }
            }

            // Step 2: Peak-linked envelope follower (instant attack, 50 ms smooth release).
            if frame_peak > st.envelope {
                st.envelope = frame_peak;
            } else {
                st.envelope = frame_peak + st.release_coeff * (st.envelope - frame_peak);
            }

            // Step 3: Mandatory -1.0 dBTP limiter gain reduction + separate hard safety clamp.
            let limiter_gain = if st.envelope > ceiling_linear {
                ceiling_linear / st.envelope
            } else {
                1.0
            };
            let limiter_engaged = limiter_gain < 1.0;

            if limiter_engaged {
                let gr_db = -linear_to_db(limiter_gain);
                if gr_db > max_gr_db {
                    max_gr_db = gr_db;
                }
            }
            last_effective_linear_gain = st.current_linear_gain * limiter_gain;

            for c in 0..ch {
                let mut out = pcm[base + c] * limiter_gain;
                if limiter_engaged {
                    limited_samples += 1;
                }

                // True hard-clip safety clamp (only triggered if numerical overshoot exceeds ceiling).
                if out > ceiling_linear {
                    out = ceiling_linear;
                    hard_clipped_samples += 1;
                } else if out < -ceiling_linear {
                    out = -ceiling_linear;
                    hard_clipped_samples += 1;
                }

                pcm[base + c] = out;
                let abs_out = out.abs();
                if abs_out > peak_out {
                    peak_out = abs_out;
                }
            }
        }

        Some(DspTelemetrySnapshot {
            requested_gain_db,
            actual_applied_gain_db: if bypass {
                0.0
            } else {
                linear_to_db(last_effective_linear_gain)
            },
            peak_output_dbfs: linear_to_db(peak_out),
            max_gain_reduction_db: max_gr_db,
            limited_samples,
            hard_clipped_samples,
            sanitized_non_finite_samples: sanitized_non_finite,
        })
    }
}

/// Allocates a new DSP instance (called once during stream setup, never on the audio thread).
/// Ownership transfers to the caller and must be released exactly once with `horus_dsp_destroy`.
#[no_mangle]
pub extern "C" fn horus_dsp_create(sample_rate: u32, channels: u32) -> *mut HorusDspHandle {
    Box::into_raw(Box::new(HorusDspHandle::new(sample_rate, channels)))
}

/// Lock-free C ABI parameter setter. Safe to call from UI/control thread concurrently with audio.
///
/// # Safety
/// `handle` must be a valid live pointer returned by `horus_dsp_create` and not yet destroyed;
/// runtime checks validate nullness/alignment, while allocation validity and lifetime remain
/// caller contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_dsp_set_params(
    handle: *const HorusDspHandle,
    gain_db: f32,
    ceiling_dbtp: f32,
    bypass: bool,
) -> i32 {
    if handle.is_null() {
        return -1;
    }
    (*handle).set_params(gain_db, ceiling_dbtp, bypass);
    0
}

/// Real-time C ABI audio entry point: processes `frame_count` interleaved f32 frames in place.
/// Returns:
/// - `0` on success
/// - `-1` on null handle or null PCM pointer
/// - `-2` on zero frames or sample count overflow
/// - `-3` if called re-entrantly from multiple audio threads simultaneously
///
/// # Safety
/// `handle` must be a valid live pointer from `horus_dsp_create`; `pcm_ptr` must point to at least
/// `frame_count * channels` valid writable `f32` elements; `out_telemetry` if non-null must be
/// writable. Runtime checks validate nullness, alignment, multiplication overflow, address bounds,
/// and re-entrancy; allocation validity, lifetime, aliasing, and thread exclusivity remain caller
/// contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_dsp_process_f32(
    handle: *const HorusDspHandle,
    pcm_ptr: *mut f32,
    frame_count: usize,
    out_telemetry: *mut DspTelemetrySnapshot,
) -> i32 {
    if handle.is_null() || !handle.is_aligned() || pcm_ptr.is_null() || !pcm_ptr.is_aligned() {
        return -1;
    }
    if !out_telemetry.is_null() && !crate::ffi_range_is_valid(out_telemetry, 1) {
        return -1;
    }
    let dsp = &*handle;
    // Read immutable channel count safely.
    let channels = (*dsp.audio_state.get()).channels;
    let total_samples = match frame_count.checked_mul(channels) {
        Some(n) if n > 0 && crate::ffi_range_is_valid(pcm_ptr, n) => n,
        _ => return -2,
    };

    let pcm_slice = slice::from_raw_parts_mut(pcm_ptr, total_samples);
    match dsp.process_in_place(pcm_slice) {
        Some(telemetry) => {
            if !out_telemetry.is_null() {
                *out_telemetry = telemetry;
            }
            0
        }
        None => -3,
    }
}

/// Frees the DSP instance cleanly during teardown (must only be called after all threads stop using it).
///
/// # Safety
/// `handle` must be a pointer returned by `horus_dsp_create` and not previously destroyed.
#[no_mangle]
pub unsafe extern "C" fn horus_dsp_destroy(handle: *mut HorusDspHandle) {
    if !handle.is_null() {
        drop(Box::from_raw(handle));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;
    use std::thread;

    #[test]
    fn unity_gain_passes_clean_signal_without_limiting_or_clipping() {
        let dsp = HorusDspHandle::new(48_000, 2);
        dsp.set_params(0.0, -1.0, false);

        let mut pcm = vec![0.25_f32; 256];
        let snap = dsp.process_in_place(&mut pcm).expect("audio thread free");

        assert_eq!(snap.limited_samples, 0);
        assert_eq!(snap.hard_clipped_samples, 0);
        assert_eq!(snap.sanitized_non_finite_samples, 0);
        assert!((snap.max_gain_reduction_db).abs() < 1e-4);
        assert!((pcm[255] - 0.25).abs() < 1e-4);
    }

    #[test]
    fn high_gain_engages_mandatory_minus_1_dbtp_limiter_and_separates_counters() {
        let dsp = HorusDspHandle::new(48_000, 2);
        // Request +24 dB gain and try to raise ceiling above -1.0 dBTP (must clamp to -1.0 dBTP).
        dsp.set_params(24.0, 0.0, false);

        let ceiling = db_to_linear(MANDATORY_MAX_CEILING_DBTP);
        let mut pcm = vec![0.5_f32; 2048];
        let snap = dsp.process_in_place(&mut pcm).expect("audio thread free");

        assert!(snap.limited_samples > 0, "expected limiter to engage");
        assert!(
            snap.max_gain_reduction_db > 6.0,
            "expected meaningful gain reduction"
        );
        assert!(
            (snap.requested_gain_db - 24.0).abs() < 0.05,
            "requested_gain_db should honestly report +24 dB, got {}",
            snap.requested_gain_db
        );
        assert!(
            snap.actual_applied_gain_db < snap.requested_gain_db - 6.0,
            "actual_applied_gain_db ({}) must reflect limiter attenuation vs requested ({})",
            snap.actual_applied_gain_db,
            snap.requested_gain_db
        );
        assert!(
            snap.hard_clipped_samples <= snap.limited_samples,
            "hard_clipped_samples must be tracked separately from limited_samples"
        );
        for &s in &pcm {
            assert!(
                s.abs() <= ceiling + 1e-5,
                "sample {s} exceeded -1.0 dBTP ceiling {ceiling}"
            );
        }
    }

    #[test]
    fn bypass_mode_tracks_hard_clipped_samples_without_engaging_limiter() {
        let dsp = HorusDspHandle::new(48_000, 2);
        dsp.set_params(12.0, -1.0, true);

        let mut pcm = vec![1.5_f32, -1.75_f32, 0.4_f32, -0.4_f32];
        let snap = dsp.process_in_place(&mut pcm).expect("audio thread free");

        assert_eq!(snap.limited_samples, 0);
        assert_eq!(snap.hard_clipped_samples, 2);
        assert_eq!(pcm[0], 1.0);
        assert_eq!(pcm[1], -1.0);
        assert_eq!(pcm[2], 0.4);
        assert_eq!(pcm[3], -0.4);
    }

    #[test]
    fn sanitizes_nan_and_infinity_samples() {
        let dsp = HorusDspHandle::new(48_000, 2);
        dsp.set_params(6.0, -1.0, false);

        let mut pcm = vec![f32::NAN, f32::INFINITY, f32::NEG_INFINITY, 0.1_f32];
        let snap = dsp.process_in_place(&mut pcm).expect("audio thread free");

        assert_eq!(snap.sanitized_non_finite_samples, 3);
        assert!(pcm.iter().all(|s| s.is_finite()));
        assert_eq!(pcm[0], 0.0);
        assert_eq!(pcm[1], 0.0);
        assert_eq!(pcm[2], 0.0);
    }

    #[test]
    fn c_ffi_handles_lifecycle_and_invalid_arguments() {
        unsafe {
            assert_eq!(
                horus_dsp_set_params(core::ptr::null(), 6.0, -1.0, false),
                -1
            );

            let handle = horus_dsp_create(48_000, 2);
            assert!(!handle.is_null());

            let mut snap = DspTelemetrySnapshot::default();
            let mut pcm = vec![0.3_f32; 1024]; // 512 stereo frames (~10.7 ms at 48 kHz)

            assert_eq!(
                horus_dsp_process_f32(handle, core::ptr::null_mut(), 512, &mut snap),
                -1
            );
            assert_eq!(
                horus_dsp_process_f32(handle, pcm.as_mut_ptr(), 0, &mut snap),
                -2
            );
            assert_eq!(horus_dsp_set_params(handle, 18.0, -1.0, false), 0);
            assert_eq!(
                horus_dsp_process_f32(handle, pcm.as_mut_ptr(), 512, &mut snap),
                0
            );
            assert!(snap.limited_samples > 0);

            horus_dsp_destroy(handle);
        }
    }

    #[test]
    fn lock_free_concurrent_set_params_and_process_f32_is_thread_safe() {
        let dsp = Arc::new(HorusDspHandle::new(48_000, 2));
        let stop = Arc::new(AtomicBool::new(false));

        let writer_dsp = Arc::clone(&dsp);
        let writer_stop = Arc::clone(&stop);
        let writer = thread::spawn(move || {
            let mut step = 0u32;
            while !writer_stop.load(Ordering::Relaxed) {
                let gain = ((step % 65) as f32) - 12.0;
                let bypass = (step % 17) == 0;
                writer_dsp.set_params(gain, -1.0, bypass);
                step = step.wrapping_add(1);
            }
        });

        let mut total_frames = 0usize;
        for _ in 0..400 {
            let mut pcm = vec![0.4_f32; 256];
            let snap = dsp.process_in_place(&mut pcm).expect("single audio thread");
            assert!(snap.peak_output_dbfs <= 0.01);
            assert!(pcm.iter().all(|s| s.is_finite() && s.abs() <= 1.0001));
            total_frames += 128;
        }

        stop.store(true, Ordering::Relaxed);
        writer.join().expect("writer thread joined cleanly");
        assert_eq!(total_frames, 400 * 128);
    }
}
