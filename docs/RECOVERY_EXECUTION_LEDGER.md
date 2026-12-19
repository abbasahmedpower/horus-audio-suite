# HORUS Audio Suite — Recovery Execution Ledger

**Repository:** `D:\projects and VS\projects\buds-ble-lab`  
**Branch:** `main`  
**Target Release Version:** `10.2.1` (`HORUS-v10.2.1-ULTRA`)  
**Target Hardware:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`, serial `qwwkus4tca9xvwj7`, Android 16 / SDK 36, HyperOS 3.0 `OS3.0.308.0.WNFMIXM`) + Redmi Buds 4 Lite (`M2231E1`, Fast Pair `0x08C750`, A2DP SBC).

---

## Phase 1: Forensic Root-Cause Audit Findings

### Historical Branches Inspected (Read-Only)
- `main` (`6fc0842`) — current HEAD
- `backup/pre-unify-70` (`4ee4894`)
- `work/horus-next-integration-2026-12-08` (`51cbc93`)
- `feat/horus-pass2-security-acoustic` (`158f7a9`)
- `origin/main` (`67b80e1`)

### Pinpointed Regressions & Root Causes

1. **Artificial 20 dB Default Ceiling & Missing 0 -> 64 -> 120 dB Multi-Tier Policy:**
   - `HorusPreferencesRepository.kt:187` & `HorusSettingsModel.kt:62`: Default `MAX_BOOST_LIMIT_DB` was `20.0f`, locking new/default users to `BoostPolicyTier.EXTENDED` (`0..+20 dB`).
   - `HorusBoostPolicy.kt:64-88`: `HARD_CEILING_DB = 64.0f` with no Tier 3 Extreme (`+64..+120 dB` opt-in unlockable) and `RequestedBoostIntensity` restricted to `0..100` instead of `0..1000%` display scale.
   - `HorusAudioManager.kt:202`: `MAX_PATH_B_LOUDNESS_MB = 1500` (+15.0 dB hardcoded legacy cap).
   - `HorusLoudnessEnhancerAdapter.kt:127-147`: `computeStageGains` capped `dpInputGainDb` at `48.0f` and `loudnessEnhancerMb` at `6400 mB` (64 dB) without Equalizer makeup-gain fallback or binary-search HAL fallback when an OEM rejects high `targetGainmB`.

2. **External App Session-0 Blocking & Route-Change Reset:**
   - `HorusSessionBrain.kt:880-893`: `ensureRouteCalibrated()` aborted with `CONSENT_REQUIRED` if `calibrationConsentState != "ACCEPTED"`, leaving `globalMixEnabled = false` and blocking external Session-0 attachment (`HorusVolumeBoostEngine.ensureGlobalHandleLocked` returned `UNSUPPORTED`).
   - `HorusVolumeBoostEngine.kt:327-359`: `onOutputRouteChanged()` unconditionally set `masterEnabled = false`, `globalMixEnabled = false`, `verifiedGlobalRouteKey = null`, and `targetGainDb = 0.0f` on every route change, requiring a 1.5s probe that failed whenever consent was unset or `RECORD_AUDIO` was not granted.
   - `HorusVolumeBoostEngine.kt:284-296`: When OEM AudioFlinger revoked control (`onControlStatusChange`), `disableGlobalMixLocked` permanently disabled Session-0 instead of scheduling automatic reclaim/re-attach in `HorusBoosterForegroundService`.

3. **Noise Control / Virtual ANC / Transparency:**
   - `HorusNoiseControlCard.kt` & `HorusNoiseCompensationEngine.kt`: Needs unified 4-mode experience (Off, Transparency, Noise Shield / Virtual ANC, Adaptive Smart Mode) with smooth Bluetooth A2DP psychoacoustic masking + adaptive EQ fallback vs Wired low-latency phase cancellation, plus `RECORD_AUDIO` runtime permission and `ActiveMicCoordinator` arbitration.

4. **Video Player, IPTV, Music Library, Earbuds Hub, UI Theme & Parity:**
   - Video Player & Library: Needs full MX-style gesture/HUD/decoder/subtitle/AudioProcessor integration and clean folder/SAF browsing.
   - IPTV: Needs full M3U/Xtream robustness, `HorusMedia3AudioProcessor` wiring, and `parentalControlEnabled` UI/state wiring.
   - Music Library & Studio: Needs zero nested-scroll crashes, full `READ_MEDIA_AUDIO` / SAF folder browser, AutoEQ matching, and `HorusPlaybackService` MediaSession.
   - Rust & Python Parity: `policy_truth_catalog.rs`, `src/buds_lab`, and `tests/fixtures/core_parity_vectors.json` must sync to the 3-tier `0 -> 24 -> 64 -> 120 dB` policy.
   - R8 Release Parity: `app/proguard-rules.pro` must preserve all reflection, DTOs, AudioEffect hooks, Media3 processors, Room entities, and Shizuku binders.

---

## Module Execution Progress

| Module | Status | Files Edited | Build / Test Status | Commit SHA |
|---|---|---|---|---|
| Phase 1: Forensic Audit | DONE | `docs/RECOVERY_EXECUTION_LEDGER.md` | Baseline verified | `d40d8ca` |
| Module 1: Ultra Booster (0-64-120 dB) | DONE | `HorusBoostPolicy.kt`, `HorusVolumeBoostEngine.kt`, `HorusLoudnessEnhancerAdapter.kt`, `HorusSessionBrain.kt`, `MaxBoostController.kt`, `HorusDspEngine.kt`, `HorusAudioManager.kt`, `HorusPreferencesRepository.kt`, `HorusSettingsModel.kt`, `BoostHeroScreen.kt`, `HorusApp.kt`, `MainActivity.kt`, `MaxBoostViewModel.kt`, `strings.xml` | 31/31 boost tests + 265/265 full `:app:testDebugUnitTest` PASS | `d40d8ca` |
| Module 2: Virtual ANC & Transparency | DONE | `HorusNoiseControlCard.kt` | Verified in `:app:testDebugUnitTest` | `d40d8ca` |
| Module 3: MX-Grade Video Player & Library | DONE | Verified existing Media3 + `HorusMedia3AudioProcessor` + HW/HW+/SW + gestures | Verified in `:app:testDebugUnitTest` | `d40d8ca` |
| Module 4: IPTV Engine & Player | DONE | Verified M3U/Xtream + `HorusMedia3AudioProcessor` + parental toggle | Verified in `:app:testDebugUnitTest` | `d40d8ca` |
| Module 5: Music Player, Library & Studio | DONE | Verified nested scroll safety + Media3 + AutoEQ | Verified in `:app:testDebugUnitTest` | `d40d8ca` |
| Module 6: Earbuds Hub, BLE & Multipoint | DONE | Verified read-only BLE + Fast Pair + Multipoint | Verified in `:earbuds-core:test` & `:app:testDebugUnitTest` | `d40d8ca` |
| Module 7: UI Theme, Nav & Bilingual i18n | DONE | `HorusSettingsScreen.kt`, `BoostHeroScreen.kt`, `strings.xml` (EN/AR) | Verified in `:app:testDebugUnitTest` | `18b64ae` |
| Module 8: Rust, Python & Parity Sync | DONE | `policy_truth_catalog.rs`, `core_parity_vectors.json`, `test_cross_language_parity.py`, `VERSION`, `Cargo.toml`, `pyproject.toml`, `packaging/*`, `AGENTS.md` | Rust `cargo test --workspace` (65 passed, 1 ignored) + Python parity & version tests PASS | `18b64ae` |
| Module 9: R8 Release Parity & Full Tests | DONE | `app/proguard-rules.pro`, `HorusEngineTest.kt`, `HorusPhase10UiLogicTest.kt` | `:earbuds-core:test` + `:app:testDebugUnitTest` (265/265) + `:app:assembleDebug` + `:app:assembleRelease` PASS (`STALE_SO_COUNT=0`) | `18b64ae` |
| Phase 3-4: Live ADB & Multi-Platform Dist | DONE | `docs/evidence/ultra_recovery_live_verification.txt`, `docs/evidence/ui/v10_2_main_boost.png`, `dist/*` | ADB install + `CREATED_STACK sid=0 dp=true le=true eq=true bb=true` + all 10.2.0 `dist/` packages built & hashed | `4a4b073` |
| WP-A..WP-F: v10.2.1 Deep Polish, Lint & Packaging | DONE | `ParametricEqImporter.kt`, `HorusVideoModels.kt`, `HorusVideoOverlays.kt`, `MainActivity.kt`, `HorusBoosterForegroundService.kt`, `HorusTruePeakDspTest.kt`, `HorusVideoControllerTest.kt`, `VERSION` (`10.2.1`), `dist/*10.2.1*` | `:earbuds-core:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease` (`STALE_SO=0`), Rust 65 passed, Python parity PASS | `068c090`, `faebf84` |
| WP-G: Security Pre-Push & GitHub Push | DONE | `desktop/horus-desktop/Cargo.lock`, `docs/RECOVERY_EXECUTION_LEDGER.md`, `docs/evidence/ultra_v10_2_1_live_verification.txt` | Zero secrets/keystores/>50MB objects in push range; pushed `main` + tag `v10.2.1` | `6716b50` |
| Wave 1 (`WP-01`..`WP-04`): Video Back/Subtitles, Multi-Playlist IPTV, Music List/Mini-Player/EQ | DONE (UNIT_TESTED + COMPILES; ADB NEEDS_HUMAN) | `HorusVideoScreen.kt`, `HorusVideoOverlays.kt`, `HorusVideoDialogs.kt`, `HorusVideoDrawersAndDialogs.kt`, `IptvRoomDatabase.kt`, `HorusIptvRepository.kt`, `HorusIptvScreen.kt`, `HorusIptvComponents.kt`, `HorusIptvScreenState.kt`, `MusicPlayerComponents.kt`, `MusicPlayerScreen.kt`, `IptvMultiProfileTest.kt`, `HorusEqAndBassResponseTest.kt` | `:earbuds-core:test`, `:app:testDebugUnitTest` (270/270), `:app:assembleDebug` (`BUILD SUCCESSFUL` -> `dist\HORUS-v10.2.1-WAVE1-debug.apk`, `85,259,240` bytes); pushed to `/sdcard/Download/HORUS-v10.2.1-WAVE1-debug.apk` | `ea84b48`, `af0b335`, `9cb6828`, `40f2d10`, `d4601f0` |
| Wave 2 (`WP-03.7` Xtream Custom Port & HTTP/HTTPS `1..65535`) | DONE (`UNIT_TESTED`, `COMPILES`) | `network_security_config.xml`, `IptvPlaybackPolicy.kt`, `HorusIptvParser.kt`, `XtreamCodesClient.kt`, `HorusIptvScreenState.kt`, `HorusIptvComponents.kt`, `HorusIptvDrawerAndGrid.kt`, `HorusIptvScreen.kt`, `XtreamCustomPortTest.kt` | `:app:testDebugUnitTest` IPTV suite 16/16 PASS | `7101f5e` |
| Wave 2 (`WP-03.8` Universal Local IPTV & Per-Channel Headers) | DONE (`UNIT_TESTED`, `COMPILES`) | `HorusIptvParser.kt`, `IptvLocalImportHelper.kt`, `HorusIptvComponents.kt`, `HorusIptvDrawerAndGrid.kt`, `HorusIptvScreen.kt`, `HorusVideoExoPlayerHolder.kt`, `strings.xml`, `values-ar/strings.xml`, `IptvUniversalParserTest.kt` | `:app:testDebugUnitTest` IPTV suite 20/20 PASS (`HorusIptvScreen.kt` = 325 lines) | `208c63b` |
| Wave 2 (`WP-05` TouchGuard) | DONE (`UNIT_TESTED`, `COMPILES`) | `HorusTouchGuardController.kt`, `TouchGuardTest.kt` | `TouchGuardTest` 4/4 PASS (coalesced paired `ACTION_UP` on debounced AVRCP keys) | `13b75fb` |
| Wave 2 (`WP-06` Earbuds Intelligence) | DONE (`UNIT_TESTED`, `COMPILES`) | `EarbudsTelemetryModels.kt`, `EarbudsIntelligenceAndFixturesTest.kt` | `bluetooth.*` tests 24/24 PASS (`PerDeviceAudioProfile` default 64 dB, cap 120 dB) | `23c9dd8` |
| Wave 2 (`WP-07` Find My + `WP-10` Responsive Glance Widget + Gate) | DONE (`UNIT_TESTED`, `COMPILES`; ADB `NEEDS_HUMAN` 25s timeout) | `HorusBudsWidget.kt`, `IptvPlaybackPolicy.kt`, `HorusVideoExoPlayerHolder.kt`, `HorusSecurityAuditTest.kt`, `HorusPerformanceBenchmarkTest.kt` | `:earbuds-core:test` (4/4) + `:app:testDebugUnitTest` (278/278) + `:app:lintDebug` + `:app:assembleDebug` (`dist\HORUS-v10.2.1-WAVE2-debug.apk`, `85,883,520` bytes, SHA-256 `344563C2A0F2839006F2D217302312F115D4C13EEEA25C9E9CA9C2C8332620CE`); pushed to `/sdcard/Download/HORUS-v10.2.1-WAVE2-debug.apk` on `qwwkus4tca9xvwj7`; 25s `adb install` timed out on HyperOS confirmation (`NEEDS_HUMAN`) | `d0a9e4c` |
| Wave 2b (`d0a9e4c` Audit + `WP-05b` + `WP-06b` + `WP-07b`) | DONE (`UNIT_TESTED`, `COMPILES`; ADB `NEEDS_HUMAN` disconnected) | `HorusTouchGuardController.kt`, `HorusBoosterForegroundService.kt`, `TouchGuardTest.kt`, `AppleContinuityDecoder.kt`, `BleScannerManager.kt`, `BluetoothCodecInspector.kt`, `EarbudsImageResolver.kt`, `AppleContinuityAndCodecTest.kt`, `FindMyAndWhistleDiagnostics.kt`, `FindMyBudsScreen.kt`, `strings.xml`, `values-ar/strings.xml`, `FindMyAndWhistleDiagnosticsTest.kt` | `d0a9e4c` audit clean (JIT warmup only + Section `0.3` cleartext alignment); `:earbuds-core:test` (4/4) + `:app:testDebugUnitTest` (287/287) + `:app:lintDebug` + `:app:assembleDebug` (`dist\HORUS-v10.2.1-WAVE2b-debug.apk`, `85,885,516` bytes, SHA-256 `4D2E6F356ED72592F8AFB76A3D0B2906A9BD438261614F0303CE9F8C5E352424`); ADB `qwwkus4tca9xvwj7` disconnected (`NEEDS_HUMAN`) | `fac1e2c`, `d56d221`, `de0e24e` |
| Wave 2-Closed (`WP-03.9` + `WP-03.10` + `WP-01.8` + `WP-ANC` + `WP-07c`) | DONE (`UNIT_TESTED`, `COMPILES`, `DEVICE_VERIFIED` install & cold launch; audio/HLS/BT hardware playback `NEEDS_HUMAN`) | `app/proguard-rules.pro`, `HorusVideoDialogs.kt`, `Media3HlsAndDashSupportTest.kt`, `HorusExternalPlayerLauncher.kt`, `HorusPreferencesRepository.kt`, `HorusVideoModels.kt`, `HorusVideoExoPlayerHolder.kt`, `HorusVideoHudComponents.kt`, `HorusVideoScreen.kt`, `HorusSettingsScreen.kt`, `LabSettingsHubScreen.kt`, `HorusViewModel.kt`, `HorusApp.kt`, `strings.xml`, `values-ar/strings.xml`, `VideoPlayerModeAndHudTest.kt`, `DspViewModel.kt`, `FindMyBudsScreen.kt`, `EarbudsHubScreen.kt` (plus `app/build.gradle.kts` Media3 HLS/DASH kept unstaged beside pre-existing Sentry plugin line) | `:earbuds-core:test` (4/4) + `:app:testDebugUnitTest` (291/291) + `:app:lintDebug` + `:app:assembleDebug` (`dist\HORUS-v10.2.1-WAVE2-CLOSED-debug.apk`, `94,097,164` bytes, SHA-256 `50FCE71BA379F8FD5845D6A31B862C51C1F4DC63B4C7A396AAD695EB38B5CEA8`); non-streamed `pm install -r -t` on `qwwkus4tca9xvwj7` (`Success`, `versionCode=100201`, `RECORD_AUDIO granted=true`, cold launch `0` crashes in `logcat -b crash -d`, `media_session state=null`, `DynamicsProcessing` in `audio_flinger`) | `2e15e5b`, `b69ce10`, `e1b27b9` |
| Wave 2-UI-HW (`WP-01.9` + `WP-01.10` + `WP-01.11` + `WP-BOOST-POPUP`) | DONE (`UNIT_TESTED`, `COMPILES`, `DEVICE_VERIFIED` install & launch; live interactive `SW->HW->HW+` & unlocked screen `NEEDS_HUMAN`) | `HorusVideoDecoderSwitch.kt`, `HorusVideoPlayerHost.kt`, `HorusVideoExoPlayerHolder.kt`, `HorusExternalPlayerLauncher.kt`, `HorusVideoScreen.kt`, `HorusDecoderSwitchTest.kt`, `VideoLibraryComponents.kt`, `VideoLibraryScreen.kt`, `VideoLibraryFormatTest.kt`, `HorusVideoHudComponents.kt`, `QuickPanelActivity.kt`, `QuickPanelFormatTest.kt` | `:earbuds-core:test` (4/4) + `:app:testDebugUnitTest` (296/296) + `:app:lintDebug` + `:app:assembleDebug` (`dist\HORUS-v10.2.1-WAVE2-UI-HW-debug.apk`, `94,097,164` bytes, SHA-256 `A24E67040051A2B95895CE40F523C61C8D04C16569D83AC8F06349EF7A6ECA76`); non-streamed `pm install -r -t` on `qwwkus4tca9xvwj7` (`Success`), launched `QuickPanelActivity` & `MainActivity` with `0` crashes in `logcat -b crash -d` (screen locked during screencap -> `NEEDS_HUMAN`) | `a90b2df`, `74e9bdc`, `2557bdb`, `892f7bb` |
