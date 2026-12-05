# HORUS Engineering Audit (`v4.0.0`)

## 1. Repository Architecture Overview
- **Android (`android/HorusAudioCompanion`)**: Kotlin 2.1.20 + Jetpack Compose BOM 2024.10.01 + Hilt 2.54 + DataStore + Glance Widget.
- **Python (`src/buds_lab/`)**: Universal Device Adapter SDK (`device_sdk.py`), Fast Pair `0xFE2C` decoder (`battery_monitor.py`), DSP engine, Windows/Linux platform adapters, Virtual Firmware Lab (`virtual_lab.py`).
- **Device Packs (`devices/`)**: `redmi/redmi_buds_4_lite/` (`M2231E1`), `mock_vendor/mock_buds_pro/`, `shared/fixtures/fast_pair_conformance.json`.

## 2. Verified Defects Found & Fixed
| ID | Severity | File & Root Cause | Fix & Regression Test |
|---|---|---|---|
| **AUD-01** | **P0** | `HorusMusicPlayer.kt`: Self-join on `HorusMusicPlayerThread` in `finally`, shared `stopRequested` race, missing `AudioTrack.pause()`/`flush()`, unvalidated `MediaCodec` output format, `AUDIOFOCUS_GAIN` resuming manually paused playback | Per-session `AtomicLong` generation + `AtomicBoolean` cancel flag (never self-joins), `track.pause(); track.flush()`, `INFO_OUTPUT_FORMAT_CHANGED` handling for 16-bit/float mono/stereo, `PlaybackFocusController` (`AcousticLocatorAndPlayerDspTest`) |
| **AUD-02** | **P0** | `HorusPcmPlayer.kt`: `@Synchronized` lock contention between UI EQ updates and audio thread; `BASS` reused `DIGITAL_GAIN_HIGH` | Immutable `@Volatile FilterSnapshot` lock-free swap; dedicated `HorusDspPreset.BASS_ENHANCED`; DataStore persistence (`HorusPreferencesRepository`) |
| **AUD-03** | **P1** | `HorusBudsWidget.kt`: Created fresh `BleScannerManager` per click, bypassing `@Singleton` throttle; used blind `delay(8_200L)` | Hilt `@EntryPoint` (`HorusWidgetEntryPoint`) sharing `@Singleton BleScannerManager`; awaits `isScanning.first { !it }`; explicit `lastRefreshStatus` |
| **AUD-04** | **P1** | `BleScannerManager.kt`: Dropped case-only battery reports; risked overwriting bound device battery with unknown device | Accepts `caseSlot?.isAvailable`; binds `deviceAddress` in `AuthoritativeDeviceRepository` (`BleScannerManagerTest`) |
| **AUD-05** | **P1** | `DeviceIdentityEvaluator.kt`: `&& !hasRedmiName` suppressed `CONFLICTING_IDENTITY`; `fastPairModelIdHex` not validated | Removed `!hasRedmiName` guard; validates 6-hex-digit Model ID format (`DeviceIdentityEvaluatorTest`) |
| **AUD-06** | **P1** | `AcousticLocatorEngine.kt`: Checked `getDevices()` only without `AudioTrack.routedDevice` verification or `AudioDeviceCallback` cleanup | Verifies `track.routedDevice` after `play()`, stops if routed to `TYPE_BUILTIN_SPEAKER`, adds `release()` (`unregisterAudioDeviceCallback`) |
| **AUD-07** | **P2** | `ProductScreens.kt`: Displayed raw `connectionState.name` (`IDENTIFIED`) | Replaced with localized human-readable EN/AR strings & freshness labels |

## 3. Remaining Risks
- Physical `Redmi Buds 4 Lite (M2231E1)` hardware validation (`0xFE2C` live behavior, A/B listening, Left/Right acoustic channel separation) is **HARDWARE NOT AVAILABLE**.
- `HorusMusicPlayer` background playback uses `AudioFocusRequest` + `AudioTrack` inside `PlayerViewModel` scope; a dedicated `MediaSessionService` is recommended before Google Play release.
- Local `rustup` toolchain (`stable-x86_64-pc-windows-msvc`) is missing its manifest on this host.
