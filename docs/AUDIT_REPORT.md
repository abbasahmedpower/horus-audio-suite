# HORUS Audio Companion — Phase 0 Audit Report

**Branch:** `horus/unified-rebuild`  
**Date:** 2026-12-06  
**Scope:** `android/HorusAudioCompanion` (`com.horus.audiocompanion`)

---

## 1. File Inventory & Responsibilities (Key Modules)

| File | LOC | Responsibility & Audit Finding |
|---|---:|---|
| `audio/HorusPcmPlayer.kt` | 327 | `SoftwarePcmProcessor` (10-band biquad EQ, headroom preamp, digital gain, sample-peak envelope limiter) + test-tone `HorusPcmPlayer` |
| `audio/HorusMusicPlayer.kt` | 727 | Custom `MediaExtractor`/`MediaCodec`/`AudioTrack` player; **Audit Finding:** duplicates Media3 ExoPlayer playback path instead of sharing Media3 `MediaSessionService` |
| `audio/HorusMedia3AudioProcessor.kt` | 125 | Media3 `BaseAudioProcessor` wrapping `SoftwarePcmProcessor` (used by `HorusVideoScreen`, not yet by `HorusMusicPlayer`) |
| `audio/HorusDspEngine.kt` | 397 | Platform `DynamicsProcessing`/`LoudnessEnhancer` wrapper; **Audit Finding:** `AppModule` constructs `HorusDspEngine(audioSessionId = 0)` separately from `HorusSessionBrain` |
| `audio/HorusSessionBrain.kt` | 246 | Tier 2 (`OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`), `AudioPlaybackCallback`, Tier 3 `sessionId=0` probe |
| `audio/MaxBoostController.kt` | 273 | Coordinates HORUS-owned MaxBoost (`0..+12 dB`), `STREAM_MUSIC`, and `AudioManager` route inspection |
| `audio/AudioSessionCoordinator.kt` | 84 | Exclusive stream ownership across Music, Video, Find My Buds, Transparency, Test Tone |
| `audio/AvSyncCompensationController.kt` | 40 | Route-keyed `[-500..+500 ms]` A/V offset store |
| `audio/AvSyncBenchmark.kt` | 67 | JSON benchmark serializer (`latency_status = NOT_MEASURED` when null) |
| `audio/TransparencyMonitorEngine.kt` | 383 | Opt-in mic->headset experimental loop (`SpscFloatRingBuffer`, HPF, `NoiseSuppressor`, `AcousticEchoCanceler`) |
| `audio/AcousticLocatorEngine.kt` | 657 | `LocatorStateMachine`, `OnRoutingChangedListener`, `PcmOutputWriter` |
| `audio/HorusSpatializerInspector.kt` | 79 | Android API 32+ `Spatializer` platform inspection |
| `data/LocalAudioLibraryRepository.kt` | 246 | `MediaStore.Audio` (categories) + `MediaStore.Video` background queries |
| `data/AuthoritativeDeviceRepository.kt` | 153 | Authoritative selected-device battery & state snapshot |
| `bluetooth/BleScannerManager.kt` | 404 | Passive BLE `0xFE2C` scanner with session generation |
| `engine/BatteryPredictor.kt` | 95 | Linear regression battery predictor (must be labeled `ESTIMATED` with `Provenance`) |
| `engine/LatencyHistogram.kt` | 66 | Percentile histogram |
| `media/video/HorusVideoScreen.kt` | 508 | Media3 `ExoPlayer` + `PlayerView` + MX gestures + SRT/VTT/ASS + live DSP toggle |

---

## 2. Dependency & Effect Audit

- **Duplicate / Isolated Paths Flagged:**
  1. `AppModule.provideHorusDspEngine()` creates `HorusDspEngine(audioSessionId = 0)` for `DspViewModel` (test-tone path), separate from `HorusSessionBrain` and `HorusMusicPlayer`.
  2. `HorusMusicPlayer` uses custom `MediaExtractor`/`MediaCodec` while `HorusVideoScreen` uses Media3 `ExoPlayer` (both now share `SoftwarePcmProcessor` coefficients, but Music should also expose `MediaSession`/uniform policy).
- **Mock / Fake Data Census (`Select-String` across `app/src/main/java/**/*.kt`):**
  - `Random`: **0 matches**.
  - `TODO` / `FIXME`: **0 matches**.
  - `Integer.MAX_VALUE`: **0 matches**.
  - `delay(`: 3 legitimate non-simulated uses (`BleScannerManager.kt:374` scan timeout, `HorusVideoScreen.kt:179` 250ms position ticker, `HorusViewModel.kt:125` 5s scan throttle).
- **Dead / Unwired Check:** `TransparencyMonitorEngine` is provided in `AppModule.kt` but not yet wired to a dedicated UI tab/ViewModel.

---

## 3. Root-Cause Table for D1–D15

| # | Root Cause & Location | Phase Target |
|---|---|---|
| D1 | `AvSyncCompensationController` + `AudioTrack.playbackHeadPosition` exist, need `Provenance` & UI calibration | Phase 5 |
| D2, D6, D7 | `SoftwarePcmProcessor` + `HorusMedia3AudioProcessor` fixed `eqBypass` vs `fullDryBypass`; needs golden biquad + RMS tests + `BoostPolicy` | Phase 1–2 |
| D3, D10 | `HorusVideoScreen` migrated to Media3 `ExoPlayer` + `HorusMedia3AudioProcessor`; needs MediaStore video gallery UI | Phase 7 |
| D4 | `AuthoritativeDeviceRepository` + `BatteryPredictor` need explicit `Provenance` enum (`MEASURED`, `REPORTED_BY_DEVICE`, `ESTIMATED`, `UNAVAILABLE`) | Phase 6 |
| D5, D8 | `LocalAudioLibraryRepository` has `scanDeviceVideos()` & `scanDeviceLibrary()`; need Video Library UI & `MediaSessionService` | Phase 7–8 |
| D9 | `HorusDesignTokens` exists; needs `DiagnosticsScreen`, live EQ curve, and consistent 5-tab navigation | Phase 4 |
| D11, D13 | `HorusSessionBrain` has Tier 2/3 & `AudioPlaybackCallback`; needs `BoostPolicy` + `AudioEffectStatus` ladder + `Visualizer` verification | Phase 2 |
| D12 | `MainActivity` opens `QuickBoostScreen` full-screen; needs translucent `BoostPanelActivity` (`HORUS Boost` alias) over background apps | Phase 3 |
| D14 | `TransparencyMonitorEngine` needs UI wiring + `HorusSpatializerInspector` + software crossfeed/ITD spatializer | Phase 9 |
| D15 | `HorusDspEngine(0)` & duplicate paths need consolidation + `scripts/verify.sh` grep gates | Phase 10 |

---

## 4. Reference Mechanism Summary (`revese engineering` / `player`)
- Reference booster uses `AudioManager.STREAM_MUSIC`, `LoudnessEnhancer`, deprecated session-0 `Equalizer`, and a translucent launch dialog. HORUS re-implements these cleanly via `BoostPanelActivity`, `HorusBoosterForegroundService`, `HorusSessionBrain`, and `HorusMedia3AudioProcessor` without copying code, assets, or `Integer.MAX_VALUE` / session-0 hacks.

---

## 5. Manifest Audit Summary (`AndroidManifest.xml`)
- **Permissions:** `BLUETOOTH`/`BLUETOOTH_ADMIN`/`ACCESS_*_LOCATION` (`maxSdkVersion=30`), `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `READ_MEDIA_AUDIO`, `READ_MEDIA_VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE` (`maxSdkVersion=32`), `SYSTEM_ALERT_WINDOW`, `RECORD_AUDIO`. **No `INTERNET`**, **no `MANAGE_EXTERNAL_STORAGE`**.
- **Components:** `MainActivity` (`exported=true`, `LAUNCHER`), `HorusAudioService` (`connectedDevice`, `exported=false`), `HorusBoosterForegroundService` (`mediaPlayback`, `exported=false`), `QuickBoostOverlayService` (`exported=false`), `HorusMediaNotificationListener` (`BIND_NOTIFICATION_LISTENER_SERVICE`, `exported=true`), `HorusTileService` (`BIND_QUICK_SETTINGS_TILE`), `HorusBudsWidgetReceiver` (`APPWIDGET_UPDATE`).

## 6. MaxBoost Parity Gap Table (C4 vs Current HORUS)

| Target (C4) | Current HORUS Status | Gap / Next Step |
|---|---|---|
| Translucent floating card over any app (<300ms) | Full-screen `QuickBoostScreen` in `MainActivity` | STEP 4: `BoostPanelActivity` (`windowIsTranslucent=true`) |
| 2-slider layout + live % + dB + hardware key sync | Implemented in `QuickBoostScreen` + `MaxBoostController` | Add `BoostPolicy` tiers (+6/+9/+12 dB) in STEP 3 |
| Session-0 global boost verification on Xiaomi/HyperOS | `HorusSessionBrain.probeTier3` only probes `Equalizer(0)` | STEP 1: `HorusBoostPoc` (`LoudnessEnhancer(0)` + `Visualizer(0)`) |
| Persistent `mediaPlayback` service + Stop action | `HorusBoosterForegroundService` implemented (`exported=false`) | STEP 4: bind from `BoostPanelActivity` + battery exemption |
| Quick Settings Tile + optional floating ball | `HorusTileService` + `QuickBoostOverlayService` exist | STEP 4: wire tile & ball directly to `BoostPanelActivity` |

