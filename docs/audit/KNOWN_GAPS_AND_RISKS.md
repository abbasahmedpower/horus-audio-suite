# HORUS Known Gaps & Risks (`M0`)

1. **Desktop GUI (`P1`)**: `desktop/horus-desktop/crates/horus-ui` is a CLI/banner, not a real GUI; `PySide6` is unavailable offline. Mitigated in M2 with `tkinter`/`ttk` desktop GUI.
2. **Rust Toolchain (`BLOCKED`)**: `stable-x86_64-pc-windows-msvc` missing manifest on this Windows host.
3. **Native Packaging (`BLOCKED` locally)**: `iscc`/`wix`, `dpkg-deb`, `rpmbuild`, and `PyInstaller` are not installed locally; handled via CI runners (`.github/workflows/ci.yml`).
4. **BLE GATT Connect on Connected Headset (`BLOCKED` by device state)**: Physical `Redmi Buds 4 Lite` timed out on BLE GATT while connected via Classic A2DP+HFP; passive `0xFE2C` works.
5. **History Exposure (`local.properties`)**: Committed in `7a48b5a`, untracked in `4b93c7e`; history rewrite awaits explicit owner approval.
