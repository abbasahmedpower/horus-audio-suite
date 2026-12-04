# HORUS V4 — Safety and Capability Boundaries

> **Target Earbuds:** Xiaomi Redmi Buds 4 Lite (exact firmware and hardware revision currently `UNKNOWN`).  
> **Hosts:** Windows 10/11, Fedora Linux (BlueZ + PipeWire + WirePlumber), Android (No Root).  
> **Android Test Targets (pending physical capture):** Xiaomi Redmi Note 13 Pro 4G, vivo V31 Plus, OnePlus 16.

## 1. Operating Mode & Mutation Contract
- Default operating mode is **`AUDIT` (Read-Only)**.
- Every system mutation (`APPLY`, `RESTORE`) requires:
  1. Dry-run diff preview.
  2. Explicit user approval (`--confirm`).
  3. Target allowlist enforcement (`ALLOWED_REGISTRY_TARGETS` — a valid SHA-256 hash alone is **not** authorization).
  4. Validated backup before mutation.
  5. Postcondition verification and rollback on failure.
- Never run administrator shells by default.
- Never assemble PowerShell or shell command strings from BLE device names, MAC addresses, or other external inputs.

## 2. Audio & DSP Boundaries
- **SW+:** Parametric EQ, biquad filtering, safe negative preamp calculation, peak/true-peak analysis, and optional dynamics processing.
- **HW+:** Hardware-aware configuration within supported/measured OS & device limits. Neither SW+ nor HW+ means electrical amplifier gain.
- Unmeasured EQ curves are never presented as measured compensation curves.
- Android in-app `AudioTrack` / session DSP is **not** automatically system-wide; scope must be labelled visibly.

## 3. Bluetooth, Battery & Multipoint Boundaries
- Production BLE is **passive / read-only** by default.
- GATT reads occur only on characteristics advertising `read` when explicitly initiated by the user.
- `research_archive/probe_buds.py.disabled` is quarantined and never imported by production code.
- `BLE RSSI` is **BLE advertising RSSI** only — never A2DP packet loss or Classic audio link quality.
- `0x7F` / unknown / stale battery states remain **`Not Available` / `UNKNOWN`**, never `0%` or `100%`.
- Multipoint capabilities remain **`NOT_TESTED`** until physically verified with two real hosts.

## 4. Firmware Boundaries
- Read and display verified firmware metadata only.
- Never reverse-engineer write payloads into production or bypass signature/bootloader protections.
- When no vendor-supported update route is verified, display: **"Firmware update not supported/verified"**.
