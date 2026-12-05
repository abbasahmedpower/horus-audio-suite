# HORUS Audio Suite — Known Limitations & Safety Boundaries

1. **Android Non-Root DSP Scope:** `HorusPcmPlayer` processes PCM generated/played inside HORUS (`AudioTrack`). Android does not permit non-root apps to intercept or modify raw PCM of third-party apps (YouTube/Spotify) without a system audio session or root/Magisk module.
2. **Passive Read-Only BLE Policy:** Undocumented Xiaomi GATT writes, native touch remapping commands, and DFU/NVRAM flashing are blocked.
3. **Redmi Buds 4 Lite (`M2231E1`) Hardware Limits:**
   - Fast Pair `0xFE2C` often reports `0x7F` (unavailable) for Case battery.
   - Standard AVRCP media events do not distinguish Left vs Right earbud touch.
   - Native earbud multipoint is unverified (`NOT_TESTED`); host-side orchestration is separate.
4. **Rust Toolchain on Current Build Host:** `cargo +stable` reports `missing manifest in toolchain 'stable-x86_64-pc-windows-msvc'`; Rust crate tests are marked `NOT RUN` until the local `rustup` toolchain is repaired.
5. **Physical Hardware Verification:** All live BLE/audio/battery behavior on physical `M2231E1` units requires on-device hardware testing beyond offline unit/conformance/simulation suites.
