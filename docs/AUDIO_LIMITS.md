# HORUS Audio Suite — Audio Processing & Boost Limits (`v9.0.0`)

This document states **honestly and precisely** what HORUS can and cannot boost or process across Android, Windows, and Linux, in compliance with `HonestyGuard` and Android OS audio architecture constraints.

---

## 1. Single Source of Truth — Gain Ceilings & Safety Guards (`HorusBoostPolicy`)

All gain clamping across `HorusVolumeBoostEngine`, `HorusSessionBrain`, `MaxBoostController`, and `HorusPlaybackCaptureController` delegates to `HorusBoostPolicy`:

| Policy Tier | HORUS Owned PCM DSP (`-1.0 dBTP` ITU-R BS.1770-5 Limiter) | Experimental Capture (`-1.0 dBTP` Limiter) | Native Per-Session `LoudnessEnhancer` / `DynamicsProcessing` | Opt-In Measured Session-0 Global Mix |
|---|---:|---:|---:|---:|
| **Standard (`DEFAULT_SAFE`)** | `+6.0 dB` | `+6.0 dB` | `+6.0 dB` | `+6.0 dB` |
| **Extended (`EXTENDED`)** | `+20.0 dB` | `+20.0 dB` | `+20.0 dB` | `+12.0 dB` |
| **Max / Lab (`LAB`)** | `+64.0 dB` | `+64.0 dB` | `+20.0 dB` (hard cap; no custom TruePeakLimiter) | `+12.0 dB` (hard cap; global mix distortion risk) |

**Mandatory Safety Rules:**
- **True-Peak Limiter:** `-1.0 dBTP` ITU-R BS.1770-5 Annex 2 oversampled detector + lookahead limiter on all HORUS-owned PCM paths.
- **Hearing Safety Warnings:** Explicit confirmation gates at `+20 dB`, `+36 dB`, and `+48 dB`.
- **Route-Change / Headset Disconnect Instant Release:** On `ACTION_AUDIO_BECOMING_NOISY` or `AudioDeviceCallback.onAudioDevicesRemoved`, HORUS immediately releases all external effect handles, stops experimental capture, resets boost to `0.0 dB` / OFF, and invalidates Session-0 opt-in until re-probed on the new route.
- **No Auto-Escalation:** Restarting the app or foreground service after an OEM kill NEVER auto-restores experimental high gain (`> +6 dB`) or Session-0 opt-in.

---

## 2. External-App Boost Tiers (What Works & Real Android Limits)

1. **Tier 1 — HORUS-Owned PCM Path (Fully Reliable):**
   - Music Player, Local Video Player, IPTV/Xtream Player, and `Open with HORUS` (`ExternalPlayerActivity`).
   - Verified digitally at `0 / +3 / +6 dB` with `<= -1.034 dBTP` true-peak compliance and `0` clipping samples.
2. **Tier 2 — Announced Third-Party Sessions (`ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`):**
   - Dynamically registered inside `HorusSessionBrain` (and re-verified by `HorusBoosterForegroundService` on `START_STICKY` OEM restarts).
   - **Spoofed Broadcast Defense (`SpoofedBroadcastValidator`):** Validates installed package name, sliding-window `BroadcastRateLimiter`, and live OS playback via `AudioManager.getActivePlaybackConfigurations()` before attaching.
   - **Limitation:** Many streaming apps (YouTube, Chrome, DRM players) never broadcast their `audioSessionId`. HORUS surfaces **`NOT_ANNOUNCED`** instead of faking boost.
3. **Tier 3 — Opt-In Measured-Only Session-0 Global Mix (Disabled by Default):**
   - Controlled by `HorusDeviceTruthProbeRunner` + `TruthProbeEvaluator`.
   - Probes (a) `LoudnessEnhancer` on own session, (b) `LoudnessEnhancer(0)` global mix, and (c) `DynamicsProcessing` using **actual measured `Visualizer` RMS delta** (`>= +1.5 dB` required above noise floor) — NEVER trusting `hasControl()` or `enabled` alone.
   - Results are persisted per `(manufacturer, model, androidSdk, outputRoute)`. Changing output routes immediately locks Session-0 until re-probed.
4. **Tier 4 — Optional Opt-In Shizuku Session Discovery (Non-Root, Disabled by Default):**
   - Parses `dumpsys audio` (`state:started`, nonzero `sessionId`) via Shizuku to discover active external players that omitted the broadcast, then attaches `LoudnessEnhancer(sessionId)`.
   - Handles Shizuku not installed, not running, permission denied, session churn, and rate limiting. **Never requests root silently.**
5. **Tier 5 — Optional Opt-In Experimental `AudioPlaybackCapture` (API 29+, Disabled by Default):**
   - Captures eligible `USAGE_MEDIA`/`USAGE_GAME` audio via user-consented `MediaProjection`, applies `SoftwarePcmProcessor` (`-1.0 dBTP` limiter), and re-renders via `AudioTrack`.
   - **Explicit Real Limits Surfaced in UI:**
     1. Apps setting `ALLOW_CAPTURE_BY_NONE` or DRM/Widevine streams return silence (auto-detected as `SILENCE_OR_DRM_BLOCKED`).
     2. Adds `40–100 ms` extra capture + DSP + render latency.
     3. **Double-audio echo risk:** Android keeps the original app stream audible during capture.

---

## 3. OEM Background Survival

`HorusBoosterForegroundService` uses legitimate `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` with `START_STICKY` receiver re-registration. `OemBatteryGuidance` provides actionable checklists and settings shortcuts for **Xiaomi HyperOS/MIUI** ("No restrictions" + Background Autostart) and **vivo FuntouchOS/OriginOS** ("High background power usage" + iManager Autostart).

---

## 4. Noise Control, ANC & Transparency Honesty

- **Hardware Earbud ANC:** Cannot be synthesized in software over Bluetooth A2DP/HFP due to `40–200 ms` Bluetooth codec/buffer latency vs `< 0.1 ms` acoustic causality. Virtual ANC remains strictly `EXPERIMENTAL`.
- **ENC:** Outgoing call microphone noise reduction only; never labeled as in-ear hardware ANC.
