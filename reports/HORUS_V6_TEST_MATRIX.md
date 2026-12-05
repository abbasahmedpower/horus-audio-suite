# HORUS V6 Test Matrix

| Suite / Check | Command | Result | Notes |
|---|---|---|---|
| Python Bytecode Compile | `python -m compileall -q src tests` | PASS | Python 3.14.7 |
| Python Unit & Security Tests | `PYTHONPATH=src python -m unittest discover -s tests -v` | PASS (48/48 in `10.761s`) | Includes `test_security_hardening.py` (4/4), `test_desktop_gui.py` |
| Release ZIP & Denylist Audit | `python scripts/package_release.py` | PASS (0 violations) | SHA-256 `327b635a538a766c10694dab84fdd57b01da15d1461951f72f86120b79942287` |
| Android Unit Tests | `./gradlew :app:testDebugUnitTest` | PASS | Includes `PcmOutputWriterTest`, `AcousticLocatorEngineTest` (1,000-step stress), `TransparencyMonitorTest` (2-thread SPSC 250k frames), `HorusAudioIntelligenceTest` (channel-stride ZCR), `HorusVideoControllerTest` |
| Android Lint | `./gradlew :app:lintDebug` | PASS (0 errors) | Clean MissingPermission check |
| Android Debug/Release APK & AAB | `./gradlew :app:assembleDebug :app:assembleRelease :app:bundleRelease` | PASS (`BUILD SUCCESSFUL in 8m 17s`) | Unsigned release APK; debug-signed debug APK |
| Physical Redmi Buds 4 Lite (Windows) | Local PC read-only check | PASS (`DEVICE-VERIFIED`) | Recorded in `docs/hardware/CONNECTED_HEADSET_VALIDATION.md` |
| Physical Android Device / ADB | `adb` | BLOCKED / NOT TESTED | No `adb` or Android device attached locally |
| Rust Core (`cargo test`) & Native Installers | `cargo` / `iscc` / `dpkg-deb` / `rpmbuild` | BLOCKED | Toolchains/packagers not installed locally |
