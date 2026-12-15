//! Re-exports of the single audio DSP source of truth in `horus_dsp::anc`.
//! Consolidated so `horus-dsp` owns all ANC, masking, and real-time FFI DSP primitives.

pub use horus_dsp::anc::{
    horus_virtual_anc_free, horus_virtual_anc_new, horus_virtual_anc_process_f32,
    horus_virtual_anc_set_params, AncBypassReason, FxLmsAncController,
    LockFreeAdaptiveAncBridge, MaskingNoiseGenerator, MaskingNoiseKind,
    ANC_OUTPUT_LIMIT_LINEAR, MAX_ANC_TAPS,
};
