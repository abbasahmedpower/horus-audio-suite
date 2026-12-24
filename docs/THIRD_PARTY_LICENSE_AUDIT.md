# HORUS OMNI — Third-Party License & Provenance Audit (Updated 2026-12-24 — C3)

## 1. Inspected External Reference Archives (Read-Only, Zero Code Copied)

| Reference Archive | Package / Version | License Status | Reuse Verdict |
|---|---|---|---|
| `D:\projects and VS\New folder\revese engineering` | `audio.volumebooster.pro` (`com.coocent.volumebooster5`) | Proprietary commercial APK (no open-source license; JADX-decompiled bytecode only) | **NO CODE/ASSET COPY.** Clean-room behavioral research only (API 34+ `LoudnessEnhancer(0)` observation). |
| `D:\projects and VS\New folder\CAPod` | `eu.darken.capod` `5.5.0-rc0` | GPL-3.0 copyleft (AndroidX Apache-2.0 transitive libs in `META-INF`) | **NO CODE/ASSET COPY.** Clean-room architectural concepts only. |
| `D:\projects and VS\New folder\PodsBattery` | `com.yugongkeji.podstool` `G1.30.2` | Proprietary commercial APK (contains Google Ad Services & vendor-private permissions) | **REJECTED COMPLETELY.** |

## 2. Active HORUS Android Dependencies (`app/build.gradle.kts:50-98`)
- AndroidX (Compose BOM `2024.10.01`, Core `1.15.0`, Media3 `1.5.1`, Room `2.6.1`, DataStore `1.1.1`, WorkManager `2.10.0`, Glance `1.1.1`, Hilt `2.54`, Security-Crypto `1.1.0`): **Apache-2.0** (`OBSERVED`).
- Kotlin (`2.1.20`), Coroutines (`1.10.2`), Coil (`2.7.0`): **Apache-2.0** (`OBSERVED`).
- Sentry Android Gradle Plugin (`6.29.0`): **MIT** (`OBSERVED`).
- JUnit (`4.13.2`, test-only): **EPL-1.0** (`OBSERVED`).
- **Neural Runtimes (Added in Phase 3, Debug ARM64 Hygiene in Phase 4):**
  - `com.microsoft.onnxruntime:onnxruntime-android:1.19.2` (+ JVM test `onnxruntime:1.19.2`): **MIT** (`OBSERVED` / `TESTED`).
  - `com.google.ai.edge.litert:litert:1.4.2`: **Apache-2.0** (`OBSERVED` / `TESTED`).
- **Provisioned Production AI Models (Added in Phase 4 — external app-private `filesDir/ai_models`, NOT bundled in APK):**
  - **breizhn/DTLN** (`https://github.com/breizhn/DTLN`, pinned commit `1de1f15a8b5b7e1c44905618ff2ef70ca8277fbc`): **MIT** (`OBSERVED`).
    - `dtln_model_1.onnx` (`1,458,237` B, SHA-256 `22b91cae3855e5a0620e66a917ca6c82c58db0e842c770f58d86751c5e8d4ae3`)
    - `dtln_model_2.onnx` (`2,510,010` B, SHA-256 `e20c92f9233fccf29cddf86970d0d0161a03aebccc26d6f4d5639c4d5ec2e639`)
    - `dtln_model_1.tflite` (`1,459,944` B, SHA-256 `91281a38e80fe9fd330e28eda7e16fe4e483ee5199a3e687a099939013c25de0`)
    - `dtln_model_2.tflite` (`2,515,804` B, SHA-256 `7ae37ec802862d8a65b5cdabfbcbbe22caaf7cd39e79adf574d15837d1520830`)
