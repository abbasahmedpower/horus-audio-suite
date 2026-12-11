# HORUS Audio Suite 9.0.0 — Installation & Uninstall Guide

**Owner:** Eng. Abbas AboAlatta — CyberHorus Tech  
**Version:** `9.0.0`

---

## 1. Android (`APK` / `AAB`)

### Install (Debug or Signed Release APK)
1. Enable **USB Debugging** (and **Install via USB** on Xiaomi HyperOS if installing over ADB).
2. Install via ADB:
   ```powershell
   adb -s <SERIAL> install -r dist/9.0.0/HORUS-Audio-Suite-9.0.0-android-debug.apk
   ```
   *(For Play Store / signed release distribution, sign `HORUS-Audio-Suite-9.0.0-android-release-unsigned.apk` or `.aab` using your own keystore — see Section 4 below.)*
3. On Xiaomi HyperOS / vivo FuntouchOS, optionally exempt **HORUS Audio Suite** from battery optimization (`Settings -> Apps -> Manage apps -> HORUS Audio Suite -> Battery saver -> No restrictions`) so the booster foreground service is not killed in the background.

### Uninstall
```powershell
adb -s <SERIAL> uninstall com.horus.audiocompanion
```
Or via Android **Settings -> Apps -> HORUS Audio Suite -> Uninstall**.

---

## 2. Linux (`DEB` / `RPM` / `tar.gz`)

> **Verification Note:** DEB, RPM, and `tar.gz` packages are built via `nFPM v2.37.1` and archive-verified on Windows; target Linux installation is marked `PACKAGED_NOT_INSTALL_TESTED` until verified on a Debian/Fedora host.

### Debian / Ubuntu (`.deb`)
```bash
sudo apt install ./HORUS-Audio-Suite-9.0.0-linux-amd64.deb
# Launch GUI:
horus-audio-suite
# Uninstall:
sudo apt remove horus-audio-suite
```

### Fedora / RHEL / openSUSE (`.rpm`)
```bash
sudo dnf install ./HORUS-Audio-Suite-9.0.0-linux-amd64.rpm
# Uninstall:
sudo dnf remove horus-audio-suite
```

---

## 3. Windows (Portable Bundle & WiX MSI)

### Portable Bundle
1. Extract `HORUS-Audio-Suite-9.0.0-windows-portable.zip`.
2. Run `launch_horus.cmd` (requires Python 3.10+ with Tkinter; optional Rust CLI diagnostic binary `horus-ui.exe` and C-ABI DSP library `horus_dsp.dll` are included for engineering diagnostics — `horus_dsp.dll` is NOT a Windows COM APO).

### Windows MSI (WiX Toolset v7.0.1)
If the WiX v7 OSMF EULA has not been accepted on your machine, accept it interactively once and build:
```powershell
& "C:\Program Files\WiX Toolset v7.0\bin\wix.exe" eula accept wix7
& "C:\Program Files\WiX Toolset v7.0\bin\wix.exe" build packaging/windows/HorusAudioSuite.wxs -o dist/9.0.0/HORUS-Audio-Suite-9.0.0-windows-x64.msi
```
- **Install:** `msiexec /i dist\9.0.0\HORUS-Audio-Suite-9.0.0-windows-x64.msi`
- **Uninstall:** `msiexec /x dist\9.0.0\HORUS-Audio-Suite-9.0.0-windows-x64.msi` (or Windows **Settings -> Installed apps -> HORUS Audio Suite -> Uninstall**).

---

## 4. Generating Your Own Android Release Keystore (`NEEDS_HUMAN`)

HORUS never commits or fabricates signing keys. To generate a release keystore locally (outside the Git repository):
```powershell
keytool -genkeypair -v -keystore F:\horus-release-key.jks -alias horus_release -keyalg RSA -keysize 4096 -validity 10000 -storetype PKCS12
```
Then sign the unsigned release APK with `apksigner`:
```powershell
& "F:\Android\Sdk\build-tools\35.0.0\apksigner.bat" sign --ks F:\horus-release-key.jks --ks-key-alias horus_release --out dist\9.0.0\HORUS-Audio-Suite-9.0.0-android-release-signed.apk dist\9.0.0\HORUS-Audio-Suite-9.0.0-android-release-unsigned.apk
```
