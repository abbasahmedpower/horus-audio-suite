# HORUS OMNI — Legacy Archive Reuse Matrix (Updated 2026-12-24 — C3)

All decisions below are strictly based on read-only in-place inspection of `D:\projects and VS\New folder\{revese engineering, CAPod, PodsBattery}`. **Zero files were copied into the HORUS repository.**

| Archive | Component / Pattern | Decision | License / Provenance | Technical Risk & HORUS Destination |
|---|---|---|---|---|
| `revese engineering` (`audio.volumebooster.pro`) | API 34+ skip of `DynamicsProcessing` in favor of single Session-0 `LoudnessEnhancer(0)` (`VbService.java:385-392`, `e7/a.java:24-131`) | `CLEAN_ROOM_REIMPLEMENT` | Proprietary decompiled APK (no reuse license) | **Low risk** when cleanly implemented with read-back (`getTargetGain()`), single-effect ownership, and normal priority (`0..10`). Destination: `HorusLoudnessEnhancerAdapter.kt`. |
| `revese engineering` | `new Equalizer(Integer.MAX_VALUE, 0)` + `DynamicsProcessing(Integer.MAX_VALUE, 0, null)` (`VbService.java:397`, `b/v.java:16`) | `REJECT` | Proprietary | **High risk** — violates Android audio-effect citizenship (`Integer.MAX_VALUE` hijacking) and stacks redundant Session-0 effects. |
| `revese engineering` | Triple `LoudnessEnhancer` create/release/recreate loop in `e7/a.java:67-131` | `REJECT` | Proprietary | **Medium risk** — causes Binder/HAL churn and audio glitches. HORUS uses in-place gain updates with delta caching. |
| `revese engineering` | Ad SDKs (`play-services-ads-identifier`, `user-messaging-platform`), `coocent` IPC slave broadcasts | `REJECT` | Proprietary | Unrelated tracking/ads; strictly forbidden in HORUS. |
| `CAPod` (`eu.darken.capod`) | Non-exported `BleScanResultReceiver`, `ACL_CONNECTED`/`ACL_DISCONNECTED` trigger, `neverForLocation` BLE scan, Glance/AppWidget battery cards | `CLEAN_ROOM_REIMPLEMENT` | GPL-3.0 (incompatible with direct copy into proprietary/Apache repo) | **Low risk** as behavioral inspiration only. HORUS already has `BleScannerManager.kt` & `HorusBudsWidget`. |
| `PodsBattery` (`com.yugongkeji.podstool`) | Ad SDKs (`AD_ID`, `ACCESS_ADSERVICES_*`), `READ_PHONE_STATE`, `DISABLE_KEYGUARD`, `HW_SIGNATURE_OR_SYSTEM`, closed-source assets | `REJECT` | Proprietary commercial APK | **High security/privacy/legal risk** — completely rejected. |
