# HORUS V7 Architecture Decision Records

## 1. Unified Audio Session (`AudioSessionCoordinator`)
- `AudioSessionCoordinator` (`audio/AudioSessionCoordinator.kt`) is the single session authority across `HORUS_MUSIC`, `HORUS_VIDEO`, `FIND_MY_BUDS`, `TRANSPARENCY_MONITOR`, and `TEST_TONE`.
- Acquiring a new session invokes the previous owner's registered stop handler and increments a monotonic `sessionGeneration` so stale callbacks cannot corrupt active state.

## 2. Android System-Wide Audio Limits
- Standard third-party Android apps cannot arbitrarily DSP-process external apps (Spotify, YouTube, browsers) without OEM/system privileges.
- Android `sessionId = 0` global-output insert effects are deprecated and unreliable across vendors (including Xiaomi HyperOS).
- HORUS separates `HORUS Player DSP`, `System media volume (AudioManager.STREAM_MUSIC)`, and `External app DSP: UNAVAILABLE / OEM integration required`.

## 3. Windows System-Wide APO Integration
- Windows system-wide processing requires a native C++ COM APO (`SFX`/`MFX`/`EFX`), INF package, signing, and endpoint association.
- Until a signed native APO installer is built and verified, HORUS Desktop provides app-local DSP + Equalizer APO config export and explicitly marks `System-wide Windows APO: NOT ACTIVE`.
