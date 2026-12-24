# WP-03.00 Repository Baseline & Regression Preservation Matrix

- **Date:** 2026-12-22
- **Branch:** `main` | **HEAD:** `e787a73a937056e061f6d08afbad9fa2eb3af0b8`
- **WP-02 Protection Gate:** **PASSED**
  - `WP-02.01B` (`UNIT_VERIFIED`), `WP-02.01C` (`UNIT_VERIFIED`), `WP-02.01D` (`UNIT_VERIFIED`).
  - `:earbuds-core:test`: `4/4 PASS`
  - `:app:testDebugUnitTest`: `321/321 PASS` across `76` suites (`0` failures)
  - `:app:assembleDebug`: `PASS` (`SHA-256: FBA86A83FB4F8D39D572EC20661664FF5C16098DA615C2632BA0EF9976599E07`)
  - Xiaomi `23117RA68G` Android 16 non-destructive smoke test: `PASS` (`RUNNING_PID=11391`, `0` crashes)

## Existing Reusable Components & Protected Contracts

| Existing Component | Path | Protection / Reuse Plan |
| --- | --- | --- |
| `earbuds-core` Domain & Interpreter | `earbuds-core/src/main/kotlin/com/horus/earbudscore/{Domain.kt,DeclarativePacketInterpreter.kt}` | Preserve all existing public classes/methods verbatim; extend additively in new files inside `com.horus.earbudscore`. |
| Fast Pair & Apple Continuity Decoders | `app/.../bluetooth/{FastPairDecoder.kt,AppleContinuityDecoder.kt}` | Preserve existing Android app callers/tests untouched; add pure-Kotlin core adapters in `earbuds-core`. |
| Existing Earbuds Catalog v2 | `app/src/main/assets/earbuds_catalog.json` | Preserve untouched so `EarbudsIdentityCatalogTest` and `Wp5EarbudImagesTest` keep 100% compatibility; add `assets/device_catalog/universal_models_v1.json`. |
| WP-02 Audio / OEM Boost / Enhanced Tracking | `app/.../audio/**`, `app/.../service/HorusPlaybackService.kt`, `app/.../ui/**` | Do not modify during WP-03.01–03.04 core implementation. |
| Sentry / Desktop / `.cursor` / `.gemini` | `src/buds_lab/**`, `HorusApplication.kt`, `build.gradle.kts`, `AndroidManifest.xml` | Protected untouched. |
