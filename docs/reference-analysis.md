# Clean-Room Reference Analysis (`player` & `revese engineering`)

> **Clean-Room Policy:** Both reference directories (`D:\projects and VS\New folder\player` and `D:\projects and VS\New folder\revese engineering`) are decompiled third-party APKs inspected solely for behavioral and Android API study. **Zero decompiled code, identifiers, strings, layouts, or proprietary assets were copied into HORUS.**

## 1. Volume Booster Reference (`revese engineering`)
- **Behavioral Pattern:** Launch-ready boost panel with separate system media volume (`AudioManager.STREAM_MUSIC`) slider and boost toggle/slider, plus optional overlay surface.
- **Android APIs Observed:**
  - `AudioManager.getStreamVolume` / `setStreamVolume(STREAM_MUSIC)` for OS media volume.
  - `android.media.audiofx.LoudnessEnhancer(audioSessionId)` for per-session loudness gain.
  - `android.media.audiofx.Equalizer(priority, 0)` on session `0` (global output mix) — **deprecated** and unreliable/blocked on modern Android and vendor ROMs (e.g., Xiaomi HyperOS).
  - App-specific media broadcast receivers (`OPEN_AUDIO_EFFECT_CONTROL_SESSION` / `CLOSE_AUDIO_EFFECT_CONTROL_SESSION`).
- **HORUS Clean-Room Design:**
  - Tier 1: `HorusMedia3AudioProcessor` (`SoftwarePcmProcessor` 10-band biquad EQ + safe preamp + MaxBoost `+12 dB` + `-1.0 dBFS` sample-peak limiter) for all HORUS-owned Music and Video streams.
  - Tier 2: Dynamic `BroadcastReceiver` for `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` / `CLOSE_AUDIO_EFFECT_CONTROL_SESSION` attaching `DynamicsProcessing` (API 28+) / `LoudnessEnhancer` / `Equalizer` to announced third-party sessions with explicit per-app `APPLIED / REFUSED / UNSUPPORTED` reporting.
  - Tier 3: Runtime-probed `sessionId = 0` check that reports actual OEM support/refusal honestly rather than claiming universal processing.

## 2. Legacy Media Player Reference (`player`)
- **Behavioral Pattern:** Unified local audio/video browser, MX-style gesture overlay (horizontal seek, left brightness, right volume, double-tap seek), playback speed, aspect/resize modes, external SRT/VTT subtitle loading, PiP, and MediaSession/notification controls.
- **HORUS Clean-Room Design:**
  - Built natively on **AndroidX Media3 (`ExoPlayer` + `MediaSession` + `BaseAudioProcessor`)** so Music and Video share one clock, one AudioFocus owner, and one HORUS DSP pipeline, without hand-rolled `MediaExtractor`/`MediaCodec` loops or `android.media.MediaPlayer` isolation.
