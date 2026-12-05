# HORUS System Architecture (`v4.0.0`)

## 1. Android Audio Pipeline (`HORUS PLAYER DSP`)
`SAF Document URI (audio/*)` -> `MediaExtractor` -> `MediaCodec` (validated `INFO_OUTPUT_FORMAT_CHANGED`, PCM-16 / PCM-Float, Mono/Stereo) -> `SoftwarePcmProcessor` (lock-free `@Volatile FilterSnapshot`, 10-band biquad EQ, `computeEqSafePreampDb` headroom, 64-sample click-free A/B crossfade, instant-attack sample-peak limiter) -> `AudioTrack` (`MODE_STREAM`).

- **Scope Boundary:** App-local PCM only. Does **not** intercept third-party apps (YouTube/Spotify).
- **Focus & Concurrency:** `PlaybackFocusController` + `AtomicLong` session generation + per-worker `AtomicBoolean` cancellation flag.

## 2. Bluetooth, Identity & Battery Architecture
`BleScannerManager` (`@Singleton`, 5-scans/30s throttle, LRU max 50, EMA RSSI) -> `FastPairDecoder` (conformance-tested against `devices/shared/fixtures/fast_pair_conformance.json`) + `DeviceIdentityEvaluator` -> `AuthoritativeDeviceRepository` (`@Singleton`, persisted `SharedPreferences` + `StateFlow`) -> `HorusApp` / `HorusAudioService` / `HorusBudsWidget` (`HorusWidgetEntryPoint`).

## 3. Acoustic Locator (`Find My Buds`)
`AcousticLocatorEngine` -> `AcousticLocatorGenerator` (1800–3000 Hz smooth-envelope chirp, `0.35f` default / `0.60f` ceiling) -> `AudioTrack` with `preferredDevice` + `routedDevice` verification + `AudioDeviceCallback` auto-stop on BT disconnect + `30s` max safety timer.

## 4. Device Pack & Cross-Platform Core
- `src/buds_lab/core/device_sdk.py`: Core SDK with zero vendor-specific commands.
- `devices/redmi/redmi_buds_4_lite/` & `devices/mock_vendor/mock_buds_pro/`: Auto-discovered packs.
- `src/buds_lab/firmware/virtual_lab.py`: Track A Virtual/Simulated Firmware Lab.
