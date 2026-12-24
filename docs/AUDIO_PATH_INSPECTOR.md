# HORUS OMNI Phase 1 — `HorusAudioPathInspector` Architecture

- **Implementation:** `android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/inspector/HorusAudioPathInspector.kt`
- **Production Entry Point:** `HorusSessionBrain.inspectAudioPath()` (`app/src/main/java/com/horus/audiocompanion/audio/HorusSessionBrain.kt:1786`)
- **Test Suite:** `android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/inspector/HorusAudioPathInspectorTest.kt`

## Real-Source Signal & Diagnostic Flow

```mermaid
flowchart TD
  BRAIN["HorusSessionBrain.inspectAudioPath()"] --> SNAP["AudioPathDiscoverySnapshot\n(Route, SessionId, Backend, Status, Req vs Applied dB)"]
  PCM["HorusDigitalLoudnessMeter / Owned PCM Path"] --> TEL["HorusAudioPathInspector.buildPcmTelemetry()\n(Measured vs Unavailable/Unknown)"]
  SNAP --> INSPECT["HorusAudioPathInspector.inspect()"]
  TEL --> INSPECT
  INSPECT --> CLASS["resolveSafeOutputClass()\n(Unknown/BT/Wired/RouteChange -> PERSONAL)"]
  INSPECT --> RULES["10 Deterministic Diagnostic Rules\n(IgnoredGain, CreateFail, NoControl, SessionMismatch,\nUnsupported, OemClamped, RouteChange, BtDisc,\nSessionReleased, StaleUi)"]
  CLASS --> REPORT["AudioPathInspectionReport\n(signalModificationProven + Findings)"]
  RULES --> REPORT
```

## Core Guarantees
1. **Truthful Metric Availability (`MetricValue<T>`):** On external/platform `AudioEffect` routes where HORUS does not own the PCM buffer, every PCM metric (`postDspRmsDbfs`, `truePeakDbtp`, `gainReductionDb`, etc.) is reported as `MetricValue.Unavailable` — never fabricated.
2. **Output Class Safety (`OutputDeviceClass`):** Unknown, ambiguous, Bluetooth, or wired headset routes default to `PERSONAL`. Any route change or Bluetooth disconnect immediately reverts `EXTERNAL_SPEAKER_PA` to `PERSONAL` until explicitly re-confirmed.
3. **10-Case Deterministic Reasoning:** Explicitly distinguishes requested gain from applied/read-back gain and catches silent no-ops, control theft (`hasControl == false`), session mismatches, OEM clamping, and stale UI state after effect release.
