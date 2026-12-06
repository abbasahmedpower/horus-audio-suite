# HORUS V7 Baseline Report

- **Working Branch:** `work/horus-v7-unified-repair` (branched from `work/horus-v6-qualification` @ `de823ad`)
- **Main Branch:** `main` @ `5a96003` (preserved untouched)
- **Remote:** `origin -> https://github.com/abbasahmedpower/horus-audio-suite.git`
- **Host Environment:** Windows 10 Pro (`10.0.19045`), Python `3.14.7` (`bleak 3.1.0`), Java `20.0.1`, Android SDK (`F:\Android\Sdk`, Gradle `8.12.1`), Rust (`BLOCKED` - missing toolchain manifest), `adb` (`BLOCKED` - not installed / no physical Android device attached).
- **Preserved User Files:** `AGENTS.md`, `android/HorusAudioCompanion/AGENTS.md`, `dsp_profiles/`, `research_archive/`, `VERSION` (`4.0.0`), `android/HorusAudioCompanion/local.properties` (never printed/committed).
- **Reproduced V7 Baseline Leads:**
  1. `HorusMusicPlayer.kt:646` passed `bypass = _state.value.abCompareOriginal || _state.value.activeProfile.isBypass` directly to `SoftwarePcmProcessor.processStereoInterleavedRange(...)`, bypassing **MaxBoost** (`digitalGainDb`) and the safety limiter whenever `SoundProfile.ORIGINAL` or `abCompareOriginal` was active.
  2. `MaxBoostController.kt` reported `HORUS_DSP_ACTIVE` from `playerState.isPlaying` without distinguishing `configuredBoostPercent` vs `effectiveDigitalGainDb` or verifying actual DSP render pass.
  3. `HorusMusicPlayer.kt` updated `positionMs` using decoded `info.presentationTimeUs` rather than `AudioTrack.getPlaybackHeadPosition()` rendered-output clock.
  4. `HorusMusicPlayer.kt` and `HorusPcmPlayer` / `DspViewModel` had separate paths without a unified `AudioSessionCoordinator`.
  5. `LocalAudioLibraryRepository.kt` filtered `IS_MUSIC != 0` (hiding podcasts/voice recordings/audiobooks) and lacked `MediaStore.Video` (`READ_MEDIA_VIDEO` / `READ_MEDIA_VISUAL_USER_SELECTED`).
  6. `HorusVideoScreen.kt` used `android.media.MediaPlayer` on a single SAF URI without a unified audio session or `MediaStore.Video` library.
  7. Visual assets still used placeholder vector `ic_launcher_foreground.xml` / `horus_logo.png` rather than optimized assets derived from the newly uploaded authoritative HORUS Pro visual reference (`media_1796546628583_a027c045.jpg`).
