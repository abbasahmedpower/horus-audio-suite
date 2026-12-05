# HORUS Installation Guide (`v4.0.0`)

## Windows 10/11
1. Install Python 3.10+ (`pip install -r requirements.txt`).
2. Launch Desktop GUI:
   ```powershell
   python scripts/launch_desktop_gui.py
   ```
3. (Optional) `.exe`/`.msi` installer is built via GitHub Actions CI when `iscc`/`wix` is present; not prebuilt locally because `iscc`/`wix` are absent on this host.

## Linux (Ubuntu / Debian / Fedora / Arch)
1. Install Python 3.10+, `python3-tk`, BlueZ, PipeWire (`pip install -r requirements.txt`).
2. Run `python3 scripts/launch_desktop_gui.py`.
3. `.deb` / `.rpm` / `AppImage` / `PKGBUILD` packages require native Linux runners (`dpkg-deb`, `rpmbuild`).

## Android 9+ (`minSdk 28`, `targetSdk 35`)
1. Install `app-debug.apk` for internal testing (`adb install app-debug.apk`) or sign `app-release-unsigned.apk` / `app-release.aab` with your release keystore.
