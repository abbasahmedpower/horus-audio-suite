# Packaging, Security & Cross-Platform Validation Report (`M13` / `M14`)

**Date:** `2026-12-10`  
**Version:** `9.0.0`

## 1. Reproducibility & Honesty Fixes Applied
- **`packaging/nfpm.yaml`:** Removed hard-coded host paths (`F:/Temp/horus_nfpm_stage/...`) and switched to reproducible relative staging directory (`build/nfpm_stage/src` and `build/nfpm_stage/devices`).
- **Rust `horus-ui.exe` Labeling:** Explicitly classified as a **Rust Desktop CLI Diagnostic Binary** (`desktop/horus-desktop/crates/horus-ui/src/main.rs`), NOT a graphical window. The real desktop GUI is the Python Tkinter application (`src/buds_lab/desktop_gui.py`).
- **Windows APO Honesty:** Exported `horus_dsp.dll` is a C-ABI DSP library; it does NOT claim to be a registered Windows COM APO (`IAudioProcessingObject`). Equalizer APO text generation in `horus-core` is explicitly labeled as an optional third-party integration, never a HORUS-native system APO.
- **Linux PipeWire / DEB / RPM Status:** Built via `nfpm.exe v2.37.1` on Windows; marked `PACKAGED_NOT_INSTALL_TESTED` because no Linux container/VM is present on this Windows host.
- **Windows MSI (`wix.exe v7.0.1`):** `BLOCKED(WIX7015)` — requires explicit user consent to WiX v7 OSMF EULA (`wix eula accept wix7`); never accepted automatically on the user's behalf.

## 2. Security & Privacy Audit Summary
- **Hardcoded Secrets / Keystores Scan:** `SECRET_HITS=0`; zero `.jks`, `.keystore`, `.pem`, `.key`, `.env`, or `local.properties` files tracked in Git.
- **MAC & Serial Redaction:** All device validation reports redact Bluetooth MACs (`XX:XX:XX:XX:6B:DE`) and ADB serials (`[REDACTED]`).
- **Exported Broadcast Hardening:** `HorusSessionBrain` validates package/session IDs, rejects own package, and enforces `BroadcastRateLimiter(12 events / 10s)`.
- **Network Security:** `res/xml/network_security_config.xml` enforces app-wide HTTPS (`cleartextTrafficPermitted="false"`) with cleartext scoped strictly to local/user IPTV gateway domains.
- **Device Profiles:** Declarative JSON (`earbuds_catalog.json` with mandatory `https://` `source_url` and `last_verified_date`); zero arbitrary Python/code execution from profiles (`test_desktop_gui_disables_arbitrary_code_adapters` PASS).
