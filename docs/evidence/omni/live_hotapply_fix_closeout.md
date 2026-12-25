# HORUS Surgical Hotfix — Live Hot-Apply & Two-Way Revert Closeout

- **Product:** HORUS Audio Suite (`com.horus.audiocompanion`)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main`)
- **Final Debug APK:** `dist\HORUS-v10.2.1-LIVE-HOTAPPLY-FIX-debug.apk`
- **APK Byte Size:** `110,918,919` bytes (`105.78 MB`)
- **APK SHA-256:** `70B0F813E87E56EFA123BFC1AE12655D0D72F1095FD0449E2A959878FB469D98`
- **Binary Integrity:** `testzip(): OK` | `20` DEX files (`40,828` `class_defs`) | `arm64-v8a` only
- **Verified USB Device:** `qwwkus4tca9xvwj7` (`23117RA68G`, Android 16 / SDK 36)
- **Git State:** Zero Git write commands executed.

---

## 1. Exact Root Causes & Surgical Fixes (`path:line`)

| Symptom | Exact Root Cause (`path:line`) | Surgical Fix |
|---|---|---|
| **Options only applied after toggling MaxBoost OFF/ON** | `HorusLoudnessEnhancerAdapter.kt:1136-1180` created a **5-band** `DynamicsProcessing` for `GENESIS_DP`, while `HorusVolumeBoostEngine.kt:241-295` (`reattachGlobalMix()`) reused that same handle on engine switches (`GENESIS_DP -> CLEAN_STUDIO / DIRECT_LE`). The `else` branch (`HorusLoudnessEnhancerAdapter.kt:590-685`) then attempted to write 10-band `PreEQ` into a 5-band DP (throwing `IllegalArgumentException` inside `runCatching`), never zeroed `PostEQ` (`+12..+15 dB` remained latched), and never cleared cross-mode delta hashes (`lastGenesisHash`, `lastDpInputGainDb`, `lastDpPreEqHash`, `lastDpMbcStateKey`). | Added atomic `recreateGlobalMixForBackendSwitch()` in `HorusVolumeBoostEngine.kt:276-310`; invalidated all cross-mode caches on engine-mode change, explicitly zeroed `PostEQ` & disabled bands on revert, respected actual `dpLocal.config` band counts, blended user 10-band EQ into `GENESIS_DP` `PreEQ`, and logged single-line `LIVE_HOT_APPLY` telemetry in `HorusLoudnessEnhancerAdapter.kt:451-840`; updated `HorusSessionBrain.kt:1881-1922` to recreate on tier switch and push live `updateDspParams` immediately while respecting real `masterEnabled`. |
| **Switching back did NOT revert (`Subwoofer / PA -> Personal Audio`, Unpin)** | `HorusViewModel.kt:263-295` (`selectOutputDeviceClass(PERSONAL, false)`) updated only `_requestedOutputClass` / `_externalPaConfirmed` without reverting `_genesisMasteringConfig.routeProfile` / `unleashedOverride` or calling `sessionBrain.updateGenesisMasteringConfig(...)`; `togglePinCurrentDeviceAsExternalPa(pin = false)` was a no-op for live audio. | Tracked `lastNonPaRouteProfile` and wired full two-way revert + immediate `sessionBrain.updateGenesisMasteringConfig(...)` commit on both `PERSONAL` selection and unpinning (`HorusViewModel.kt:263-360`). |
| **Audio Enhancement (7 modes) did nothing to live audio** | `HorusViewModel.kt:206-219` (`selectEnhancementMode`) updated `aiEnhancementController` UI state only and never pushed live DSP parameters to `sessionBrain`. | Mapped all 7 `HorusAudioEnhancementMode` entries to reversible `genesisVocalProbability` + `HorusGenesisMasteringConfig` DSP parameters (reverting cleanly on `STANDARD_DSP`) and committed live via `sessionBrain.updateGenesisMasteringConfig(...)` (`HorusViewModel.kt:206-265`). |

---

## 2. Unit & Regression Verification (`TESTED`)

- **Command:** `:earbuds-core:test` + 9 `:app:testDebugUnitTest` suites (`-Xmx512m`, `SerialGC`, `--no-daemon --max-workers=1`, `F:\Temp`, `F:\.gradle`) -> **`BUILD SUCCESSFUL in 1m 8s`**
- **Total:** **56/56 PASS** (`0` failures, `0` errors, `0` skipped), including `HorusControlPlaneAndHapticBassTest` **7/7 PASS** (`noToggleHotApplyAndTwoWayRevertUpdatesBackendLiveWithoutTogglingMasterBoost`).

---

## 3. Live No-Toggle Two-Way Proof on `qwwkus4tca9xvwj7` (`VERIFIED ON DEVICE`)

- **Install:** `adb -s qwwkus4tca9xvwj7 install -r -t dist\HORUS-v10.2.1-LIVE-HOTAPPLY-FIX-debug.apk` -> **`Success`** (`HORUS_PID=27998`).
- **Live No-Toggle Two-Way Trace (`HorusBoost` + `HorusControlPlane`, MaxBoost stayed ON, `toggleCount == 0`):**
  - `13:08:33.332` (`Voice Clarity` tapped):
    `LIVE_HOT_APPLY sid=0 prevTier=GENESIS_DP newTier=GENESIS_DP route=EARBUDS_HEADPHONES inputGainDb=30.0 preEqBand0Db=15.0 bassDb=100 eqHash=1558491841 reappliedLive=true`
    `GENESIS_DP_APPLIED ... totalCumDb=82.1 stages=[In+30.0 | Pre+14.3 | MBC+21.3 | Post+10.6 | Lim+6.0] enabled=true hasControl=true` (`readBackGainMb=8212`)
  - `13:08:34.738` (`Standard DSP` revert tapped):
    `LIVE_HOT_APPLY sid=0 prevTier=GENESIS_DP newTier=GENESIS_DP route=EARBUDS_HEADPHONES inputGainDb=30.0 preEqBand0Db=15.0 bassDb=100 eqHash=1558491841 reappliedLive=true`
    `GENESIS_DP_APPLIED ... totalCumDb=81.5 stages=[In+30.0 | Pre+14.3 | MBC+21.3 | Post+10.0 | Lim+6.0] enabled=true hasControl=true` (`readBackGainMb=8155`)
  - Repeated `Voice Clarity` -> `Standard DSP` (`13:08:41.417` -> `13:08:42.811`): reproduced exact `8155 mB -> 8212 mB -> 8155 mB` (`Post+10.0 -> Post+10.6 -> Post+10.0`) live without touching the MaxBoost toggle.
- **AudioFlinger Session 0:** Strictly **1 HORUS effect** (`DynamicsProcessing`, `Pid=27998`, `Priority=2147483647`, `Ctrl=yes`, `Locked=yes`, `Enabled=y`, `PCM_FLOAT`).
- **Crash Buffer:** `logcat -b crash -d` = **`0` bytes** (`0` crashes / `0` ANRs).
