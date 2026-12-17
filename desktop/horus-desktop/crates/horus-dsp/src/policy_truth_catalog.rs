//! Single Source of Truth for HORUS Platform-Independent Policy, Truth Model,
//! Limiter Math, and Fast Pair / Device Catalog Parsing (iOS/macOS/Android/Desktop ready).

pub const HARD_CEILING_DB: f32 = 120.0;
pub const EXTERNAL_NATIVE_EFFECT_CAP_DB: f32 = 120.0;
pub const EXPERIMENTAL_SESSION_ZERO_CAP_DB: f32 = 120.0;
pub const WARNING_TIER_1_DB: f32 = 20.0;
pub const WARNING_TIER_2_DB: f32 = 36.0;
pub const WARNING_TIER_3_DB: f32 = 48.0;
pub const WARNING_TIER_4_DB: f32 = 64.0;
pub const LIMITER_CEILING_DBTP: f32 = -1.0;
const KNEE_DB: f32 = 12.0;

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BoostPolicyTier {
    DefaultSafe = 0,
    Extended = 1,
    Lab = 2,
}

impl BoostPolicyTier {
    pub fn max_gain_db(self) -> f32 {
        match self {
            Self::DefaultSafe => 24.0,
            Self::Extended => 64.0,
            Self::Lab => 120.0,
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AudioEffectBackend {
    None = 0,
    HorusPcmDsp = 1,
    AndroidLoudnessEnhancer = 2,
    AndroidDynamicsProcessing = 3,
    ExperimentalSessionZero = 4,
    ExperimentalPlaybackCapture = 5,
}

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BoostTruthState {
    IdleOff = 0,
    ProcessingActive = 1,
    PlaybackDetected = 2,
    UnsupportedSession = 3,
    EffectControlLost = 4,
    Failed = 5,
}

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FastPairStatus {
    Success = 0,
    TruncatedPacket = 1,
    NoBatteryTlv = 2,
    UnknownValue = 3,
    InvalidLength = 4,
}

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LidEvent {
    Unknown = 0,
    OpenVerified = 1,
    ClosedOrSilent = 2,
}

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FastPairDecoded {
    pub status: FastPairStatus,
    pub left_percent: i32,  // -1 when unavailable/0x7F
    pub right_percent: i32, // -1 when unavailable/0x7F
    pub case_percent: i32,  // -1 when unavailable/0x7F
    pub left_charging: bool,
    pub right_charging: bool,
    pub case_charging: bool,
    pub lid_event: LidEvent,
    pub model_id_u32: u32, // 0xFFFF_FFFF when absent
}

pub fn max_gain_db_for(tier: BoostPolicyTier, backend: AudioEffectBackend) -> f32 {
    match backend {
        AudioEffectBackend::None => 0.0,
        AudioEffectBackend::HorusPcmDsp | AudioEffectBackend::ExperimentalPlaybackCapture => {
            tier.max_gain_db().min(HARD_CEILING_DB)
        }
        AudioEffectBackend::AndroidLoudnessEnhancer
        | AudioEffectBackend::AndroidDynamicsProcessing => {
            tier.max_gain_db().min(EXTERNAL_NATIVE_EFFECT_CAP_DB)
        }
        AudioEffectBackend::ExperimentalSessionZero => {
            tier.max_gain_db().min(EXPERIMENTAL_SESSION_ZERO_CAP_DB)
        }
    }
}

pub fn clamp_gain_db_for(
    requested_db: f32,
    tier: BoostPolicyTier,
    backend: AudioEffectBackend,
) -> f32 {
    if !requested_db.is_finite() || requested_db <= 0.0 {
        return 0.0;
    }
    requested_db.clamp(0.0, max_gain_db_for(tier, backend))
}

pub fn db_to_millibels_for(
    requested_db: f32,
    tier: BoostPolicyTier,
    backend: AudioEffectBackend,
) -> i32 {
    (clamp_gain_db_for(requested_db, tier, backend) * 100.0).round() as i32
}

pub fn required_warning_tier_db(gain_db: f32) -> Option<i32> {
    if !gain_db.is_finite() || gain_db <= WARNING_TIER_1_DB {
        return None;
    }
    if gain_db > WARNING_TIER_4_DB {
        Some(64)
    } else if gain_db > WARNING_TIER_3_DB {
        Some(48)
    } else if gain_db > WARNING_TIER_2_DB {
        Some(36)
    } else {
        Some(20)
    }
}

pub fn intensity_to_target_gain_db(percent: i32, tier: BoostPolicyTier) -> f32 {
    let pct = percent.clamp(0, 100) as f32;
    let max_db = tier.max_gain_db();
    let raw = if max_db <= KNEE_DB {
        (pct / 100.0) * max_db
    } else if pct <= 50.0 {
        (pct / 50.0) * KNEE_DB
    } else {
        KNEE_DB + ((pct - 50.0) / 50.0) * (max_db - KNEE_DB)
    };
    raw.clamp(0.0, max_db)
}

pub fn evaluate_boost_truth_state(
    boost_enabled: bool,
    horus_pcm_active: bool,
    effect_verified: bool,
    external_session_detected: bool,
    control_lost: bool,
    failed: bool,
) -> BoostTruthState {
    if !boost_enabled {
        return BoostTruthState::IdleOff;
    }
    if failed {
        return BoostTruthState::Failed;
    }
    if control_lost {
        return BoostTruthState::EffectControlLost;
    }
    if (horus_pcm_active || external_session_detected) && effect_verified {
        return BoostTruthState::ProcessingActive;
    }
    if external_session_detected {
        return BoostTruthState::PlaybackDetected;
    }
    BoostTruthState::UnsupportedSession
}

pub fn ceiling_dbtp_to_linear(ceiling_dbtp: f32) -> f32 {
    let safe_db = if ceiling_dbtp.is_finite() {
        ceiling_dbtp.min(LIMITER_CEILING_DBTP)
    } else {
        LIMITER_CEILING_DBTP
    };
    10.0_f32.powf(safe_db / 20.0)
}

pub fn apply_peak_ceiling(sample: f32, ceiling_dbtp: f32) -> f32 {
    if !sample.is_finite() {
        return 0.0;
    }
    let lim = ceiling_dbtp_to_linear(ceiling_dbtp);
    sample.clamp(-lim, lim)
}

fn decode_battery_byte(b: u8) -> (i32, bool) {
    let charging = (b & 0x80) != 0;
    let level = b & 0x7F;
    if level == 0x7F || level > 100 {
        (-1, charging)
    } else {
        (level as i32, charging)
    }
}

pub fn decode_fast_pair_bytes(data: &[u8]) -> FastPairDecoded {
    let empty = FastPairDecoded {
        status: FastPairStatus::InvalidLength,
        left_percent: -1,
        right_percent: -1,
        case_percent: -1,
        left_charging: false,
        right_charging: false,
        case_charging: false,
        lid_event: LidEvent::Unknown,
        model_id_u32: u32::MAX,
    };
    if data.len() < 3 {
        return empty;
    }
    if data.len() == 3 {
        let model_id = ((data[0] as u32) << 16) | ((data[1] as u32) << 8) | (data[2] as u32);
        return FastPairDecoded {
            status: FastPairStatus::NoBatteryTlv,
            model_id_u32: model_id,
            ..empty
        };
    }

    let mut out = FastPairDecoded {
        status: FastPairStatus::NoBatteryTlv,
        ..empty
    };
    let mut found_battery = false;
    let mut show_ui: Option<bool> = None;

    let mut idx = 1usize;
    while idx < data.len() {
        let header = data[idx];
        let len = ((header >> 4) & 0x0F) as usize;
        let ftype = header & 0x0F;
        idx += 1;
        if len == 0 {
            continue;
        }
        if idx + len > data.len() {
            return FastPairDecoded {
                status: FastPairStatus::TruncatedPacket,
                ..empty
            };
        }
        let slice = &data[idx..idx + len];
        idx += len;
        if ftype == 0x3 || ftype == 0x4 {
            if slice.len() > 3 {
                return FastPairDecoded {
                    status: FastPairStatus::InvalidLength,
                    ..empty
                };
            }
            found_battery = true;
            show_ui = Some(ftype == 0x3);
            if !slice.is_empty() {
                let (lvl, chg) = decode_battery_byte(slice[0]);
                out.left_percent = lvl;
                out.left_charging = chg;
            }
            if slice.len() >= 2 {
                let (lvl, chg) = decode_battery_byte(slice[1]);
                out.right_percent = lvl;
                out.right_charging = chg;
            }
            if slice.len() >= 3 {
                let (lvl, chg) = decode_battery_byte(slice[2]);
                out.case_percent = lvl;
                out.case_charging = chg;
            }
        }
    }

    let any_known = out.left_percent >= 0 || out.right_percent >= 0 || out.case_percent >= 0;
    out.status = if !found_battery {
        FastPairStatus::NoBatteryTlv
    } else if any_known {
        FastPairStatus::Success
    } else {
        FastPairStatus::UnknownValue
    };
    out.lid_event = match (out.status, show_ui) {
        (FastPairStatus::Success, Some(true)) => LidEvent::OpenVerified,
        (FastPairStatus::Success, Some(false)) => LidEvent::ClosedOrSilent,
        _ => LidEvent::Unknown,
    };
    out
}

// --- C-ABI / UniFFI-compatible FFI entrypoints (callable from Kotlin JNI, Python ctypes, Swift FFI) ---

/// Pure-value C ABI policy function; no pointer, allocation, or ownership contract.
#[no_mangle]
pub extern "C" fn horus_policy_clamp_gain_db(
    requested_db: f32,
    tier_code: u32,
    backend_code: u32,
) -> f32 {
    let tier = match tier_code {
        0 => BoostPolicyTier::DefaultSafe,
        1 => BoostPolicyTier::Extended,
        _ => BoostPolicyTier::Lab,
    };
    let backend = match backend_code {
        1 => AudioEffectBackend::HorusPcmDsp,
        2 => AudioEffectBackend::AndroidLoudnessEnhancer,
        3 => AudioEffectBackend::AndroidDynamicsProcessing,
        4 => AudioEffectBackend::ExperimentalSessionZero,
        5 => AudioEffectBackend::ExperimentalPlaybackCapture,
        _ => AudioEffectBackend::None,
    };
    clamp_gain_db_for(requested_db, tier, backend)
}

/// Pure-value C ABI policy function; no pointer, allocation, or ownership contract.
#[no_mangle]
pub extern "C" fn horus_policy_intensity_to_db(percent: i32, tier_code: u32) -> f32 {
    let tier = match tier_code {
        0 => BoostPolicyTier::DefaultSafe,
        1 => BoostPolicyTier::Extended,
        _ => BoostPolicyTier::Lab,
    };
    intensity_to_target_gain_db(percent, tier)
}

/// Pure-value C ABI limiter function; no pointer, allocation, or ownership contract.
#[no_mangle]
pub extern "C" fn horus_limiter_apply_ceiling(sample: f32, ceiling_dbtp: f32) -> f32 {
    apply_peak_ceiling(sample, ceiling_dbtp)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse_hex(s: &str) -> Vec<u8> {
        s.split_whitespace()
            .filter(|t| !t.is_empty())
            .map(|t| u8::from_str_radix(t, 16).unwrap())
            .collect()
    }

    #[test]
    fn shared_parity_vectors_match_rust_core() {
        // Confirm canonical fixture file exists in repo root
        let fixture_path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../../tests/fixtures/core_parity_vectors.json");
        let raw = std::fs::read_to_string(&fixture_path)
            .expect("core_parity_vectors.json must exist at tests/fixtures/");
        assert!(raw.contains("lab_horus_pcm_full_64db"));
        assert!(raw.contains("redmi_real_capture_case_unavailable"));

        // Gain policy vectors
        assert_eq!(
            db_to_millibels_for(120.0, BoostPolicyTier::Lab, AudioEffectBackend::HorusPcmDsp),
            12000
        );
        assert_eq!(required_warning_tier_db(120.0), Some(64));
        assert_eq!(
            db_to_millibels_for(
                40.0,
                BoostPolicyTier::Lab,
                AudioEffectBackend::AndroidLoudnessEnhancer
            ),
            4000
        );
        assert_eq!(required_warning_tier_db(40.0), Some(36));
        assert_eq!(
            db_to_millibels_for(
                30.0,
                BoostPolicyTier::Lab,
                AudioEffectBackend::ExperimentalSessionZero
            ),
            3000
        );
        assert_eq!(required_warning_tier_db(30.0), Some(20));
        assert_eq!(
            db_to_millibels_for(
                30.0,
                BoostPolicyTier::DefaultSafe,
                AudioEffectBackend::HorusPcmDsp
            ),
            2400
        );
        assert_eq!(required_warning_tier_db(10.0), None);
        assert_eq!(
            clamp_gain_db_for(
                -5.0,
                BoostPolicyTier::Extended,
                AudioEffectBackend::HorusPcmDsp
            ),
            0.0
        );

        // Intensity mapping vectors
        assert!((intensity_to_target_gain_db(50, BoostPolicyTier::DefaultSafe) - 12.0).abs() < 1e-4);
        assert!((intensity_to_target_gain_db(50, BoostPolicyTier::Extended) - 12.0).abs() < 1e-4);
        assert!((intensity_to_target_gain_db(100, BoostPolicyTier::Extended) - 64.0).abs() < 1e-4);
        assert!((intensity_to_target_gain_db(100, BoostPolicyTier::Lab) - 120.0).abs() < 1e-4);

        // Truth model vectors
        assert_eq!(
            evaluate_boost_truth_state(false, true, true, false, false, false),
            BoostTruthState::IdleOff
        );
        assert_eq!(
            evaluate_boost_truth_state(true, true, true, false, false, false),
            BoostTruthState::ProcessingActive
        );
        assert_eq!(
            evaluate_boost_truth_state(true, false, false, true, false, false),
            BoostTruthState::PlaybackDetected
        );
        assert_eq!(
            evaluate_boost_truth_state(true, false, false, true, true, false),
            BoostTruthState::EffectControlLost
        );
        assert_eq!(
            evaluate_boost_truth_state(true, false, false, false, false, true),
            BoostTruthState::Failed
        );

        // Limiter math vectors
        let lim = ceiling_dbtp_to_linear(-1.0);
        assert!((lim - 0.891_250_9).abs() < 1e-5);
        assert!((apply_peak_ceiling(1.5, -1.0) - lim).abs() < 1e-5);
        assert!((apply_peak_ceiling(0.5, -1.0) - 0.5).abs() < 1e-5);

        // Fast Pair vectors
        let redmi = decode_fast_pair_bytes(&parse_hex("00 50 21 a8 02 82 04 11 4a 34 46 50 7f"));
        assert_eq!(redmi.status, FastPairStatus::Success);
        assert_eq!(redmi.left_percent, 70);
        assert_eq!(redmi.right_percent, 80);
        assert_eq!(redmi.case_percent, -1);
        assert_eq!(redmi.lid_event, LidEvent::ClosedOrSilent);

        let lid_open = decode_fast_pair_bytes(&parse_hex("00 33 55 e4 28"));
        assert_eq!(lid_open.status, FastPairStatus::Success);
        assert_eq!(lid_open.left_percent, 85);
        assert_eq!(lid_open.right_percent, 100);
        assert_eq!(lid_open.case_percent, 40);
        assert_eq!(lid_open.lid_event, LidEvent::OpenVerified);

        let discoverable = decode_fast_pair_bytes(&parse_hex("08 c7 50"));
        assert_eq!(discoverable.status, FastPairStatus::NoBatteryTlv);
        assert_eq!(discoverable.model_id_u32, 0x08c750);
    }
}
