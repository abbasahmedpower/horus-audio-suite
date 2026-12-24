# HORUS PRE-PHASE-5 REFACTORING & FULL POWER UNLOCK — Closeout Report

**Product:** HORUS Audio Suite (`com.horus.audiocompanion`)  
**Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main` @ `e787a73a937056e061f6d08afbad9fa2eb3af0b8`)  
**Final Debug APK:** `dist\HORUS-v10.2.1-PRE-PHASE5-REFACTOR-debug.apk`  
**APK Size:** `109,995,479` bytes  
**APK SHA-256:** `00EB7D0E75631F0A9B0B38A7E2028F9FC6BBD555541087BCAC648D728BD0770C`  
**Status:** `VERIFIED` (COMPILE + UNIT + DEX/ABI) | `NEEDS_HUMAN` (USB device `qwwkus4tca9xvwj7` was disconnected during install/live smoke; reconnect USB to install & run live subwoofer listening test)

---

## 1. Root Causes Fixed & Files Modified

1. **Broke the `+30 dB` Single-Stage Clamp (`OEM_GAIN_CLAMPED`) -> `+86.0 dB` Cumulative 5-Stage `DynamicsProcessing` Drive:**
   - `audio/dsp/HorusGenesisMasteringDsp.kt`: Distributed total requested drive (`0..+86.0 dB` across `0..1000%`, >`45 dB` already at `50%`) across all 5 HAL-safe stages inside ONE Session-0 `DynamicsProcessing` instance (`InputGain <= +30 dB`, `PreEQ <= +15 dB`, `MBC pre+post <= +25 dB` + `-70 dBFS` noise gate, `PostEQ <= +10 dB`, `Limiter <= +6 dB`) and added `preampDb` + `bassBoostStrength` + `totalCumulativeDriveDb`.
   - `audio/boost/HorusLoudnessEnhancerAdapter.kt`: Passed live `params.preampDb` and `params.bassStrength` into `HorusGenesisDpPlanner.buildPlan(...)`, read back all 5 stages from `dpLocal`, and published `lastGenesisTotalCumulativeDb`, `lastGenesisRequestedCumulativeDb`, and `lastGenesisStageBreakdown`.
   - `audio/HorusSessionBrain.kt`: Wired `inspectAudioPath(...)` to report real cumulative `GENESIS_DP_5STAGE` requested vs read-back gain (eliminating the `+120 dB -> 30 dB OEM_GAIN_CLAMPED` mismatch), widened `updateStudioDsp` `preampDb` to `-15..+15 dB`, and auto-disabled conflicting `Smooth / Late-Night` (`nightModeEnabled = false`) when `SUBWOOFER_PA_DJ`, `DEAD_EARBUD_RESCUE`, or `Boost > 50%` is engaged.
2. **Fixed `External Speaker / PA` & Persistent Chinese Subwoofer Device Pinning (`DESKTOP-HNQ4HU5`, etc.):**
   - `audio/inspector/HorusAudioPathInspector.kt` & `audio/dsp/HorusSplAndExposureGuard.kt`: Added `pinnedExternalPaDevice: Boolean = false` to `resolveSafeOutputClass` / `resolveOutputCeiling` (preserving 100% of existing Phase 2 tests while allowing explicitly confirmed/pinned Bluetooth A2DP & wired subwoofers to stay `EXTERNAL_SPEAKER_PA`).
   - `data/HorusPreferencesRepository.kt`: Added DataStore `PINNED_EXTERNAL_PA_DEVICES` (`pinnedExternalPaDevices`, `setDevicePinnedAsExternalPa`).
   - `viewmodel/HorusViewModel.kt` & `ui/components/HorusAudioPathAndSplCard.kt`: Added instant `External Speaker / PA` switching (auto-engaging `SUBWOOFER_PA_DJ` + `unleashedOverride = true`) and 1-tap **`Pin "<DeviceName>" as Subwoofer / PA`** persistence that auto-restores on A2DP reconnect without reverting to `Personal Audio`.
3. **Wired Session-0 `Preamp` & `Bass Boost` + Dedicated `Reset Preamp` Button + Clean Tab 1 UI:**
   - `ui/BassBoostControl.kt`: Displays truthful `Session 0 + Internal PCM Active` when enabled.
   - `ui/SoundStudioScreen.kt` (`324 / 325` lines): Widened `Preamp` slider to `-15..+15 dB` and added a dedicated **`Reset Preamp`** button (`onPreampDbChange(0.0f)`) independent of EQ `Reset Flat` and Bass `Reset to 0`.
   - `ui/BoostHeroScreen.kt`, `ui/HorusApp.kt`, `ui/components/HorusGenesisMasteringCard.kt`: Wired the Hero `HorusGainHeadroomGauge` to real live cumulative Session-0 gain (fixing `Applied: +0.0 dB`), removed the redundant `HorusUnleashedOverdriveCard` from dual-pane, preserved the 4 frozen tabs, and added 1:1 EN/AR strings in `values/strings.xml` and `values-ar/strings.xml`.

---

## 2. Verification Results

- **Preflight Resource Gate (`OBSERVED`):** `RAM_FREE_MB=2967.3 | FREE_COMMIT_MB=2156 | F_FREE_GB=1.29`.
- **Compile & Unit Tests (`TESTED`):**
  - `:app:compileDebugKotlin` & `:app:compileDebugUnitTestKotlin` — `BUILD SUCCESSFUL`.
  - `:earbuds-core:test` (`UP-TO-DATE`) + `:app:testDebugUnitTest` (6 suites: `HorusGenesisMasteringEngineTest` (9 tests), `HorusUnleashedOverdriveTest`, `HorusOmniPhase2DspAndSplTest`, `HorusOmniPhase3AiRuntimeTest`, `HorusUiArchitectureAuditTest`, `R12SecurityHardeningTest`) — **25/25 PASS** (`BUILD SUCCESSFUL in 1m 6s`).
- **APK Binary, DEX `class_defs` & ABI Hygiene (`OBSERVED`):**
  - `:app:assembleDebug` — `BUILD SUCCESSFUL in 1m 22s`.
  - `verify_dex_classdefs.py`: `ZIP testzip(): OK`, `20` DEX files, `TOTAL_CLASS_DEFS=40782`, all target `class_defs` (`HorusApplication`, `MainActivity`, `HorusViewModel`, `ChargingCaseAndDiagnosticsSectionKt`, `ChargingCaseIntelligenceEngine`) verified `[OK]`.
  - Native `.so` libraries: `SO_COUNT=7` (`arm64-v8a` only).
- **USB Install & Live Smoke (`NEEDS_HUMAN`):**
  - `adb -s qwwkus4tca9xvwj7 install -r -t` reported `adb.exe: device 'qwwkus4tca9xvwj7' not found` (phone disconnected from USB).

---

## 3. F2 Claim Ledger

| # | Claim | Label | Evidence / Citation |
|---|-------|-------|---------------------|
| 1 | 5-stage `HorusGenesisDpPlanner` reaches `>= 83 dB` cumulative drive (`<= 86 dB`) at 100% and `> 45 dB` at 50% with zero single stage exceeding Android 16's 30 dB HAL ceiling | `TESTED` | `HorusGenesisMasteringEngineTest.genesisDpPlannerDeliversHighPerceivedGainAt50And100Percent` (PASS) |
| 2 | Pinned Chinese BT subwoofer (e.g., `DESKTOP-HNQ4HU5`) stays `EXTERNAL_SPEAKER_PA` across A2DP reconnect without reverting to `PERSONAL` | `TESTED` | `HorusGenesisMasteringEngineTest.pinnedChineseBluetoothSubwooferStaysExternalPaAcrossReconnect` (PASS) |
| 3 | Session-0 `Preamp` (`-15..+15 dB`) & `Bass Boost` propagate to `DynamicsProcessing`, and `Reset Preamp` resets only `preampDb` independently | `TESTED` | `HorusGenesisMasteringEngineTest.sessionZeroPreampAndBassBoostPropagateAndPreampResetIsIndependent` (PASS) |
| 4 | All 4 frozen tabs, 325-line Compose cap (`SoundStudioScreen.kt = 324` lines), EN/AR string parity, and R12 security hardening remain 100% intact | `TESTED` | `HorusUiArchitectureAuditTest` + `R12SecurityHardeningTest` (PASS in 25/25 suite) |
| 5 | `dist\HORUS-v10.2.1-PRE-PHASE5-REFACTOR-debug.apk` passes ZIP/DEX `class_defs` + `arm64-v8a`-only ABI check | `OBSERVED` | `verify_dex_classdefs.py` (`40782` class_defs, `SO_COUNT=7`, SHA-256 `00EB7D0E...`) |
| 6 | Live USB installation, `GENESIS_DP_APPLIED` cumulative read-back, and subwoofer listening test on `qwwkus4tca9xvwj7` | `NEEDS_HUMAN` | Reconnect `qwwkus4tca9xvwj7` via USB and run `F:\Android\Sdk\platform-tools\adb.exe -s qwwkus4tca9xvwj7 install -r -t "D:\projects and VS\projects\buds-ble-lab\dist\HORUS-v10.2.1-PRE-PHASE5-REFACTOR-debug.apk"` |
