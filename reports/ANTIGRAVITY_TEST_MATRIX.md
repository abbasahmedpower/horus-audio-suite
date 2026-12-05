# HORUS Verification & Test Matrix (`work/horus-world-class`)

| Suite / Gate | Status | Command / Scope | Observed Evidence |
|---|---|---|---|
| Python Unit, Conformance, Security, AETHER, Case Battery & Desktop GUI | **PASS** | `PYTHONPATH=src python -m unittest discover -s tests -v` | `Ran 46 tests in 21.658s — OK` |
| Release Archive & Audit | **PASS** | `python scripts/package_release.py` | `Archive Audit: PASS (0 violations)` |
| Physical Headset Validation (`Redmi Buds 4 Lite`) | **PASS — physical hardware** (Read-Only) | Windows PnP + `BleakScanner` (6s & 8s) + `BleakClient` | Classic A2DP+HFP connected; BLE `0xFE2C` `L=60%, R=70%, Case=None (0x7F)`; 8s RSSI `-65..-60 dBm`; GATT `TimeoutError` |
| Android Unit Tests, Lint & Debug APK | **PASS** | `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon --console=plain --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m"` | `BUILD SUCCESSFUL in 1m 48s` (0 lint errors, includes 2-thread `LockFreeAudioRingBuffer` test & `HorusSpatializerInspector.kt`) |
| Android R8 Release APK & AAB Bundle | **PASS** | `.\gradlew.bat :app:assembleRelease :app:bundleRelease --no-daemon --console=plain --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m"` | `BUILD SUCCESSFUL in 2m 41s` (`app-release-unsigned.apk` + `app-release.aab`) |
| Rust Workspace (`desktop/horus-desktop`) | **BLOCKED** | `cargo +stable test` | `missing manifest in toolchain 'stable-x86_64-pc-windows-msvc'` |
| Native Desktop Installers (`.exe`, `.deb`, `.rpm`) | **BLOCKED** (Locally) | `iscc`/`wix`/`dpkg-deb`/`rpmbuild` | Tools not installed on this Windows host (configured for GitHub Actions CI) |
