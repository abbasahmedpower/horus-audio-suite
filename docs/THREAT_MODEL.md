# HORUS Audio Suite — Threat Model (`v4.0.0`)

## 1. Assets
1. **Commercial Earbuds Hardware (`M2231E1`)**: Must never receive undocumented GATT writes, NVRAM modifications, or DFU/bootloader commands.
2. **User Privacy & BLE Telemetry**: Local BLE addresses, device names, and battery history (`logs/telemetry_log.jsonl`).
3. **Host Integrity**: Windows Registry audio keys, Linux PipeWire/WirePlumber configs, and Python/Android runtime.
4. **Release Integrity**: Signed Android APKs/AABs, desktop packages, and source archives.

## 2. Trust Boundaries
- **BLE Air Interface -> Parsers**: Untrusted advertisements (`0xFE2C`) crossing into `FastPairDecoder` (Kotlin/Python/Rust) and `DeviceIdentityEvaluator`.
- **External Device Packs -> `DeviceAdapterRegistry`**: Untrusted `device.json` / `capabilities.json` crossing into host Python.
- **SAF User Audio Files -> `HorusMusicPlayer`**: Untrusted media files crossing into `MediaExtractor` / `MediaCodec`.
- **Host OS Commands -> `subprocess` / Registry**: Host diagnostics and apply steps.

## 3. Threat-to-Control-to-Test Matrix
| Attacker / Threat | Control | Verification / Regression Test |
|---|---|---|
| **Malicious BLE Advertiser** (truncated/oversized/malformed `0xFE2C`, spoofed `0xFE2C` claiming Redmi) | Strict bounds checking (`len < 3`, `len > 3` battery TLV), `0x7F` sentinel preservation, multi-signal `DeviceIdentityEvaluator` | `FastPairDecoderTest`, `test_fast_pair_conformance.py`, `DeviceIdentityEvaluatorTest` |
| **Malicious Device Pack** (code execution via `adapter.py`, path traversal, oversized JSON, duplicate ID) | `allow_code_adapters=False` by default, `relative_to` traversal check, `256 KiB` cap, duplicate `pack_id` rejection | `test_device_sdk.py::test_untrusted_pack_blocks_code_execution_oversized_and_duplicates` |
| **Hostile BLE Name -> Command Injection** (`$(...)`, quotes, XML/PS injection in toast/PnP) | Static PowerShell scripts, env-var passing (`HORUS_TOAST_TITLE`/`MSG`), XML escaping | `test_security_hardening.py::test_toast_never_interpolates_hostile_strings` |
| **Malicious Audio File** (unsupported channels/PCM encoding, corrupt headers) | Explicit `channels in 1..2`, `PCM_16BIT`/`PCM_FLOAT` checks, deterministic `finally` cleanup | `HorusMusicPlayer.kt`, `HorusEngineTest`, `AcousticLocatorAndPlayerDspTest` |
| **Tampered / Polluted Release** (`local.properties`, secrets, `.git`, logs) | `package_release.py` exclusion denylist + `audit_release_zip()` + SHA-256 | `test_safety.py::test_release_zip_denylist_and_checksum` |
| **Hostile Local App / Backup Extraction (Android)** | No `INTERNET` permission, `allowBackup="false"`, `dataExtractionRules`, minimal exported components | `AndroidManifest.xml`, `lintDebug` |
