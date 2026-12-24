# Booster and Feature Regression Audit

Date: 2026-12-17
Repository: `D:\projects and VS\projects\buds-ble-lab`
Branch: `main`
Current HEAD: `6fc0842d37d411eeaf5d92dc5befe66c29a4dbe7`
Comparison: `backup/pre-unify-70` (`4ee4894`) -> `main` (`6fc0842`)

## Initial state

The eight previously modified tracked files are now clean. The following untracked paths were preserved and not inspected or modified: `.cursor/`, `.cursorignore/`, `Python/`, `android/HorusAudioCompanion/.kotlin/`, and `appdata/`.

`git worktree list` still reports an additional Copilot worktree outside the canonical repository; Phase C is therefore not independently verified as complete.

## Diff scope

The requested booster/UI/audio comparison reports substantial changes in the main branch, including:

- `HorusSessionBrain.kt`: 562 changed lines.
- `HorusBoosterForegroundService.kt`: 675 changed lines.
- `TransparencyMonitorEngine.kt`: 973 changed lines.
- `MainActivity.kt`: 124 changed lines.
- `MaxBoostController.kt`, `HorusDspEngine.kt`, `HorusNoiseCompensationEngine.kt`, `HorusPcmPlayer.kt`, `DspViewModel.kt`, and UI screens also changed.
- `ActiveMicCoordinator.kt` and `AudioRouteResolver.kt` are added on `main` relative to the recovery branch.

The exact complete machine-readable comparison is available from:

```text
git diff backup/pre-unify-70..main -- android/HorusAudioCompanion/app/src/main/java
```

## C1-C7 status

| ID | Finding | Current status |
|---|---|---|
| C1 | Session-0 only activated by manual Lab probe | **Fixed in current code**: `HorusSessionBrain.start()` calls `ensureRouteCalibrated`; automatic calibration calls `runPerDeviceTruthProbe()` when consent is accepted and a record is missing/stale. |
| C2 | Route change cleared Session-0 without re-probe | **Fixed in current code**: `handleRouteChangeSafety()` schedules `ensureRouteCalibrated(debounceMs = 1500L, ...)`. |
| C3 | QuickPanelActivity was launcher instead of MainActivity | **Fixed in current manifest**: `MainActivity` owns the `MAIN`/`LAUNCHER` intent filter; QuickPanelActivity is a separate explicit action. |
| C4 | Mixed Arabic/English QuickPanel detail | **Fixed in current mapper path**: `HorusBoostStatusMapper` has locale-specific `headlineFor()` and `detailFor()` values. |
| C5 | Toggle ON with 0 dB displayed as active boost | **Fixed in current mapper/UI path**: zero gain reports off/standby language and instructs the user to raise the slider above 0 dB. |
| C6 | Possible nested scroll containers | **Not proven closed by this audit**; requires device/UI verification. |
| C7 | Hardcoded 1200 mB fallback clamp | **Fixed in current code**: `HorusSessionBrain.attachToSession()` uses `HorusBoostPolicy.dbToMillibelsFor()` as the policy source of truth. |

## R8 / Release audit

`app/proguard-rules.pro` contains keep rules for manifest components, Room entities/DAOs, WorkManager, Glance, TileService, injected members, and native method descriptors. The current file does not show blanket keep rules for all Compose or Media3 classes, but those frameworks normally provide their own consumer rules. No release failure or runtime R8 stripping result was produced in this read-only audit, so R8 parity remains **UNVERIFIED** until `assembleRelease` and a release artifact inspection pass.

## KSP / ActiveMicCoordinator

`ActiveMicCoordinator.kt` exists on `main` and is a normal Kotlin source class. It depends on coroutines `MutableStateFlow`/`StateFlow` and Java `ExecutorService`/`Executors`; it does not require a generated Hilt/KSP symbol itself. The recovery branch lacked this source while `AppModule` referenced it, explaining the historical `NonExistentClass` KSP failure.

## Regression conclusion

The current source already contains automatic calibration, route-change recovery, MainActivity launcher ownership, policy-based gain conversion, and the added mic coordinator. A complete release build and feature-by-feature runtime verification are still required before claiming the reported booster regression is fixed. No source restoration was performed during this forensic step.
