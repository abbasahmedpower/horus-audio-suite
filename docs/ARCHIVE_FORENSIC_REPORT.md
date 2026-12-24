# HORUS OMNI — Phase 0.1 Archive Forensic Report (C3)

- **Date:** 2026-12-24
- **Mode:** STRICT READ-ONLY IN-PLACE INSPECTION (Zero files copied into repository)
- **Inspected Archives (`OBSERVED`):**
  1. `D:\projects and VS\New folder\revese engineering` (`audio.volumebooster.pro` / `com.coocent.volumebooster5`)
  2. `D:\projects and VS\New folder\CAPod` (`eu.darken.capod` v5.5.0-rc0)
  3. `D:\projects and VS\New folder\PodsBattery` (`com.yugongkeji.podstool` vG1.30.2)

---

## 1. Conclusive Answer: Why `audio.volumebooster.pro` Sounds Dramatically Louder on Redmi Note 13 Pro / HyperOS (`OBSERVED`)

Exact `path:line` evidence from `D:\projects and VS\New folder\revese engineering`:

| Component | Exact `path:line` | Observed Behavior |
|---|---|---|
| **API 34+ `DynamicsProcessing` Skip** | `sources\com\coocent\volumebooster5\service\VbService.java:385-392` | `if (i11 < 34 && i11 >= 28 && aVar.f1046a == null)` — **`audio.volumebooster.pro` explicitly SKIPS `DynamicsProcessing` on Android 14 / 15 / 16 (`Build.VERSION.SDK_INT >= 34`)!** On API 28–33 it only called `new DynamicsProcessing(Integer.MAX_VALUE, 0, null)` (`sources\b\v.java:16`). |
| **Session-0 `LoudnessEnhancer` Gain Engine** | `sources\e7\a.java:24, 108-131`; `VbService.java:141-162` | Uses AOSP `new LoudnessEnhancer(0)` on Session 0 (`f2415c = 0`), sets `loudnessEnhancer.setEnabled(true)`, and applies `loudnessEnhancer.setTargetGain(boost_level * 100)` (e.g., `boost_level = 20 -> 2000 mB`, up to `3000 mB`), checking `loudnessEnhancer.getTargetGain()` before updating (`VbService.java:154`). |
| **Session-0 Wake/Pin `Equalizer`** | `VbService.java:395-399` | Creates `new Equalizer(Integer.MAX_VALUE, 0); equalizer.setEnabled(true);` alongside `LoudnessEnhancer(0)` (explains the `EqualizerBundle` Priority `2147483647` observed in live `dumpsys media.audio_flinger`). |
| **Foreground Service Lifecycle** | `VbService.java:361-379` | Runs `startForeground(1001, ...)` with silent notification channel `"channel_1"` to survive OEM background kills. |

### Root-Cause Synthesis
1. On Redmi Note 13 Pro (Android 16 / HyperOS 3.0, API `>= 34`), AOSP `LoudnessEnhancer(0)` (`fe3199be-aed0-413f-87bb-11260eb63cf1`, `insert pref: first`) runs directly inside AudioFlinger's `AudioOut_15` (`DEEP_BUFFER`) MIXER thread and applies direct millibel gain (`0..3000 mB`) cleanly ahead of Dolby `DAP`.
2. In contrast, HORUS's `AndroidLoudnessEnhancerFactory` defaulted to `DynamicsProcessing` on API 34+, which never fell back to `LoudnessEnhancer(0)` as long as `DynamicsProcessing` constructed without throwing — resulting in far weaker audible loudness on HyperOS API 34+ compared to `LoudnessEnhancer(0)`.
3. **Clean-Room HORUS Decision (No Code Copied, No `Integer.MAX_VALUE`, No Dummy `Equalizer` Stack):**
   - Prefer **ONE single `LoudnessEnhancer(0)`** (`0..3000 mB` with `getTargetGain()` read-back & vendor-clamping telemetry) on **Android 14+ (`API >= 34`)** in `SessionZeroBackendMode.AUTO` (keeping `DynamicsProcessing` available via `SessionZeroBackendMode.DYNAMICS_PROCESSING` and on API 28–33).
   - **REJECT** `Integer.MAX_VALUE` priority, **REJECT** stacking a dummy `Equalizer`, **REJECT** `e7/a.java`'s triple create-release-recreate thrash, and **REJECT** all ads/tracking (`play-services-ads-identifier`, `user-messaging-platform`).

---

## 2. `CAPod` (`eu.darken.capod` v5.5.0-rc0) Forensics (`OBSERVED`)
- **Manifest (`CAPod\resources\AndroidManifest.xml:1-120`):** `minSdk=32`, `targetSdk=36`, `BLUETOOTH_SCAN` with `neverForLocation`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, zero ad/tracker permissions.
- **Architectural Patterns Observed:** `BleScanResultReceiver` (non-exported), `BluetoothEventReceiver` (`ACL_CONNECTED`/`ACL_DISCONNECTED`), `WidgetProvider` + `AncWidgetProvider` (`APPWIDGET_UPDATE`, non-exported).
- **License Risk:** `CAPod` is GPL-3.0 licensed; direct code copy is **FORBIDDEN** (`CLEAN_ROOM_REIMPLEMENT` architectural concepts only).

## 3. `PodsBattery` (`com.yugongkeji.podstool` vG1.30.2) Forensics (`OBSERVED`)
- **Manifest (`PodsBattery\resources\AndroidManifest.xml:1-120`):** Closed-source commercial app requesting `AD_ID`, `ACCESS_ADSERVICES_*`, `READ_PHONE_STATE`, `DISABLE_KEYGUARD`, `WRITE_EXTERNAL_STORAGE`, `huawei.android.permission.HW_SIGNATURE_OR_SYSTEM`, and broad `<queries>` for 15+ Chinese app stores/payment apps.
- **Decision:** **REJECT** all code, assets, permissions, ad SDKs, and Accessibility workarounds.
