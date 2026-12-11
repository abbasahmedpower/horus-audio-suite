# Changelog — HORUS Audio Suite (`v9.0.0`)

All notable engineering phases executed cleanly on branch `work/horus-next-integration-2026-12-08` (credited to **Eng. Abbas AboAlatta — CyberHorus Tech**).

---

## [9.0.0] — 2026-12-09

### Phase 0 — Baseline Audit & Defect Discovery
- Audited every screen, service, manifest component, permission, and audio controller against Ground Rules 1–6.
- Identified and cataloged defects `D1`–`D9`, `P0-a` (`ProductScreens.kt:347` lint error), `P0-b` (`HorusSessionBrain.kt` premature `APPLIED` honesty violation), `P0-c` (`MainActivity` unnecessary `exported="true"`), and `P0-d` (`EXTRA_TARGET_TAB` & QuickBoost Settings routing).

### Phase 1 + P0 — Hardening Fixes, Permissions & Live Media Library (`13e3a77`)
- **P0-a:** Fixed `ProduceStateDoesNotAssignValue` lint error in `ProductScreens.kt` (achieved `0` lint errors).
- **P0-b:** Fixed `HorusSessionBrain.kt` to report `PENDING` until `AudioEffect` creation, enablement, and verification all succeed.
- **P0-c / P0-d:** Set `MainActivity` `android:exported="false"`; fixed `EXTRA_TARGET_TAB` and QuickBoost Settings navigation.
- **D2 / D3:** Added `videoPermissionLauncher`, Android 14 partial visual access (`READ_MEDIA_VISUAL_USER_SELECTED`) banner + "Select more" action, `ON_RESUME` permission refresh, and debounced MediaStore `ContentObserver`s (`78` unit tests passing).

### Phase 2 — Unified Library Search, Video Folders & Arabic Normalization (`030efc9`)
- **D4:** Created `HorusTextNormalizer` verified on Arabic normalization (`أحمد == احمد`, `مدرسة == مدرسه`, `كِتَاب == كتاب`), unified Audio + Video search, added Video Folders tab (`LocalVideoItem.folderName`), DataStore sort/filter persistence, and explicit empty/error/loading states (`83` unit tests passing).

### Phase 3 — Playback Service, AudioFocus & Background Hardening (`4fc0e36`)
- Implemented `PlaybackLifecycleCoordinator`, dynamic `ACTION_AUDIO_BECOMING_NOISY` receiver, and platform `MediaSession` integration in `HorusMusicPlayer`, `HorusPlaybackService`, and `HorusAudioService`.
- Verified all 4 AudioFocus/Noisy unit tests (`AUDIOFOCUS_GAIN`, `AUDIOFOCUS_LOSS_TRANSIENT`, `AUDIOFOCUS_LOSS`, `ACTION_AUDIO_BECOMING_NOISY`) (`87` unit tests passing).

### Phase 4 — 3-Tier External-App Boost (`c045137`)
- **D1:** Fixed Tier B external session broadcast registration (`ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`), synced QuickPanel slider/toggle state into `HorusVolumeBoostEngine`, added `STANDBY` state, enforced own-package guard on Tier B, and kept Tier C (`session 0`) opt-in only (`88` unit tests passing).

### Phase 5 & 5b — Shared Rust DSP Core (`horus-dsp`) & Android `.so` Cross-Compile (`8ee53cc`, `7c7b150`)
- Created `desktop/horus-desktop/crates/horus-dsp` (`gain.rs`, `biquad.rs`, `limiter.rs` at `-0.3 dBFS`, `state.rs`, `error.rs`, `iptv.rs`, lock-free `HorusAtomicDspBridge`, C ABI FFI); verified `29/29` workspace Cargo tests.
- Cross-compiled and `llvm-readelf`-verified Android native libraries via NDK `25.1.8937393`: `arm64-v8a/libhorus_dsp.so` (`0.36 MB`) and `armeabi-v7a/libhorus_dsp.so` (`0.25 MB`).

### Phase 6 — HORUS Safety Guards (`c70f1b8`)
- Implemented all 8 testable safety guards (`LimiterGuard`, `HearingGuard`, `SessionGuard`, `ControlGuard`, `RouteGuard`, `PermissionGuard`, `ThermalGuard`, `HonestyGuard`) + `HorusGuardsRegistry` (`Flow<List<GuardStatus>>`) surfaced live in `DiagnosticsScreen` (`93` unit tests passing).

### Phase 7 — IPTV Hardening & Xtream Codes Support (`3e05b9c`)
- **D5:** Added scoped `res/xml/network_security_config.xml`, `IptvCredentialVault` (`EncryptedSharedPreferences`, zero credential logging), 7-action `XtreamCodesClient` + EPG TTL cache, Room `HorusIptvDatabase`, live `DefaultLoadControl` + custom `User-Agent` + exponential-backoff failover, and URL scheme validation (`javascript:`, `file:`, `data:` rejected) (`97` unit tests passing, including loopback HTTP mock & 7-case M3U fuzz suite).

### Phase 8 — Translucent External Player Window (`ee654bc`)
- **D6:** Added `ExternalPlayerActivity` (`ACTION_VIEW` for `audio/*` `content://` + `file://`, `singleTask`, `excludeFromRecents="true"`, no storage permission required), `Theme.Horus.External` (`windowIsTranslucent=true`, `backgroundDimEnabled=false`), swipe-to-dismiss bottom-sheet UI, reduced `Theme.Horus.QuickPanel` dim from `0.58` to `0.25`, and hardened `HorusNavigationIntentRouter` (`101` unit tests passing).

### Phase 9 — Honest Earbuds Identity Catalog (`4430a22`)
- **D9:** Created versioned `assets/earbuds_catalog.json` with source attribution (Xiaomi Redmi Buds 4 Lite `M2231E1` `0x038F`/`0x02B0`, Bose NC 700, Google Fast Pair Reference), `EarbudsIdentityCatalog` resolver with strict `H1`–`H4` honesty rules (never shows `0%` for unread batteries; generic fallback art for unknown models), and official GFPS specification byte-vector tests (`106` unit tests passing).

### Phase 10 — UI/UX Polish, Stitch Tokens & Adaptive Layouts (`8b58bc5`)
- **D7:** Built animated `HorusSwitch` (`animateColorAsState`, `animateDpAsState` + `spring`, `>= 48dp` target, TalkBack) and replaced 100% of legacy Material `Switch`es app-wide.
- **D8:** Upgraded `HorusSettingsScreen` (all 6 DataStore-backed sections + JSON backup/restore + 5-session conditional rating prompt) and `InfoScreen` (credit `"Eng. Abbas AboAlatta"`, version/build, interactive Open-Source Licenses dialog, Privacy/GitHub/Feedback links).
- Converted Google Stitch tokens (Light/Dark colors, 4dp spacing, squircle radii, Arabic/English typography + RTL mirroring) and added `HorusAdaptiveLayout` (Phone, Tablet `800x1280`, Foldable `884x1104` + posture, Desktop `1440x900`).
- Deleted orphaned `EqStudioScreen.kt` and wired `HorusNoiseControlCard` to live `TransparencyMonitorEngine` (`110` unit tests passing).

### Phase 11 — Final Hardening, Documentation & Release Packaging
- Audited `AndroidManifest.xml`: verified minimal exported components, exact `foregroundServiceType` bindings (`connectedDevice`, `mediaPlayback`), and legacy Bluetooth/location permissions strictly capped at `maxSdkVersion="30"` (preserving paired `ACCESS_COARSE_LOCATION` + `ACCESS_FINE_LOCATION` per Android Lint `[CoarseFineLocation]`).
- Hardened `proguard-rules.pro` for R8 release builds (explicitly keeping all Manifest components, `libhorus_dsp.so` JNI/Rust FFI symbols, Room entities/DAOs, EncryptedSharedPreferences, Hilt/WorkManager/Glance).
- Verified zero hardcoded secrets or tracked keystores (`SECRET_HITS=0`) and scoped `network_security_config.xml`.
- Authored `docs/ARCHITECTURE.md`, `docs/AUDIO_LIMITS.md`, `docs/TEST_MATRIX.md`, and `CHANGELOG.md`.
- Ran fresh verification suites (`cargo test`, Python unit tests, Gradle `lintDebug testDebugUnitTest assembleDebug`, `assembleRelease`, `bundleRelease`), packaged `dist/9.0.0/` release artifacts (Android APK/AAB, Windows portable + WiX MSI, Linux DEB/RPM/tar.gz), and generated `dist/9.0.0/SHA256SUMS.txt` & `RELEASE_MANIFEST.json`.

---

## [9.0.0 — End-to-End Hardware Verification & Final Hardening] — 2026-12-11

Executed directly on `main` and verified against physical **Xiaomi Redmi Note 13 Pro (`23117RA68G`, Android 16 / HyperOS `OS3.0.308.0.WNFMIXM`)**:

- **Phase 0 (Baseline):** Recorded live ADB device properties, permissions, Doze status, AudioFlinger baseline (`MiSound` + `Dolby DAP` on Session 0), and toolchain inventory in `docs/evidence/device_baseline.md`.
- **Phase 1 (Boost Truth — Major Root-Cause Fixes):**
  - Fixed `Visualizer` normalization blindness (`SCALING_MODE_NORMALIZED` -> `SCALING_MODE_AS_PLAYED` + `MEASUREMENT_MODE_PEAK_RMS`) in `HorusDeviceTruthProbe.kt` and `HorusBoostPoc.kt`.
  - Fixed `AudioOut_D` vs `AudioOut_15` (`DEEP_BUFFER`) mixer split by upgrading the Truth Probe `AudioTrack` to stereo `250 ms` deep-buffer (`-20 dBFS`).
  - Proved live via `dumpsys media.audio_flinger` (`Effect ID 9619 Loudness Enhancer Enabled=y` on `AudioOut_15` alongside YouTube `session 8449` + `MiSound` + `Dolby DAP`) and `Visualizer` RMS: **`LoudnessEnhancer(ownSession) = +3.80 dB`**, **`DynamicsProcessing(ownSession) = +9.90 dB`**, **`LoudnessEnhancer(0) = +3.42 dB @ +6 dB` (`+7.27 dB @ +12 dB`)**, and **HORUS Tier-1 PCM = `0.00 / +3.00 / +6.00 / +12.00 dB` (ISP `-1.50 dBTP <= -1.0 dBTP`, `0` clips)**.
  - Wired Decision Ladder **T-A** in `HorusSessionBrain.kt` (auto-enables safe `0..+12 dB` Session-0 external boost ONLY when Truth Probe verifies `>= +1.5 dB` on the exact active route; instant safety release + re-probe required on route switch/headset disconnect).
- **Phase 2 & 3 (Earbuds & Latency Lab):** Verified read-only GATT/Fast Pair evidence (`M2231E1`, `0x08C750`, SBC-only), documented Wireshark filters for manual HCI snoop (`NEEDS_HUMAN`), and verified live `DualMicrophoneAcquisition = DEGRADED_SINGLE_MIC_ONLY` + zero-fabrication `UNMEASURED` latency gate on `qwwkus4tca9xvwj7`.
- **Phase 4 & 5 (Video & Music Live Verification):** Added `HW`/`HW+`/`SW` `MediaCodecSelector` + fallback, `0.25–4.0x` playback speeds, Bluetooth A/V sync offset (`-500..+500 ms`, EN/AR strings), verified `9/12` real user video files (`docs/evidence/video_matrix.md`), and verified live MediaStore scan (`2,595` audio incl. `506` `duration=NULL` recovered + `2,421` videos + live Arabic search `"قران"` = `47`, `"سورة"` = `151`).
- **Phase 6 & 7 (UI Screenshots & Hygiene):** Captured real phone screenshots (`docs/evidence/ui/*.png`), fixed `scripts/package_release.py` to exclude `dist/` (`70/70` Python tests passing in `13.6 s`), verified `0` forbidden tracked files and `0` MAC leaks across all reports/evidence.
- **Phase 8 (Packaging & Final Report):** Packaged Android Debug + Release unsigned APK/AAB, Linux DEB + RPM + `tar.gz` (nFPM `v2.37.1`), Windows portable ZIP (WiX MSI gated on interactive EULA `NEEDS_HUMAN`), generated `dist/9.0.0/SHA256SUMS.txt`, `docs/INSTALL_UNINSTALL.md`, and `docs/FINAL_REPORT_AR.md`.
