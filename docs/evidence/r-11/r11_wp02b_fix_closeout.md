# R11-WP02B Fix Closeout

Date: 2026-12-23
Status: IMPLEMENTED / VERIFICATION COMPLETE

## Authorization and scope

This continuation was limited to diagnosing and fixing the four identity regressions reported by R11-WP02. No tests were skipped, deleted, or weakened. The existing two-module Gradle graph (`:earbuds-core` and `:app`) was preserved.

Recovery reference: `docs/evidence/r-11/r11_wp01_hf1_recovery_manifest.md`.

## Root causes and minimal fixes

1. `R11EvidenceAndIdentityTest.unifiedIdentityEngine_handlesAllFiveMatchOutcomes_andNeverPromotesNameOrVendorAlone` failed because the `RESEARCH_ONLY` branch of `UnifiedDeviceIdentityEngine` omitted its legacy confidence, so the data-class default `UNKNOWN_DEVICE` was returned. Fixed by explicitly returning `DeviceIdentityConfidence.PROBABLE_MODEL`; evidence remains `E0_UNKNOWN` and the outcome remains `RELATED_MODEL_UNVERIFIED`.
2. `EarbudsIdentityCatalogTest.resolver_matchesRedmiAndFastPairModelId_neverGuessesFromPartialNames_honestyRuleH2` failed because `EarbudsIdentityResolver` had no exact-name-plus-vendor path and fell through to the heuristic fallback. Added an exact catalog-name path requiring the entry's matching vendor ID. Partial names and uncorroborated names still cannot produce a catalog match.
3. `EarbudsIntelligenceAndFixturesTest.identificationPipeline_fourStagesWithConfidenceScoresAndOuiFallback` failed for the same missing exact-name-plus-vendor path. The added path preserves the expected `CATALOG_EXACT_NAME`, 0.90 confidence, and generic fallback behavior for OUI-only resolution.
4. `R11CatalogConsolidationAndIdentityBridgeTest.singleSourceCatalogBridge_eliminatesDriftAcrossLegacyEarbudsAndCapabilityViews` failed because the bridge filtered out `RESEARCH_ONLY` canonical models even though the legacy compatibility mirror contains them. The bridge now projects research-only records while continuing to exclude `UNTESTED_FAMILY` records; no unsupported model is promoted to verified identity.

## Files changed in this continuation

- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/EarbudsIdentityCatalog.kt`
- `android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UnifiedDeviceIdentityEngine.kt`
- `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/CanonicalCatalogBridge.kt`
- `docs/evidence/r-11/r11_wp02b_fix_closeout.md`
- `docs/evidence/r-11/r11_wp02b_tests.txt`
- `docs/evidence/r-11/r11_wp02b_assemble_debug.txt`

## Verification

Resource preflight before verification: approximately 2.153 GB free RAM, 2.158 GB Windows commit headroom, and 2.119 GB free on F:. The proven C1-only profile was used: `-Xmx1024m -XX:MaxMetaspaceSize=288m -XX:TieredStopAtLevel=1`, one worker, in-process Kotlin, sequential execution, and `F:\Temp`/`F:\.gradle` directories.

Exact focused command: recorded in `r11_wp02b_tests.txt`.

- `:earbuds-core:test`: **PASS — 18 tests, 0 failures, 0 errors, 0 skipped**.
- Focused `:app:testDebugUnitTest`: **PASS — 66 tests, 0 failures, 0 errors, 0 skipped**.
- Combined Gradle verification: **BUILD SUCCESSFUL, exit code 0**.
- `:app:assembleDebug`: **PASS, exit code 0**; recorded in `r11_wp02b_assemble_debug.txt`.
- Gradle stop: completed; no Gradle daemons remained.

APK SHA-256:

`49E431057E093299AC1878916311B52B2960F8D8CE532124103D1B16F915654D`

APK: `android/HorusAudioCompanion/app/build/outputs/apk/debug/app-debug.apk`

## Protection verification

- `BleScannerManager.kt`: no edit was made during this WP02B continuation. It was already dirty in the recovery baseline, so exact historical attribution remains **ATTRIBUTION_UNCERTAIN** rather than being falsely claimed from the current diff.
- R-02B and R-03 protected audio/media/DSP paths: no edit was made during this continuation.
- `HorusSettingsScreen.kt`, `AndroidManifest.xml`, Sentry, desktop, `.cursor/`, `.gemini/`, and `AGENTS.md`: no edit was made during this continuation.
- No Git write commands, ADB commands, cache/file deletion, `gradlew clean`, GATT writes, vendor commands, RFCOMM operations, firmware operations, or device operations were performed.
- Static search of the WP02 read-only BLE implementation continues to find no `writeCharacteristic` or `writeDescriptor` calls.

R11-WP02B is complete. Stopping cleanly before R11-WP03.
