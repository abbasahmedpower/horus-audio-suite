# HORUS R11-WAVE3-HOTFIX — `HorusApplication ClassNotFoundException` Recovery, DEX `class_defs` Proof & Sentinel Guard Closeout

- **Work Package:** `R11-WAVE3-HOTFIX`
- **Product:** HORUS Audio Suite (`com.horus.audiocompanion`)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)
- **Crash Evidence Analyzed:** `docs/evidence/r-11/wave3_launch_crash.txt` (PIDs 4628, 4738, 4929, 6307, 3234: `RuntimeException: Unable to instantiate application com.horus.audiocompanion.HorusApplication: ClassNotFoundException`)
- **Verification Status:**
  - **`:earbuds-core:test`:** `VERIFIED` (**27 / 27 PASS**, 7 suites, 0 failures, 0 errors, 0 skipped) → `docs/evidence/r-11/r11_wave3_hotfix_tests.txt`
  - **Focused `:app:testDebugUnitTest`:** `VERIFIED` (**62 / 62 PASS**, 14 suites, including new sentinel regression test in `UniversalCompanionBridgeTest` 5/5) → `docs/evidence/r-11/r11_wave3_hotfix_tests.txt`
  - **`:app:assembleDebug --rerun-tasks` (Gradle stopped):** `VERIFIED` (`ASSEMBLE_EXIT=0`, `49 actionable tasks: 49 executed`, `BUILD SUCCESSFUL in 7m 22s`) → `docs/evidence/r-11/r11_wave3_hotfix_assemble.txt`
    - **New APK Path:** `android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk`
    - **New APK Size:** `86,536,196` bytes *(down from stale `94,097,426` B)*
    - **New APK Timestamp:** `2026-12-23 18:41:01`
    - **New APK SHA-256:** `AF0869B59D46417F865496429AF2A282B594BE51F1FA33652458BFC5C7F287B1` *(differs from broken `DE4C95B0...`)*
  - **Binary DEX `class_defs` Proof:** `VERIFIED` (ZIP `testzip() == OK`, all 19 DEX `Adler32` & `SHA-1` `[OK]`, `Lcom/horus/audiocompanion/HorusApplication;` verified in `classes16.dex`, `+997` dropped project classes recovered)
  - **Physical Device Launch Verification:** `NEEDS_HUMAN` (zero ADB commands executed per policy).
  - **Wave 4 Status:** NOT STARTED (stopped cleanly at hotfix gate).

---

## 1. Proven Root Cause (Before-vs-After DEX `class_defs` Forensics)

1. **Exact Root Cause of Launch Crash (`ClassNotFoundException: HorusApplication`):**
   - Python DEX header + `class_defs` parsing of the broken Wave 3 APK (`DE4C95B0F83EE0ACA8FFFCD9D6D6CCC179F007132F0BB38C2958CEABBDBC0A92`) proved that while ZIP integrity and all 19 DEX headers (`file_size`, `Adler32`, `SHA-1`) were `[OK]`, **`Lcom/horus/audiocompanion/HorusApplication;` was completely absent from `class_defs` across all 19 DEX files** (`TOTAL_CLASS_DEFS = 39,406`; `classes16.dex` had only `117` classes / `169,776` B).
   - This occurred because Wave 2's `:app:dexBuilderDebug` failed mid-run (`FileNotFoundException` on `desugar_graph/.../graph.bin`), leaving truncated/incomplete incremental `project_dex_archive` / `dex` buckets that Wave 3's incremental build carried forward (`997` project classes dropped across `classes5.dex`–`classes16.dex`).
   - `classes.dex` (`43,741,884` B, `17,422` classes, `65,070` methods, `123,285` strings, `data_size = 41,725,060` B) is the primary multidex bucket packed near the 65,536 method-ID ceiling with debug dependencies (`material-icons-extended`, Compose, Media3, Sentry), which is valid for `minSdk = 28` (native ART multidex).
2. **`minSdk` / Multidex / Manifest Config Audit (Read-Only):**
   - `app/build.gradle.kts`: `applicationId = "com.horus.audiocompanion"`, `minSdk = 28`, `targetSdk = 35`, `compileSdk = 35` — native ART multidex is enabled by default on API 21+; no `multiDexEnabled` misconfiguration.
   - `app/src/main/AndroidManifest.xml`: `<application android:name=".HorusApplication" ...>` resolves cleanly to `com.horus.audiocompanion.HorusApplication` (`namespace = "com.horus.audiocompanion"`).

---

## 2. Targeted Fixes Applied

1. **Cleared Stale `:app` DEX Intermediates Only (no `gradlew clean`, preserved `F:\.gradle`):**
   - Removed `app\build\intermediates\dex`, `app\build\intermediates\project_dex_archive`, `app\build\intermediates\desugar_graph`, and `app\build\intermediates\sub_project_dex_archive`, then rebuilt with `:app:assembleDebug --rerun-tasks`.
2. **Fixed Confirmed `BatteryReading` Sentinel Bug (`UniversalCompanionBridge.kt:213-256`):**
   - Audited all `BatteryReading(` call sites in `app/src/main/java` (4 total, all in `UniversalCompanionBridge.kt`).
   - Added `.takeIf { it in 0..100 }` guards for `snap.leftPercent`, `snap.rightPercent`, and `snap.casePercent` (matching `singleGenericPercent` at `L205`) so persisted `-1` / `127` sentinels can never throw `IllegalArgumentException` in `BatteryReading.init`.
   - Added deterministic regression test `universalBridge_sanitizesMinusOneAnd127SentinelsWithoutThrowing` in `UniversalCompanionBridgeTest.kt`.

---

## 3. Mandatory Binary Proof (Broken vs Rebuilt APK)

| Metric / Target `class_defs` | Broken Wave 3 APK (`DE4C95B0...`) | Rebuilt Hotfix APK (`AF0869B5...`) |
|---|---|---|
| **APK Size** | `94,097,426` B | **`86,536,196` B** |
| **APK SHA-256** | `DE4C95B0F83EE0ACA8FFFCD9D6D6CCC179F007132F0BB38C2958CEABBDBC0A92` | **`AF0869B59D46417F865496429AF2A282B594BE51F1FA33652458BFC5C7F287B1`** |
| **ZIP `testzip()`** | `OK` | **`OK`** |
| **DEX Count & Checksums (`Adler32` + `SHA-1`)** | 19 DEX (`[OK]`) | **19 DEX (ALL 19 `[OK]`)** |
| **Total DEX Bytes** | `77,978,524` B | **`79,853,828` B** (`+1,875,304` B) |
| **Total `class_defs`** | `39,406` | **`40,403`** (`+997` recovered project classes) |
| `Lcom/horus/audiocompanion/HorusApplication;` | **`MISSING_FROM_CLASS_DEFS`** | **`classes16.dex`** |
| `Lcom/horus/audiocompanion/MainActivity;` | `classes16.dex` | **`classes16.dex`** |
| `Lcom/horus/audiocompanion/viewmodel/HorusViewModel;` | `classes11.dex` | **`classes11.dex`** |
| `Lcom/horus/audiocompanion/ui/components/ChargingCaseAndDiagnosticsSectionKt;` | `classes9.dex` | **`classes9.dex`** |
| `Lcom/horus/earbudscore/ChargingCaseIntelligenceEngine;` | `classes2.dex` | **`classes2.dex`** |

---

## 4. Protected Boundary Confirmation

- **Modified Source/Test Files (2 only):** `UniversalCompanionBridge.kt`, `UniversalCompanionBridgeTest.kt`.
- **Untouched Protected Paths:** `HorusApplication.kt` / Sentry, `BleScannerManager.kt`, `WP-02`, `R-02 / R-02B` (`media/video/*`), `R-03` (`HorusSessionBrain`, `AudioEffectArbitrator`, `HorusMedia3AudioProcessor`, `HorusPcmPlayer`, `HorusTruePeakDsp`, `horus-dsp`), `HorusSettingsScreen.kt`, `AndroidManifest.xml`, `settings.gradle.kts`, desktop, `.cursor/`, `.gemini/`, `AGENTS.md`.
- **Forbidden Operations:** Zero Git write commands (`0` staged files), zero ADB commands, zero GATT writes, zero `gradlew clean`, zero global cache deletions.

---

## 5. Stop Gate

**`R11-WAVE3-HOTFIX` is COMPLETE and VERIFIED.** Ready for owner installation & launch check of `AF0869B5...` on the Redmi Note 13 Pro (`NEEDS_HUMAN`). **Stopped cleanly before Wave 4.**
