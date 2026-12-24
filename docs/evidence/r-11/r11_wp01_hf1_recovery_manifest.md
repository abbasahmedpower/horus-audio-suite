# R11-WP01-HF1 Recovery Manifest

Generated: 2026-12-23T08:23:55+02:00

## Baseline
- Branch: main
- HEAD: e787a73a937056e061f6d08afbad9fa2eb3af0b8
- Previously reported dirty entries: 102
- Current dirty entries: 102

## Attribution
All 102 current dirty entries predate this continuation and are classified PRE_EXISTING_DIRTY unless explicitly listed as partial HF1 implementation. Exact pre-edit snapshots/checksums are unavailable; attribution is uncertain for overlapping paths.

## HF1 partial paths
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CanonicalDeviceCatalog.kt (untracked)
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/CanonicalCatalogBridge.kt (untracked)
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CapabilityEvidenceModel.kt (untracked)
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UnifiedDeviceIdentityEngine.kt (untracked)
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalDeviceModels.kt (untracked)
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/DeviceIdentityEvaluator.kt
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/EarbudsIdentityCatalog.kt
- HF1_PARTIALLY_MODIFIED: android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/capability/DeviceCapabilityRegistry.kt
- HF1_NEW_FILE: android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/UniversalCompanionBridge.kt

## Protected
- PROTECTED: android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/BleScannerManager.kt (pre-existing dirty; no edits in this continuation)
- PROTECTED: WP-02/WP-03, DSP/Media3, manifest, settings UI, desktop, research, existing evidence/audits

## Complete current status
 M AGENTS.md
 M android/HorusAudioCompanion/app/build.gradle.kts
 M android/HorusAudioCompanion/app/src/main/AndroidManifest.xml
 M android/HorusAudioCompanion/app/src/main/assets/device_capabilities_registry.json
 M android/HorusAudioCompanion/app/src/main/assets/earbuds_catalog.json
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/HorusApplication.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/MainActivity.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusMedia3AudioProcessor.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusPcmPlayer.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusSessionBrain.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusLoudnessEnhancerAdapter.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusVolumeBoostEngine.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/dsp/HorusTruePeakDsp.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/AppleContinuityDecoder.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/BleScannerManager.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/DeviceIdentityEvaluator.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/EarbudsIdentityCatalog.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/FastPairDecoder.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/capability/DeviceCapabilityRegistry.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoDecoderTelemetry.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoExoPlayerHolder.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoPlayerHost.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusVideoScreen.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/service/HorusPlaybackService.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/EarbudsBatteryHeroSection.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/EarbudsHubScreen.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/HorusApp.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/HorusSettingsScreen.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/LabSettingsHubScreen.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/viewmodel/HorusViewModel.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/viewmodel/MaxBoostViewModel.kt
 M android/HorusAudioCompanion/app/src/main/res/values-ar/strings.xml
 M android/HorusAudioCompanion/app/src/main/res/values/strings.xml
 M android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/HorusPerformanceBenchmarkTest.kt
 M android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/bluetooth/AppleContinuityAndCodecTest.kt
 M android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/ui/HorusUiArchitectureAuditTest.kt
 M desktop/horus-desktop/crates/horus-dsp/src/lib.rs
 M desktop/horus-desktop/crates/horus-dsp/src/limiter.rs
 M docs/PROGRESS.md
 M requirements.txt
 M src/buds_lab/desktop_gui.py
 M src/buds_lab/engineering_lab/cli.py
?? .cursor/
?? .cursorignore
?? .roorules
?? AGENT_BOOTSTRAP_PROMPT.txt
?? GEMINI.md
?? Python/
?? android/HorusAudioCompanion/app/src/main/assets/device_catalog/
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/AudioEffectArbitrator.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusEnhancedSessionTracker.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusOemAudioDiagnostics.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/boost/HorusOemSessionOrchestrator.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/CanonicalCatalogBridge.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/bluetooth/UniversalCompanionBridge.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusAudioSessionRebindCoordinator.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusMedia3DecoderPolicies.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/media/video/HorusPlaybackFallbackAndSnapshot.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/HorusSettingsSections.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/components/HorusEnhancedSessionTrackingSection.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/components/HorusOemAudioDiagnosticsSection.kt
?? android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/ui/components/UniversalDeviceHeroStrip.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/AudioEffectArbitratorTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/HorusDspTestVectorsTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/boost/HorusEnhancedSessionTrackerTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/boost/HorusOemSessionOrchestratorTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/bluetooth/R11CatalogConsolidationAndIdentityBridgeTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/bluetooth/UniversalCompanionBridgeTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/DecoderFallbackStateMachineTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/HorusAudioSessionRebindCoordinatorTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/HorusPlaybackStateSnapshotTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/HorusVideoHotfixRegressionTest.kt
?? android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/media/video/Media3DecoderPolicyTest.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CanonicalDeviceCatalog.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/CapabilityEvidenceModel.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/DeviceVisualAssetResolver.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/StandardBluetoothParsers.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UnifiedDeviceIdentityEngine.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalBatteryEngine.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalDeviceModels.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalSafetyAndAdapters.kt
?? android/HorusAudioCompanion/earbuds-core/src/main/kotlin/com/horus/earbudscore/UniversalStateMachines.kt
?? android/HorusAudioCompanion/earbuds-core/src/test/kotlin/com/horus/earbudscore/R11EvidenceAndIdentityTest.kt
?? android/HorusAudioCompanion/earbuds-core/src/test/kotlin/com/horus/earbudscore/UniversalCompanionCoreTest.kt
?? appdata/
?? docs/adr/ADR-003-universal-earbuds-companion.md
?? docs/agent/
?? docs/evidence/booster_and_feature_regression_audit.md
?? docs/evidence/master/
?? docs/evidence/r-02/
?? docs/evidence/r-03/
?? docs/evidence/r-11/
?? docs/evidence/wp-01-16/
?? docs/evidence/wp-02-01b/
?? docs/evidence/wp-02-01c/
?? docs/evidence/wp-02-01d/
?? docs/evidence/wp-02-final/
?? docs/evidence/wp-03-00/
?? docs/evidence/wp-03-01/
?? docs/evidence/wp-03-06/
?? docs/research/
?? src/buds_lab/sentry_init.py
