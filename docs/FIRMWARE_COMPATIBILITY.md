# Firmware Compatibility & Research Report

## Track A — Virtual / Host-Side Firmware Lab
- Implemented in `src/buds_lab/firmware/virtual_lab.py` (`VirtualFirmwareLab`).
- **100% Virtual / Simulated:** Models state transitions, RPA rotation, packet-loss/TLV fault injection, and strict read-only command validation without touching physical earbud NVRAM.

## Track B — Vendor Firmware Research (Redmi Buds 4 Lite `M2231E1`)
- **Status:** **NOT AVAILABLE / UNVERIFIED.**
- No official, cryptographically verifiable Xiaomi public firmware binary, documented BLE DFU protocol, or guaranteed recovery path is available for `M2231E1`.
- **Policy Enforcement:** HORUS prohibits generating fake firmware binaries, sending undocumented DFU/bootloader commands, or cross-flashing incompatible targets.
- **nRF5340 Isolation:** `firmware_lab/nrf5340_audio_dk/README.md` is strictly scaffolding documentation for Nordic nRF5340 Audio DK and is **never** compatible with Redmi Buds 4 Lite.
- **What is needed for real OTA support:** Official signed firmware package from Xiaomi, verified hardware-revision matching, documented transport/DFU protocol, and a tested brick-recovery procedure.
