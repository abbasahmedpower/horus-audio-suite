# ADR-MAXBOOST-DSP: Honest Scope Separation Between HORUS-Owned Playback DSP and System Media Volume

- **Status:** Accepted (V3)
- **Author:** Eng/Abbas AboAlatta — CyberHorus Tech
- **Scope:** Android (`HorusAudioCompanion`) and Desktop (`buds_lab` / Windows & Linux)

## Context

Users opening **HORUS MaxBoost** expect a fast, reliable volume boost panel and local audio experience. However, mobile and desktop operating systems enforce strict audio-isolation boundaries:

1. **Android:** Third-party applications cannot legally or reliably intercept and DSP-process PCM streams owned by arbitrary external apps (Spotify, YouTube, browsers, games) without system/root privileges. `audioSessionId = 0` is OEM-dependent and is NOT universal system-wide DSP.
2. **Windows:** Per-app/endpoint volume control (`AudioEndpointVolume`) is distinct from system-wide PCM DSP. System-wide DSP on Windows requires a signed/installed Audio Processing Object (APO) such as Equalizer APO or a custom signed driver.

## Decision

HORUS MaxBoost enforces a strict, truthful dual-control architecture:

1. **Volume Boost (`0..100%` → `+0.0..+12.0 dB`):**
   - Applies exclusively to **HORUS-owned audio playback** (`HorusMusicPlayer` → `SoftwarePcmProcessor` with `-1.0 dBFS` soft limiter).
   - Never claims to process third-party app playback (`HORUS_DSP_ACTIVE`, `HORUS_DSP_READY_IDLE`, `HORUS_DSP_DISABLED`, `NOT_APPLIED_TO_EXTERNAL_APP`).
2. **System Sound (`0..100%`):**
   - Synchronizes directly with `AudioManager.STREAM_MUSIC` within OS min/max bounds (`getStreamMinVolume`..`getStreamMaxVolume`), respecting `isVolumeFixed` (`FIXED_VOLUME_DEVICE`).
   - Never touches ringer, alarm, or call streams.
3. **Desktop Quick Boost Panel:**
   - Controls HORUS preview DSP gain (`0..12 dB`) and explicitly displays `System-wide Windows APO: NOT ACTIVE` unless the user exports and applies an Equalizer APO config.

## Consequences

- Zero deceptive UI claims or fake "system-wide boost" indicators.
- Clipping and speaker/earbud distortion are bounded by the `-1.0 dBFS` limiter inside `SoftwarePcmProcessor`.
