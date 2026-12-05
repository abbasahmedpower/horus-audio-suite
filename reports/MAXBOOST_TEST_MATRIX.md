# HORUS MaxBoost V3 Test Matrix

| Area | Test / Check | Type | Status |
|---|---|---|---|
| MaxBoost Math (`0..100% -> 0..12 dB`, `STREAM_MUSIC` bounds) | `MaxBoostControllerTest` (JVM) | Automated Unit Test | PASS (`:app:testDebugUnitTest`) |
| Software PCM Limiter under `+12 dB` boost | `MaxBoostControllerTest.softwarePcmProcessor_appliesMaxBoostWithLimiterProtection` | Automated Unit Test | PASS (`:app:testDebugUnitTest`) |
| MediaStore Library Filter (title/artist/album/folder) | `LocalAudioLibraryTest` (JVM) | Automated Unit Test | PASS (`:app:testDebugUnitTest`) |
| Android Lint & Debug APK | `:app:lintDebug :app:assembleDebug` | Build & Static Check | PASS (`app-debug.apk`, 62,123,473 bytes) |
| Android Release APK & AAB | `:app:assembleRelease :app:bundleRelease` | Release Build | PASS (`app-release-unsigned.apk` 4,000,823 bytes; `app-release.aab` 4,907,614 bytes) |
| Desktop Quick Boost Panel (`MaxBoost` slider + honest APO status) | `tests/test_desktop_gui.py` | Automated Unit Test | PASS (`unittest`, 46 tests in 13.649s) |
| Security, Fast Pair, AETHER Spatial, Case Battery | `tests/test_*.py` | Automated Unit Test | PASS (`unittest`, 46 tests in 13.649s) |
| Release Archive Audit | `scripts/package_release.py` | Packaging & Denylist Check | PASS (`Archive Audit: PASS (0 violations)`) |
| Physical Redmi Buds 4 Lite (Windows Classic + BLE `0xFE2C`) | Local PC Hardware Validation | Physical Read-Only Test | PASS (recorded in `CONNECTED_HEADSET_VALIDATION.md`) |
| Android Physical Device / Emulator UI & MediaStore Playback | `adb` / Device | Hardware Test | BLOCKED (`adb` not installed / no Android device attached) |
| Windows `.exe` / Linux `.deb` / `.rpm` Native Installers | `iscc` / `PyInstaller` / `dpkg-deb` / `rpmbuild` | Packaging | BLOCKED (native packagers not installed locally) |
| Rust Core (`cargo +stable test`) | `cargo` | Automated Unit Test | BLOCKED (`missing manifest in toolchain 'stable-x86_64-pc-windows-msvc'`) |
