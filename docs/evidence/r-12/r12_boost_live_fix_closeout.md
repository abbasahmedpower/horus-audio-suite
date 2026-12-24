# HORUS `R12-BOOST-LIVE-FIX` — Missing `DynamicsProcessing` & Silent Booster Root-Cause Closeout

- **Date:** 2026-12-23
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`, `0` staged files)
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Connected Physical Device:** Redmi Note 13 Pro (`qwwkus4tca9xvwj7`, Android 16 / HyperOS 3.0)
- **Overall Status:** `UNIT_TEST_VERIFIED` + `BUILD_VERIFIED` + `DEX_INTEGRITY_VERIFIED` + `DEVICE_SMOKE_VERIFIED`; live interactive listening test with boost toggled ON remains `NEEDS_HUMAN`.

---

## 1. Proven Root Causes (Exact `file:line` & Live Hardware Evidence)

1. **Async Session-0 Self-Disable Race (`HorusSessionBrain.kt:1303-1315` & `L1481-1500`):**
   - *Smoking Gun:* `syncBoostParameters()` dispatched `HorusSessionAttachCoordinator.syncBoostParameters(engine, enabled, safePct)` and `engine.updateDspParams(...)` asynchronously onto `controlExecutor`, then **immediately** called `syncUserGlobalStack(engine, ...)` synchronously on the Main thread.
   - `syncUserGlobalStack()` read the **stale** `engine.state.value.masterEnabled` (`false`) before `controlExecutor` had processed the enable command, evaluated `shouldEnable = false`, and queued `engine.setUserGlobalStackEnabled(enabled = false, ...)` right behind `setMasterEnabled(true)` — **immediately releasing and disabling Session 0**! That is why `com.horus.audiocompanion` (`PID 20752`) had **0 `DynamicsProcessing` instances** on Session 0.
2. **Competing Third-Party Booster Active on Device (`audio.volumebooster.pro`, `PID 12426`):**
   - Live `dumpsys media.audio_flinger` client-PID trace proved that BOTH `EqualizerBundle` (`Pid 12426`, `Priority 2147483647`, `Ctrl: yes`) and `Loudness Enhancer` (`Pid 12426`, `Priority 0`, `Ctrl: yes`) on Session 0 belonged to **`audio.volumebooster.pro`** (running a foreground service), NOT `com.horus.audiocompanion`!
3. **Failure-Reason Clobbering (`HorusVolumeBoostEngine.kt:178, 195`):**
   - When `ensureGlobalHandleLocked()` failed or lost control (`CONTROL_NOT_GRANTED`), `setUserGlobalStackEnabled()` overwrote `lastFailureReason` with the caller's label instead of preserving the actual conflict reason (`"Session-0 control conflict (another booster or Dolby DAP holds control)"`).
4. **End-to-End `0..1000%` / `+30.0 dB` Wiring & Missing Live Telemetry:**
   - Added direct `setBoostIndex(0..1000)` (`0.0..+30.0 dB` via `HorusExtremeBoostCurve`) across `MaxBoostViewModel` -> `HorusSessionBrain.syncExtremeBoostIndex` -> `HorusVolumeBoostEngine.setBoostIndex`, positive priority `10` for `DynamicsProcessing`, single-effect `SessionZeroBackendMode` (`AUTO` / `DYNAMICS_PROCESSING` / `LOUDNESS_ENHANCER`), and structured non-PII `Log.i("HorusBoost", ...)` telemetry on every state/gain/control transition.
5. **AGP Incremental `zipflinger` v2 Signature Bug Caught During Live USB Install:**
   - Incremental `assembleDebug` reused a stale `app-debug.apk` causing `INSTALL_PARSE_FAILED_NO_CERTIFICATES` (`SHA-256 digest of contents did not verify`). Deleting only `app-debug.apk` and re-running `:app:packageDebug` produced a clean freshly v2-signed `86,771,255`-byte APK that installed with `Success`.

---

## 2. Exact Changed Files (Protected Boundaries Untouched)
- `app/src/main/java/com/horus/audiocompanion/audio/HorusSessionBrain.kt` — fixed `syncUserGlobalStack` async race (`boostEnabledOverride`), added `syncExtremeBoostIndex(...)` + `Log.i("HorusBoost", ...)`.
- `app/src/main/java/com/horus/audiocompanion/audio/boost/HorusVolumeBoostEngine.kt` — added `setBoostIndex(...)`, preserved real `CONTROL_NOT_GRANTED` conflict reasons in `setUserGlobalStackEnabled(...)`, added `Log.i("HorusBoost", ...)`.
- `app/src/main/java/com/horus/audiocompanion/audio/boost/HorusLoudnessEnhancerAdapter.kt` — added `SessionZeroBackendMode` (`AUTO / DYNAMICS_PROCESSING / LOUDNESS_ENHANCER`), `DEFAULT_DP_PRIORITY = 10` (strictly single-effect, never `Int.MAX_VALUE`), `hasControl()` conflict enforcement, and `Log.i("HorusBoost", ...)`.
- `app/src/main/java/com/horus/audiocompanion/viewmodel/MaxBoostViewModel.kt` — added `setBoostIndex(Int)` and `setPreferredSessionZeroBackend(SessionZeroBackendMode)`.
- `app/src/test/java/com/horus/audiocompanion/audio/boost/R12VolumeBoosterRestorationTest.kt` — added `setBoostIndex_reaches200_500_and1000WithoutClamping_andReportsHasControlConflict`.

---

## 3. Verification Evidence
- **Unit Tests (`UNIT_TEST_VERIFIED` — 323 / 323 PASS):**
  - `:earbuds-core:test`: **32 / 32 PASS** (`CORE_EXIT=0`)
  - Focused `:app:testDebugUnitTest`: **291 / 291 PASS** (`APP_TEST_EXIT=0`, `5m 44s`, `-Xmx960m`, no `-XX:-UseGCOverheadLimit`). Log: `docs/evidence/r-12/r12_boost_live_fix_tests.txt`.
- **APK & DEX Proof (`BUILD_VERIFIED` + `DEX_INTEGRITY_VERIFIED`):**
  - Artifact: `dist/HORUS-v10.2.1-R12-BOOST-LIVE-FIX-debug.apk` (`86,771,255` bytes)
  - SHA-256: `9A51E489F0BAC7FAAF6D7DCC6E48D58D0968FEFD92F3ECC940CED17DE4950981`
  - `verify_dex_classdefs.py` + `verify_wave4_final_classdefs.py`: `DEX_EXIT=0 | FINAL_DEX_EXIT=0`.
- **Live USB Install & Smoke (`DEVICE_SMOKE_VERIFIED` on `qwwkus4tca9xvwj7`):**
  - `adb install -r -t`: `Success` (user data preserved)
  - Cold launch `MainActivity`: `Status: ok` (`4437 ms`), `PID=11456` alive, `logcat -d -b crash`: `<empty - ZERO crashes>`.
  - Log: `docs/evidence/r-12/r12_boost_live_fix_usb_smoke.txt`.

---

## 4. Next Action (`NEEDS_HUMAN` Live Listening Verification)
1. Stop/close the competing third-party app **`audio.volumebooster.pro`** (`PID 12426`) on the Redmi Note 13 Pro so it is not competing on Session 0.
2. Play audio (e.g., Instagram/YouTube/Music), toggle **HORUS Volume Boost ON**, and drag the slider across `200% -> 500% -> 1000%` (after Extreme opt-in).
3. Verify audible loudness increase and check live logs via `adb -s qwwkus4tca9xvwj7 logcat -d -s HorusBoost:I HorusBoost:W` and `adb -s qwwkus4tca9xvwj7 shell dumpsys media.audio_flinger`.
