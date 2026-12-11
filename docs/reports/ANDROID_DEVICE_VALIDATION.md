# Real Android Device Validation Report (`M2`)

**Test Date:** `2026-12-10T14:53:40+02:00`  
**ADB Tool:** `F:\Android\Sdk\platform-tools\adb.exe` (v1.0.41 / 37.0.3)  
**Device Serial:** `[REDACTED]`

---

## 1. Physical Device Under Test

| Attribute | Observed Value |
|---|---|
| **Manufacturer** | `Xiaomi` |
| **Model / Product** | `23117RA68G` (`Redmi Note 13 Pro`, `emerald_global`) |
| **Android Version / SDK** | **Android 16 (SDK 36)** |
| **OS Build** | **HyperOS 3.0** (`OS3.0.308.0.WNFMIXM`) |
| **Connected Headset** | **Xiaomi Redmi Buds 4 Lite** (`M2231E1`), Fast Pair Model `0x08C750`, BR/EDR `VID=0x02B0` `PID=0x042C`, Redacted MAC `XX:XX:XX:XX:6B:DE` |
| **Active Audio Route** | `bt_a2dp(80)` (`STREAM_MUSIC` step `10/15`, `A2dpOffloadEnabled: false`, HAL `AUDIO_FORMAT_PCM_32_BIT`, `1024` frames) |
| **Negotiated Codec** | **SBC Only** (`optional codec(support=0 \| enabled=-1)`, `LE_AUDIO=-1`) |

---

## 2. Safe In-Place Install & Live Runtime Verification

- **Upgrade Command:** `adb install -r android\HorusAudioCompanion\app\build\outputs\apk\debug\app-debug.apk`
  - **Result:** `Performing Streamed Install -> Success` (`INSTALL_EXIT=0`)
  - **Safety Preserved:** Existing `com.horus.audiocompanion` upgraded in-place without uninstalling or clearing user data.
- **Launch Command:** `adb shell am start -n com.horus.audiocompanion/.QuickPanelActivity`
  - **Result:** `Displayed com.horus.audiocompanion/.QuickPanelActivity for user 0: +4s137ms`, active process `PID=26382`
  - **Background WorkManager:** `WidgetRefreshWorker` completed with `SUCCESS`
  - **Runtime Crashes / Fatal Exceptions:** **`CRASH_LINES=0`**

---

## 3. Live AudioFlinger & Session-0 Evidence (HyperOS 3.0)

Captured directly from `adb shell dumpsys media.audio_flinger`:
```text
1 Effect Chains
  3 effects for session 0
    - name: DynamicsProcessing
```
**Key Physical Finding:** HyperOS 3.0 maintains **3 OEM system effects on Session 0** (including `DynamicsProcessing`). Any third-party app attempting to claim reliable universal system-wide boost via Session 0 competes directly with the OEM sound pipeline. This physically validates HORUS's decision to treat Tier A (HORUS-owned Media3 PCM) as the primary reliable path, Tier B (announced external sessions) as conditional, and Session 0 as `UNSUPPORTED / DEPRECATED`.

---

## 4. Virtual ANC & Bluetooth HCI Snoop Status

- **Redmi Buds 4 Lite Virtual ANC Route Finding:** Selecting the headset microphone (`bt_sco_hs`, `codec: 0`) forces Bluetooth Classic HFP/SCO mode, dropping stereo A2DP, while `A2dpOffloadEnabled=false` + `1024`-frame HAL buffers (`21.3 ms`) + SBC transport latency (`~140 ms`) exceed broadband acoustic causality (`<= 1.5 ms`). `DualMicrophoneAcquisitionEvaluator` and `FxLmsAncController` automatically engage safety bypass (`ROUTE_CONFLICT_HFP_DROPS_A2DP` / `LatencyExceedsCausalBudget`).
- **HCI Snoop Capture:** `getprop persist.bluetooth.btsnooplogmode` returned empty (disabled on phone). The 6-scenario case-lid HCI capture awaits user activation of **Enable Bluetooth HCI snoop log** in Developer Options (`NEEDS_USER_ACTION`).
- **Other OEM Devices (OnePlus / vivo / Android 9, 12, 14, 15):** Not physically attached (`NEEDS_DEVICE`).
