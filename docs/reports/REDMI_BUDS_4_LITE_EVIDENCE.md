# Xiaomi Redmi Buds 4 Lite (`M2231E1`) — Physical Hardware Evidence Report

**Capture Date:** `2026-12-10T14:16:33+02:00`  
**Host Phone:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`), Android 16 (SDK 36), HyperOS 3.0 (`OS3.0.308.0.WNFMIXM`)  
**Capture Method:** Read-only `adb shell dumpsys bluetooth_manager`, `dumpsys audio`, `dumpsys media.audio_flinger`, and Windows PnP Bluetooth query (zero GATT writes, zero mutations).  
**Privacy:** All MAC addresses and serial numbers are redacted (`XX:XX:XX:XX:6B:DE`).

---

## 1. Observed Bluetooth Identity & Protocol Evidence

| Field | Observed Value | Evidence State | Source |
|---|---|---|---|
| **Manufacturer Name** | `Xiaomi` | `VERIFIED` | GMS Fast Pair metadata (`dumpsys bluetooth_manager`) |
| **Model Name** | `Redmi Buds 4 Lite` (`M2231E1`) | `VERIFIED` | BR/EDR RNR + Fast Pair metadata |
| **Fast Pair Model ID** | **`0x08C750`** (`FAST_PAIR_08c750`) | `VERIFIED` | `hardware_version=FAST_PAIR_08c750` in `dumpsys bluetooth_manager` |
| **Bluetooth VID / PID** | `VID=0x02B0`, `PID=0x042C` (BR/EDR Class `0x240404`) | `VERIFIED` | Android `dumpsys bluetooth_manager` & Windows PnP AVRCP (`VID&000102B0`) |
| **Exposed Service UUIDs** | `00001101` (SPP), `0000110b` (A2DP Sink), `0000110e` (AVRCP), `0000111e` (HFP), `df21fe2c` (Fast Pair `0xFE2C`) | `VERIFIED` | `dumpsys bluetooth_manager` |
| **Active Profiles** | `A2DP (1.3 / 0x0103)`, `HFP (1.7 / 0x0107)`, `AVRCP Controller (1.6 / 0x0106)` | `VERIFIED` | `dumpsys bluetooth_manager` |
| **LE Audio / BAS GATT** | `LE_AUDIO = -1`, `BATTERY = -1` | `UNSUPPORTED` | `profile connection policy` in `dumpsys bluetooth_manager` |
| **Negotiated A2DP Optional Codecs** | `optional codec(support=0 \| enabled=-1)` → **SBC Only** (no AAC/LDAC/aptX/LC3) | `VERIFIED` | `dumpsys bluetooth_manager` |
| **A2DP Offload on Phone** | `A2dpOffloadEnabled: false` (software A2DP encode, HAL frame count `1024`, `AUDIO_FORMAT_PCM_32_BIT`) | `VERIFIED` | `dumpsys bluetooth_manager` & `dumpsys media.audio_flinger` |
| **HFP SCO Mic Route** | `bt_sco_hs` (`codec: 0`, `isActiveHfpDevice=true`, `is_preferred_microphone_for_calls=true`) | `VERIFIED` | `dumpsys audio` & `dumpsys bluetooth_manager` |

---

## 2. Observed Battery Evidence (Snapshot 1 — Both Earbuds Out / Connected)

| Slot | Observed Value | Charging State | Low Threshold | Status |
|---|---|---|---|---|
| **Left Earbud** | `100%` | `false` (discharging) | `15%` | `VERIFIED` (`untethered_left_battery=100`) |
| **Right Earbud** | `100%` | `false` (discharging) | `15%` | `VERIFIED` (`untethered_right_battery=100`) |
| **Charging Case** | **`-1` (Unavailable)** | `false` | `19%` | `UNAVAILABLE` (`untethered_case_battery=-1` — NEVER displayed as `0%`) |
| **Charging Cycle Count** | Not exposed by protocol | — | — | `NOT_AVAILABLE` (never fabricated) |
| **Independent Case MAC** | Not independently visible | — | — | `NOT_AVAILABLE` |

### Pending Multi-Scenario HCI Snoop Battery Captures
- Checked `getprop persist.bluetooth.btsnooplogmode`: currently **empty (disabled)**.
- Per Section 4.2/4.3 of the Master Spec, the 6 case-lid scenarios (closed, lid open, left removed, right removed, both removed, charging cable connected) require the user to enable **Bluetooth HCI snoop log** in Developer Options, toggle Bluetooth off/on, and run the timestamped 6-scenario capture (`NEEDS_USER_ACTION`).

---

## 3. Native ANC, Transparency & Host-Processed Virtual ANC Feasibility

| Capability | Status on Redmi Buds 4 Lite | Evidence & Physical Rationale |
|---|---|---|
| **Native Hardware ANC** | `UNSUPPORTED` | Hardware has no feed-forward/feedback ANC DSP or native ANC control characteristic (`M2231E1` is an open-fit passive earbud). |
| **Native Transparency Mode** | `UNSUPPORTED` | No native earbud ambient passthrough mode exposed. |
| **Call Mic ENC (HFP)** | `CONDITIONAL` | Outgoing call voice suppression via phone/HFP only — explicitly NOT in-ear ANC. |
| **Host-Processed Virtual ANC over Bluetooth Classic** | `IMPRACTICAL_OVER_CLASSIC_BT` (Experimental Lab) | Observed on phone: (1) Opening `bt_sco_hs` mic forces Bluetooth Classic HFP/SCO mode, dropping stereo A2DP; (2) `A2dpOffloadEnabled=false` with `1024`-frame HAL buffers (`21.3 ms` per block) plus SBC A2DP transport delay (`~120–220 ms` round-trip) violates broadband acoustic causality (`< 0.5–1.0 ms` required for open-fit broadband cancellation). Host Virtual ANC controller must therefore detect BT Classic route, measure real latency, and **automatically engage safety bypass / degraded mode** instead of faking cancellation, while remaining testable on low-latency wired/USB routes! |
