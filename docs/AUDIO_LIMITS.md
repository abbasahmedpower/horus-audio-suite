# HORUS Audio Suite — Audio Processing & Boost Limits (`v9.0.0`)

This document states **honestly and precisely** what HORUS can and cannot boost or process across Android, Windows, and Linux, in compliance with `HonestyGuard` and Android OS audio architecture constraints.

---

## 1. What HORUS **CAN** Process Reliably (Tier A — Owned PCM Path)

When audio is played inside HORUS — **Music Player**, **Local Video Player**, **IPTV/Xtream Player**, or **ExternalPlayerActivity** (`Open with HORUS`) — HORUS owns the Media3 ExoPlayer pipeline (`HorusMedia3AudioProcessor`):

| Capability | Status | Guarantee |
|---|---|---|
| Pre-gain / MaxBoost | **FULLY RELIABLE** | Smoothed gain curve up to configured cap (`6..64 dB` software range; default user cap `20 dB`) |
| 10-Band Parametric/Peaking EQ | **FULLY RELIABLE** | Sample-rate-aware biquad filtering (`horus-dsp` / Kotlin fallback) with instant `Reset 0 dB` |
| Peak Ceiling & Anti-Clipping | **MANDATORY** | Hard peak limiter (`-1.0 dBTP` in Kotlin PCM chain; `-0.3 dBFS` ceiling in Rust `horus-dsp`) |
| Telemetry Truthfulness | **VERIFIED** | Separates `requestedGainDb`, `appliedGainDb`, `limiterGainReductionDb`, `limited_samples`, and `hard_clamped_samples` |

---

## 2. What Depends on External Apps & OEM Audio HAL (Tier B & Tier C)

### Tier B — Third-Party Apps Announcing AudioEffect Sessions
- **Mechanism:** `HorusBoosterForegroundService` listens dynamically for `AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` and `ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION`.
- **Works when:** The external player broadcasts its valid `audioSessionId` (e.g., compliant local music players, some podcast players) AND the OEM HAL permits `LoudnessEnhancer` on that session.
- **Does NOT work when:** An app (such as DRM-protected streaming apps or apps that omit the broadcast) never announces its `audioSessionId`. In that case, HORUS reports **`PlaybackDetected — processing unavailable for this app`** and NEVER falsely claims `Boost Active`.

### Tier C — Global Output Mix (`audioSessionId = 0`)
- **Status:** **Opt-in Best-Effort ONLY** (`enableGlobalMixByDefault = false`).
- **Why:** Android officially deprecates attaching insert effects (`LoudnessEnhancer`/`Equalizer`) to session `0`. OEM Audio HALs frequently reject it, silently ignore target gain, or revoke control when another OEM sound enhancer (Dolby Atmos, Dirac, Mi Sound, OReality) claims priority.
- **Behavior:** Only probed when the user explicitly clicks **Probe Tier 3**, and results are displayed verbatim.

---

## 3. OEM & Device Capability Expectations

> **Honesty Notice:** Physical Android hardware testing on these OEMs is currently marked `NEEDS_DEVICE` because `0` Android devices were attached over ADB during Phase 11 packaging. Capabilities below distinguish OS architectural facts from device-specific verification status.

| OEM / ROM Family | Tier A (HORUS Media3 PCM) | Tier B (3rd-Party Session Broadcast) | Tier C (Session 0 Global Mix) | Hardware Verification |
|---|---|---|---|---|
| **Xiaomi / Redmi (HyperOS / MIUI)** | Reliable (in-app PCM) | Works for broadcasting players; Mi Sound / Dolby may steal control (`ControlGuard` detects) | Often blocked or ignored by OEM Audio HAL | `NEEDS_DEVICE` |
| **OnePlus (OxygenOS)** | Reliable (in-app PCM) | Works for broadcasting players; OReality/Dirac conflict possible | Unreliable / frequently rejected | `NEEDS_DEVICE` |
| **vivo (FuntouchOS / OriginOS)** | Reliable (in-app PCM) | Works for broadcasting players; aggressive background kills require `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Frequently ignored on Android 12+ | `NEEDS_DEVICE` |
| **AOSP / Pixel (Android 9–15+)** | Reliable (in-app PCM) | Standard `AudioEffect` session contract | Deprecated; device/HAL-dependent | `NEEDS_DEVICE` |
| **Windows / Linux Desktop** | Reliable via `horus-dsp` Rust engine | OS mixer is separate from in-app DSP | N/A | Rust DSP unit-tested (`15/15`) |

---

## 4. Noise Control, ANC & Transparency Honesty

- **Hardware Earbud ANC:** Cannot be synthesized in software over Bluetooth A2DP/HFP because Bluetooth codec + OS buffer round-trip latency (`40–200 ms`) far exceeds acoustic phase-cancellation physics (`< 0.1 ms`). HORUS disables Hardware ANC unless a verified headset protocol exposes native ANC control.
- **ENC (Call Microphone Noise Reduction):** Android's `NoiseSuppressor` / `AcousticEchoCanceler` reduce background noise on the **outgoing microphone capture** only; HORUS never labels ENC as in-ear ANC.
- **Experimental Transparency Monitor (`TransparencyMonitorEngine`):** Routes phone microphone → 120 Hz wind high-pass filter → bounded gain (`-6..+6 dB`) & limiter (`±0.95`) → connected headset. Requires `RECORD_AUDIO` and a connected headset (blocks speaker output to prevent acoustic feedback). Mic-to-ear latency is explicitly labeled **`UNVERIFIED`** unless measured via physical acoustic loopback.
- **AudioPlaybackCapture:** Never used as a volume boost path (Android keeps the original stream audible, which would cause phase/echo doubling).
