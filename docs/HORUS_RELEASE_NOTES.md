# HORUS Audio Suite v4.0.0 — Release Notes

## Highlights
- **Evidence-Based Redmi Identity (`DeviceIdentityEvaluator`)**: Classifies `CONFIRMED_REDMI_BUDS_4_LITE` / `PROBABLE_REDMI_BUDS_4_LITE` / `UNKNOWN_XIAOMI_DEVICE` / `UNKNOWN_BLUETOOTH_DEVICE` / `CONFLICTING_IDENTITY` — never from `0xFE2C` alone.
- **Authoritative State & Real Glance Widget (`AuthoritativeDeviceRepository`, `HorusBudsWidget`)**: Unified persistence across app, service, and widget; manual Refresh runs a real bounded scan and preserves last valid data on failure.
- **Honest Background Monitoring (`HorusAudioService`)**: Explicit `MonitoringStatus` lifecycle without misleading continuous active notifications.
- **Local Music Player (`HorusMusicPlayer`)**: SAF local file import (`MP3/M4A/AAC/WAV/FLAC/OGG`) decoded through `SoftwarePcmProcessor` (`HORUS PLAYER DSP`) with `Original` bypass, `Balanced`, `Bass`, `Vocal`, `Custom`, and click-free A/B comparison.
- **Find My Buds (`AcousticLocatorEngine`)**: Safe chirp/sweep acoustic locator with Bluetooth route verification, conservative amplitude ceiling, user consent, and 30s/disconnect auto-stop.
- **Universal Device Adapter SDK & Packs**: `devices/redmi/redmi_buds_4_lite/`, `devices/mock_vendor/mock_buds_pro/`, `scripts/create_device_pack.py`, and `VirtualFirmwareLab`.
