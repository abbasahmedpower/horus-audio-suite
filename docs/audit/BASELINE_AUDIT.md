# HORUS Baseline Audit (`M0`)

- **Workspace:** `d:\projects and VS\projects\buds-ble-lab`
- **Base Commit:** `5a96003` (`main` -> branched to `work/horus-world-class`)
- **Host OS:** Microsoft Windows 10 Pro `10.0.19045` (64-bit)
- **Installed Toolchains:**
  - Python `3.14.7` (`bleak`, `rich`, `numpy`, `tkinter` installed; `PySide6`, `PyQt6`, `PyInstaller`, `scipy` NOT installed)
  - Java `20.0.1`, Android SDK 35 (`F:\Android\Sdk`), Gradle `8.12.1` (`adb.exe` NOT found)
  - Rust: `stable-x86_64-pc-windows-msvc` listed by `rustup`, **BLOCKED** (`missing manifest`)
  - Windows Installer Packagers (`iscc`, `wix`) & Linux Packagers (`dpkg-deb`, `rpmbuild`): **NOT INSTALLED** on this host
- **Baseline Tests:** Python `42/42 PASS`, Android `:app:testDebugUnitTest` + `:app:lintDebug` + `:app:assembleDebug` + `:app:assembleRelease` + `:app:bundleRelease` `PASS`, Rust `NOT RUN`, Desktop GUI `NOT IMPLEMENTED` (was Rust CLI placeholder only).
