# HORUS Test Report (`v4.0.0`)

## 1. Android Gradle Suite
- **Command:** `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --no-daemon --console=plain --max-workers=2`
- **Tests Covered:**
  - `DeviceIdentityEvaluatorTest` (Fast Pair UUID alone != Redmi, confirmation, Xiaomi unknown, conflicting identity)
  - `AcousticLocatorAndPlayerDspTest` (amplitude ceiling, L/R synthetic isolation, `Original` bypass equivalence, click-free A/B switch, `PlaybackFocusController` manual pause vs `AUDIOFOCUS_GAIN`, `BASS` vs `VOCAL` response)
  - `BleScannerManagerTest` (5-scans/30s throttle, LRU eviction, EMA RSSI, freshness decay, case-only `0xFE2C` battery)
  - `FastPairDecoderTest` (empty, short, discoverable, truncated, >100%, multi-TLV, fuzzing)
  - `HorusEngineTest` (biquad stability, `NaN`/`Inf` rejection, `computeAutoPreampDb`, ring buffer, `BatteryPredictor`)
  - `MultipointStatusManagerTest`

## 2. Python Unit, Conformance & Pack Suite
- **Command:** `python -m unittest discover -s tests -v`
- **Result:** Verified (`test_safety`, `test_bluetooth`, `test_dsp`, `test_latency`, `test_fast_pair_conformance`, `test_device_sdk`, `test_device_packs_and_virtual_firmware`, `tests/unit/*`, `tests/integration/*`).

## 3. Rust Workspace (`desktop/horus-desktop`)
- **Command:** `cargo +stable test`
- **Status:** **NOT RUN** — host `rustup` error: `missing manifest in toolchain 'stable-x86_64-pc-windows-msvc'`.

## 4. Physical Hardware Tests (`Redmi Buds 4 Lite — M2231E1`)
- **Status:** **HARDWARE NOT AVAILABLE** — see `docs/HORUS_HARDWARE_VALIDATION.md`.
