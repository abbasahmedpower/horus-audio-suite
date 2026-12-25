# HORUS Targeted Fix — MaxBoost Level Controls (Buttons & Slider) Closeout

- **Product:** HORUS Audio Suite (`com.horus.audiocompanion`)
- **Repository:** `D:\projects and VS\projects\buds-ble-lab` (`main`)
- **Final Debug APK:** `dist\HORUS-v10.2.1-MAXBOOST-LEVELS-FIX-debug.apk`
- **APK Size:** `110,918,919` bytes (`105.78 MB`)
- **APK SHA-256:** `762B01F9D955C25DFD53B216E69F3A0D3DE6DE7DB8F7EAD6C8726B5369DB7CA5`
- **Binary Integrity:** `testzip(): OK` | `20` DEX files (`40,831` `class_defs`) | `arm64-v8a` only
- **Verified USB Device:** `qwwkus4tca9xvwj7` (`23117RA68G`, Android 16 / SDK 36, `HORUS_PID=26310`, `lastUpdateTime=2026-12-25 13:51:16`)
- **Git State:** Zero Git write commands executed.

---

## 1. Exact Root Causes & Fixes (`path:line`)

| Root Cause (`path:line`) | Impact | Fix Applied |
|---|---|---|
| `MaxBoostController.kt:162-177` (`prefs.settingsSnapshot.collect`) | Every `setBoostIndex` write to DataStore re-emitted `settingsSnapshot`, immediately overwriting `policyTier`, `userMaxBoostLimitDb`, and `requestedGainDb` back to stale DataStore values. | Gated `settingsSnapshot.collect` strictly on changes to `maxBoostLimitDb` / `extremeBoostUnlocked` and aligned with `HorusExtremeBoostCurve`. |
| `MaxBoostController.kt:238-252` (`setPolicyTier`) | With `extremeBoostUnlocked == true`, tapping `Standard` or `Pro` kept `boostIndex = 1000`, producing an identical `BoostSyncKey` dropped by `.distinctUntilChanged()`. | Mapped `Standard -> 200% (+12.0 dB)`, `Pro -> 500% (+20.0 dB)`, `Extreme -> 1000% (+30.0 dB)` with immediate `volumeBoostEnabled = true`, DataStore persistence, and `MAXBOOST_LEVEL_TAP` logging. |
| `MaxBoostController.kt:314-327` (`setBoostIndex`) & `HorusSessionBrain.kt:1570` | Dragging the Boost slider did not update `policyTier` or auto-enable boost when `> 0`, and `enabled || clampedIdx > 0` fought explicit `OFF` / `0%` reverts. | Auto-enabled boost on `clampedIdx > 0`, cleanly dropped to `0.0 dB` (`enabled = false`) at `0%`, updated `policyTier` per zone, and changed `syncExtremeBoostIndex` to `enabled && clampedIdx > 0`. |
| `HorusLoudnessEnhancerAdapter.kt:465-467` | `maxOf(lastRequestedBoostIndex, requestedFromDb)` forcibly inflated `200% -> 400%` and `500% -> 667%` inside `GENESIS_DP`. | Used `lastRequestedBoostIndex` directly when `> 0` so every Boost level produces its true proportional 5-stage `DynamicsProcessing` drive. |

---

## 2. Unit & Regression Verification (`TESTED`)

- **Command:** `:earbuds-core:test` + 9 `:app:testDebugUnitTest` suites (`-Xmx512m`, `SerialGC`, `--no-daemon --max-workers=1`, `F:\Temp`, `F:\.gradle`) -> **`BUILD SUCCESSFUL in 1m 8s`**
- **Total:** **57/57 PASS** (`0` failures, `0` errors, `0` skipped), including new `steppingMaxBoostLevelsUpAndDownProducesDistinctMonotonicGainWithoutTogglingMaster` (`HorusControlPlaneAndHapticBassTest`: **8/8 PASS**).

---

## 3. Live On-Device Proof on `qwwkus4tca9xvwj7` (`VERIFIED ON DEVICE`, `toggleCount == 0`)

All 3 level buttons (`Pro +64 dB`, `Extreme +120 dB`, `Standard +24 dB`) and 3 Boost slider positions (`35%`, `80%`, `12%`) were tapped live WITHOUT touching the Master OFF/ON toggle (`HORUS_PID=26310`):

| Live Control Action | `MAXBOOST_LEVEL_TAP` | `LIVE_HOT_APPLY` | `GENESIS_DP_APPLIED` (`totalCumDb` & Stages) |
|---|---|---|---|
| `Pro +64 dB` button | `source=button requested=500 accepted=500 tier=EXTENDED reqDb=20.0` | `inputGainDb=20.0 preEqBand0Db=9.8 reappliedLive=true` | **`51.5 dB`** (`In+20.0 \| Pre+7.4 \| MBC+14.7 \| Post+5.3 \| Lim+4.0`) |
| `Extreme +120 dB` button | `source=button requested=1000 accepted=1000 tier=LAB reqDb=30.0` | `inputGainDb=30.0 preEqBand0Db=15.0 reappliedLive=true` | **`81.9 dB`** (`In+30.0 \| Pre+14.3 \| MBC+21.3 \| Post+10.3 \| Lim+6.0`) |
| `Standard +24 dB` button (revert) | `source=button requested=200 accepted=200 tier=DEFAULT_SAFE reqDb=12.0` | `inputGainDb=8.0 preEqBand0Db=5.3 reappliedLive=true` | **`25.6 dB`** (`In+8.0 \| Pre+2.9 \| MBC+10.7 \| Post+2.3 \| Lim+1.6`) |
| Boost slider (`35%`) | `source=slider requested=340 accepted=340 tier=EXTENDED reqDb=15.7` | `inputGainDb=13.6 preEqBand0Db=7.4 reappliedLive=true` | **`37.7 dB`** (`In+13.6 \| Pre+5.0 \| MBC+12.6 \| Post+3.7 \| Lim+2.7`) |
| Boost slider (`80%`) | `source=slider requested=818 accepted=818 tier=LAB reqDb=26.4` | `inputGainDb=26.4 preEqBand0Db=14.5 reappliedLive=true` | **`71.2 dB`** (`In+26.4 \| Pre+12.2 \| MBC+18.9 \| Post+8.5 \| Lim+5.3`) |
| Boost slider (`12%`, revert) | `source=slider requested=96 accepted=96 tier=DEFAULT_SAFE reqDb=5.8` | `inputGainDb=3.8 preEqBand0Db=3.7 reappliedLive=true` | **`16.6 dB`** (`In+3.8 \| Pre+1.4 \| MBC+9.3 \| Post+1.3 \| Lim+0.8`) |

- **AudioFlinger Session 0:** Strictly **1 HORUS effect** (`DynamicsProcessing`, `Pid=26310`, `Priority=2147483647`, `Ctrl=yes`, `Locked=yes`, `Enabled=y`, `PCM_FLOAT`).
- **Crash Buffer:** `logcat -b crash -d` = **`0` bytes** (`0` crashes / `0` ANRs).
