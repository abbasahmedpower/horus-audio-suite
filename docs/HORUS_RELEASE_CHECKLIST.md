# HORUS Release Checklist (`v4.0.0`)

- [x] **Security & Permissions:** Read-only BLE policy enforced; no undocumented GATT writes; no secrets or `local.properties` in release ZIP; `ACCESS_COARSE_LOCATION` + `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`), `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` declared properly.
- [x] **Build & R8:** `assembleDebug`, `lintDebug` (0 errors), `lintVitalRelease` (0 errors), and `minifyReleaseWithR8` / `assembleRelease` pass.
- [ ] **Release Signing:** `app-release-unsigned.apk` requires an external production keystore before Play Store / public distribution.
- [x] **Archive Hygiene:** `scripts/package_release.py` excludes `.git`, `.gradle`, `.vs`, `build`, `__pycache__`, `logs`, `backups`, `target`, `local.properties`, `*.log`, and runs `audit_release_zip()` (`0 violations`).
- [ ] **Physical Hardware Validation:** Pending real `Redmi Buds 4 Lite (M2231E1)` device test (`docs/HORUS_HARDWARE_VALIDATION.md`).
