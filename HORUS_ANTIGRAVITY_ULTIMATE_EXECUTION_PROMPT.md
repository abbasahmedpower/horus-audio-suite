# HORUS Audio Suite — Ultimate Antigravity Master Execution Prompt (v9.1+)

**Owner:** Eng. Abbas AboAlatta — CyberHorus Tech  
**Feedback Inbox:** `abbasahmedower@gmail.com`  
**Canonical GitHub Remote:** `https://github.com/abbasahmedpower/horus-audio-suite.git`  
**Android Package (`applicationId`):** `com.horus.audiocompanion`  
**Primary Editable Repository:** `D:\projects and VS\projects\buds-ble-lab`  
**Historical Distributions (Forensic Read-Only Reference — Never Overwrite):** `D:\projects and VS\projects\buds-ble-lab\dist`  
**UI/UX Design Reference (Google Stitch — 26 Screens + Design System):** `D:\projects and VS\New folder\stitch_horus_audio_super_app_system(4)\stitch_horus_audio_super_app_system`  
**Quarantined Engineering Lab Reference Prototypes:** `D:\projects and VS\New folder\horus_iot_project\engineering_lab_prototypes`  
**Behavior-Only Legacy References (Clean-Room Only — Zero Code/Asset Copy):**
- `D:\projects and VS\New folder\music player`
- `D:\projects and VS\New folder\player`
- `D:\projects and VS\New folder\iptv`
- `D:\projects and VS\New folder\revese engineering`

---

## 0. MANDATORY WINDOWS ENVIRONMENT & TOOLCHAIN CONSTANTS (DO NOT SKIP)

`C:` has < 1 GB free. Every Android/Gradle command MUST set:
```powershell
$env:ANDROID_HOME = "F:\Android\Sdk"
$env:ANDROID_SDK_ROOT = "F:\Android\Sdk"
$env:GRADLE_USER_HOME = "F:\.gradle"
$env:TEMP = "F:\Temp"
$env:TMP = "F:\Temp"
$env:JAVA_TOOL_OPTIONS = "-Djava.io.tmpdir=F:\Temp"
```
Run Gradle with `--no-daemon --console=plain --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m"`.

Verified local packagers on this PC:
- **nFPM (Debian `.deb` & Fedora `.rpm`):** `F:\Android\Tools\nfpm\nfpm.exe` (`v2.37.1`) — uses `packaging/nfpm.yaml` with Linux payloads (`type: tree`, excluding `__pycache__`).
- **WiX Toolset CLI (Windows `.msi`):** `C:\Program Files\WiX Toolset v7.0\bin\wix.exe` (`v7.0.1`) — uses `packaging/windows/HorusAudioSuite.wxs`. Requires user OSMF EULA acceptance (`wix eula accept wix7`) before first build; do NOT accept legal EULAs autonomously without owner approval.
- **ADB:** `F:\Android\Sdk\platform-tools\adb.exe`.
- **Rust:** Repair `rustup default stable` / reinstall missing toolchain manifest before claiming `cargo test` results.

---

## 1. NON-NEGOTIABLE ENGINEERING LAWS

1. **Evidence First:** Every feature, test, and package carries an explicit status: `IMPLEMENTED`, `UNIT_TESTED`, `INTEGRATION_TESTED`, `PHYSICALLY_VERIFIED`, `PACKAGED_NOT_INSTALL_TESTED`, `UNSUPPORTED`, `UNKNOWN`, `NEEDS_DEVICE`, or `BLOCKED(exact reason)`. Never fabricate test counts, acoustic measurements, screenshots, or binary artifacts.
2. **Git & Data Safety:** Never run `git reset --hard`, `git clean -fdx`, force-push, or touch `main`. Always back up working changes to `F:\Temp\` before creating a new feature branch. Never commit `local.properties`, keystores (`.jks`), `dist/`, `.venv/`, `__pycache__/`, `logs/`, raw MAC dumps, or third-party JADX/decompiled files.
3. **Clean-Room & Licensing Law:** Study legacy folders strictly for UX/behavior. Never copy, translate, or de-obfuscate JADX/smali/Java/resources from `com.coocent.*` or `ru.iptvremote.*`, and never commit APK-ripped `.so` libraries (`libvlc.so`, etc.). Use official Maven OSS coordinates only (`AndroidX Media3`, `Coil`, `OkHttp`, or official Maven `libvlc-all` only if justified by an ADR and recorded in `docs/THIRD_PARTY_LICENSE_AUDIT.md`).
4. **Honest Hardware & Audio Physics:**
   - **ANC vs ENC:** Keep the simple 3-button UX (`Normal | ANC | Transparency`) for end users, **but** activate Hardware ANC / Hardware Transparency ONLY when the connected headset pack exposes a verified native mode. On unsupported headsets (such as `Redmi Buds 4 Lite`), disable Hardware ANC with a plain explanation and label phone/PC mic processing strictly as **ENC / Microphone Noise Reduction** — never as hardware ANC.
   - **MaxBoost (`0.0 .. +64.0 dB`):** Separate **Path A (HORUS PCM DSP: Music, Video, Live IPTV, Find Buds)** with mandatory `-1.0 dBTP` true-peak limiter always ON and warning confirmation tiers at `20 / 36 / 48 dB`, **Path B (External `AudioEffect` sessions — OEM-dependent, best-effort, never claimed universal)**, and **Path C (`AudioManager.STREAM_MUSIC`)**. Never show bare `UNSUPPORTED` in the UI; always use `HorusBoostStatusMapper` bilingual EN/AR status strings.
   - **Battery & Case (`0x7F`):** Always render 3 cells (`Left | Right | Case`) with source and freshness timestamp. Sentinel `0x7F` MUST display `Unavailable` (`غير متاح`), never `0%` or `100%`. Never fabricate charge cycle counts.
   - **Read-Only Hardware Default:** Production BLE/GATT and firmware analysis are **read-only**. `DESTRUCTIVE_OR_FIRMWARE_WRITE` remains blocked behind `SafetyGate`; AI can diagnose and propose patches but can NEVER flash firmware or write undocumented GATT/I2C registers autonomously.
   - **No Pirate IPTV Lists:** Ship zero default channels; parse user-supplied M3U/M3U8 files/URLs defensively with size/line limits and cancellation.

---

## 2. ARCHITECTURE & LANGUAGE LAYERING (PROVEN MONOREPO)

Do NOT rewrite working layers into one language for cosmetics. Keep clean boundaries:
- **Android Consumer Super App (`android/HorusAudioCompanion`):** Kotlin + Jetpack Compose + Hilt + DataStore + AndroidX Media3 (`MediaSessionService`, single `AudioSessionCoordinator` for Music, Video, Live IPTV, and Find Buds).
- **Desktop GUI & Engineering Lab (`src/buds_lab/`):** Python 3.10+ (`desktop_gui.py` + `engineering_lab/` fault-isolated modules: `SafetyGate`, `firmware_triage.py`, `touch_forensics.py`, `ai_diagnostic.py`, `virtual_device.py`, Ghidra headless read-only argv builder).
- **Deterministic Shared Core (`desktop/horus-desktop/crates/`):** Rust (`horus-core`, `horus-ui`) for deterministic DSP/protocol parsers where toolchain and FFI justify it.
- **Apple Readiness (`iOS` / `iPadOS`):** Portable domain contracts & SwiftUI ADR; mark real `.ipa` builds `BLOCKED (requires macOS + Xcode)` on Windows.
- **Single Source of Version:** Root `VERSION` file drives Android `versionName`/`versionCode`, Python `pyproject.toml`, Rust `Cargo.toml`s, About screen, release notes, and installers, enforced by `tests/test_version_consistency.py`.

---

## 3. UI/UX DESIGN SYSTEM (STITCH REFERENCE → COMPOSE TOKENS)

Implement the Google Stitch design language (`horus_audio_design_system.md` + 26 bilingual AR/EN screens) directly in Compose (`HorusDesignTokens.kt`) with zero runtime dependency on Stitch/Canva/Figma:
- **Dark Theme (default, no pure `#000000`):** `background #0F1117`, `surface #171A23`, `surface-elevated #1F2330`, `primary (Horus Gold) #E0B94A`, `secondary (Teal-Cyan) #5CD6E6`, `on-surface #E8EAF0`.
- **Light Theme (no pure `#FFFFFF`):** `background #F7F5F0`, `surface #FCFBF8`, `surface-elevated #F0EDE5`, `primary #9A7B16`, `secondary #0C7A8A`, `on-surface #1D2029`.
- **Typography & RTL:** Bilingual Arabic (default RTL) + English (LTR), tabular numerals for dB/battery/timecode, ≥ 48 dp touch targets, TalkBack labels, squircle geometry.
- **Launch Flow:** Dark `Theme.Horus.Splash` → translucent centered `QuickPanelActivity` card over dimmed launcher (`Theme.Horus.QuickPanel`, scrim dismiss, Volume Boost + System Sound synced, Enter → `MainActivity`).
- **Main Navigation:** Clear task hierarchy (`Home | Studio | Music | Video | Live | Devices`) + top-bar Settings gear opening grouped professional Settings (with developer Monitor/BLE/Multipoint/Diag collapsed under `Devices -> Advanced`). Every Settings action must be wired (zero empty callbacks).

---

## 4. WAVE-GATED EXECUTION PLAN (EXECUTE SEQUENTIALLY; COMMIT AFTER EACH WAVE)

### WAVE 1 — Product Polish, Stitch UI Alignment & Audio/Media Hardening
1. Verify baseline (`git status`, `VERSION`, `tests/test_version_consistency.py`, `56` Python tests, `65` Android unit tests).
2. Align `HorusDesignTokens.kt`, `Theme.kt`, `QuickPanelActivity.kt`, and all primary screens with Stitch Dark/Light tokens and full AR/EN strings parity.
3. Verify persisted DataStore backing for: High-Gain confirmation (`20/36/48 dB` reset), theme mode, language, A/V sync offset (`-500..+500 ms`), Find Buds mode/volume restore, and GitHub update cache (`200` / `404` / `403` / `IOException`).
4. Ensure Music, Video (MX-class gestures, gesture lock, SRT/VTT/ASS subtitles, resume position), and IPTV Live (M3U/M3U8, categories, search, favorites) all share `AudioSessionCoordinator` + Path A DSP (`-1.0 dBTP` limiter) and clean `MediaSession`.
5. Run `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:bundleRelease` and commit.

### WAVE 2 — HORUS Engineering Lab & Prototype Audit Integration
1. Keep `horus_iot_project/engineering_lab_prototypes/` unchanged as reference; verify all 12 audit items in `docs/engineering-lab/PROTOTYPE_CODE_REVIEW.md`.
2. Expand `src/buds_lab/engineering_lab/` with:
   - Local JSON-RPC Orchestrator isolating Audio Lab, Firmware Analysis, Touch Forensics, Power Probe (PPK2/Joulescope abstraction), BLE Protocol Engine, AI Diagnostics, and Virtual Device Simulator.
   - Unit, fuzz, and failure-recovery tests verifying: zero false hangs on idle, identical-point stuck check, streaming firmware triage with size caps, prompt-injection sanitization, and `SafetyGate` blocking AI/destructive writes.
3. Expose the Engineering Workshop as a clearly separated desktop tab in `desktop_gui.py` (with `SIMULATED` badges for virtual devices).
4. Run `python -m unittest discover -s tests -v` and commit.

### WAVE 3 — Cross-Platform Packaging, Manifest & GitHub Push
1. Place all release outputs under `dist/<version>/` (never deleting older folders in `dist/`):
   - Android: `HORUS-Audio-Suite-<ver>-android.apk` (sideload debug), `HORUS-Audio-Suite-<ver>-android-release-unsigned.apk` (R8), `HORUS-Audio-Suite-<ver>-android.aab`.
   - Linux Debian & Fedora (via `F:\Android\Tools\nfpm\nfpm.exe` + `packaging/nfpm.yaml`): `horus-audio-suite_<ver>_amd64.deb`, `horus-audio-suite-<ver>-1.x86_64.rpm` (mark `PACKAGED_NOT_INSTALL_TESTED` unless tested in Linux/WSL).
   - Windows Portable & Generic Linux: `HORUS-Audio-Suite-<ver>-windows-portable.zip`, `HORUS-Audio-Suite-<ver>-linux-x86_64.tar.gz`.
   - Windows MSI (via `C:\Program Files\WiX Toolset v7.0\bin\wix.exe` + `packaging/windows/HorusAudioSuite.wxs`): build if `wix7` EULA is already accepted by owner; otherwise mark `BLOCKED (WiX OSMF EULA)` and print exact command.
   - `HORUS-<ver>-SHARE.txt`, `SHA256SUMS`, `RELEASE_MANIFEST.json`.
2. Run `git diff --check`, secret/license audit, commit cleanly, and push ONLY the feature branch to `origin` (never force-push or merge to `main` without approval).
3. Deliver a final **Arabic evidence-based executive report** with: Feature Status Table, test counts, artifact table (path, size, SHA-256), read-only Bluetooth headset evidence, explicit **Non-claims** list, and remaining `NEEDS_DEVICE` / `BLOCKED` items.
