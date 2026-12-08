# HORUS Project Baseline (`M0`)

- **Primary Repository:** `D:\projects and VS\projects\buds-ble-lab`
- **Backup Bundle:** `F:\Temp\horus_backup_2026-12-08\buds-ble-lab-pre-v9.bundle` (verified readable)
- **Feature Branch:** `work/horus-next-integration-2026-12-08` (branched from `work/horus-v8-master` @ `f60eee6`; `main` @ `5a96003` untouched)
- **Reconciled Authoritative Version:** `9.0.0` (`VERSION`, `pyproject.toml`, `horus-core/Cargo.toml`, `horus-ui/Cargo.toml` verified via `tests/test_version_consistency.py`)
- **Installed Toolchains:**
  - Android SDK: `F:\Android\Sdk`, Gradle cache `F:\.gradle`, Temp `F:\Temp`
  - Python: `3.14.7` (`56/56` unit tests passing)
  - nFPM: `2.37.1` (`F:\Android\Tools\nfpm\nfpm.exe`) — `.deb` and `.rpm` generated (`PACKAGED_NOT_INSTALL_TESTED`)
  - WiX Toolset CLI: `7.0.1+642f1a0` (`C:\Program Files\WiX Toolset v7.0\bin\wix.exe`) — requires user OSMF EULA acceptance (`wix eula accept wix7`)
  - Rust (`rustup`): `BLOCKED` (`missing manifest in toolchain 'stable-x86_64-pc-windows-msvc'`)
  - ADB / Physical Phone: `0` attached devices (`NEEDS_DEVICE`)
  - Read-Only Windows Bluetooth Inventory: `Redmi Buds 4 Lite` (`54:2F:04:EC:6B:DE`, `DEVPKEY_Bluetooth_Battery: Empty`), `inkax-T05` (`48:CD:16:6E:A6:4B`)
