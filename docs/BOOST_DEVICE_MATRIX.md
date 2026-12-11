# HORUS 9.0.0 — Boost Device Probe Matrix

**Owner:** Eng. Abbas AboAlatta — CyberHorus Tech
**Probe Engines:**
- `com.horus.audiocompanion.audio.boost.HorusDeviceTruthProbeRunner` (Per-Device Measured RMS Truth Probe persisted per `(manufacturer, model, androidSdk, outputRoute)`)
- `com.horus.audiocompanion.audio.boost.HorusBoostProbeSuite` (Deterministic 997 Hz @ -30 dBFS HORUS-Owned PCM DSP + ITU-R BS.1770-5 True-Peak ISP Stress)

> **Current ADB Status (2026-12-10 External-App Hardening Pass):** `NEEDS_DEVICE` — `F:\Android\Sdk\platform-tools\adb.exe devices -l` returned **0 attached devices** during this verification pass. Earlier live measurements captured on the user's connected **Xiaomi Redmi Note 13 Pro (`23117RA68G`)** during the M1/M2.5 pass on `2026-12-10` are preserved verbatim below and clearly separated from unrun tiers (`NEEDS_DEVICE`).

---

## 1. Verified Hardware Observations (Xiaomi Redmi Note 13 Pro — `2026-12-10`)

- **Device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`)
- **OS / ROM:** Android 16 (SDK 36) / HyperOS 3.0 (`OS3.0.308.0.WNFMIXM`)
- **Connected Headset:** Xiaomi Redmi Buds 4 Lite (`M2231E1`, Fast Pair ID `0x08C750`, Bluetooth A2DP SBC `44.1 kHz`)
- **Observed AudioFlinger Session-0 State:** `3` active OEM system effects already attached on Session `0` (including system `DynamicsProcessing`), demonstrating why `hasControl()` / constructor success is **NOT** proof of external-app gain on HyperOS.

| Tier | Mechanism | Status | `hasControl()` | Measured Digital Delta (dB) | Evidence / Notes |
|---|---|---|:---:|---:|---|
| **Tier 1 (A)** | HORUS-Owned PCM DSP (`HorusMedia3AudioProcessor` + ITU-R BS.1770-5 `-1.0 dBTP` TruePeakLimiter) | **VERIFIED_DIGITAL** | `true` (owned) | `+0.00 / +3.00 / +6.00 dB` (ISP `<= -1.034 dBTP`, `0` clips) | Verified deterministically on 997 Hz @ `-30 dBFS` + 11/11 EBU/BS.1770-5 stress cases |
| **T0** | `AudioManager.STREAM_MUSIC` + BT Absolute Volume | **SUPPORTED** | `true` | N/A (OS volume steps) | Real media volume control within OS steps; Redmi Buds 4 Lite AVRCP sync |
| **Tier 2** | `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` + `LoudnessEnhancer(sessionId)` (spoof-validated + rate-limited) | **NEEDS_DEVICE** (controlled probe blocked by HyperOS USB install prompt) | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Code verified by JVM unit tests; controlled probe APK (`com.horus.externalsessionprobe`) requires on-screen HyperOS install confirmation when phone is reconnected |
| **Tier 3 (Opt-In)** | Measured-Only `LoudnessEnhancer(0)` Global Mix (gated by `HorusDeviceTruthProbeRunner`, max `+12 dB`) | **NEEDS_DEVICE** (LOCKED OFF by default) | `NEEDS_DEVICE` | `NEEDS_DEVICE` | HyperOS AudioFlinger shows 3 OEM effects on Session 0; HORUS refuses activation unless Visualizer RMS measures `>= +1.5 dB` delta on the exact active route |
| **Tier 4 (Opt-In)** | Shizuku Non-Root `dumpsys audio` Active Session Discovery | **NEEDS_DEVICE** (OFF by default) | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Parser + churn + rate-limit + permission-denied verified by JVM tests; requires Shizuku running on phone for live test |
| **Tier 5 (Opt-In)** | Experimental `MediaProjection` + `AudioPlaybackCapture` + `-1.0 dBTP` Re-Render (API 29+) | **NEEDS_DEVICE** (OFF by default, EXPERIMENTAL) | N/A | `NEEDS_DEVICE` | Real Android limits surfaced: DRM/opt-out apps return silence, `40–100 ms` extra latency, double-audio echo risk |

---

## 2. Per-App External Reach Truth Matrix (Honest Status Per App)

HORUS never claims "works on all apps." Every external app reports one of five structured UI states (`NOT_ANNOUNCED`, `PENDING`, `APPLIED(+dB measured)`, `REFUSED(reason)`, `UNSUPPORTED(reason)`):

| External App | Broadcasts `OPEN_AUDIO_EFFECT_CONTROL_SESSION`? | Expected Tier 2 Result | Live Device Verification (`23117RA68G`) |
|---|:---:|---|---|
| **HORUS Music / Video / IPTV / Open With HORUS** | N/A (Tier 1 Owned PCM) | **VERIFIED** (`+0..+64 dB`, `-1.0 dBTP` TruePeakLimiter) | **VERIFIED_DIGITAL** |
| **Controlled Probe (`com.horus.externalsessionprobe`)** | Yes (explicit `AudioTrack` + broadcast) | `APPLIED` (when OEM HAL allows) | `NEEDS_DEVICE` (awaiting USB reconnect + HyperOS install tap) |
| **YouTube (`com.google.android.youtube`)** | Typically **No** (proprietary ExoPlayer pipeline) | `NOT_ANNOUNCED` unless discovered via opt-in Shizuku or verified Session-0 | `NEEDS_DEVICE` |
| **Spotify (`com.spotify.music`)** | Historically optional / OEM-dependent | `APPLIED` if broadcast + HAL accepts, else `NOT_ANNOUNCED` / `REFUSED(reason)` | `NEEDS_DEVICE` |
| **Chrome / WebView (`com.android.chrome`)** | Typically **No** | `NOT_ANNOUNCED` | `NEEDS_DEVICE` |
| **DRM Streaming Apps (Netflix, Prime, etc.)** | **No** (and blocks `AudioPlaybackCapture`) | `NOT_ANNOUNCED` / `SILENCE_OR_DRM_BLOCKED` on experimental capture | `NEEDS_DEVICE` |

---

## 3. Other Target Devices (Not Yet Attached)

| Device / ROM | Status |
|---|---|
| OnePlus (OxygenOS) | `NEEDS_DEVICE` |
| vivo / iQOO (FuntouchOS / OriginOS) | `NEEDS_DEVICE` |
| Google Pixel / AOSP (Android 14 / 15) | `NEEDS_DEVICE` |
