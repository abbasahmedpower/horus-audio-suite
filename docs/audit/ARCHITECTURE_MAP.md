# HORUS Architecture Map (`M0`)

- **Core (`src/buds_lab/core/`)**: `device_sdk.py` (declarative-first `DeviceAdapterRegistry`), `capability_registry.py`, `device_registry.py` (RPA tracking), `multipoint_orchestrator.py`.
- **Monitoring & Audio (`src/buds_lab/monitoring/`, `src/buds_lab/audio/`)**: Fast Pair `0xFE2C` decoder, EQ/APO preset generator, latency analyzer.
- **Platform Adapters (`src/buds_lab/platforms/`)**: `windows/` (`multipoint_manager.py`, `windows_audio.py`, `audio_audit.py`), `linux/` (`pipewire_audit.py`, `wireplumber.py`, `easyeffects.py`, `multipoint_manager.py`).
- **Android (`android/HorusAudioCompanion/`)**: Jetpack Compose 5-tab app (`Home`, `Sound`, `Player`, `Find Buds`, `Settings`), Hilt DI, `AuthoritativeDeviceRepository` (schema v2), `BleScannerManager`, `HorusMusicPlayer`, `HorusDspEngine`, `AcousticLocatorEngine`, `HorusBudsWidget`.
- **Desktop (`desktop/horus-desktop/`)**: Rust `horus-core` + CLI `horus-ui` (not a native GUI; Python `tkinter`/`ttk` Desktop GUI added in M2).
