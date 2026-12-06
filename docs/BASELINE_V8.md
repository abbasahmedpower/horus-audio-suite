# HORUS v8 — M0 Baseline Report

Generated: 2026-12-06
Branch: `work/horus-v8-master` (branched from `horus/unified-rebuild` @ `757c052`)
`VERSION` file: `4.0.0` (target single source of truth for v8: `7.1.0`)

## 1. Build, Test & Lint Baseline
Command executed in `android/HorusAudioCompanion`:
```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --no-daemon --console=plain --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m"
```
- Exit Code: `0` (`BUILD SUCCESSFUL in 2m 13s`, `60 actionable tasks: 1 executed, 59 up-to-date`)
- Unit tests (`testDebugUnitTest`): `21` suites, `63` tests, `0` failures, `0` errors, `0` skipped.
- Lint (`:app:lintDebug`): `0` errors (`app/build/reports/lint-results-debug.html`).
- Python baseline: `Python 3.14.7` installed; `pytest` module not installed in system Python and `.venv` is absent (`BLOCKED` for Python test run unless `pytest` is installed or a venv is created).

## 2. Device & Toolchain Inventory
- `adb` (`F:\Android\Sdk\platform-tools\adb.exe`): `0` devices attached (`List of devices attached` empty).
- Android SDK system images present: `android-33`, `android-36`, `android-37.0` (`Wear_OS_XL_Round` AVD).
- Windows Bluetooth paired/enumerated devices (`Get-PnpDevice -Class Bluetooth -Status OK`):
  - `Redmi Buds 4 Lite Avrcp Transport` (`VID&000102B0`)
  - `inkax-T05`
  - `Eng/abbas AboAlatta`

## 3. Verified Code Findings (F1–F6)
- **F1 (External Boost Disconnected):**
  - `HorusVolumeBoostEngine.onThirdPartySessionOpened(...)` (`HorusVolumeBoostEngine.kt:105`) has **0 callers** in `src/main`.
  - `HorusSessionBrain.kt` attaches `LoudnessEnhancer(sessionId)` independently without wiring into `HorusVolumeBoostEngine`.
  - `HorusBoostPoc.kt:91` (`LoudnessEnhancer(0)`) is only a diagnostic probe.
  - `HorusBoostPolicy.kt` caps at `LAB = +12.0 dB`.
- **F2 (No MediaSession):** `grep` across `app/src/main` confirms `0` `MediaSession` / `MediaSessionService` implementations (`media3-session:1.5.1` is declared in `build.gradle.kts` but unused).
- **F3 (Launch Theme & Flow):** `AndroidManifest.xml:43` sets `android:theme="@android:style/Theme.Material.Light.NoActionBar"`. `MainActivity` opens full-screen `QuickBoostScreen` directly with no splash or translucent floating panel.
- **F4 (Theme / Typography):** `ui/theme/Type.kt:12` uses `FontFamily.SansSerif`; no bundled Arabic/Latin brand fonts in `res/font`.
- **F5 (Manifest & Platform Nits):**
  - `android.permission.MODIFY_AUDIO_SETTINGS` is missing from `AndroidManifest.xml`.
  - `QuickBoostOverlayService` (`AndroidManifest.xml:66`) has no `foregroundServiceType` and is started via `startService(...)` (`MainActivity.kt:143`).
  - `VERSION` is `4.0.0` instead of `7.1.0`.
  - `git ls-files` shows `0` tracked `__pycache__/*.pyc`, `.vs/`, `.idea/`, `local.properties`, `logs/`, or `backups/` files (those are untracked/ignored).
