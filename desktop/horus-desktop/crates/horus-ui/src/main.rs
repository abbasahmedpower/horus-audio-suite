use horus_core::{
    decode_fast_pair_fe2c, detect_hfp_hijack, generate_equalizer_apo_text, AudioGateProcessor,
    NoiseGate,
};

fn main() {
    println!("==========================================================");
    println!(
        "  HORUS Audio Suite Desktop CLI (Rust) — v{}",
        env!("CARGO_PKG_VERSION")
    );
    println!("  CyberHorus Tech | Eng/Abbas AboAlatta");
    println!("==========================================================");

    let sample_fe2c = [
        0x00, 0x50, 0xca, 0x1c, 0x83, 0x44, 0x02, 0x11, 0xad, 0x34, 0x46, 0x50, 0x7f,
    ];
    let tel = decode_fast_pair_fe2c(&sample_fe2c);
    println!(
        "[0xFE2C] L: {:?}% | R: {:?}% | Case: {:?}",
        tel.left.and_then(|s| s.level_percent),
        tel.right.and_then(|s| s.level_percent),
        tel.case_slot.and_then(|s| s.level_percent),
    );

    let hfp = detect_hfp_hijack(true, false, true);
    println!("[HFP Guard] Hijacked={} ({})", hfp.hijacked, hfp.reason);

    let mut gate = NoiseGate::new(0.02);
    let mut frame = [0.005_f32; 16];
    let rms = gate.process_frame(&mut frame);
    println!(
        "[NoiseGate] Backend={} | Input RMS={:.4}",
        gate.backend_name(),
        rms
    );

    let apo = generate_equalizer_apo_text(
        "OpenFitBalanced",
        -3.0,
        &[(80, 2.0, 0.9), (2400, -1.0, 1.41)],
    );
    println!("\n[Generated Equalizer APO Snippet]\n{apo}");
}
