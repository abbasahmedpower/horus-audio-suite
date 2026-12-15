//! HORUS Audio Suite — Rust Core (`horus-core`)
//! Engineered by Eng. Abbas AboAlatta
//!
//! Safety Guardrail:
//! Strictly Host-Side Virtual Firmware & Passive 0xFE2C Telemetry.
//! Never writes to earbud NVRAM or sends undocumented GATT commands.

pub mod adaptive_anc;
pub mod gt911_diagnostics;
pub use horus_dsp::iptv as horus_iptv;
pub mod lan_multipoint;
pub use horus_dsp::rust_dsp_bridge;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BatterySlot {
    pub raw_byte: u8,
    pub level_percent: Option<u8>,
    pub charging: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FastPairParseStatus {
    Success,
    TruncatedPacket,
    NoBatteryTlv,
    UnknownValue,
    InvalidLength,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FastPairTelemetry {
    pub status: FastPairParseStatus,
    pub show_ui: Option<bool>,
    pub left: Option<BatterySlot>,
    pub right: Option<BatterySlot>,
    pub case_slot: Option<BatterySlot>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ActiveCodec {
    Sbc,
    SbcXq,
    Aac,
    Unknown,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HfpHijackStatus {
    pub hijacked: bool,
    pub reason: String,
}

/// Decode a single Google Fast Pair battery byte (MSB = charging, bits 6..0 = level or 0x7F; >100 is invalid).
pub fn decode_battery_byte(byte_val: u8) -> BatterySlot {
    let charging = (byte_val & 0x80) != 0;
    let raw_level = byte_val & 0x7F;
    let level_percent = if raw_level == 0x7F || raw_level > 100 {
        None
    } else {
        Some(raw_level)
    };
    BatterySlot {
        raw_byte: byte_val,
        level_percent,
        charging,
    }
}

/// Decode Google Fast Pair 0xFE2C Service Data LTV payload by delegating to `horus-dsp`
/// (single source of truth in `horus_dsp::policy_truth_catalog::decode_fast_pair_bytes`).
pub fn decode_fast_pair_fe2c(data: &[u8]) -> FastPairTelemetry {
    use horus_dsp::policy_truth_catalog::{decode_fast_pair_bytes, FastPairStatus, LidEvent};

    let decoded = decode_fast_pair_bytes(data);
    let status = match decoded.status {
        FastPairStatus::Success => FastPairParseStatus::Success,
        FastPairStatus::TruncatedPacket => FastPairParseStatus::TruncatedPacket,
        FastPairStatus::NoBatteryTlv => FastPairParseStatus::NoBatteryTlv,
        FastPairStatus::UnknownValue => FastPairParseStatus::UnknownValue,
        FastPairStatus::InvalidLength => FastPairParseStatus::InvalidLength,
    };
    let has_battery = matches!(
        status,
        FastPairParseStatus::Success | FastPairParseStatus::UnknownValue
    );
    let to_slot = |pct: i32, charging: bool| -> Option<BatterySlot> {
        if !has_battery {
            return None;
        }
        let raw_level = if (0..=100).contains(&pct) {
            pct as u8
        } else {
            0x7F
        };
        let raw_byte = raw_level | if charging { 0x80 } else { 0x00 };
        Some(BatterySlot {
            raw_byte,
            level_percent: if raw_level <= 100 {
                Some(raw_level)
            } else {
                None
            },
            charging,
        })
    };
    let show_ui = match decoded.lid_event {
        LidEvent::OpenVerified => Some(true),
        LidEvent::ClosedOrSilent => Some(false),
        LidEvent::Unknown => None,
    };

    FastPairTelemetry {
        status,
        show_ui,
        left: to_slot(decoded.left_percent, decoded.left_charging),
        right: to_slot(decoded.right_percent, decoded.right_charging),
        case_slot: to_slot(decoded.case_percent, decoded.case_charging),
    }
}

/// Detect whether Bluetooth Hands-Free Profile (HFP) has hijacked media playback.
pub fn detect_hfp_hijack(
    a2dp_active: bool,
    hfp_active: bool,
    media_playing: bool,
) -> HfpHijackStatus {
    if hfp_active && media_playing && !a2dp_active {
        HfpHijackStatus {
            hijacked: true,
            reason: "HFP SCO link is active during media playback (low-bandwidth mono mode)."
                .to_string(),
        }
    } else {
        HfpHijackStatus {
            hijacked: false,
            reason: "Stereo A2DP / normal routing.".to_string(),
        }
    }
}

/// Generate a sanitized Equalizer APO profile (Preamp + Filter PK, no unsupported Limiter command).
pub fn generate_equalizer_apo_text(
    profile_name: &str,
    preamp_db: f32,
    bands: &[(u32, f32, f32)],
) -> String {
    let safe_name: String = profile_name
        .chars()
        .filter(|&c| c != '\r' && c != '\n')
        .collect();
    let safe_preamp = if preamp_db.is_finite() {
        preamp_db.clamp(-24.0, 12.0)
    } else {
        0.0
    };

    let mut out = format!(
        "# HORUS Audio Suite (Rust Core) — Profile: {safe_name}\n# By Eng. Abbas AboAlatta\nPreamp: {safe_preamp:.2} dB\n"
    );
    for (i, &(freq, gain, q)) in bands.iter().enumerate() {
        let safe_freq = freq.clamp(10, 22000);
        let safe_gain = if gain.is_finite() {
            gain.clamp(-24.0, 24.0)
        } else {
            0.0
        };
        let safe_q = if q.is_finite() && q > 0.0 {
            q.clamp(0.1, 20.0)
        } else {
            1.41
        };
        out.push_str(&format!(
            "Filter {}: ON PK Fc {} Hz Gain {:+.2} dB Q {:.2}\n",
            i + 1,
            safe_freq,
            safe_gain,
            safe_q
        ));
    }
    out
}

/// Interface for simple host-side audio gate processing (not ML/RNNoise).
pub trait AudioGateProcessor {
    fn backend_name(&self) -> &'static str;
    fn process_frame(&mut self, samples: &mut [f32]) -> f32;
}

/// Click-free energy-based Noise Gate with per-sample gain smoothing (no RNNoise or ONNX model).
pub struct NoiseGate {
    pub threshold: f32,
    pub attenuation: f32,
    pub attack_coeff: f32,
    pub release_coeff: f32,
    current_gain: f32,
}

impl NoiseGate {
    pub fn new(threshold: f32) -> Self {
        Self {
            threshold: threshold.max(0.0),
            attenuation: 0.1,
            attack_coeff: 0.25,
            release_coeff: 0.15,
            current_gain: 1.0,
        }
    }
}

impl AudioGateProcessor for NoiseGate {
    fn backend_name(&self) -> &'static str {
        "EnergyNoiseGate"
    }

    fn process_frame(&mut self, samples: &mut [f32]) -> f32 {
        if samples.is_empty() {
            return 0.0;
        }
        let rms = (samples.iter().map(|s| s * s).sum::<f32>() / samples.len() as f32).sqrt();
        let target_gain = if rms < self.threshold {
            self.attenuation.clamp(0.0, 1.0)
        } else {
            1.0
        };

        for s in samples.iter_mut() {
            let coeff = if target_gain > self.current_gain {
                self.attack_coeff.clamp(0.01, 1.0)
            } else {
                self.release_coeff.clamp(0.01, 1.0)
            };
            self.current_gain += coeff * (target_gain - self.current_gain);
            *s *= self.current_gain;
        }
        rms
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_redmi_buds4_lite_fe2c_payload() {
        let raw = [
            0x00, 0x50, 0xca, 0x1c, 0x83, 0x44, 0x02, 0x11, 0xad, 0x34, 0x46, 0x50, 0x7f,
        ];
        let tel = decode_fast_pair_fe2c(&raw);
        assert_eq!(tel.status, FastPairParseStatus::Success);
        assert_eq!(tel.show_ui, Some(false)); // ftype 0x4 = hide UI
        assert_eq!(tel.left.unwrap().level_percent, Some(70));
        assert_eq!(tel.right.unwrap().level_percent, Some(80));
        assert_eq!(tel.case_slot.unwrap().level_percent, None);
    }

    #[test]
    fn rejects_too_short_fe2c_packets() {
        assert_eq!(
            decode_fast_pair_fe2c(&[]).status,
            FastPairParseStatus::InvalidLength
        );
        assert_eq!(
            decode_fast_pair_fe2c(&[0x00, 0x10]).status,
            FastPairParseStatus::InvalidLength
        );
        assert_eq!(
            decode_fast_pair_fe2c(&[0x01, 0x02, 0x03]).status,
            FastPairParseStatus::NoBatteryTlv
        );
    }

    #[test]
    fn detects_hfp_hijack_correctly() {
        let hijacked = detect_hfp_hijack(false, true, true);
        assert!(hijacked.hijacked);
        let normal = detect_hfp_hijack(true, false, true);
        assert!(!normal.hijacked);
    }

    #[test]
    fn apo_export_sanitizes_and_has_no_limiter() {
        let txt = generate_equalizer_apo_text(
            "OpenFit\nInjected: bad",
            -3.0,
            &[(80, 2.0, 0.9), (2400, -1.0, 1.41)],
        );
        assert!(txt.contains("Profile: OpenFitInjected: bad\n"));
        assert!(txt.contains("Preamp: -3.00 dB"));
        assert!(txt.contains("Filter 1: ON PK Fc 80 Hz"));
        assert!(!txt.contains("Limiter:"));
    }

    #[test]
    fn noise_gate_smoothly_attenuates_without_hard_step() {
        let mut gate = NoiseGate::new(0.05);
        let mut frame = [0.01_f32; 32];
        let rms = gate.process_frame(&mut frame);
        assert!(rms < 0.05);
        assert!(frame[31] < frame[0]); // smooth ramp down
        assert!(frame[31] < 0.002);
    }
}
