# HUABE — Android Boost Probe & Compatibility Report

**Date:** `2026-12-10`  
**Tested Device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, Android 16 / SDK 36, HyperOS 3.0) + Redmi Buds 4 Lite (`M2231E1`)

| Tier | Mechanism | Verification Status | Measured Result | Honest Limitations |
|---|---|---|---|---|
| **Test A (Tier A)** | HORUS-Owned Media3 PCM (`SoftwarePcmProcessor` + 4x True-Peak Limiter) | **VERIFIED_DIGITAL** (Unit-tested + APK installed & launched on device) | `997 Hz @ -30 dBFS`: `0/+3/+6 dB` delta error `<= 0.35 dB`; `fs/4 @ 45°` ISP held `<= -0.90 dBTP` | Acoustic dB SPL requires external calibrated coupler (`NOT_MEASURED`) |
| **Test B (Tier B)** | External App `OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION` + `LoudnessEnhancer` | **CONDITIONAL** (Unit-tested with fake factory & rate limiter; live external app session depends on 3rd-party app broadcast) | Rate-limited (`12/10s`), own-package filtered, in-place gain update | Apps not broadcasting `audioSessionId` (e.g. DRM streams) show `PlaybackDetected — unavailable` |
| **Test C (Tier C)** | Session 0 Global Mix (`LoudnessEnhancer(0)` / `Equalizer(0,0)`) | **UNSUPPORTED / DEPRECATED** | HyperOS 3.0 `dumpsys media.audio_flinger` confirmed 3 OEM effects already own Session 0 | Never promoted to active global boost |
| **T5** | `AudioPlaybackCapture` | **ANALYSIS_ONLY** | Not used as boost path | Android keeps original stream audible (echo/phase conflict) |
