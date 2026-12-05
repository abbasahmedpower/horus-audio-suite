# Xiaomi Redmi Buds 4 Lite (`M2231E1`) — Reference Device Status

## Identity
- **Brand:** Xiaomi
- **Model:** Redmi Buds 4 Lite (`M2231E1`)
- **Pack:** `devices/redmi/redmi_buds_4_lite/`

## Capability Matrix (Strict Evidence Separation)
| Capability | State | Notes & Platform Limitations |
|---|---|---|
| Passive Fast Pair `0xFE2C` Battery | **SUPPORTED** (Tested & Verified on capture) | Left/Right decoded from LTV; `0x7F` treated as unavailable, never fabricated. |
| Case Battery Telemetry | **EXPERIMENTAL** | Only available when case broadcasts non-`0x7F` byte in `0xFE2C`. |
| App-Local PCM DSP (Android) | **SUPPORTED** (Tested) | Processes HORUS `AudioTrack` PCM only; non-root Android cannot intercept third-party apps (YouTube/Spotify). |
| System-Wide DSP (Windows/Linux) | **SUPPORTED** (Implemented) | Equalizer APO (Windows) / PipeWire & EasyEffects (Linux). |
| Host-Side MediaSession Touch | **SUPPORTED** (Implemented) | Standard AVRCP media keys; cannot distinguish Left vs Right earbud touch. |
| Native Touch Remapping (GATT) | **UNKNOWN** | Blocked by read-only policy; no verified official Xiaomi GATT write spec. |
| Native Multipoint | **NOT_TESTED** | Host-side source orchestrator is separate from native earbud dual-A2DP. |
| Vendor OTA Firmware Update | **UNSUPPORTED** | No verified official firmware binary or recovery path. |
