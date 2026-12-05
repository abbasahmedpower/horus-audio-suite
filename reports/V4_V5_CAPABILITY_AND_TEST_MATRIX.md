# HORUS V4/V5 Capability & Verification Matrix

| Feature / Subsystem | Classification | Evidence / Command |
|---|---|---|
| Find My Buds (`PLAY_THROUGH_EARBUDS`, `LocatorStateMachine`, `OnRoutingChangedListener`, `ROUTE_UNVERIFIED` block) | `IMPLEMENTED` + `UNIT-TESTED` | `AcousticLocatorEngineTest` (`:app:testDebugUnitTest` PASS) |
| Find My Buds (`OFFICIAL_DEVICE_BEEP` earbud hardware buzzer) | `UNAVAILABLE` / `NOT_SUPPORTED` | No verified public protocol; never sends undocumented GATT writes |
| Find My Buds L/R Stereo Separation on Bluetooth | `SUPPORTED_UNVERIFIED` | Labelled experimental until physically tested per transport/profile |
| MaxBoost (`0..100% -> +0..+12 dB`), Envelope Limiter (`-1 dBFS`), EQ Reset Flat / Undo / Restore | `IMPLEMENTED` + `UNIT-TESTED` | `MaxBoostControllerTest`, `HorusPcmProcessorDspTest` (`:app:testDebugUnitTest` PASS) |
| Experimental Transparency Monitor (`SpscFloatRingBuffer`, `OnePoleHighPassFilter`, `median/p95/p99` latency stats) | `IMPLEMENTED` + `UNIT-TESTED` | `TransparencyMonitorTest` (`:app:testDebugUnitTest` PASS); NOT hardware ANC |
| On-Device AI (`HorusAudioIntelligence` + `DeterministicRuleAudioIntelligence`) | `IMPLEMENTED` + `UNIT-TESTED` | `HorusAudioIntelligenceTest` (`:app:testDebugUnitTest` PASS) |
| MX-Style Video Player (`HorusVideoPlayerScreen`, SAF URI, gestures, SRT/VTT parser) | `IMPLEMENTED` + `UNIT-TESTED` | `HorusVideoControllerTest` (`:app:testDebugUnitTest` PASS) |
| Android Lint, Debug APK, Release APK, Release AAB | `IMPLEMENTED` + `UNIT-TESTED` | `:app:lintDebug :app:assembleDebug :app:assembleRelease :app:bundleRelease` (`BUILD SUCCESSFUL in 8m 30s`) |
| Python Suite & Desktop Quick Boost GUI | `IMPLEMENTED` + `UNIT-TESTED` | `python -m unittest discover -s tests -v` (46/46 PASS in `7.082s`) |
| Release ZIP Packaging & Denylist Audit | `IMPLEMENTED` + `UNIT-TESTED` | `python scripts/package_release.py` (`Archive Audit: PASS (0 violations)`) |
| Physical Redmi Buds 4 Lite (Windows Classic A2DP+HFP + BLE `0xFE2C`) | `DEVICE-VERIFIED` | Recorded in `docs/hardware/CONNECTED_HEADSET_VALIDATION.md` |
| Android Physical Device / ADB End-to-End Playback & Latency | `BLOCKED` | `adb` not installed / no Android device attached |
| Rust Core (`cargo +stable test`) & Native `.exe`/`.deb`/`.rpm` Installers | `BLOCKED` | Missing `stable-x86_64-pc-windows-msvc` manifest & native packagers (`iscc`, `PyInstaller`, `dpkg-deb`, `rpmbuild`) |
