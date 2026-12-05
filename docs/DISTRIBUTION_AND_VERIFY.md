# HORUS Distribution, Hardening & Download Verification

## 1. Verifying Downloads
- **Release ZIP:**
  ```bash
  sha256sum -c buds-ble-lab-v4.0.0-release.zip.sha256
  ```
- **Android APK (once CI release-signed):**
  ```bash
  apksigner verify --print-certs horus-audio-companion-release.apk
  ```

## 2. Windows Least Privilege & SmartScreen
- HORUS runs **without Administrator elevation** by default (BLE scan, battery dashboard, Equalizer APO text export).
- Elevation is requested **only** on explicit user `APPLY` steps with dry-run diff, SHA-256 backup, and transactional rollback (`windows_audio.py`).
- Unsigned Windows binaries trigger Microsoft Defender SmartScreen until signed with an Authenticode EV/OV certificate via CI secrets.

## 3. Linux Hardening (Fedora / Debian / Arch)
- Runs as unprivileged user (`NoNewPrivileges=yes`, `ProtectSystem=strict`, `PrivateTmp=yes` for any systemd `--user` unit).
- Flatpak/AppImage targets must omit network/camera/microphone permissions unless the user explicitly enables RTA microphone measurement.
- Arch Linux distribution targets `PKGBUILD` consuming the verified CI tarball + `.sha256`.
