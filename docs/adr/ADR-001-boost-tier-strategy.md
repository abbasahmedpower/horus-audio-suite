# ADR-001: Multi-Tier Volume Boost Strategy & Platform Audio Boundaries

- **Status:** Accepted
- **Date:** 2026-12-10
- **Owner:** Eng. Abbas AboAlatta — CyberHorus Tech

## Context
Users expect a volume booster to amplify audio cleanly without distortion, yet mobile and desktop operating systems enforce strict audio-session sandboxing. Naive apps attach a deprecated global `AudioEffect(0)` and falsely claim "Boost Active" even when OEM ROMs (Xiaomi HyperOS, vivo Funtouch/OriginOS, OnePlus OxygenOS) silently ignore or drop the effect.

## Decision
HORUS enforces an **honest, evidence-driven, multi-tier boost strategy** whose policy caps and truth model live in a single Rust core (`desktop/horus-desktop/crates/horus-dsp/src/policy_truth_catalog.rs`):

1. **Tier A — Own PCM Pipeline (`HORUS_PCM_DSP`, up to 64 dB in Lab tier, mandatory `-1.0 dBTP` ITU-R BS.1770-5 limiter):**
   - Applies to HORUS internal Music, Video, and IPTV Media3 playback via `HorusMedia3AudioProcessor`.
   - 100% reliable across all Android devices and portable to iOS/macOS in-app playback.
2. **Tier B — Announced External Sessions (`ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`, capped at 20 dB):**
   - Dynamically registered inside `HorusBoosterForegroundService`.
   - Validated against `AudioManager.activePlaybackConfigurations` and rate-limited against spoofed broadcasts.
   - Only external apps that legitimately announce their session ID can be attached; native Android effects lack our custom true-peak limiter, so gain is capped at `20 dB`.
3. **Tier C — Opt-In Measured Session-0 (`EXPERIMENTAL_SESSION_ZERO`, capped at 12 dB):**
   - Disabled by default. Unlocked ONLY after `HorusDeviceTruthProbe` verifies an actual measured digital level delta on the specific `(manufacturer, model, Android API, output route)`.
4. **Optional Opt-In Tiers (Non-Default):**
   - Non-root Shizuku session discovery (`HorusShizukuSessionDiscovery`) and experimental `AudioPlaybackCapture` (`HorusPlaybackCaptureTier`), each explicitly labelled with DRM/latency/double-audio limits.
5. **Honest Per-App UI States:**
   - Every app reports `NOT_ANNOUNCED`, `PENDING`, `APPLIED(+dB measured)`, `REFUSED(reason)`, or `UNSUPPORTED(reason)`. Never show "Boost Active" before effect creation, enablement, and verification succeed.

## Cross-Platform Consequences (iOS / macOS / Windows / Linux)
- **Android:** Cannot boost every external app; coverage depends on Tier B broadcasts and OEM AudioEffect enforcement.
- **iOS:** Cannot boost other apps at all due to `AVAudioSession` sandboxing — HORUS on iOS operates exclusively on its own in-app media player (`Tier A`).
- **macOS:** System-wide EQ/boost requires a signed CoreAudio `AudioServerPlugIn` virtual audio driver installed with explicit user consent.
- **Windows / Linux:** Uses WASAPI / Equalizer APO (Windows) and PipeWire filter-chain / EasyEffects (Linux).
