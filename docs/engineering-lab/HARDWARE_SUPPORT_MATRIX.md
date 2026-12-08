# HORUS Hardware Support Matrix (Evidence-Backed)

| Device / Platform | Discovery | Battery L/R | Case Battery | Hardware ANC | Multipoint | Firmware Write |
|---|---|---|---|---|---|---|
| Generic Bluetooth Headset | `VERIFIED_SUPPORTED` | `SUPPORTED_BY_SPEC` (OS/BAS) | `UNKNOWN` | `UNSUPPORTED` / `UNKNOWN` | `UNKNOWN` | `BLOCKED` (Read-Only) |
| Redmi Buds 4 Lite (`M2231E1`) | `PHYSICALLY_VERIFIED` (Windows BT Classic `54:2F:04:EC:6B:DE`) | Fast Pair `0xFE2C` when advertised (`UNIT_TESTED`) | `0x7F` -> `UNAVAILABLE` (Windows PnP `DEVPKEY_Bluetooth_Battery`: `Empty`) | `UNSUPPORTED` (Not exposed) | Mode B host call-priority (`UNIT_TESTED`) | `BLOCKED` (Read-Only) |
| Simulated Device (`VirtualDeviceModel`) | `SIMULATED` | `SIMULATED` | `SIMULATED` (`None`) | `SIMULATED` (`False`) | `SIMULATED` (`False`) | `BLOCKED` |
