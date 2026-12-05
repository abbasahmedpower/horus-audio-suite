# HORUS V6 Security & Privacy Review

1. **Device Pack Code Execution (`M0-06`):** Fixed in `src/buds_lab/desktop_gui.py` (`allow_code_adapters=False`). Untrusted third-party device packs cannot execute arbitrary Python code.
2. **Identifier Redaction (`SEC-01`):** Redacted raw MAC address in `research_archive/gatt_dump.txt` in the working tree (`XX:XX:XX:XX:XX:XX`), guarded by `test_gatt_dump_contains_no_unredacted_mac`. Historical Git commits remain untouched per non-destructive Git rules unless the owner approves history rewriting + key/MAC rotation.
3. **CI Supply-Chain Hardening (`CI-01`):** Removed `|| true` from `pip-audit` in `.github/workflows/ci.yml`, added `xvfb-run` for Linux GUI verification, and added `if-no-files-found: error` to artifact uploads.
4. **Android Permissions & Privacy:**
   - **No `INTERNET` permission** in `AndroidManifest.xml`.
   - **No `MANAGE_EXTERNAL_STORAGE`**; audio library uses `READ_MEDIA_AUDIO` / `READ_EXTERNAL_STORAGE (maxSdkVersion=32)` in-context + SAF.
   - `RECORD_AUDIO` is requested strictly in-context for Experimental Transparency Monitor (`TransparencyMonitorEngine`) and checked inline via `ContextCompat.checkSelfPermission`.
   - `SYSTEM_ALERT_WINDOW` (floating Quick Boost overlay) is disabled by default and requires explicit user opt-in + `Settings.canDrawOverlays()`.
   - Release APKs remain unsigned locally (`app-release-unsigned.apk`); no signing keystores or passwords are stored in the repository.
