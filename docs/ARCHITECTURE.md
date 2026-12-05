# HORUS Audio Suite — Architecture (v4.0.0)

## Layer Separation
1. **HORUS Core (`src/buds_lab/core/`, `desktop/horus-desktop/crates/horus-core/`)**
   - Contains only vendor-agnostic domain logic: `DeviceAdapterRegistry`, `EarbudDeviceAdapter`, `DeviceProfile`, `CapabilityRegistry`, `DeviceRegistry` (RPA tracking), `SoftwarePcmProcessor` / `HorusDspEngine`, and read-only safety enforcement.
   - Zero vendor-specific UUIDs or proprietary GATT write commands in Core.
2. **Device Packs (`devices/<vendor>/<pack_id>/`)**
   - Self-contained manifests (`device.json`, `capabilities.json`), optional isolated `protocol/adapter.py`, `fixtures/`, and `tests/`.
   - Auto-discovered by `DeviceAdapterRegistry.discover_packs()` without modifying Core.
   - Unknown devices fall back to `GenericUnknownProtocolAdapter` with all unverified capabilities marked `UNKNOWN`.
3. **Platform Adapters**
   - **Android (`android/HorusAudioCompanion/`)**: Kotlin + Jetpack Compose + Hilt DI + Coroutines + `BleScannerManager` (5-scans/30s throttle, LRU eviction, EMA RSSI) + `HorusPcmPlayer` (app-local `AudioTrack` PCM DSP) + `HorusDspEngine` (`DynamicsProcessing` / `LoudnessEnhancer`).
   - **Windows (`src/buds_lab/platforms/windows/`)**: Registry transactional backup/restore, Equalizer APO generation, audio endpoint audit, host-side multipoint orchestrator.
   - **Linux / Fedora (`src/buds_lab/platforms/linux/`)**: PipeWire / WirePlumber audit and safe experimental configuration rollback, EasyEffects integration, BlueZ inspection.
4. **Firmware Lab (`src/buds_lab/firmware/`, `firmware_lab/`)**
   - **Track A (`virtual_lab.py`)**: 100% host-side virtual/simulated state machine, fault injection, and read-only guard.
   - **Track B (`docs/FIRMWARE_COMPATIBILITY.md`)**: Vendor firmware verification policy (no unverified flashing). `firmware_lab/nrf5340_audio_dk/` is scaffolding only and never compatible with Redmi Buds 4 Lite.
