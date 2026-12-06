# HORUS v8 — Boost Device Probe Matrix (`M1`)

Target Hardware: Xiaomi / Redmi (HyperOS / MIUI) + Redmi Buds 4 Lite (`M2231E1`)
Probe Implementation: `com.horus.audiocompanion.audio.boost.HorusBoostProbeSuite`

> **Status:** `NEEDS_DEVICE` — No physical Android phone is currently attached over `adb` (`F:\Android\Sdk\platform-tools\adb.exe devices` returned 0 devices). The probe suite is compiled and ready to run in `DiagnosticsScreen` ("Boost Probe") once a device is connected.

## Probe Matrix Template (Live Device Measurements Required)

| Tier | Mechanism | Status | `hasControl()` | Measured RMS Delta (dB) | Notes |
|---|---|---|:---:|---:|---|
| T0 | `AudioManager.STREAM_MUSIC` Max + BT Absolute Volume | `NEEDS_DEVICE` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Measure max step & Redmi Buds 4 Lite AVRCP sync |
| T1 | `LoudnessEnhancer(0)` Global Mix | `NEEDS_DEVICE` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Verify YouTube / Spotify / Chrome RMS delta |
| T2 | `DynamicsProcessing(priority, 0)` Limiter (API 28+) | `NEEDS_DEVICE` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Verify limiter stage on session 0 |
| T3 | `Equalizer(priority, 0)` (Normal vs Aggressive) | `NEEDS_DEVICE` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Compare normal priority (0) vs aggressive (100) |
| T4 | `AudioManager.getActivePlaybackConfigurations()` + `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Identify active apps & broadcasting session IDs |
| T5 | `MediaProjection` + `AudioPlaybackCapture` (API 29+, opt-in) | `NEEDS_DEVICE` | `NEEDS_DEVICE` | `NEEDS_DEVICE` | Opt-in fallback; DRM/opt-out apps excluded |
